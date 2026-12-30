package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Finds round "skip next" buttons (a right-pointing triangle followed by a vertical bar, inside a disc), as used by
 * video ads. Pixel based, no fixed position. Triangle-only icons (AdChoices, play) and plus/X glyphs are rejected.
 * Prototype logic was tested on a real screenshot of a Meta video ad.
 */
object SkipIconDetector {
    private const val W = 480
    private val sizes = intArrayOf(22, 30, 40, 52)

    private class Hit(val x: Int, val y: Int, val s: Int, val score: Float)

    private fun at(g: IntArray, h: Int, x: Float, y: Float): Int =
        g[y.roundToInt().coerceIn(0, h - 1) * W + x.roundToInt().coerceIn(0, W - 1)]

    fun analyze(frame: Frame, menu: Rect?, sw: Int, sh: Int): List<Candidate> {
        val src = frame.bitmap
        if (src.width < 80 || src.height < 80 || sw <= 0 || sh <= 0) return emptyList()
        val h = max(80, (src.height.toFloat() * W / src.width).roundToInt())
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
        val topBand = (h * 0.28f).toInt()
        val leftBand = (W * 0.26f).toInt()
        val rightBand = (W * 0.74f).toInt()
        for (s in sizes) {
            if (s >= h) continue
            val stride = max(2, s / 6)
            var y = 0
            while (y + s <= h && y <= topBand) {
                var x = 0
                while (x + s <= W) {
                    val cx = x + s / 2
                    if (cx <= leftBand || cx >= rightBand) {
                        val sc = evalWindow(g, h, x, y, s)
                        if (sc > 0f) hits.add(Hit(x, y, s, sc))
                    }
                    x += stride
                }
                y += stride
            }
        }
        hits.sortByDescending { it.score }
        val kept = ArrayList<Hit>()
        for (hh in hits) {
            if (kept.size >= 4) break
            val cx = hh.x + hh.s / 2f
            val cy = hh.y + hh.s / 2f
            var dup = false
            for (k in kept) {
                val lim = max(k.s, hh.s) * 0.8f
                if (abs(k.x + k.s / 2f - cx) < lim && abs(k.y + k.s / 2f - cy) < lim) { dup = true; break }
            }
            if (!dup) kept.add(hh)
        }
        val fx = sw.toFloat() / W
        val fy = sh.toFloat() / h
        val out = ArrayList<Candidate>()
        for (k in kept) {
            val r = Rect((k.x * fx).toInt(), (k.y * fy).toInt(), ((k.x + k.s) * fx).toInt(), ((k.y + k.s) * fy).toInt())
            if (menu != null && Rect.intersects(menu, r)) continue
            val note = "visual skip-next icon (triangle+bar in disc) shape=${"%.2f".format(k.score)} " +
                "work[x=${k.x},y=${k.y},s=${k.s}] of ${W}x$h -> real ${r.flattenToString()} of ${sw}x$sh"
            out.add(Candidate(Source.VISUAL, "Skip icon (visual)", r, (k.score * 0.88f).coerceAtMost(0.9f), note = note))
        }
        return out
    }

    private fun evalWindow(g: IntArray, h: Int, x: Int, y: Int, s: Int): Float {
        val cx = x + s / 2f
        val cy = y + s / 2f
        // disc colour: ring at 0.40*s (a few glyph pixels may intrude, so use the median)
        val ring = IntArray(16)
        for (a in 0 until 16) {
            val ang = a * Math.PI / 8.0
            ring[a] = at(g, h, (cx + 0.40 * s * cos(ang)).toFloat(), (cy + 0.40 * s * sin(ang)).toFloat())
        }
        val sorted = ring.sortedArray()
        val d = (sorted[7] + sorted[8]) / 2
        var out = 0
        for (v in ring) if (abs(v - d) > 16) out++
        if (out > 3) return 0f
        // the disc must differ from what is outside it
        var differ = 0
        for (a in 0 until 12) {
            val ang = a * Math.PI / 6.0
            val v = at(g, h, (cx + 0.68 * s * cos(ang)).toFloat(), (cy + 0.68 * s * sin(ang)).toFloat())
            if (abs(v - d) >= 20) differ++
        }
        if (differ < 9) return 0f

        val hs = max(3, (0.30f * s).toInt())
        val x0 = cx.toInt() - hs
        val y0 = cy.toInt() - hs
        val n = 2 * hs + 1
        if (x0 < 0 || y0 < 0 || x0 + n > W || y0 + n > h) return 0f
        var minX = n; var maxX = -1; var minY = n; var maxY = -1
        var count = 0
        val mask = BooleanArray(n * n)
        for (j in 0 until n) for (i in 0 until n) {
            if (abs(g[(y0 + j) * W + x0 + i] - d) >= 45) {
                mask[j * n + i] = true
                count++
                if (i < minX) minX = i
                if (i > maxX) maxX = i
                if (j < minY) minY = j
                if (j > maxY) maxY = j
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
        if (tail < 0.75f * bh) return 0f                                  // tall vertical bar on the right
        if ((col[0] + col[1]) / 2f < 0.6f * bh) return 0f                 // triangle base on the left
        var midMin = Int.MAX_VALUE
        val m0 = (bw * 0.55f).toInt()
        val m1 = max(m0 + 1, (bw * 0.72f).toInt())
        for (i in m0 until minOf(m1, bw)) if (col[i] < midMin) midMin = col[i]
        if (midMin == Int.MAX_VALUE || midMin > 0.6f * bh) return 0f      // triangle tapers before the bar
        val lim = (bw * 0.45f).toInt()
        for (i in 0 until lim) if (col[i + 1] > col[i] + 1) return 0f     // non-increasing taper
        return 0.7f + 0.3f * minOf(1f, fill / 0.4f)
    }
}
