package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Layer 3: finds X-shaped close icons using pixels only (no fixed template, no fixed position).
 * A window is an "X" when both diagonals share one colour, the four mid-edge areas share a different
 * colour, and both colours are fairly uniform. Works for light-on-dark and dark-on-light icons.
 */
object IconDetector {
    private const val W = 360
    private val sizes = intArrayOf(12, 17, 24, 34, 46)

    private class Hit(val x: Int, val y: Int, val s: Int, val score: Float)

    fun analyze(frame: Frame, menu: Rect?, sw: Int, sh: Int): List<Candidate> {
        val src = frame.bitmap
        if (src.width < 40 || src.height < 40) return emptyList()
        val h = max(40, (src.height.toFloat() * W / src.width).roundToInt())
        val small = Bitmap.createScaledBitmap(src, W, h, true)
        val px = IntArray(W * h)
        small.getPixels(px, 0, W, 0, 0, W, h)
        if (small !== src) small.recycle()
        val g = IntArray(W * h)
        for (i in px.indices) {
            val c = px[i]
            g[i] = ((((c shr 16) and 0xFF) * 299) + (((c shr 8) and 0xFF) * 587) + ((c and 0xFF) * 114)) / 1000
        }

        val hits = ArrayList<Hit>()
        for (s in sizes) {
            if (s >= W || s >= h) continue
            val stride = max(2, s / 4)
            val d0 = max(1, (s * 0.14f).toInt())
            val d1 = s - 1 - d0
            var y = 0
            while (y + s <= h) {
                var x = 0
                while (x + s <= W) {
                    val sc = score(g, x, y, s, d0, d1)
                    if (sc >= 0.55f) hits.add(Hit(x, y, s, sc))
                    x += stride
                }
                y += stride
            }
        }
        hits.sortByDescending { it.score }

        val kept = ArrayList<Hit>()
        for (hh in hits) {
            if (kept.size >= 8) break
            val cx = hh.x + hh.s / 2f
            val cy = hh.y + hh.s / 2f
            var overlap = false
            for (k in kept) {
                val lim = max(k.s, hh.s) * 0.8f
                if (abs(k.x + k.s / 2f - cx) < lim && abs(k.y + k.s / 2f - cy) < lim) { overlap = true; break }
            }
            if (!overlap) kept.add(hh)
        }

        val fx = sw.toFloat() / W   // work pixels -> real screen pixels, per axis
        val fy = sh.toFloat() / h
        val out = ArrayList<Candidate>()
        for (k in kept) {
            val r = Rect((k.x * fx).toInt(), (k.y * fy).toInt(), ((k.x + k.s) * fx).toInt(), ((k.y + k.s) * fy).toInt())
            if (menu != null && Rect.intersects(menu, r)) continue
            val cxNorm = r.centerX().toFloat() / sw
            val cyNorm = r.centerY().toFloat() / sh
            val p = prior(cxNorm, cyNorm)
            if (p <= 0f) continue
            val s = k.score * 0.78f * p
            out.add(Candidate(Source.ICON, "X icon", r, s, note = "shape ${"%.2f".format(k.score)} prior ${"%.2f".format(p)}"))
        }
        return out
    }

    private fun prior(fx: Float, fy: Float): Float {
        // Real ad close/skip buttons almost always sit in the top corners or side edges — never mid-video!
        val topCorner = fy < 0.22f && (fx < 0.26f || fx > 0.74f)
        if (topCorner) return 1.0f
        val topOrSideEdge = fy < 0.14f || (fy < 0.35f && (fx < 0.16f || fx > 0.84f))
        return if (topOrSideEdge) 0.85f else 0f
    }

    private fun score(g: IntArray, x: Int, y: Int, s: Int, d0: Int, d1: Int): Float {
        var sumA = 0
        var sumB = 0
        var sumSq = 0
        var n = 0
        for (i in d0..d1) {
            val a = g[(y + i) * W + x + i]
            val b = g[(y + i) * W + x + (s - 1 - i)]
            sumA += a
            sumB += b
            sumSq += a * a + b * b
            n++
        }
        if (n == 0) return 0f
        val meanA = sumA / n.toFloat()
        val meanB = sumB / n.toFloat()
        if (abs(meanA - meanB) > 22f) return 0f
        val meanD = (meanA + meanB) / 2f
        val stdD = sqrt(max(0f, sumSq / (2f * n) - meanD * meanD))
        if (stdD > 38f) return 0f

        val m = s / 2
        val o0 = max(1, (s * 0.08f).toInt())
        val o1 = max(o0, (s * 0.3f).toInt())
        var sumO = 0
        var sumO2 = 0
        var no = 0
        for (i in o0..o1) {
            val t = g[(y + i) * W + x + m]
            val b = g[(y + s - 1 - i) * W + x + m]
            val l = g[(y + m) * W + x + i]
            val r = g[(y + m) * W + x + s - 1 - i]
            sumO += t + b + l + r
            sumO2 += t * t + b * b + l * l + r * r
            no += 4
        }
        val meanO = sumO / no.toFloat()
        val stdO = sqrt(max(0f, sumO2 / no.toFloat() - meanO * meanO))
        val contrast = abs(meanD - meanO)
        if (contrast < 45f || stdO > 32f) return 0f

        val c = ((contrast - 45f) / 90f).coerceIn(0f, 1f)
        val k = (1f - (stdD + stdO) / 90f).coerceIn(0f, 1f)
        return 0.5f + 0.5f * (0.6f * c + 0.4f * k)
    }
}
