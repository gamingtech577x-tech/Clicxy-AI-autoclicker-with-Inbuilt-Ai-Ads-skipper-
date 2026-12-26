package com.aiautoclicker.engine

import com.aiautoclicker.core.NormalizedRect
import com.aiautoclicker.core.PixelRect
import kotlin.math.roundToInt

object GeometryUtils {

    fun toPixelRect(
        norm: NormalizedRect,
        screenWidth: Int,
        screenHeight: Int,
        minWidthPx: Int = 1,
        minHeightPx: Int = 1
    ): PixelRect {
        val w = screenWidth.coerceAtLeast(1)
        val h = screenHeight.coerceAtLeast(1)
        val c = norm.clamped()
        var left = (c.left * w).roundToInt()
        var top = (c.top * h).roundToInt()
        var right = (c.right * w).roundToInt()
        var bottom = (c.bottom * h).roundToInt()

        val minW = minWidthPx.coerceAtMost(w)
        val minH = minHeightPx.coerceAtMost(h)
        if (right - left < minW) {
            right = (left + minW).coerceAtMost(w)
            left = (right - minW).coerceAtLeast(0)
        }
        if (bottom - top < minH) {
            bottom = (top + minH).coerceAtMost(h)
            top = (bottom - minH).coerceAtLeast(0)
        }
        return PixelRect(left, top, right, bottom)
    }

    fun toNormalizedRect(
        rect: PixelRect,
        screenWidth: Int,
        screenHeight: Int
    ): NormalizedRect {
        val w = screenWidth.coerceAtLeast(1).toFloat()
        val h = screenHeight.coerceAtLeast(1).toFloat()
        return NormalizedRect(
            left = rect.left / w,
            top = rect.top / h,
            right = rect.right / w,
            bottom = rect.bottom / h
        ).clamped()
    }

    /**
     * Clamps a rectangle inside usable screen bounds [boundLeft..boundRight, boundTop..boundBottom]
     * while preserving or enforcing minimum dimensions.
     */
    fun clampRectWithinBounds(
        leftInput: Int,
        topInput: Int,
        rightInput: Int,
        bottomInput: Int,
        boundLeft: Int,
        boundTop: Int,
        boundRight: Int,
        boundBottom: Int,
        minWidthPx: Int,
        minHeightPx: Int
    ): PixelRect {
        val maxW = (boundRight - boundLeft).coerceAtLeast(1)
        val maxH = (boundBottom - boundTop).coerceAtLeast(1)
        val minW = minWidthPx.coerceIn(1, maxW)
        val minH = minHeightPx.coerceIn(1, maxH)

        var left = leftInput
        var top = topInput
        var right = rightInput
        var bottom = bottomInput

        if (right - left < minW) right = left + minW
        if (bottom - top < minH) bottom = top + minH

        if (right - left > maxW) {
            left = boundLeft
            right = boundRight
        }
        if (bottom - top > maxH) {
            top = boundTop
            bottom = boundBottom
        }

        if (left < boundLeft) {
            val shift = boundLeft - left
            left += shift
            right += shift
        }
        if (right > boundRight) {
            val shift = right - boundRight
            left -= shift
            right -= shift
        }
        if (top < boundTop) {
            val shift = boundTop - top
            top += shift
            bottom += shift
        }
        if (bottom > boundBottom) {
            val shift = bottom - boundBottom
            top -= shift
            bottom -= shift
        }

        return PixelRect(
            left = left.coerceIn(boundLeft, boundRight - minW),
            top = top.coerceIn(boundTop, boundBottom - minH),
            right = right.coerceIn(boundLeft + minW, boundRight),
            bottom = bottom.coerceIn(boundTop + minH, boundBottom)
        )
    }

    /**
     * Creates a centered preset rectangle suitable for initial area selection.
     */
    fun defaultSelectionRect(
        boundLeft: Int,
        boundTop: Int,
        boundRight: Int,
        boundBottom: Int,
        minWidthPx: Int,
        minHeightPx: Int
    ): PixelRect {
        val usableW = (boundRight - boundLeft).coerceAtLeast(1)
        val usableH = (boundBottom - boundTop).coerceAtLeast(1)
        val rectW = (usableW * 0.45f).roundToInt().coerceIn(minWidthPx.coerceAtMost(usableW), usableW)
        val rectH = (usableH * 0.14f).roundToInt().coerceIn(minHeightPx.coerceAtMost(usableH), usableH)
        val left = boundLeft + (usableW - rectW) / 2
        val top = boundTop + (usableH - rectH) / 3
        return PixelRect(left, top, left + rectW, top + rectH)
    }

    fun isPointInsideAny(x: Int, y: Int, rects: List<PixelRect>): Boolean {
        for (r in rects) {
            if (r.containsPoint(x, y)) return true
        }
        return false
    }

    fun overlapsAnySignificantly(rect: PixelRect, exclusions: List<PixelRect>, ratioThreshold: Float = 0.35f): Boolean {
        val area = rect.area()
        if (area <= 0L) return false
        for (ex in exclusions) {
            if (ex.containsPoint(rect.centerX(), rect.centerY())) return true
            val overlap = rect.overlapArea(ex)
            if (overlap.toFloat() / area.toFloat() >= ratioThreshold) return true
        }
        return false
    }
}
