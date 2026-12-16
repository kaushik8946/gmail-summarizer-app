package dev.kaushik.gmailsummarizer.core.data

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.preferences by preferencesDataStore("appearance_privacy")
@Singleton class Preferences @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val welcome = booleanPreferencesKey("welcome")
    private val theme = stringPreferencesKey("theme")
    private val dynamic = booleanPreferencesKey("dynamic")
    private val retention = intPreferencesKey("retention")
    val state = context.preferences.data.map { UiPreferences(it[welcome] ?: false, it[theme] ?: "System", it[dynamic] ?: false, it[retention] ?: 30) }
    suspend fun welcomeDone() {
        val diagnostic = AppLog.begin(LogEvent.PREFERENCES_WELCOME_DONE)
        try { context.preferences.edit { it[welcome] = true } 
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
    suspend fun save(value: UiPreferences) {
        val diagnostic = AppLog.begin(LogEvent.PREFERENCES_SAVE)
        try { context.preferences.edit { it[theme] = value.theme; it[dynamic] = value.dynamic; it[retention] = value.retention } 
        } catch (failure: Throwable) { diagnostic.failed(failure); throw failure }
        finally { diagnostic.close() }
    }
}
data class UiPreferences(val welcomed: Boolean = false, val theme: String = "System", val dynamic: Boolean = false, val retention: Int = 30)
