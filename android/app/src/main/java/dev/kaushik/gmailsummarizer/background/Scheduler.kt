package dev.kaushik.gmailsummarizer.background

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import android.content.Context
import androidx.room.withTransaction
import androidx.work.*
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.domain.DigestScheduler
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.time.*
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** LocalDateTime.atZone moves gaps forward and uses the earlier offset for overlaps. */
fun dailyInstant(date: LocalDate, time: LocalTime, zone: ZoneId): Instant = date.atTime(time).atZone(zone).withEarlierOffsetAtOverlap().toInstant()
fun nextDaily(now: Instant, time: LocalTime, zone: ZoneId): Instant {
    val date = now.atZone(zone).toLocalDate()
    val today = dailyInstant(date, time, zone)
    return if (today > now) today else dailyInstant(date.plusDays(1), time, zone)
}
/** Longer than the 240 s worker step timeout plus WorkManager scheduling slack. */
const val STALL_AFTER_MS = 15 * 60_000L
@Serializable data class SlotTask(val accountId: String, val version: String, val date: String, val zone: String)
@Singleton class Scheduler @Inject constructor(@ApplicationContext context: Context, private val repo: Repository) : DigestScheduler {
    private val work = WorkManager.getInstance(context)
    override suspend fun enqueueRun(request: RunRequest): RunId {
        val diagnostic = AppLog.begin(LogEvent.SCHEDULE_ENQUEUE_RUN)
        try {
            var created: String? = null
            val id = repo.db.withTransaction {
                val account = repo.get<Account>(request.accountId) ?: throw AppFailure("ACCOUNT_MISSING", "Add a Gmail account first.")
                require(account.enabled) { "Enable the selected account first." }
                val active = repo.dao.accountRuns(account.id).firstOrNull { Stage.valueOf(it.stage) !in terminalStages }
                if (active != null) return@withTransaction active.id
                if (request.slot != null) repo.dao.slot(request.slot)?.let { return@withTransaction it.runId }
                val llm = repo.get<LlmProfile>(account.llmId) ?: throw AppFailure("LLM_MISSING", "Assign an LLM profile in account settings.")
                val defaults = account.overrides ?: repo.defaults()
                val processing = defaults.copy(hours = request.hours ?: defaults.hours, maxEmails = request.maxEmails ?: defaults.maxEmails)
                processing.validate()
                val snapshot = RunSnapshot(account, llm, processing, request)
                val new = newId()
                val now = System.currentTimeMillis()
                repo.dao.insertRun(RunRow(new, account.id, Stage.Queued.name, now, now, repo.vault.encrypt(new, codec.encodeToString(snapshot)), request.slot))
                if (request.slot != null) repo.dao.claimSlot(SlotClaim(request.slot, new, account.id))
                created = new
                new
            }
            AppLog.event(if (created != null) LogEvent.SCHEDULE_CREATED else LogEvent.SCHEDULE_REUSED, runId = id)
            created?.let { continueRun(it) }
            return RunId(id)
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    suspend fun continueRun(id: String, delaySeconds: Long = 0) {
        val diagnostic = AppLog.begin(LogEvent.SCHEDULE_CONTINUE_RUN, runId = id)
        try {
            AppLog.event(LogEvent.SCHEDULE_CONTINUATION, runId = id, count = delaySeconds.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            val row = repo.dao.run(id) ?: return
            val snapshot = repo.snapshot(row)
            val scheduled = snapshot.request.slot != null
            val schedule = snapshot.account.schedule
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (scheduled && schedule.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                .setRequiresCharging(scheduled && schedule.charging).build()
            val request = OneTimeWorkRequestBuilder<RunWorker>().setInputData(workDataOf("runId" to id))
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).addTag("run:$id").build()
            work.enqueueUniqueWork("digest-pipeline", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    /**
     * A run whose worker died (process killed, crash outside the worker's handlers) keeps its last stage forever.
     * Runs idle longer than any single step can take are re-queued once, then marked Needs attention.
     * A run caught mid-send is never retried: it becomes Delivery uncertain.
     */
    suspend fun recoverStalledRuns(now: Long = System.currentTimeMillis()): List<String> {
        val diagnostic = AppLog.begin(LogEvent.SCHEDULE_RECOVER_STALLED)
        val gaveUp = mutableListOf<String>()
        try {
            val lease = repo.dao.lease()
            if (lease != null && lease.expires > now) return gaveUp
            for (row in repo.dao.runs()) {
                val stage = Stage.valueOf(row.stage)
                if (stage in terminalStages || stage == Stage.RetryScheduled || now - row.updated < STALL_AFTER_MS) continue
                if (row.cancelled) { repo.stage(row.id, Stage.Cancelled, "Cancelled."); continue }
                when {
                    stage == Stage.Sending -> {
                        repo.dao.outbox(row.id)?.let { repo.dao.transition(it.id, Stage.Sending.name, Stage.DeliveryUncertain.name) }
                        repo.stage(row.id, Stage.DeliveryUncertain, "Interrupted during sending; inspect Sent mail before retrying.")
                    }
                    row.attempts < 1 -> {
                        repo.dao.updateRun(row.copy(attempts = row.attempts + 1, status = "Stopped unexpectedly; resuming.", updated = now))
                        continueRun(row.id)
                    }
                    else -> { repo.stage(row.id, Stage.NeedsAttention, "Processing stopped unexpectedly. Tap Resume to try again."); gaveUp += row.id }
                }
                AppLog.event(LogEvent.SCHEDULE_RECOVER_STALLED, runId = row.id, stage = stage)
            }
            return gaveUp
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    /**
     * Records a scheduled day that produced no digest. Manual runs and previews have no slot and never land here.
     * Returns the item while the user has not yet been told about this kind of failure for this day.
     */
    suspend fun recordFailure(runId: String, code: String, reason: String): BacklogItem? {
        val diagnostic = AppLog.begin(LogEvent.BACKLOG_SAVED, runId = runId)
        try {
            val (row, snapshot, date) = scheduledDay(runId) ?: return null
            val existing = repo.backlog(row.accountId).firstOrNull { it.date == date }
            val item = existing?.copy(failures = existing.failures + 1, code = code, reason = reason, runId = runId)
                ?: BacklogItem(row.accountId, date, snapshot.zone, code, reason, runId = runId)
            repo.putBacklog(item)
            repo.get<Account>(row.accountId)?.let { scheduleSameDayRetry(it) }
            return item.takeUnless { it.alerted == failureKind(code).name }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    /** A day with no run to point at: the slot worker came late and skipped it. Saved without an alert; nothing failed. */
    suspend fun saveMissedDays(account: Account, task: SlotTask, scheduled: LocalDate, latest: LocalDate) {
        for (day in missedDays(scheduled, latest)) {
            if (repo.dao.slot("${account.id}:${task.version}:$day:${task.zone}") != null) continue
            if (repo.backlog(account.id).any { it.date == day.toString() }) continue
            repo.putBacklog(BacklogItem(account.id, day.toString(), task.zone, "SLOT_MISSED", "The app did not run at the scheduled time.", alerted = FailureKind.Other.name))
            AppLog.event(LogEvent.BACKLOG_SAVED)
        }
    }
    /**
     * Called once a scheduled run has ended in a failure state. Saves the day, then tells the user once per kind:
     * a Gmail problem is a phone notification only; Gmail working but the LLM failing is a notification and an email.
     * Then the retry cycle goes on to the next owed day, so one stubborn day cannot hold up the others.
     */
    suspend fun onScheduledFailure(runId: String, code: String, reason: String, alerts: AlertSink) {
        val (row) = scheduledDay(runId) ?: return   // manual runs and previews are not scheduled days: nothing to save or continue
        val item = recordFailure(runId, code, reason)
        if (item != null) {
            val account = repo.get<Account>(item.accountId)
            val kind = failureKind(item.code)
            if (account != null) {
                repo.putBacklog(item.copy(alerted = kind.name))
                runCatching { alerts.notify(account, item, kind) }.onFailure { AppLog.failure(LogEvent.ALERT_SENT, it) }
                if (kind == FailureKind.Llm) runCatching { alerts.email(account, item) }.onFailure { AppLog.failure(LogEvent.NOTICE_EMAIL, it) }
            }
        }
        repo.backlog(row.accountId).firstOrNull { it.runId == runId && it.failures == MAX_BACKLOG_ATTEMPTS }?.let { stuck ->
            repo.get<Account>(stuck.accountId)?.let { account -> runCatching { alerts.stuck(account, stuck) }.onFailure { AppLog.failure(LogEvent.ALERT_SENT, it) } }
        }
        if (repo.backlog(row.accountId).any { it.pending }) drainBacklog(row.accountId)
    }
    /** The run, its snapshot and the day it belongs to, for a scheduled or backlog run only. Manual runs and previews give null. */
    private suspend fun scheduledDay(runId: String): Triple<RunRow, RunSnapshot, String>? {
        val row = repo.dao.run(runId) ?: return null
        val snapshot = repo.snapshot(row)
        if (snapshot.request.preview) return null
        val date = snapshot.request.slot?.let(::slotDay) ?: return null
        return Triple(row, snapshot, date)
    }
    /**
     * A scheduled run that ended Sent or NoNewMail: its day is no longer owed. Then the retry cycle moves on to the
     * next owed day. Today's own run starts a cycle only when "Retry on the next day" is on. Runs without a slot
     * (manual, preview) are ignored.
     */
    suspend fun onScheduledSuccess(runId: String) {
        val (row, _, date) = scheduledDay(runId) ?: return
        val owed = repo.backlog(row.accountId)
        val wasOwed = owed.any { it.date == date }
        if (wasOwed) { repo.clearBacklog(row.accountId, date); AppLog.event(LogEvent.BACKLOG_CLEARED, runId = runId) }
        val rest = owed.filter { it.date != date }
        if (rest.isEmpty()) { work.cancelUniqueWork("backlog:${row.accountId}"); return }
        val account = repo.get<Account>(row.accountId) ?: return
        if (startsNextDayCycle(account.schedule, wasOwed)) rest.filterNot { it.stuck() }.forEach { repo.putBacklog(it.copy(pending = true)) }
        if (rest.any { it.pending } || startsNextDayCycle(account.schedule, wasOwed)) drainBacklog(row.accountId)
    }
    /** "Run backlog now" and a same-day retry both start a cycle: every owed day becomes pending, oldest first. */
    suspend fun startCycle(accountId: String, includeStuck: Boolean = false): RunId? {
        repo.backlog(accountId).filter { includeStuck || !it.stuck() }.forEach { repo.putBacklog(it.copy(pending = true)) }
        return drainBacklog(accountId)
    }
    /** The user gives up on a day: it leaves the backlog. Its mail is not marked delivered, so nothing is hidden. */
    suspend fun skipDay(accountId: String, date: String) {
        repo.clearBacklog(accountId, date)
        if (repo.backlog(accountId).isEmpty()) work.cancelUniqueWork("backlog:$accountId")
    }
    /** A repaired App Password lets the owed days run again, if a retry option is on. Never starts one when both are off. */
    suspend fun afterRepair(accountId: String): RunId? {
        val account = repo.get<Account>(accountId) ?: return null
        if (!account.enabled || account.authPaused || !(account.schedule.retrySameDay || account.schedule.retryNextDay)) return null
        return if (repo.backlog(accountId).isEmpty()) null else startCycle(accountId)
    }
    /** Writes the days that left no trace into the backlog, silently: nothing failed, the app just was not running. */
    suspend fun saveGapDays(account: Account) {
        val schedule = account.schedule
        if (!account.enabled || !schedule.enabled) return
        val zone = if (schedule.zone.isBlank()) ZoneId.systemDefault() else runCatching { ZoneId.of(schedule.zone) }.getOrDefault(ZoneId.systemDefault())
        val known = repo.dao.slotIds(account.id).mapNotNull(::slotDay).toSet() + repo.backlog(account.id).map { it.date }
        val gaps = gapDays(Instant.now(), schedule.since, LocalTime.parse(schedule.time), zone, known)
        for (day in gaps) repo.putBacklog(BacklogItem(account.id, day.toString(), zone.id, "SLOT_MISSED", "The app did not run at the scheduled time.", alerted = FailureKind.Other.name))
        if (gaps.isNotEmpty()) { AppLog.event(LogEvent.BACKLOG_SAVED, count = gaps.size); scheduleSameDayRetry(account) }
    }
    /**
     * Starts the oldest pending day, one at a time, so three missed days produce three separate digests. A failed run
     * is resumed in place, which keeps that day's window and any summaries already paid for; a day that never ran, or
     * whose saved state would fail the same way again, gets a fresh run whose mail window ends at that day's slot time.
     * Each day is attempted once per cycle: it stops being pending when started, so a failing day goes to the back.
     */
    suspend fun drainBacklog(accountId: String): RunId? {
        val diagnostic = AppLog.begin(LogEvent.BACKLOG_DRAIN)
        try {
            val account = repo.get<Account>(accountId)?.takeIf { it.enabled && !it.authPaused } ?: return null
            if (repo.dao.accountRuns(accountId).any { Stage.valueOf(it.stage) !in terminalStages }) return null
            val item = pendingInOrder(repo.backlog(accountId)).firstOrNull() ?: return null
            repo.putBacklog(item.copy(pending = false))   // the attempt is consumed up front, so a throw below cannot loop
            val failed = item.runId?.let { repo.dao.run(it) }
            if (failed != null && item.code !in FRESH_RUN_CODES && Stage.valueOf(failed.stage) in setOf(Stage.NeedsAttention, Stage.Failed)) {
                if (resumeRun(failed.id)) return RunId(failed.id)
                return drainBacklog(accountId)
            }
            val zone = runCatching { ZoneId.of(item.zone) }.getOrDefault(ZoneId.systemDefault())
            val end = dailyInstant(LocalDate.parse(item.date), LocalTime.parse(account.schedule.time), zone).toEpochMilli()
            val slot = "backlog:${account.id}:${item.date}:${newId()}"
            val id = enqueueRun(RunRequest(account.id, preview = false, slot = slot, windowEnd = end))
            repo.putBacklog(item.copy(runId = id.value, pending = false))
            return id
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    /** Same rule as the Resume button; a run that is sending, sent or uncertain is never touched. */
    private suspend fun resumeRun(id: String): Boolean {
        val row = repo.dao.run(id) ?: return false
        val out = repo.dao.outbox(id)
        if (out?.state in setOf(Stage.Sending.name, Stage.DeliveryUncertain.name, Stage.Sent.name)) return false
        val spool = repo.dao.spool(id)
        val now = System.currentTimeMillis()
        val next = resumeStage(out != null, spool?.complete == true && spool.created > now - 86_400_000)
        repo.dao.updateRun(row.copy(stage = next.name, status = "Retrying a missed day.", cancelled = false, attempts = 0, updated = now))
        if (out != null) repo.dao.updateOutbox(out.copy(state = Stage.ReadyToSend.name))
        continueRun(id)
        return true
    }
    /** Repeats every N hours until the next scheduled daily run, which takes over. */
    suspend fun scheduleSameDayRetry(account: Account) {
        val schedule = account.schedule
        if (!schedule.retrySameDay || !schedule.enabled) return
        val zone = if (schedule.zone.isBlank()) ZoneId.systemDefault() else runCatching { ZoneId.of(schedule.zone) }.getOrDefault(ZoneId.systemDefault())
        val now = Instant.now()
        val delay = sameDayRetryDelay(now, schedule.retryHours, nextDaily(now, LocalTime.parse(schedule.time), zone)) ?: return
        val request = OneTimeWorkRequestBuilder<BacklogWorker>().setInputData(workDataOf("accountId" to account.id))
            .setInitialDelay(delay.toMillis(), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (schedule.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).setRequiresCharging(schedule.charging).build())
            .addTag("schedule:${account.id}").build()
        work.enqueueUniqueWork("backlog:${account.id}", ExistingWorkPolicy.REPLACE, request)
    }
    override suspend fun cancelRun(runId: RunId) {
        val diagnostic = AppLog.begin(LogEvent.SCHEDULE_CANCEL_RUN)
        try {
            val row = repo.dao.run(runId.value) ?: return
            repo.dao.updateRun(row.copy(cancelled = true, status = if (row.stage == Stage.Sending.name) "Cancellation requested; sending may already have occurred." else "Cancellation requested."))
            // Do not cancel the shared chain, which would also cancel other accounts' jobs.
            if (Stage.valueOf(row.stage) !in setOf(Stage.Sending, Stage.DeliveryUncertain, Stage.Sent)) {
                repo.stage(row.id, Stage.Cancelled, "Cancelled before submission.")
                repo.dao.deleteSpool(row.id); repo.dao.deleteBatches(row.id)
            }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    override suspend fun reconcileSchedules() {
        val diagnostic = AppLog.begin(LogEvent.SCHEDULE_RECONCILE_SCHEDULES)
        try {
            val recovery = PeriodicWorkRequestBuilder<ReconcileWorker>(6, TimeUnit.HOURS).build()
            work.enqueueUniquePeriodicWork("schedule-recovery", ExistingPeriodicWorkPolicy.KEEP, recovery)
            for (stored in repo.accounts()) {
                var account = stored
                if (account.enabled && account.schedule.enabled && account.schedule.since == 0L) {
                    account = account.copy(schedule = account.schedule.copy(since = System.currentTimeMillis()))
                    repo.put(account.id, "account", account)
                }
                if (!account.enabled || !account.schedule.enabled || account.authPaused) { work.cancelAllWorkByTag("schedule:${account.id}"); continue }
                runCatching { saveGapDays(account) }.onFailure { AppLog.failure(LogEvent.BACKLOG_SAVED, it) }
                val schedule = account.schedule
                val zone = if (schedule.zone.isBlank()) ZoneId.systemDefault() else ZoneId.of(schedule.zone)
                val time = LocalTime.parse(schedule.time)
                val now = Instant.now()
                val due = nextDaily(now, time, zone)
                val date = due.atZone(zone).toLocalDate().toString()
                val slotId = "slot:${account.id}:${schedule.version}:$date:${zone.id}"
                repo.put(slotId, "slot", SlotTask(account.id, schedule.version, date, zone.id))
                val request = OneTimeWorkRequestBuilder<SlotWorker>().setInputData(workDataOf("slotId" to slotId))
                    .setInitialDelay(Duration.between(now, due).toMillis().coerceAtLeast(0), TimeUnit.MILLISECONDS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(if (schedule.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).setRequiresCharging(schedule.charging).build())
                    .addTag("schedule:${account.id}").build()
                work.enqueueUniqueWork(slotId, ExistingWorkPolicy.KEEP, request)
            }
            // Repair queued work after process death without changing a Sending record into a retry.
            val lease = repo.dao.lease()
            if (lease == null || lease.expires < System.currentTimeMillis()) {
                repo.dao.sending().forEach { out ->
                    repo.dao.transition(out.id, Stage.Sending.name, Stage.DeliveryUncertain.name)
                    repo.stage(out.runId, Stage.DeliveryUncertain, "Interrupted during submission. Reconcile before retrying.")
                }
            }
            repo.dao.expireSpool(System.currentTimeMillis() - 86_400_000)
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
