package com.adskipper.universal

import com.aiautoclicker.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/** Foreground service: owns the screen-capture permission and the floating menu. */
class MonitorService : Service() {

    private var cap: ScreenCapturer? = null
    private var menu: FloatingMenu? = null
    private var shuttingDown = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_NOT_STICKY
        if (intent.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        if (intent.action != ACTION_START) return START_NOT_STICKY

        createChannel()
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            DebugLog.add("Could not start foreground service: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (cap != null) return START_NOT_STICKY

        val code = intent.getIntExtra(EXTRA_CODE, 0)
        val data = IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java)
        if (data == null) {
            DebugLog.add("Screen capture permission data missing")
            shutdown()
            return START_NOT_STICKY
        }
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(code, data)
            cap = ScreenCapturer(this, projection)
        } catch (e: Exception) {
            DebugLog.add("Screen capture failed to start: ${e.javaClass.simpleName} ${e.message}")
            shutdown()
            return START_NOT_STICKY
        }
        instance = this
        val m = FloatingMenu(this)
        menu = m
        if (Prefs.showMenu) m.show()
        val c = cap
        DebugLog.add("Service started. Screen capture ready (${c?.capW}x${c?.capH})")
        Engine.notifyChanged()
        if (intent.getBooleanExtra(EXTRA_AUTO, false)) Engine.start()
        return START_NOT_STICKY
    }

    fun shutdown() {
        if (shuttingDown) return
        shuttingDown = true
        Engine.stop()
        menu?.hide()
        menu = null
        cap?.release()
        cap = null
        if (instance === this) instance = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (e: Exception) { }
        stopSelf()
        DebugLog.add("Service stopped")
        Engine.notifyChanged()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        shutdown()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Ad Skipper running", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, AdSkipperActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, MonitorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.uas_ic_stat)
            .setContentTitle("Cliski — Universal Ad Skipper is on")
            .setContentText("Tap to open. Use Stop to switch it off.")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val ACTION_START = "com.adskipper.universal.START"
        const val ACTION_STOP = "com.adskipper.universal.STOP"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_AUTO = "auto"
        private const val CHANNEL = "adskipper_service"
        private const val NOTIF_ID = 42

        @Volatile var instance: MonitorService? = null

        val isRunning: Boolean get() = instance != null
        val capturer: ScreenCapturer? get() = instance?.cap
        fun menuOrNull(): FloatingMenu? = instance?.menu
        fun menuBounds(): Rect? = instance?.menu?.bounds()

        fun start(ctx: Context, resultCode: Int, data: Intent, autoStart: Boolean) {
            val i = Intent(ctx, MonitorService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
                .putExtra(EXTRA_AUTO, autoStart)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            instance?.shutdown()
        }
    }
}
