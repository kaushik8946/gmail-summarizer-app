package dev.kaushik.gmailsummarizer.ui

import dev.kaushik.gmailsummarizer.core.model.AppFailure
import dev.kaushik.gmailsummarizer.core.model.ConnectionCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ConnectionFeedbackTest {
    @Test fun authenticationFailureExplainsTheKeyAndAccessProblem() = runBlocking {
        val result = runConnectionCheck("LLM") { throw AppFailure("LLM_AUTH", "provider-private") }
        assertFalse(result.ok)
        assertTrue(result.detail.contains("API key rejected"))
        assertTrue(result.detail.contains("permissions"))
        assertTrue(connectionTestNotice(listOf(result)).contains("API key rejected"))
        assertFalse(result.detail.contains("provider-private"))
    }
    @Test fun missingKeyPromptsEntryInsteadOfSilentFailure() = runBlocking {
        val result = runConnectionCheck("LLM") { throw AppFailure("KEY_UNAVAILABLE", "Saved credentials unavailable") }
        assertFalse(result.ok)
        assertTrue(result.detail.contains("Enter an API key"))
    }
    @Test fun networkFailureDoesNotBlameTheKey() = runBlocking {
        val result = runConnectionCheck("LLM") { throw AppFailure("LLM_NETWORK", "Connection interrupted. Check network.", true) }
        assertFalse(result.ok)
        assertTrue(result.detail.contains("network"))
        assertFalse(result.detail.contains("key rejected"))
    }
    @Test fun successKeepsDetailAndProvidesImmediateConfirmation() = runBlocking {
        val result = runConnectionCheck("LLM") { ConnectionCheck("provider label", true, "Streaming succeeded") }
        assertTrue(result.ok)
        assertEquals("LLM", result.service)
        assertEquals("Streaming succeeded", result.detail)
        assertEquals("LLM: connection successful.", connectionTestNotice(listOf(result)))
    }
    @Test fun unexpectedErrorsBecomeVisibleWithoutLeakingExceptionText() = runBlocking {
        for (failure in listOf(IllegalArgumentException("secret-key"), IllegalStateException("private response"))) {
            val result = runConnectionCheck("LLM") { throw failure }
            assertFalse(result.ok)
            assertFalse(result.detail.contains("secret-key"))
            assertFalse(result.detail.contains("private response"))
            assertTrue(result.detail.contains("settings"))
        }
    }
    @Test fun cancellingATestStillPropagatesCancellation() = runBlocking {
        val cancellation = CancellationException("cancel")
        try { runConnectionCheck("LLM") { throw cancellation }; fail("Expected cancellation") }
        catch (actual: CancellationException) { assertSame(cancellation, actual) }
    }
    @Test fun aggregateFeedbackReportsPartialFailureAccurately() {
        val passed = ConnectionCheck("Read", true, "OK")
        val failed = ConnectionCheck("LLM", false, "API key rejected")
        assertEquals("All 2 connection tests passed.", connectionTestNotice(listOf(passed, passed)))
        assertEquals("1 of 2 connection tests failed. Review the results below.", connectionTestNotice(listOf(passed, failed)))
        assertEquals("No connections were tested.", connectionTestNotice(emptyList()))
    }
}
