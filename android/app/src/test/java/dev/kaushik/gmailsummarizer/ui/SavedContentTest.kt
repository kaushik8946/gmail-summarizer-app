package dev.kaushik.gmailsummarizer.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import javax.crypto.AEADBadTagException

class SavedContentTest {
    private val runId = "01234567-89ab-cdef-0123-456789abcdef"

    @Test fun progressUpdateCancellationDoesNotBecomeAnError() = runBlocking {
        var state = SavedContentState<String>(loading = true)
        val started = CompletableDeferred<Unit>()
        val oldLoad = launch(start = CoroutineStart.UNDISPATCHED) {
            state = loadSavedContent(runId) { started.complete(Unit); awaitCancellation() }
        }
        started.await()
        oldLoad.cancelAndJoin()
        assertTrue(oldLoad.isCancelled)
        assertNull(state.error)
        state = loadSavedContent(runId) { "saved digest" }
        assertEquals("saved digest", state.value)
        assertNull(state.error)
        assertFalse(state.loading)
    }

    @Test fun successfulRetryClearsOldErrorAndReturnsCurrentContent() = runBlocking {
        var state = loadSavedContent<String>(runId) { throw IOException("private path") }
        assertEquals(SavedContentError.Storage, state.error)
        state = loadSavedContent(runId) { "recovered digest" }
        assertEquals("recovered digest", state.value)
        assertNull(state.error)
        assertFalse(state.loading)
    }

    @Test fun missingDigestIsNormalAndClearsPreviousFailure() = runBlocking {
        var state = loadSavedContent<String>(runId) { throw AEADBadTagException("private") }
        assertEquals(SavedContentError.Decryption, state.error)
        state = loadSavedContent(runId) { null }
        assertNull(state.value)
        assertNull(state.error)
        assertFalse(state.loading)
    }

    @Test fun genuineDecryptionFailureIsDistinguishedFromDataFormatAndStorage() = runBlocking {
        val cases = listOf(
            AEADBadTagException("private cipher details") to SavedContentError.Decryption,
            SerializationException("private saved content") to SavedContentError.Format,
            IllegalArgumentException("private envelope") to SavedContentError.Format,
            IOException("private storage path") to SavedContentError.Storage,
            IllegalStateException("private unexpected error") to SavedContentError.Unavailable
        )
        for ((failure, expected) in cases) {
            val state = loadSavedContent<String>(runId) { throw failure }
            assertEquals(expected, state.error)
            assertNull(state.value)
            assertFalse(state.loading)
            assertFalse(state.error!!.message.contains("private"))
        }
    }

    @Test fun originalCancellationIsPropagated() = runBlocking {
        val expected = CancellationException("superseded")
        try { loadSavedContent<String>(runId) { throw expected }; fail("Expected cancellation") }
        catch (actual: CancellationException) { assertSame(expected, actual) }
    }

    @Test fun cancelledLoaderCannotPublishLateContentOrAnError() = runBlocking {
        for (throwAfterCancellation in listOf(false, true)) {
            var published: SavedContentState<String>? = null
            val job = launch {
                published = loadSavedContent(runId) {
                    currentCoroutineContext().cancel()
                    if (throwAfterCancellation) throw IOException("late storage failure")
                    "stale content"
                }
            }
            job.join()
            assertTrue(job.isCancelled)
            assertNull(published)
        }
    }
}
