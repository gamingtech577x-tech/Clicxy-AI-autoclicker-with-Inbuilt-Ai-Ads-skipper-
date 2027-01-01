package com.aiautoclicker.automation

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.aiautoclicker.core.RuntimeState

/**
 * In-app-only notification dispatcher.
 * NEVER posts app alerts, errors, or rule notifications to Android's system notification panel!
 * Instead publishes them to [RuntimeState.inAppAlerts] (shown in the sleek in-app banner & alert log)
 * plus a short subtle toast when appropriate.
 */
object AutomationNotifier {
    private val mainHandler = Handler(Looper.getMainLooper())

    fun notify(context: Context, title: String, message: String, @Suppress("UNUSED_PARAMETER") notifId: Int = 2001) {
        val alert = InAppAlert(
            title = title.take(60),
            message = message.take(220)
        )
        RuntimeState.postInAppAlert(alert)
        mainHandler.post {
            runCatching {
                Toast.makeText(context.applicationContext, "$title: $message", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
