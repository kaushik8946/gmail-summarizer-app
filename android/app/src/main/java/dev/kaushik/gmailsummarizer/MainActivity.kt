package dev.kaushik.gmailsummarizer

import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import dagger.hilt.android.AndroidEntryPoint
import dev.kaushik.gmailsummarizer.ui.AppViewModel
import dev.kaushik.gmailsummarizer.ui.SummarizerApp

@AndroidEntryPoint class MainActivity : ComponentActivity() {
    override fun onStart() { super.onStart(); AppLog.event(LogEvent.ACTIVITY_START) }
    override fun onResume() { super.onResume(); AppLog.event(LogEvent.ACTIVITY_RESUME) }
    override fun onPause() { AppLog.event(LogEvent.ACTIVITY_PAUSE); super.onPause() }
    override fun onStop() { AppLog.event(LogEvent.ACTIVITY_STOP); super.onStop() }
    override fun onDestroy() { AppLog.event(LogEvent.ACTIVITY_DESTROY); super.onDestroy() }
    companion object { const val EXTRA_ACCOUNT = "accountId" }
    private val model: AppViewModel by viewModels()
    override fun onNewIntent(intent: android.content.Intent) { super.onNewIntent(intent); setIntent(intent); model.openAccount(intent.getStringExtra(EXTRA_ACCOUNT)) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) model.openAccount(intent?.getStringExtra(EXTRA_ACCOUNT))
        AppLog.event(LogEvent.ACTIVITY_CREATE)
        enableEdgeToEdge()
        setContent { SummarizerApp(model) }
    }
}
