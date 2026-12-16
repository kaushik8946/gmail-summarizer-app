package dev.kaushik.gmailsummarizer

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp
import dev.kaushik.gmailsummarizer.background.Scheduler
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.domain.RunCoordinator
import kotlinx.coroutines.*
import javax.inject.Inject

@HiltAndroidApp class SummarizerApplication : Application() {
    @Inject lateinit var repo: Repository
    @Inject lateinit var scheduler: Scheduler
    @Inject lateinit var coordinator: RunCoordinator
    @Inject lateinit var preferences: Preferences
    override fun onCreate() {
        super.onCreate()
        AppLog.event(LogEvent.APP_START)
        PDFBoxResourceLoader.init(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { scheduler.reconcileSchedules(); scheduler.recoverStalledRuns() }.onFailure { AppLog.failure(LogEvent.APP_RECOVERY, it) } }
    }
}
