package com.aiautoclicker.automation

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aiautoclicker.R
import com.aiautoclicker.ui.MainActivity

/**
 * Lightweight notification helper for Error Recovery alerts and Conditional Rule notifications.
 * Gracefully no-ops if POST_NOTIFICATIONS is not granted on Android 13+.
 */
object AutomationNotifier {
    private const val CHANNEL_ID = "clicxy_automation_alerts"
    private const val CHANNEL_NAME = "Automation Alerts"

    fun notify(context: Context, title: String, message: String, notifId: Int = 2001) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val ok = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!ok) return
        }
        val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = "Alerts from Smart OCR Rules, Tracking, and Error Recovery" }
            mgr.createNotificationChannel(ch)
        }
        val openIntent = PendingIntent.getActivity(
            context,
            notifId,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_area)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        runCatching { mgr.notify(notifId, n) }
    }
}
