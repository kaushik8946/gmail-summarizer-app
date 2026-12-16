package dev.kaushik.gmailsummarizer.background

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.*
import dev.kaushik.gmailsummarizer.SummarizerApplication
import dev.kaushik.gmailsummarizer.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.time.*

class RunWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val diagnostic = AppLog.begin(LogEvent.RUN_WORKER)
        try {
            val app = applicationContext as SummarizerApplication
            val repo = app.repo
            val id = inputData.getString("runId") ?: return Result.failure()
            val owner = this.id.toString()
            AppLog.event(LogEvent.WORKER_RUN, runId = id, count = runAttemptCount)
            if (!repo.claim(owner)) { AppLog.event(LogEvent.WORKER_LEASE_BUSY, runId = id); return Result.retry() }
            try {
                val more = withTimeout(240_000) { app.coordinator.step(id) }
                repo.dao.run(id)?.takeIf { it.attempts != 0 }?.let { repo.dao.updateRun(it.copy(attempts = 0)) }
                if (more) app.scheduler.continueRun(id)
                return Result.success()
            } catch (failure: TimeoutCancellationException) {
                AppLog.failure(LogEvent.WORKER_TIMEOUT, failure, id)
                val row = repo.dao.run(id) ?: return Result.success()
                if (row.stage == Stage.Sending.name) {
                    repo.dao.outbox(id)?.let { repo.dao.transition(it.id, Stage.Sending.name, Stage.DeliveryUncertain.name) }
                    repo.stage(id, Stage.DeliveryUncertain, "Interrupted during sending; inspect Sent mail.")
                } else app.scheduler.continueRun(id)
                return Result.success()
            } catch (cancel: CancellationException) {
                // State remains durable; an interrupted Sending record is reconciled as uncertain.
                throw cancel
            } catch (failure: AppFailure) {
                AppLog.failure(LogEvent.WORKER_FAILURE, failure, id)
                val row = repo.dao.run(id) ?: return Result.success()
                if (failure.code == "RUN_CANCELLED") {
                    repo.stage(id, Stage.Cancelled, failure.safeMessage)
                    repo.dao.deleteSpool(id); repo.dao.deleteBatches(id)
                    return Result.success()
                }
                if (failure.code == "MAIL_AUTH") repo.get<Account>(row.accountId)?.let { repo.put(it.id, "account", it.copy(authPaused = true)) }
                if (failure.retryable && row.attempts < 2 && row.stage != Stage.Sending.name) {
                    repo.dao.updateRun(row.copy(attempts = row.attempts + 1, status = failure.safeMessage, updated = System.currentTimeMillis()))
                    app.scheduler.continueRun(id, maxOf(failure.retryAfterSeconds ?: 0, (30L shl row.attempts) + (0..15).random()))
                } else repo.stage(id, Stage.NeedsAttention, "${failure.code}: ${failure.safeMessage}")
                return Result.success()
            } catch (failure: Throwable) {
                // Throwable, not Exception: a class-initialisation Error (e.g. a bad regex) must still end the
                // run visibly instead of leaving it on its last stage forever. VirtualMachineErrors are rethrown.
                if (failure is VirtualMachineError) throw failure
                AppLog.failure(LogEvent.WORKER_FAILURE, failure, id)
                val out = repo.dao.outbox(id)
                if (out?.state == Stage.Sending.name) {
                    repo.dao.transition(out.id, Stage.Sending.name, Stage.DeliveryUncertain.name)
                    repo.stage(id, Stage.DeliveryUncertain, "Submission may have occurred; inspect Sent mail.")
                } else repo.stage(id, Stage.NeedsAttention, "Processing stopped safely. Check settings, storage availability and device unlock; then retry.")
                return Result.success()
            } finally { withContext(NonCancellable) { repo.dao.releaseLease(owner) } }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
class SlotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val diagnostic = AppLog.begin(LogEvent.SLOT_WORKER)
        try {
            val app = applicationContext as SummarizerApplication
            return try {
                val slotId = inputData.getString("slotId") ?: return Result.failure()
                val task = app.repo.get<SlotTask>(slotId) ?: return Result.success()
                val account = app.repo.get<Account>(task.accountId) ?: return Result.success()
                if (!account.enabled || !account.schedule.enabled || account.authPaused || account.schedule.version != task.version) return Result.success()
                val effectiveZone = account.schedule.zone.ifBlank { ZoneId.systemDefault().id }
                if (effectiveZone != task.zone) { app.scheduler.reconcileSchedules(); return Result.success() }
                val now = Instant.now().atZone(ZoneId.of(task.zone))
                val scheduledDate = LocalDate.parse(task.date)
                val latest = if (now.toLocalTime() >= LocalTime.parse(account.schedule.time)) now.toLocalDate() else now.toLocalDate().minusDays(1)
                // Old delayed slots coalesce into the latest daily slot, never a replay per missed day.
                if (scheduledDate > latest) { app.scheduler.reconcileSchedules(); return Result.success() }
                val date = maxOf(scheduledDate, latest)
                val identity = "${account.id}:${task.version}:$date:${task.zone}"
                app.scheduler.enqueueRun(RunRequest(account.id, preview = false, slot = identity))
                app.scheduler.reconcileSchedules()
                Result.success()
            } catch (failure: Exception) { AppLog.failure(LogEvent.WORKER_RETRY, failure); Result.retry() }
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
class ReconcileWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = AppLog.trace(LogEvent.RECONCILE_WORKER) { reconcile() }
    private suspend fun reconcile(): Result = try {
        val app = applicationContext as SummarizerApplication
        app.scheduler.reconcileSchedules()
        app.scheduler.recoverStalledRuns()
        val days = app.preferences.state.firstCompat().retention
        if (days > 0) {
            val cutoff = System.currentTimeMillis() - days * 86_400_000L
            app.repo.dao.runs().filter { it.created < cutoff && Stage.valueOf(it.stage) in terminalStages && it.stage != Stage.DeliveryUncertain.name }.forEach { row ->
                app.repo.dao.deleteSpool(row.id); app.repo.dao.deleteBatches(row.id); app.repo.dao.deleteOutbox(row.id); app.repo.dao.deleteRun(row.id)
            }
        }
        Result.success()
    } catch (failure: Exception) { AppLog.failure(LogEvent.WORKER_RETRY, failure); Result.retry() }
}
private suspend fun <T> kotlinx.coroutines.flow.Flow<T>.firstCompat(): T = this.first()
class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_TIME_CHANGED && intent.action != Intent.ACTION_TIMEZONE_CHANGED) return
        AppLog.event(LogEvent.CLOCK_CHANGED)
        WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<ReconcileWorker>().build())
    }
}
