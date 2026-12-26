package com.aiautoclicker.engine

import com.aiautoclicker.core.PixelRect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

data class VisualIconCandidate(
    val label: String,
    val bounds: PixelRect,
    val confidence: Float,
    val note: String
)

/**
 * Pure-pixel detector for round "skip next" icon buttons (right-pointing triangle tapering before
 * a tall vertical bar inside a contrasting disc), commonly used by video ads without text labels.
 * Triangle-only icons (play / AdChoices) and plus/X glyphs are rejected.
 */
object SkipIconDetector {

    private const val WORK_WIDTH = 480
    private val SIZES = intArrayOf(22, 30, 40, 52)

    private class Hit(val x: Int, val y: Int, val s: Int, val score: Float)

    private fun at(g: IntArray, h: Int, x: Float, y: Float): Int =
        g[y.roundToInt().coerceIn(0, h - 1) * WORK_WIDTH + x.roundToInt().coerceIn(0, WORK_WIDTH - 1)]

    fun detect(
        frame: PixelFrame,
        screenWidth: Int,
        screenHeight: Int,
        searchRegion: PixelRect? = null,
        excludedRects: List<PixelRect> = emptyList()
    ): List<VisualIconCandidate> {
        if (frame.width < 80 || frame.height < 80 || screenWidth <= 0 || screenHeight <= 0) {
            return emptyList()
        }

        val h = max(80, (frame.height.toFloat() * WORK_WIDTH / frame.width).roundToInt())
        val g = downscaleGray(frame, WORK_WIDTH, h)

        val hits = mutableListOf<Hit>()
        for (s in SIZES) {
            if (s >= h || s >= WORK_WIDTH) continue
            val stride = max(2, s / 6)
            var y = 0
            while (y + s <= h) {
                var x = 0
                while (x + s <= WORK_WIDTH) {
                    val sc = evalWindow(g, h, x, y, s)
                    if (sc > 0f) hits.add(Hit(x, y, s, sc))
                    x += stride
                }
                y += stride
            }
        }

        hits.sortByDescending { it.score }
        val kept = mutableListOf<Hit>()
        for (hh in hits) {
            if (kept.size >= 4) break
            val cx = hh.x + hh.s / 2f
            val cy = hh.y + hh.s / 2f
            val dup = kept.any { k ->
                val lim = max(k.s, hh.s) * 0.8f
                abs(k.x + k.s / 2f - cx) < lim && abs(k.y + k.s / 2f - cy) < lim
            }
            if (!dup) kept.add(hh)
        }

        val fx = screenWidth.toFloat() / WORK_WIDTH
        val fy = screenHeight.toFloat() / h
        val out = mutableListOf<VisualIconCandidate>()
        for (k in kept) {
            val r = PixelRect(
                (k.x * fx).toInt(),
                (k.y * fy).toInt(),
                ((k.x + k.s) * fx).toInt(),
                ((k.y + k.s) * fy).toInt()
            )
            if (searchRegion != null && !searchRegion.containsPoint(r.centerX(), r.centerY())) continue
            if (GeometryUtils.overlapsAnySignificantly(r, excludedRects)) continue
            out.add(
                VisualIconCandidate(
                    label = "Skip icon",
                    bounds = r,
                    confidence = (k.score * 0.90f).coerceAtMost(0.92f),
                    note = "triangle+bar disc shape=${"%.2f".format(k.score)}"
                )
            )
        }
        return out
    }

    private fun evalWindow(g: IntArray, h: Int, x: Int, y: Int, s: Int): Float {
        val cx = x + s / 2f
        val cy = y + s / 2f

        val ring = IntArray(16)
        for (a in 0 until 16) {
            val ang = a * Math.PI / 8.0
            ring[a] = at(g, h, (cx + 0.40 * s * cos(ang)).toFloat(), (cy + 0.40 * s * sin(ang)).toFloat())
        }
        val sorted = ring.sortedArray()
        val discColor = (sorted[7] + sorted[8]) / 2
        var outliers = 0
        for (v in ring) if (abs(v - discColor) > 16) outliers++
        if (outliers > 3) return 0f

        var differ = 0
        for (a in 0 until 12) {
            val ang = a * Math.PI / 6.0
            val v = at(g, h, (cx + 0.68 * s * cos(ang)).toFloat(), (cy + 0.68 * s * sin(ang)).toFloat())
            if (abs(v - discColor) >= 20) differ++
        }
        if (differ < 9) return 0f

        val hs = max(3, (0.30f * s).toInt())
        val x0 = cx.toInt() - hs
        val y0 = cy.toInt() - hs
        val n = 2 * hs + 1
        if (x0 < 0 || y0 < 0 || x0 + n > WORK_WIDTH || y0 + n > h) return 0f

        var minX = n
        var maxX = -1
        var minY = n
        var maxY = -1
        var count = 0
        val mask = BooleanArray(n * n)
        for (j in 0 until n) {
            for (i in 0 until n) {
                if (abs(g[(y0 + j) * WORK_WIDTH + x0 + i] - discColor) >= 45) {
                    mask[j * n + i] = true
                    count++
                    if (i < minX) minX = i
                    if (i > maxX) maxX = i
                    if (j < minY) minY = j
                    if (j > maxY) maxY = j
                }
            }
        }
        val fill = count.toFloat() / (n * n)
        if (fill < 0.18f || fill > 0.70f) return 0f
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        if (bw < 6 || bh < 6) return 0f
        val ratio = bw.toFloat() / bh
        if (ratio < 0.8f || ratio > 1.7f) return 0f

        val col = IntArray(bw)
        for (i in 0 until bw) {
            var c = 0
            for (j in minY..maxY) if (mask[j * n + minX + i]) c++
            col[i] = c
        }
        val k = max(2, (bw * 0.22f).roundToInt())
        var tail = 0f
        for (i in bw - k until bw) tail += col[i]
        tail /= k
        if (tail < 0.75f * bh) return 0f
        if ((col[0] + col[1]) / 2f < 0.6f * bh) return 0f

        var midMin = Int.MAX_VALUE
        val m0 = (bw * 0.55f).toInt()
        val m1 = max(m0 + 1, (bw * 0.72f).toInt())
        for (i in m0 until minOf(m1, bw)) {
            if (col[i] < midMin) midMin = col[i]
        }
        if (midMin == Int.MAX_VALUE || midMin > 0.6f * bh) return 0f

        val lim = (bw * 0.45f).toInt()
        for (i in 0 until lim) {
            if (col[i + 1] > col[i] + 1) return 0f
        }
        return 0.7f + 0.3f * minOf(1f, fill / 0.4f)
    }

    internal fun downscaleGray(frame: PixelFrame, dstW: Int, dstH: Int): IntArray {
        val out = IntArray(dstW * dstH)
        val sxRatio = frame.width.toFloat() / dstW
        val syRatio = frame.height.toFloat() / dstH
        for (y in 0 until dstH) {
            val sy = (y * syRatio).toInt().coerceIn(0, frame.height - 1)
            val srcRow = sy * frame.width
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx = (x * sxRatio).toInt().coerceIn(0, frame.width - 1)
                val c = frame.pixels[srcRow + sx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                out[dstRow + x] = (r * 299 + g * 587 + b * 114) / 1000
            }
        }
        return out
    }
}
