package dev.kaushik.gmailsummarizer.core.logging

import dev.kaushik.gmailsummarizer.core.domain.DeliveryOutcome
import dev.kaushik.gmailsummarizer.core.model.AppFailure
import dev.kaushik.gmailsummarizer.core.model.ExtractionStatus
import dev.kaushik.gmailsummarizer.core.model.Stage
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class AppLogTest {
    private val lines = mutableListOf<String>()
    private val logger = DiagnosticLogger { _, line -> lines += line }
    private val id = "01234567-89ab-cdef-0123-456789abcdef"

    @Test fun spansHaveStableKeysAndMatchingUniqueOperationIds() {
        val first = logger.begin(LogEvent.RUN_STEP, id)
        val second = logger.begin(LogEvent.RUN_STEP, id)
        second.close(); first.close()
        assertEquals(4, lines.size)
        assertTrue(lines.all { "key=GS.RUN_STEP" in it && "run=$id" in it })
        assertTrue("op=1 phase=START" in lines[0].replace(" run=$id", ""))
        assertTrue("op=2" in lines[1] && "op=2" in lines[2] && "op=1" in lines[3])
        assertTrue(lines.drop(2).all { Regex("elapsed_ms=[0-9]+").containsMatchIn(it) && "phase=END" in it })
        assertEquals(1, lines.map { it.substringBefore(' ') }.distinct().size)
    }
    @Test fun rawIdentifiersRoutesAndThrowableContentCannotLeak() {
        val secret = "private@example.com\nFORGED api-key=secret"
        logger.event(LogEvent.RUN_STAGE, secret, Stage.Fetching)
        logger.screen(secret)
        logger.failure(LogEvent.WORKER_FAILURE, AppFailure(secret, secret), secret)
        logger.failure(LogEvent.WORKER_FAILURE, IllegalArgumentException(secret))
        logger.failure(LogEvent.WORKER_FAILURE, RuntimeException(secret, RuntimeException(secret)))
        assertTrue(lines.none { "private" in it || "FORGED" in it || "secret" in it || '\n' in it })
        assertTrue(lines[0].contains("run=REDACTED"))
        assertTrue(lines[1].contains("screen=UNKNOWN"))
        assertTrue(lines[2].contains("error=APP_FAILURE"))
    }
    @Test fun knownFailureCodesSurviveWithoutTheirMessages() {
        val span = logger.begin(LogEvent.LLM_CALL, null)
        span.failed(AppFailure("LLM_AUTH", "do not log key")); span.close()
        assertTrue(lines.last().contains("phase=FAILURE"))
        assertTrue(lines.last().contains("error=LLM_AUTH"))
        assertFalse(lines.last().contains("do not log"))
    }
    @Test fun cancellationHasItsOwnPhase() {
        val span = logger.begin(LogEvent.RUN_WORKER, id)
        span.failed(CancellationException("private cancellation message")); span.close()
        assertTrue(lines.last().contains("phase=CANCELLED"))
        assertFalse(lines.last().contains("private"))
    }
    @Test fun sinkFailuresDoNotBreakOperationsOrMaskOriginalFailures() {
        val broken = DiagnosticLogger { _, _ -> error("sink failed") }
        val span = broken.begin(LogEvent.RUN_STEP, id)
        span.failed(IllegalArgumentException("original")); span.close()
        broken.event(LogEvent.LLM_HTTP, httpStatus = 429)
        broken.failure(LogEvent.RUN_STEP, RuntimeException())
    }
    @Test fun typedOutcomesAndNumericMetadataRemainUseful() {
        logger.extraction(ExtractionStatus.PasswordNotFound)
        logger.delivery(id, DeliveryOutcome.Uncertain)
        logger.event(LogEvent.LLM_HTTP, count = 3, httpStatus = 429)
        logger.screen("account/{id}")
        assertTrue(lines[0].contains("status=PasswordNotFound"))
        assertTrue(lines[1].contains("outcome=Uncertain"))
        assertTrue(lines[2].contains("count=3 http_status=429"))
        assertTrue(lines[3].contains("screen=account/{id}"))
    }
    @Test fun tracePreservesNonLocalReturnAndExceptionIdentity() {
        fun result(): Int { AppLog.trace(LogEvent.UI_ACTION) { return 42 } }
        assertEquals(42, result())
        val original = IllegalStateException("private")
        try { AppLog.trace(LogEvent.UI_ACTION) { throw original } }
        catch (actual: IllegalStateException) { assertSame(original, actual); return }
        fail("Expected the original exception")
    }
}
