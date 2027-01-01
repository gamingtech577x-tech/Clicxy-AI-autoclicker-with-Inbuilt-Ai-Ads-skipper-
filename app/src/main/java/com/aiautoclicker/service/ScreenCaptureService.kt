package com.aiautoclicker.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.aiautoclicker.R
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.ui.MainActivity
import com.aiautoclicker.util.DisplayHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.max
import kotlin.math.min

data class CapturedFrame(
    val bitmap: Bitmap,
    val realWidth: Int,
    val realHeight: Int,
    val scaleX: Float,
    val scaleY: Float,
    val isNewFrame: Boolean,
    val frameSequence: Long = 0L
)

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    var realWidth: Int = 0
        private set

    @Volatile
    var realHeight: Int = 0
        private set

    @Volatile
    var captureWidth: Int = 0
        private set

    @Volatile
    var captureHeight: Int = 0
        private set

    private var displayDensity = 0
    private var lastFrameBitmap: Bitmap? = null
    private var stagingBitmap: Bitmap? = null
    private var nextFrameSequence = 0L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val captureMutex = Mutex()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            mainHandler.post {
                stopCaptureInternal("Screen capture permission revoked")
                stopSelf()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCaptureInternal("Capture stopped")
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopCaptureInternal("Screen capture consent cancelled")
                    stopSelf()
                    return START_NOT_STICKY
                }

                startForegroundCompat()

                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                stopProjectionOnly()

                val proj = runCatching {
                    mgr.getMediaProjection(resultCode, resultData)
                }.getOrNull()

                if (proj == null) {
                    stopCaptureInternal("Unable to start MediaProjection")
                    stopSelf()
                    return START_NOT_STICKY
                }

                proj.registerCallback(projectionCallback, mainHandler)
                mediaProjection = proj
                setupVirtualDisplay()
                RuntimeState.setScreenCaptureActive(true)
                RuntimeState.updateDiagnostics {
                    it.copy(statusMessage = "Screen capture ready (${captureWidth}×${captureHeight} in-memory)")
                }
                com.adskipper.universal.Engine.notifyChanged()
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (mediaProjection != null) {
            val metrics = DisplayHelper.getMetrics(this)
            if (metrics.width != realWidth || metrics.height != realHeight) {
                setupVirtualDisplay()
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        TaskCleanupService.performCompleteShutdown(applicationContext)
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopCaptureInternal("Capture service stopped")
        instance = null
        super.onDestroy()
    }

    private fun setupVirtualDisplay() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        clearCachedFrame()

        val metrics = DisplayHelper.getMetrics(this)
        realWidth = metrics.width
        realHeight = metrics.height
        displayDensity = metrics.densityDpi

        // Downscale capture cleanly (max 720px on shorter side) to drastically cut RAM/CPU/GC
        // pressure and stop OEM battery killers from closing the app!
        val scale = min(1f, 720f / min(realWidth, realHeight).coerceAtLeast(1).toFloat())
        captureWidth = max(2, (realWidth * scale).toInt())
        captureHeight = max(2, (realHeight * scale).toInt())

        val reader = ImageReader.newInstance(
            captureWidth,
            captureHeight,
            PixelFormat.RGBA_8888,
            2
        )
        imageReader = reader
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "AIAutoClickerCapture",
            captureWidth,
            captureHeight,
            displayDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )
    }

    /**
     * Captures a frame in memory ONLY (never saved to disk or uploaded).
     * Returns a copy so callers can recycle it safely while [lastFrameBitmap] remains valid
     * for static interstitial ad screens where ImageReader returns null between redraws.
     */
    suspend fun captureFrameInfo(hideOverlaysTemporarily: Boolean = false): CapturedFrame? = captureMutex.withLock {
        if (imageReader == null || mediaProjection == null) return@withLock null

        val metrics = DisplayHelper.getMetrics(this)
        if (metrics.width != realWidth || metrics.height != realHeight) {
            mainHandler.post { setupVirtualDisplay() }
            delay(150L)
        }

        try {
            if (hideOverlaysTemporarily) {
                mainHandler.post { RuntimeState.setAllOverlaysTemporarilyHidden(true) }
                delay(45L)
            }

            val currentReader = imageReader ?: return@withLock null
            var img = currentReader.acquireLatestImage()
            if (img == null && lastFrameBitmap == null) {
                delay(35L)
                img = currentReader.acquireLatestImage()
            }

            var isNew = false
            if (img != null) {
                try {
                    val plane = img.planes[0]
                    val buffer = plane.buffer
                    buffer.rewind()
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * img.width
                    val paddedWidth = img.width + rowPadding / pixelStride
                    if (paddedWidth == img.width) {
                        val target = lastFrameBitmap?.takeIf {
                            !it.isRecycled && it.isMutable && it.width == img.width && it.height == img.height
                        } ?: Bitmap.createBitmap(img.width, img.height, Bitmap.Config.ARGB_8888).also {
                            lastFrameBitmap?.recycle()
                            lastFrameBitmap = it
                        }
                        target.copyPixelsFromBuffer(buffer)
                    } else {
                        val stage = stagingBitmap?.takeIf {
                            !it.isRecycled && it.isMutable && it.width == paddedWidth && it.height == img.height
                        } ?: Bitmap.createBitmap(paddedWidth, img.height, Bitmap.Config.ARGB_8888).also {
                            stagingBitmap?.recycle()
                            stagingBitmap = it
                        }
                        stage.copyPixelsFromBuffer(buffer)
                        val cropped = Bitmap.createBitmap(stage, 0, 0, img.width, img.height)
                        lastFrameBitmap?.recycle()
                        lastFrameBitmap = cropped
                    }
                    isNew = true
                } finally {
                    img.close()
                }
            }

            val cached = lastFrameBitmap ?: return@withLock null
            val copy = cached.copy(Bitmap.Config.ARGB_8888, false) ?: return@withLock null
            val sx = realWidth.toFloat() / copy.width.coerceAtLeast(1)
            val sy = realHeight.toFloat() / copy.height.coerceAtLeast(1)
            CapturedFrame(
                bitmap = copy,
                realWidth = realWidth,
                realHeight = realHeight,
                scaleX = sx,
                scaleY = sy,
                isNewFrame = isNew
            )
        } catch (_: Throwable) {
            null
        } finally {
            if (hideOverlaysTemporarily) {
                mainHandler.post { RuntimeState.setAllOverlaysTemporarilyHidden(false) }
            }
        }
    }

    private fun clearCachedFrame() {
        runCatching { lastFrameBitmap?.recycle() }
        lastFrameBitmap = null
        runCatching { stagingBitmap?.recycle() }
        stagingBitmap = null
    }

    private fun stopProjectionOnly() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        clearCachedFrame()
        mediaProjection?.let { proj ->
            runCatching { proj.unregisterCallback(projectionCallback) }
            runCatching { proj.stop() }
        }
        mediaProjection = null
    }

    private fun stopCaptureInternal(reason: String) {
        stopProjectionOnly()
        RuntimeState.setScreenCaptureActive(false)
        RuntimeState.updateDiagnostics {
            it.copy(statusMessage = reason)
        }
        com.adskipper.universal.Engine.notifyChanged()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.capture_notif_channel),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = "Required by Android while screen capture is active"
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
                enableLights(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat() {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenCaptureService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_area)
            .setContentTitle(getString(R.string.capture_notif_title))
            .setContentText(getString(R.string.capture_notif_text))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(R.drawable.ic_stop, getString(R.string.tb_stop), stopIntent)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_START = "com.aiautoclicker.action.START_CAPTURE"
        const val ACTION_STOP = "com.aiautoclicker.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        private const val CHANNEL_ID = "ai_auto_clicker_capture"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var instance: ScreenCaptureService? = null
            private set

        fun stop(context: Context) {
            context.stopService(Intent(context, ScreenCaptureService::class.java))
        }
    }
}
