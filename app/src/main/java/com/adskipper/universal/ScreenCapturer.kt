package com.adskipper.universal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.min

/** Screen capture through the official MediaProjection permission. Frames stay in memory only. */
class ScreenCapturer(private val ctx: Context, private val projection: MediaProjection) {

    @Volatile var realW = 0
    @Volatile var realH = 0
    @Volatile var capW = 0
    @Volatile var capH = 0
    @Volatile var scale = 1f

    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var last: Bitmap? = null
    private var released = false
    private val dpi = ctx.resources.displayMetrics.densityDpi

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            DebugLog.add("Screen capture was stopped by the system or the user")
            MonitorService.instance?.shutdown()
        }
    }

    init {
        projection.registerCallback(callback, Handler(Looper.getMainLooper()))
        val sz = realSize()
        configure(sz.x, sz.y)
    }

    @Suppress("DEPRECATION")
    private fun realSize(): Point {
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Point(b.width(), b.height())
        } else {
            val p = Point()
            wm.defaultDisplay.getRealSize(p)
            p
        }
    }

    private fun configure(w: Int, h: Int) {
        realW = w
        realH = h
        val sc = min(1f, 720f / min(w, h).toFloat())
        scale = sc
        capW = max(2, (w * sc).toInt())
        capH = max(2, (h * sc).toInt())
        val newReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        val d = display
        if (d == null) {
            display = projection.createVirtualDisplay(
                "AdSkipperCapture", capW, capH, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                newReader.surface, null, null
            )
        } else {
            d.resize(capW, capH, dpi)
            d.surface = newReader.surface
        }
        reader?.close()
        reader = newReader
        last?.recycle()
        last = null
    }

    /**
     * Returns the newest frame. If the screen has not produced a new image since the last call,
     * the previous frame is returned with changed = false so callers can skip heavy work.
     */
    @Synchronized
    fun grab(): Frame? {
        if (released) return null
        try {
            val sz = realSize()
            if (sz.x != realW || sz.y != realH) configure(sz.x, sz.y)
            val rd = reader ?: return null
            val img = try { rd.acquireLatestImage() } catch (e: Exception) { null }
            if (img != null) {
                try {
                    val plane = img.planes[0]
                    val pixelStride = plane.pixelStride
                    val rowPadding = plane.rowStride - pixelStride * img.width
                    val full = Bitmap.createBitmap(img.width + rowPadding / pixelStride, img.height, Bitmap.Config.ARGB_8888)
                    full.copyPixelsFromBuffer(plane.buffer)
                    val bmp = if (rowPadding == 0) {
                        full
                    } else {
                        val cropped = Bitmap.createBitmap(full, 0, 0, img.width, img.height)
                        full.recycle()
                        cropped
                    }
                    last?.recycle()
                    last = bmp
                    return Frame(bmp, scale, true)
                } finally {
                    img.close()
                }
            }
            val l = last ?: return null
            return Frame(l, scale, false)
        } catch (e: Exception) {
            DebugLog.add("Capture error: ${e.javaClass.simpleName} ${e.message}")
            return null
        }
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        try { projection.unregisterCallback(callback) } catch (e: Exception) { }
        try { display?.release() } catch (e: Exception) { }
        try { reader?.close() } catch (e: Exception) { }
        try { projection.stop() } catch (e: Exception) { }
        display = null
        reader = null
        last?.recycle()
        last = null
    }
}
