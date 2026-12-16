package dev.kaushik.gmailsummarizer.ui

import android.database.sqlite.SQLiteException
import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException

internal enum class SavedContentError(val message: String, val event: LogEvent) {
    Decryption("Saved content could not be decrypted. Unlock the device and retry. If the problem persists, its encryption key may be unavailable or the saved data may be damaged.", LogEvent.UI_DIGEST_LOAD_DECRYPTION),
    Format("Saved content has an unsupported or damaged data format. Retry loading; if the problem persists, this saved digest may be incompatible with this app version.", LogEvent.UI_DIGEST_LOAD_FORMAT),
    Storage("Saved content could not be read from storage. Check available storage and retry.", LogEvent.UI_DIGEST_LOAD_STORAGE),
    Unavailable("Saved content could not be loaded. Retry loading and check diagnostics if the problem persists.", LogEvent.UI_DIGEST_LOAD_FAILURE)
}

internal data class SavedContentState<T>(val value: T? = null, val error: SavedContentError? = null, val loading: Boolean = false)

/** Cancellation is normal when run progress changes; it must never become a content error. */
internal suspend fun <T> loadSavedContent(runId: String, load: suspend () -> T?): SavedContentState<T> {
    return try {
        val value = load()
        currentCoroutineContext().ensureActive()
        SavedContentState(value = value)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (failure: Exception) {
        currentCoroutineContext().ensureActive()
        val error = when (failure) {
            is GeneralSecurityException, is ProviderException -> SavedContentError.Decryption
            is SerializationException, is IllegalArgumentException -> SavedContentError.Format
            is IOException, is SQLiteException -> SavedContentError.Storage
            else -> SavedContentError.Unavailable
        }
        AppLog.failure(error.event, failure, runId)
        SavedContentState(error = error)
    }
}
