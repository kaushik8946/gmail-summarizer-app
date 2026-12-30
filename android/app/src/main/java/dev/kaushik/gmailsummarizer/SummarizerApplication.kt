package dev.kaushik.gmailsummarizer

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import android.app.Application
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp
import dev.kaushik.gmailsummarizer.background.*
import dev.kaushik.gmailsummarizer.core.domain.DigestDelivery
import dev.kaushik.gmailsummarizer.core.model.Account
import dev.kaushik.gmailsummarizer.core.model.BacklogItem
import dev.kaushik.gmailsummarizer.core.model.backlogId
import dev.kaushik.gmailsummarizer.core.data.*
import dev.kaushik.gmailsummarizer.core.domain.RunCoordinator
import kotlinx.coroutines.*
import javax.inject.Inject

@HiltAndroidApp class SummarizerApplication : Application() {
    @Inject lateinit var repo: Repository
    @Inject lateinit var scheduler: Scheduler
    @Inject lateinit var coordinator: RunCoordinator
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var delivery: DigestDelivery
    /** Phone notification for every failed day; LLM failures also email the account's own address. */
    val alerts: AlertSink by lazy {
        object : AlertSink {
            override fun notify(account: Account, item: BacklogItem, kind: FailureKind) = Alerts.notify(this@SummarizerApplication, backlogId(item.accountId, item.date), item.accountId, alertTitle(kind), alertBody(account.email, item.date, item.reason))
            override fun stuck(account: Account, item: BacklogItem) = Alerts.notify(this@SummarizerApplication, backlogId(item.accountId, item.date) + ":stuck", item.accountId, "Digest day needs you", stuckBody(account.email, item.date))
            override suspend fun email(account: Account, item: BacklogItem): Boolean = delivery.sendNotice(account, noticeSubject(item.date), noticeBody(account.email, item))
        }
    }
    override fun onCreate() {
        super.onCreate()
        AppLog.event(LogEvent.APP_START)
        PDFBoxResourceLoader.init(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { scheduler.reconcileSchedules(); scheduler.recoverStalledRuns().forEach { reportScheduledFailure(it, "RUN_STALLED", "Processing stopped unexpectedly.") } }
                .onFailure { AppLog.failure(LogEvent.APP_RECOVERY, it) }
        }
    }
}
