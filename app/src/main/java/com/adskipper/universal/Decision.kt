package com.adskipper.universal

import android.graphics.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Layer 4: merges the three detection layers and decides whether a tap is strictly justified. */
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

    private fun cx(r: Rect): Int = (r.left + r.right) shr 1
    private fun cy(r: Rect): Int = (r.top + r.bottom) shr 1
    private fun rw(r: Rect): Int = r.right - r.left
    private fun rh(r: Rect): Int = r.bottom - r.top

    private fun near(a: Rect, b: Rect): Boolean {
        val dx = abs(cx(a) - cx(b))
        val dy = abs(cy(a) - cy(b))
        val big = max(max(rw(a), rh(a)), max(rw(b), rh(b)))
        val lim = min(220, max(72, big))
        return dx < lim && dy < lim
    }

    private fun isExplicitTextSkip(c: Candidate): Boolean {
        if (c.weak || c.pending) return false
        if (c.source != Source.ACCESSIBILITY && c.source != Source.OCR) return false
        val k = Labels.classify(c.label)
        return k == Labels.Kind.SKIP || k == Labels.Kind.CLOSE
    }

    fun evaluate(
        all: List<Candidate>,
        adScore: Float,
        thresholdPct: Int,
        countdownActive: Boolean = false
    ): Verdict {
        val live = all.filter { !it.pending && it.score > 0f }.sortedByDescending { it.score }
        val clusters = ArrayList<ArrayList<Candidate>>()
        for (c in live) {
            var target: ArrayList<Candidate>? = null
            for (cl in clusters) {
                if (cl.any { near(it.rect, c.rect) }) { target = cl; break }
            }
            if (target != null) target.add(c) else clusters.add(arrayListOf(c))
        }

        val fused = ArrayList<Fused>()
        for (cl in clusters) {
            val per = HashMap<Source, Float>()
            for (c in cl) per[c.source] = max(per[c.source] ?: 0f, c.score)
            var miss = 1f
            for (v in per.values) miss *= (1f - v)
            val combined = 1f - miss
            val weak = cl.all { it.weak }
            // Never tap an uncorroborated weak/unlabeled square icon (mute/info/pause/share buttons!).
            if (weak && cl.size < 2) continue
            val hasExplicitText = cl.any { isExplicitTextSkip(it) }
            val hasAi = cl.any { it.note == "gemini ai" }
            val mul = if (hasExplicitText || hasAi) 0.82f + 0.18f * adScore else 0.55f + 0.45f * adScore
            val conf = combined * mul * (if (weak) 0.72f else 1f)
            val pick = cl.firstOrNull { it.note == "gemini ai" }
                ?: cl.firstOrNull { it.source == Source.ACCESSIBILITY && !it.weak }
                ?: cl.firstOrNull { it.source == Source.OCR && !it.weak }
                ?: cl.firstOrNull { it.source == Source.VISUAL }
                ?: cl[0]
            val tp = pick.tapRect
            fused.add(Fused(cx(tp), cy(tp), pick.rect, pick.label, conf, ArrayList(cl), weak))
        }
        fused.sortByDescending { it.confidence }

        val th = (thresholdPct.coerceAtLeast(50)) / 100f
        val best = fused.firstOrNull { f ->
            if (f.confidence < th) return@firstOrNull false
            val hasAi = f.parts.any { it.note == "gemini ai" }
            // While an ad countdown timer is actively running, ONLY allow explicit Skip/Close text buttons (never AI/visual X)!
            if (countdownActive && f.parts.none { isExplicitTextSkip(it) }) return@firstOrNull false
            // Weak labels ("continue", "not now") need very strong fullscreen ad context
            if (f.weak && adScore < 0.80f) return@firstOrNull false
            // Uncorroborated visual-only shape (no OCR/A11y/AI confirmation) needs VERY strong confidence + ad context
            val visualOnly = f.parts.all { it.source == Source.VISUAL || it.source == Source.ICON }
            if (visualOnly && !hasAi && (f.confidence < max(th, 0.74f) || adScore < 0.72f)) return@firstOrNull false
            true
        }
        val reason = when {
            fused.isEmpty() -> "no safe dismiss-control candidates on screen"
            adScore < 0.55f -> "ad context too weak (${fmt(adScore)})"
            countdownActive && best == null -> "countdown running — waiting for Skip/Close button"
            best == null -> "best '${fused[0].label}' ${fmt(fused[0].confidence)} below threshold ${fmt(th)}"
            else -> "ok"
        }
        return Verdict(fused, if (adScore >= 0.55f) best else null, reason)
    }
}
