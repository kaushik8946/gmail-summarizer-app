package dev.kaushik.gmailsummarizer.core.logging

import android.util.Log
import dev.kaushik.gmailsummarizer.core.domain.DeliveryOutcome
import dev.kaushik.gmailsummarizer.core.model.AppFailure
import dev.kaushik.gmailsummarizer.core.model.ExtractionStatus
import dev.kaushik.gmailsummarizer.core.model.Stage
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong

/** Only fixed keys, enums, numeric metadata and validated opaque run IDs reach Logcat. */
object AppLog {
    const val TAG = "GS_TRACE"
    private val logger = DiagnosticLogger { priority, line -> Log.println(priority, TAG, line); Unit }
    fun begin(event: LogEvent, runId: String? = null) = logger.begin(event, runId)
    fun event(event: LogEvent, runId: String? = null, stage: Stage? = null, count: Int? = null, httpStatus: Int? = null) =
        logger.event(event, runId, stage, count, httpStatus)
    fun failure(event: LogEvent, failure: Throwable, runId: String? = null) = logger.failure(event, failure, runId)
    fun screen(route: String) = logger.screen(route)
    fun extraction(status: ExtractionStatus) = logger.extraction(status)
    fun delivery(runId: String, outcome: DeliveryOutcome) = logger.delivery(runId, outcome)

    /** Finally also runs for non-local returns and coroutine cancellation. */
    inline fun <T> trace(event: LogEvent, block: () -> T): T {
        val span = begin(event)
        try { return block() }
        catch (failure: Throwable) { span.failed(failure); throw failure }
        finally { span.close() }
    }
}

/** Separate sink makes privacy and failure isolation testable without Android's Log implementation. */
internal class DiagnosticLogger(private val sink: (Int, String) -> Unit) {
    private val session = UUID.randomUUID().toString()
    private val sequence = AtomicLong()
    private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val routes = setOf("home", "history", "settings", "accounts", "account/{id}", "profiles", "profile/{id}", "passwords", "password/{id}", "processing", "categories", "ignored", "prompts", "privacy", "welcome", "diagnostics", "run/{id}")
    private fun runField(id: String?) = if (id == null) "" else " run=${if (uuid.matches(id)) id else "REDACTED"}"
    private fun write(priority: Int, line: String) {
        // Logging must never break processing, including when Android's JVM stub throws in tests.
        try { sink(priority, "session=$session $line") } catch (_: Throwable) { /* Diagnostic sink only. */ }
    }
    fun begin(event: LogEvent, runId: String?): LogSpan {
        val operation = sequence.incrementAndGet()
        val fields = "key=GS.${event.name} op=$operation${runField(runId)}"
        val priority = if (event.name.startsWith("VAULT_")) Log.DEBUG else Log.INFO
        write(priority, "$fields phase=START")
        return LogSpan { phase, elapsed, error -> write(if (error == null) priority else Log.WARN, "$fields phase=$phase elapsed_ms=$elapsed${error?.let { " error=$it" }.orEmpty()}") }
    }
    fun event(event: LogEvent, runId: String? = null, stage: Stage? = null, count: Int? = null, httpStatus: Int? = null) {
        write(Log.INFO, buildString {
            append("key=GS.${event.name} phase=EVENT${runField(runId)}")
            stage?.let { append(" stage=${it.name}") }
            count?.let { append(" count=$it") }
            httpStatus?.let { append(" http_status=$it") }
        })
    }
    fun failure(event: LogEvent, failure: Throwable, runId: String? = null) =
        write(Log.WARN, "key=GS.${event.name} phase=FAILURE${runField(runId)} error=${safeFailure(failure)}")
    fun screen(route: String) = write(Log.INFO, "key=GS.UI_SCREEN phase=EVENT screen=${if (route in routes) route else "UNKNOWN"}")
    fun extraction(status: ExtractionStatus) = write(Log.INFO, "key=GS.ATTACHMENT_RESULT phase=EVENT status=${status.name}")
    fun delivery(runId: String, outcome: DeliveryOutcome) = write(Log.INFO, "key=GS.DELIVERY_RESULT phase=EVENT${runField(runId)} outcome=${when (outcome) { DeliveryOutcome.Accepted -> "Accepted"; DeliveryOutcome.Rejected -> "Rejected"; DeliveryOutcome.Uncertain -> "Uncertain" }}")
}

class LogSpan internal constructor(private val emit: (String, Long, String?) -> Unit) {
    private val started = System.nanoTime()
    private var error: String? = null
    fun failed(failure: Throwable) { error = safeFailure(failure) }
    fun close() { emit(if (error == "CANCELLED") "CANCELLED" else if (error != null) "FAILURE" else "END", ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0), error) }
}

/** Never read a throwable message, cause, stack trace, or arbitrary class name. */
internal fun safeFailure(failure: Throwable): String = when (failure) {
    is CancellationException -> "CANCELLED"
    is AppFailure -> failure.code.takeIf { it in knownFailureCodes } ?: "APP_FAILURE"
    is IllegalArgumentException -> "VALIDATION"
    is java.io.IOException -> "IO"
    is java.security.GeneralSecurityException -> "SECURITY"
    else -> "UNEXPECTED"
}
private val knownFailureCodes = setOf(
    "LLM_AUTH", "LLM_RATE", "LLM_SERVER", "LLM_CONFIG",
    "ACCOUNT_DISABLED", "ACCOUNT_MISSING", "ACCOUNT_REMOVED", "DIGEST_MISSING", "EXTRACTION_BUDGET", "EXTRACTION_TIMEOUT", "KEY_UNAVAILABLE", "LLM_CONTEXT", "LLM_EMPTY", "LLM_ENDPOINT", "LLM_JSON", "LLM_MERGE", "LLM_MISSING", "LLM_NETWORK", "LLM_REFUSAL", "LLM_REQUEST_BUDGET", "LLM_SINGLE_TOO_LARGE", "LLM_SPLIT_LIMIT", "LLM_STREAM", "MAIL_AUTH", "MAIL_CANDIDATE_BUDGET", "MAIL_ID_CHANGED", "MAIL_MISSING", "MAIL_NETWORK", "RESERVED_COVERAGE", "RUN_CANCELLED", "RUN_MISSING", "SMTP_NETWORK", "SOURCE_BUDGET", "STALE_PREVIEW"
)
