package com.aiautoclicker.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.overlay.FloatingToolbarService
import com.aiautoclicker.overlay.SelectionOverlayService

/**
 * Lightweight lifecycle watcher (NOT a foreground service — posts zero notifications).
 * Guarantees that when the user swipes Clicxy away from Recent Apps, EVERY running engine,
 * overlay, capture stream, AND the Accessibility Service itself (`disableSelf()`) stops cleanly,
 * so the next time the user opens Clicxy they must re-enable Accessibility.
 */
class TaskCleanupService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        performCompleteShutdown(applicationContext)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    companion object {
        fun ensureStarted(context: Context) {
            runCatching {
                context.startService(Intent(context.applicationContext, TaskCleanupService::class.java))
            }
        }

        /**
         * Stops every automation engine, overlay, screen capture service, and turns off
         * the Accessibility Service cleanly via Android's official [AccessibilityService.disableSelf].
         */
        @Volatile
        private var shuttingDown = false

        fun performCompleteShutdown(context: Context) {
            if (shuttingDown) return
            shuttingDown = true
            try {
                val app = runCatching { AiAutoClickerApp.instance }.getOrNull()
                runCatching { app?.coordinator?.stopActiveJob() }
                runCatching { com.adskipper.universal.Engine.stop() }
                runCatching { app?.automationEngine?.shutdownAll() }
                runCatching { context.stopService(Intent(context, FloatingToolbarService::class.java)) }
                runCatching { context.stopService(Intent(context, SelectionOverlayService::class.java)) }
                runCatching { ScreenCaptureService.stop(context) }
                RuntimeState.setOverlayMenuVisible(false)
                RuntimeState.setSelectionActive(false)
                RuntimeState.clearHighlights()
                RuntimeState.clearAllExclusionRects()
                AutoClickerAccessibilityService.disableAndShutdown()
            } finally {
                shuttingDown = false
            }
        }
    }
}
