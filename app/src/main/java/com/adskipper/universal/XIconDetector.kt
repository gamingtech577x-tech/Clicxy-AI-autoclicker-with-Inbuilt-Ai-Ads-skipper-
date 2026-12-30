package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Visual X-icon finder (Layer 3b). Works on pixels only and never assumes a screen position.
 *
 * For each window it checks that BOTH diagonals are a thin line that is consistently lighter (or darker) than
 * the pixels on either side of it, that the four mid-edge areas are NOT line-coloured, and that the window is not
 * a plus sign. Because it compares each diagonal sample with its own immediate neighbours (not with one flat
 * background colour) it also works for transparent icons over photos, light X on dark circles, dark X on light
 * backgrounds and thin icons. A surrounding disc is detected separately and only raises the score.
 */
object XIconDetector {
    private const val W = 480
    private val sizes = intArrayOf(14, 20, 28, 40, 56)
    private val tPts = floatArrayOf(0.2f, 0.3f, 0.7f, 0.8f)
    private const val THR = 32

    private class Hit(val x: Int, val y: Int, val s: Int, val score: Float, val pol: Int, val circle: Boolean, val iso: Float)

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
        val topBand = (h * 0.26f).toInt()
        val sheetBottom = (h * 0.58f).toInt()
        val leftBand = (W * 0.24f).toInt()
        val rightBand = (W * 0.76f).toInt()
        for (s in sizes) {
            if (s >= h) continue
            val stride = max(2, s / 5)
            var y = 0
            while (y + s <= h && y <= sheetBottom) {
                var x = 0
                while (x + s <= W) {
                    val cx = x + s / 2
                    val inScanBand = y <= topBand || cx <= leftBand || cx >= rightBand
                    if (inScanBand) {
                        val hit = evalWindow(g, h, x, y, s)
                        if (hit != null) hits.add(hit)
                    }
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

        // work pixels -> real screen pixels, per axis
        val fx = sw.toFloat() / W
        val fy = sh.toFloat() / h
        val out = ArrayList<Candidate>()
        for (k in kept) {
            val r = Rect((k.x * fx).toInt(), (k.y * fy).toInt(), ((k.x + k.s) * fx).toInt(), ((k.y + k.s) * fy).toInt())
            if (menu != null && Rect.intersects(menu, r)) continue
            val shape = if (k.circle) "circular X" else "cross X"
            var score = (k.score * 0.88f + if (k.circle) 0.04f else 0f).coerceAtMost(0.92f)
            if (k.iso > 22f) score *= 0.7f   // not isolated: probably text or picture detail
            val note = "visual $shape ${if (k.pol > 0) "light-on-dark" else "dark-on-light"} shape=${"%.2f".format(k.score)} isoStd=${"%.0f".format(k.iso)} " +
                "work[x=${k.x},y=${k.y},s=${k.s}] of ${W}x$h -> real ${r.flattenToString()} of ${sw}x$sh (fx=${"%.2f".format(fx)},fy=${"%.2f".format(fy)})"
            out.add(Candidate(Source.VISUAL, "X icon (visual)", r, score, note = note))
        }
        return out
    }

    private fun at(g: IntArray, h: Int, x: Int, y: Int): Int =
        g[y.coerceIn(0, h - 1) * W + x.coerceIn(0, W - 1)]

    /** Brightness of a thin line sample: best of the pixel and its two perpendicular neighbours. */
    private fun lineAt(g: IntArray, h: Int, x: Int, y: Int, ux: Int, uy: Int, pol: Int): Int {
        val a = at(g, h, x, y)
        val b = at(g, h, x + ux, y + uy)
        val c = at(g, h, x - ux, y - uy)
        return if (pol > 0) max(a, max(b, c)) else minOf(a, minOf(b, c))
    }

    /** Counts samples along a straight line whose neighbours on BOTH sides are clearly different. */
    private fun goodSamples(
        g: IntArray, h: Int, x0: Int, y0: Int, dxs: Int, dys: Int, n: Int, off: Int, pol: Int, ux: Int, uy: Int, sums: IntArray
    ): Int {
        var good = 0
        for (t in tPts) {
            val px = x0 + (t * n * dxs).roundToInt()
            val py = y0 + (t * n * dys).roundToInt()
            val line = lineAt(g, h, px, py, ux, uy, pol)
            val f1 = at(g, h, px + ux * off, py + uy * off)
            val f2 = at(g, h, px - ux * off, py - uy * off)
            val d1 = pol * (line - f1)
            val d2 = pol * (line - f2)
            if (d1 >= THR / 2 && d2 >= THR / 2 && pol * (line - (f1 + f2) / 2) >= THR) {
                good++
                sums[0] += line
                sums[1] += pol * (line - (f1 + f2) / 2)
                if (line < sums[2]) sums[2] = line
                if (line > sums[3]) sums[3] = line
            }
        }
        return good
    }

    private fun evalWindow(g: IntArray, h: Int, x: Int, y: Int, s: Int): Hit? {
        val n = s - 1
        val off = max(2, (s * 0.15f).roundToInt())
        for (pol in intArrayOf(1, -1)) {
            val sums = intArrayOf(0, 0, 255, 0)   // line sum, contrast sum, line min, line max
            // main diagonal: from (x,y) going down-right; perpendicular unit = (1,-1)
            val g1 = goodSamples(g, h, x, y, 1, 1, n, off, pol, 1, -1, sums)
            if (g1 < 3) continue
            // anti diagonal: from (x+n,y) going down-left; perpendicular unit = (1,1)
            val g2 = goodSamples(g, h, x + n, y, -1, 1, n, off, pol, 1, 1, sums)
            if (g2 < 3 || g1 + g2 < 8) continue   // all 8 samples must agree
            if (sums[3] - sums[2] > 36) continue   // a drawn stroke has one colour; photo texture does not

            val lineMean = sums[0] / (g1 + g2)
            val contrast = sums[1] / (g1 + g2)

            // mid-edge areas must NOT look like the line
            val m = n / 2
            val d = max(1, (n * 0.1f).roundToInt())
            val mids = intArrayOf(
                at(g, h, x + m, y + d), at(g, h, x + m, y + n - d),
                at(g, h, x + d, y + m), at(g, h, x + n - d, y + m)
            )
            var midGood = 0
            for (v in mids) if (pol * (lineMean - v) >= THR / 2) midGood++
            if (midGood < 3) continue

            // reject plus signs / asterisks: horizontal and vertical midlines must not also be lines
            val hs = intArrayOf(0, 0, 255, 0)
            val gh = goodSamples(g, h, x, y + m, 1, 0, n, off, pol, 0, 1, hs)
            val gv = goodSamples(g, h, x + m, y, 0, 1, n, off, pol, 1, 0, hs)
            if (gh >= 3 && gv >= 3) continue

            val c = ((contrast - THR) / 90f).coerceIn(0f, 1f)
            val frac = (g1 + g2) / 8f
            val score = 0.5f + 0.5f * (0.45f * c + 0.3f * frac + 0.25f * ((midGood - 2) / 2f))

            // a surrounding disc: ring samples outside the window differ from the inner mid-edge colour
            val inner = mids.sum() / 4
            val cx = x + n / 2f
            val cy = y + n / 2f
            val rr = s * 0.78f
            var ringDiff = 0
            for (a in 0 until 8) {
                val ang = a * Math.PI / 4.0
                val rx = (cx + rr * Math.cos(ang)).roundToInt()
                val ry = (cy + rr * Math.sin(ang)).roundToInt()
                if (abs(at(g, h, rx, ry) - inner) >= 28) ringDiff++
            }
            // isolation: a real icon sits on a plain background or disc; letters and picture detail do not
            var iso = 999f
            for (kk in floatArrayOf(0.95f, 1.4f, 1.9f)) {
                var sum = 0.0
                var sq = 0.0
                for (a in 0 until 16) {
                    val ang = a * Math.PI / 8.0
                    val v = at(g, h, (cx + kk * s * Math.cos(ang)).roundToInt(), (cy + kk * s * Math.sin(ang)).roundToInt()).toDouble()
                    sum += v
                    sq += v * v
                }
                val mean = sum / 16.0
                val sd = Math.sqrt(max(0.0, sq / 16.0 - mean * mean)).toFloat()
                if (sd < iso) iso = sd
            }
            return Hit(x, y, s, score.coerceIn(0f, 1f), pol, ringDiff >= 6, iso)
        }
        return null
    }
}
