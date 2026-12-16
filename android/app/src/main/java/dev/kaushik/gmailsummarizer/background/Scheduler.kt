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
    suspend fun recoverStalledRuns(now: Long = System.currentTimeMillis()) {
        val diagnostic = AppLog.begin(LogEvent.SCHEDULE_RECOVER_STALLED)
        try {
            val lease = repo.dao.lease()
            if (lease != null && lease.expires > now) return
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
                    else -> repo.stage(row.id, Stage.NeedsAttention, "Processing stopped unexpectedly. Tap Resume to try again.")
                }
                AppLog.event(LogEvent.SCHEDULE_RECOVER_STALLED, runId = row.id, stage = stage)
            }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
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
            for (account in repo.accounts()) {
                if (!account.enabled || !account.schedule.enabled || account.authPaused) { work.cancelAllWorkByTag("schedule:${account.id}"); continue }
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
