package dev.kaushik.gmailsummarizer.ui

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import dev.kaushik.gmailsummarizer.core.model.AppFailure
import dev.kaushik.gmailsummarizer.core.model.ConnectionCheck
import kotlinx.coroutines.CancellationException

/** Always produce an on-screen result for a completed test, without exposing provider exceptions. */
internal suspend fun runConnectionCheck(service: String, test: suspend () -> ConnectionCheck): ConnectionCheck = try {
    test().copy(service = service)
} catch (cancel: CancellationException) {
    throw cancel
} catch (failure: AppFailure) {
    AppLog.failure(LogEvent.UI_CONNECTION_CHECK, failure)
    val detail = when {
        service == "LLM" && failure.code == "LLM_AUTH" -> "API key rejected or access denied. Check the API key and model permissions."
        service == "LLM" && failure.code == "KEY_UNAVAILABLE" -> "API key unavailable. Enter an API key, then test again."
        else -> failure.safeMessage
    }
    ConnectionCheck(service, false, detail)
} catch (failure: IllegalArgumentException) {
    AppLog.failure(LogEvent.UI_CONNECTION_CHECK, failure)
    ConnectionCheck(service, false, "Check the connection settings and credential format, then test again.")
} catch (failure: Exception) {
    AppLog.failure(LogEvent.UI_CONNECTION_CHECK, failure)
    ConnectionCheck(service, false, "Connection test could not complete. Check your network, settings and device unlock, then retry.")
}

/** Short feedback for Toast; the complete failure detail remains visible beneath the test button. */
internal fun connectionTestNotice(results: List<ConnectionCheck>): String {
    if (results.isEmpty()) return "No connections were tested."
    if (results.size == 1) {
        val result = results.single()
        return if (result.ok) "${result.service}: connection successful."
        else "${result.service}: ${result.detail}"
    }
    val failed = results.count { !it.ok }
    return if (failed == 0) "All ${results.size} connection tests passed."
    else "$failed of ${results.size} connection tests failed. Review the results below."
}
