package com.adskipper.universal

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One place for every coordinate conversion. The "real" system is the physical display in pixels
 * (what AccessibilityService.dispatchGesture and getBoundsInScreen use). Bitmaps (capture, OCR, visual
 * detectors) are smaller, so they are converted per axis with the bitmap's own width and height.
 */
object Coords {
    class Scale(val sx: Float, val sy: Float)

    fun scaleFor(bmpW: Int, bmpH: Int, realW: Int, realH: Int): Scale =
        Scale(realW.toFloat() / max(1, bmpW), realH.toFloat() / max(1, bmpH))

    /** True when the bitmap and the display have the same shape (within 1.5%). */
    fun aspectMatches(bmpW: Int, bmpH: Int, realW: Int, realH: Int): Boolean {
        if (bmpW <= 0 || bmpH <= 0 || realW <= 0 || realH <= 0) return false
        val a = bmpW.toFloat() / bmpH
        val b = realW.toFloat() / realH
        return abs(a - b) / b <= 0.015f
    }

    fun toReal(r: Rect, s: Scale): Rect =
        Rect((r.left * s.sx).toInt(), (r.top * s.sy).toInt(), (r.right * s.sx).toInt(), (r.bottom * s.sy).toInt())

    fun pointInBounds(x: Int, y: Int, w: Int, h: Int): Boolean = x >= 0 && y >= 0 && x < w && y < h

    fun visibleFraction(r: Rect, w: Int, h: Int): Float {
        val area = r.width().toLong() * r.height().toLong()
        if (area <= 0L) return 0f
        val ix = max(0, min(r.right, w) - max(r.left, 0))
        val iy = max(0, min(r.bottom, h) - max(r.top, 0))
        return (ix.toLong() * iy.toLong()).toFloat() / area.toFloat()
    }

    /** Returns null when the tap point and rectangle are usable, otherwise the reason for rejecting them. */
    fun check(r: Rect, cx: Int, cy: Int, w: Int, h: Int): String? {
        if (w <= 0 || h <= 0) return "screen size unknown"
        if (!pointInBounds(cx, cy, w, h)) return "tap point ($cx,$cy) is outside the ${w}x$h screen"
        if (visibleFraction(r, w, h) < 0.6f) return "rect ${r.flattenToString()} is mostly outside the ${w}x$h screen"
        return null
    }

    fun describe(realX: Int, realY: Int, cap: ScreenCapturer?): String {
        if (cap == null || cap.realW <= 0 || cap.realH <= 0) return "real=($realX,$realY)"
        val cx = (realX.toLong() * cap.capW / cap.realW).toInt()
        val cy = (realY.toLong() * cap.capH / cap.realH).toInt()
        return "real=($realX,$realY) of ${cap.realW}x${cap.realH} -> capture=($cx,$cy) of ${cap.capW}x${cap.capH}"
    }
}
