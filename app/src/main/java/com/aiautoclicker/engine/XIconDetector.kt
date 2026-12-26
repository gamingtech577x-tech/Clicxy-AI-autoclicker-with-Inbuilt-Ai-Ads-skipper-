package com.aiautoclicker.engine

import com.aiautoclicker.core.PixelRect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-pixel detector for thin cross "X" and circular "X" close icons used on interstitial ads.
 * Supports light-on-dark and dark-on-light icons, rejects '+' and '*' shapes, and scores
 * surrounding isolation so text or photo detail does not produce false positives.
 */
object XIconDetector {

    private const val WORK_WIDTH = 480
    private val SIZES = intArrayOf(14, 20, 28, 40, 56)
    private val T_PTS = floatArrayOf(0.2f, 0.3f, 0.7f, 0.8f)
    private const val CONTRAST_THR = 32

    private class Hit(
        val x: Int,
        val y: Int,
        val s: Int,
        val score: Float,
        val pol: Int,
        val circle: Boolean,
        val iso: Float
    )

    private fun at(g: IntArray, h: Int, x: Int, y: Int): Int =
        g[y.coerceIn(0, h - 1) * WORK_WIDTH + x.coerceIn(0, WORK_WIDTH - 1)]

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
        val g = SkipIconDetector.downscaleGray(frame, WORK_WIDTH, h)

        val hits = mutableListOf<Hit>()
        for (s in SIZES) {
            if (s >= h || s >= WORK_WIDTH) continue
            val stride = max(2, s / 5)
            var y = 0
            while (y + s <= h) {
                var x = 0
                while (x + s <= WORK_WIDTH) {
                    val hit = evalWindow(g, h, x, y, s)
                    if (hit != null) hits.add(hit)
                    x += stride
                }
                y += stride
            }
        }

        hits.sortByDescending { it.score }
        val kept = mutableListOf<Hit>()
        for (hh in hits) {
            if (kept.size >= 8) break
            val cx = hh.x + hh.s / 2f
            val cy = hh.y + hh.s / 2f
            val overlap = kept.any { k ->
                val lim = max(k.s, hh.s) * 0.8f
                abs(k.x + k.s / 2f - cx) < lim && abs(k.y + k.s / 2f - cy) < lim
            }
            if (!overlap) kept.add(hh)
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
            var score = (k.score * 0.88f + if (k.circle) 0.04f else 0f).coerceAtMost(0.92f)
            if (k.iso > 22f) score *= 0.7f
            // Boost slightly for typical top-corner ad close positions
            val normY = r.centerY().toFloat() / screenHeight
            val normX = r.centerX().toFloat() / screenWidth
            if (normY < 0.22f && (normX < 0.25f || normX > 0.75f)) {
                score = (score + 0.04f).coerceAtMost(0.95f)
            }
            val shape = if (k.circle) "circular X" else "cross X"
            out.add(
                VisualIconCandidate(
                    label = "X icon ($shape)",
                    bounds = r,
                    confidence = score,
                    note = "${if (k.pol > 0) "light-on-dark" else "dark-on-light"} shape=${"%.2f".format(k.score)}"
                )
            )
        }
        return out
    }

    private fun lineSample(g: IntArray, h: Int, x: Int, y: Int, px: Int, py: Int, pol: Int): Int {
        var best = at(g, h, x, y)
        for (k in intArrayOf(-1, 1)) {
            val v = at(g, h, x + px * k, y + py * k)
            if (pol * (v - best) > 0) best = v
        }
        return best
    }

    private fun goodSamples(
        g: IntArray,
        h: Int,
        x0: Int,
        y0: Int,
        dx: Int,
        dy: Int,
        n: Int,
        off: Int,
        pol: Int,
        px: Int,
        py: Int,
        sums: IntArray
    ): Int {
        var ok = 0
        for (t in T_PTS) {
            val step = (n * t).roundToInt()
            val sx = x0 + dx * step
            val sy = y0 + dy * step
            val lv = lineSample(g, h, sx, sy, px, py, pol)
            val s1 = at(g, h, sx + px * off, sy + py * off)
            val s2 = at(g, h, sx - px * off, sy - py * off)
            val c1 = pol * (lv - s1)
            val c2 = pol * (lv - s2)
            if (c1 >= CONTRAST_THR && c2 >= CONTRAST_THR) {
                ok++
                sums[0] += lv
                sums[1] += (c1 + c2) / 2
                if (lv < sums[2]) sums[2] = lv
                if (lv > sums[3]) sums[3] = lv
            }
        }
        return ok
    }

    private fun evalWindow(g: IntArray, h: Int, x: Int, y: Int, s: Int): Hit? {
        val n = s - 1
        val off = max(2, (s * 0.14f).roundToInt())

        for (pol in intArrayOf(1, -1)) {
            val sums = intArrayOf(0, 0, 255, 0)
            val g1 = goodSamples(g, h, x, y, 1, 1, n, off, pol, 1, -1, sums)
            if (g1 < 3) continue
            val g2 = goodSamples(g, h, x + n, y, -1, 1, n, off, pol, 1, 1, sums)
            if (g2 < 3 || g1 + g2 < 8) continue
            if (sums[3] - sums[2] > 36) continue

            val lineMean = sums[0] / (g1 + g2)
            val contrast = sums[1] / (g1 + g2)

            val m = n / 2
            val d = max(1, (n * 0.1f).roundToInt())
            val mids = intArrayOf(
                at(g, h, x + m, y + d),
                at(g, h, x + m, y + n - d),
                at(g, h, x + d, y + m),
                at(g, h, x + n - d, y + m)
            )
            var midGood = 0
            for (v in mids) if (pol * (lineMean - v) >= CONTRAST_THR / 2) midGood++
            if (midGood < 3) continue

            val hs = intArrayOf(0, 0, 255, 0)
            val gh = goodSamples(g, h, x, y + m, 1, 0, n, off, pol, 0, 1, hs)
            val gv = goodSamples(g, h, x + m, y, 0, 1, n, off, pol, 1, 0, hs)
            if (gh >= 3 && gv >= 3) continue

            val c = ((contrast - CONTRAST_THR) / 90f).coerceIn(0f, 1f)
            val frac = (g1 + g2) / 8f
            val score = 0.5f + 0.5f * (0.45f * c + 0.3f * frac + 0.25f * ((midGood - 2) / 2f))

            val inner = mids.sum() / 4
            val cx = x + n / 2f
            val cy = y + n / 2f
            val rr = s * 0.78f
            var ringDiff = 0
            for (a in 0 until 8) {
                val ang = a * Math.PI / 4.0
                val rx = (cx + rr * cos(ang)).roundToInt()
                val ry = (cy + rr * sin(ang)).roundToInt()
                if (abs(at(g, h, rx, ry) - inner) >= 28) ringDiff++
            }

            var iso = 999f
            for (kk in floatArrayOf(0.95f, 1.4f, 1.9f)) {
                var sum = 0.0
                var sq = 0.0
                for (a in 0 until 16) {
                    val ang = a * Math.PI / 8.0
                    val v = at(
                        g, h,
                        (cx + kk * s * cos(ang)).roundToInt(),
                        (cy + kk * s * sin(ang)).roundToInt()
                    ).toDouble()
                    sum += v
                    sq += v * v
                }
                val mean = sum / 16.0
                val sd = sqrt(max(0.0, sq / 16.0 - mean * mean)).toFloat()
                if (sd < iso) iso = sd
            }
            return Hit(x, y, s, score.coerceIn(0f, 1f), pol, ringDiff >= 6, iso)
        }
        return null
    }
}
