package com.adskipper.universal

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Layer 4: merges the three detection layers and decides whether a tap is justified. */
object Decision {
    class Fused(
        val tapX: Int,
        val tapY: Int,
        val rect: Rect,
        val label: String,
        val confidence: Float,
        val parts: List<Candidate>,
        val weak: Boolean
    )

    class Verdict(val fused: List<Fused>, val chosen: Fused?, val reason: String)

    private fun fmt(f: Float): String = "%.2f".format(f)

    private fun near(a: Rect, b: Rect): Boolean {
        val dx = abs(a.centerX() - b.centerX())
        val dy = abs(a.centerY() - b.centerY())
        val big = max(max(a.width(), a.height()), max(b.width(), b.height()))
        val lim = min(220, max(72, big))
        return dx < lim && dy < lim
    }

    fun evaluate(all: List<Candidate>, adScore: Float, thresholdPct: Int): Verdict {
        val live = all.filter { !it.pending && it.score > 0f }.sortedByDescending { it.score }
        val clusters = ArrayList<ArrayList<Candidate>>()
        for (c in live) {
            var target: ArrayList<Candidate>? = null
            for (cl in clusters) {
                if (cl.any { near(it.rect, c.rect) }) { target = cl; break }
            }
            if (target != null) target.add(c) else clusters.add(arrayListOf(c))
        }

        val mul = 0.55f + 0.45f * adScore
        val fused = ArrayList<Fused>()
        for (cl in clusters) {
            val per = HashMap<Source, Float>()
            for (c in cl) per[c.source] = max(per[c.source] ?: 0f, c.score)
            var miss = 1f
            for (v in per.values) miss *= (1f - v)
            val combined = 1f - miss
            val weak = cl.all { it.weak }
            val conf = combined * mul * (if (weak) 0.85f else 1f)
            val pick = cl.firstOrNull { it.source == Source.ACCESSIBILITY }
                ?: cl.firstOrNull { it.source == Source.OCR }
                ?: cl[0]
            val tp = pick.tapRect
            fused.add(Fused(tp.centerX(), tp.centerY(), pick.rect, pick.label, conf, ArrayList(cl), weak))
        }
        fused.sortByDescending { it.confidence }

        val th = thresholdPct / 100f
        val best = fused.firstOrNull { it.confidence >= th && (!it.weak || adScore >= 0.55f) }
        val reason = when {
            fused.isEmpty() -> "no dismiss-control candidates on screen"
            adScore < 0.35f -> "ad context too weak (${fmt(adScore)})"
            best == null -> "best '${fused[0].label}' ${fmt(fused[0].confidence)} is below threshold ${fmt(th)}"
            else -> "ok"
        }
        return Verdict(fused, if (adScore >= 0.35f) best else null, reason)
    }
}
