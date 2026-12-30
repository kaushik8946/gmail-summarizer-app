package dev.kaushik.gmailsummarizer.background

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.kaushik.gmailsummarizer.MainActivity
import dev.kaushik.gmailsummarizer.R
import dev.kaushik.gmailsummarizer.core.logging.AppLog
import dev.kaushik.gmailsummarizer.core.logging.LogEvent

/** Phone notifications for scheduled days that failed. Text is fixed per failure kind: never mail content. */
object Alerts {
    private const val CHANNEL = "failures"
    fun enabled(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()
    fun notify(context: Context, id: String, accountId: String, title: String, body: String) {
        if (!enabled(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Failed digests", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "A scheduled digest could not be made. It is saved and retried." })
        val open = PendingIntent.getActivity(context, id.hashCode(), Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_ACCOUNT, accountId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title).setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body)).setContentIntent(open).setAutoCancel(true).build()
        try { NotificationManagerCompat.from(context).notify(id.hashCode(), notification); AppLog.event(LogEvent.ALERT_SENT) }
        catch (_: SecurityException) { /* Permission revoked between the check and the post. */ }
    }
}
