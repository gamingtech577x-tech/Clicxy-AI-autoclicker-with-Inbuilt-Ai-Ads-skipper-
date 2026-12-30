package com.adskipper.universal

import android.graphics.Rect

/**
 * Classifies and verifies visual X/Skip icon candidates with strict anti-misclick guards:
 * - On screen, plausible icon size, not in system bars
 * - Does not overlap text (<=22%) or forbidden controls (<=15%)
 * - Never accepted while a countdown timer is running
 * - Strictly requires strong ad context (>=0.62f) for corner X shapes so tiny banners never trigger fake clicks
 * - Instant 1-frame pass ONLY for high-confidence circular corner X icons during a confirmed fullscreen SDK ad
 */
object DismissVerifier {
    enum class Kind { PANEL_X, AD_X, UNRELATED }

    private var seen = HashMap<String, Int>()
    private var lastLog = ""

    fun reset() { seen = HashMap(); lastLog = "" }

    private fun barHeight(name: String): Int {
        val res = App.instance.resources
        val id = res.getIdentifier(name, "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else 0
    }

    private fun key(r: Rect) = "${r.centerX() / 48}_${r.centerY() / 48}"

    private fun prevCount(map: Map<String, Int>, r: Rect): Int {
        val kx = r.centerX() / 48
        val ky = r.centerY() / 48
        var best = 0
        for (dx in -1..1) for (dy in -1..1) best = maxOf(best, map["${kx + dx}_${ky + dy}"] ?: 0)
        return best
    }

    private fun overlapFraction(c: Rect, z: Rect): Float {
        val area = c.width().toLong() * c.height().toLong()
        if (area <= 0L) return 0f
        val ix = maxOf(0, minOf(c.right, z.right) - maxOf(c.left, z.left))
        val iy = maxOf(0, minOf(c.bottom, z.bottom) - maxOf(c.top, z.top))
        return (ix.toLong() * iy.toLong()).toFloat() / area.toFloat()
    }

    fun verify(
        raw: List<Candidate>,
        fresh: Boolean,
        adScore: Float,
        app: AppInstallDetector.Result?,
        zones: List<Rect>,
        textRects: List<Rect>,
        sw: Int,
        sh: Int,
        countdownActive: Boolean = false,
        strongFsActivity: Boolean = false
    ): List<Candidate> {
        val density = App.instance.resources.displayMetrics.density
        if (fresh) {
            val next = HashMap<String, Int>()
            for (c in raw) next[key(c.rect)] = minOf(5, prevCount(seen, c.rect) + 1)
            val before = seen
            seen = next
            return evaluate(raw, before, true, adScore, app, zones, textRects, sw, sh, density, countdownActive, strongFsActivity)
        }
        return evaluate(raw, seen, false, adScore, app, zones, textRects, sw, sh, density, countdownActive, strongFsActivity)
    }

    private fun isCornerOrTopBar(r: Rect, sw: Int, sh: Int): Boolean {
        if (sw <= 0 || sh <= 0) return false
        val fx = r.centerX().toFloat() / sw
        val fy = r.centerY().toFloat() / sh
        val topCorner = fy <= 0.24f && (fx <= 0.24f || fx >= 0.76f)
        val topBar = fy <= 0.12f && (fx <= 0.28f || fx >= 0.72f)
        return topCorner || topBar
    }

    private fun evaluate(
        raw: List<Candidate>, counts: Map<String, Int>, fresh: Boolean, adScore: Float,
        app: AppInstallDetector.Result?, zones: List<Rect>, textRects: List<Rect>, sw: Int, sh: Int, density: Float,
        countdownActive: Boolean, strongFsActivity: Boolean
    ): List<Candidate> {
        val out = ArrayList<Candidate>()
        val log = ArrayList<String>()
        var quiet = 0
        for (c in raw) {
            if (countdownActive) { quiet++; continue }
            val r = c.rect
            val where = "${r.flattenToString()} centre=(${r.centerX()},${r.centerY()})"
            val head = "Visual candidate $where method=${c.note}"
            val bad = Coords.check(r, r.centerX(), r.centerY(), sw, sh)
            if (bad != null) { quiet++; continue }
            val sbH = barHeight("status_bar_height")
            val nbH = barHeight("navigation_bar_height")
            if (r.bottom <= sbH || (nbH > 0 && r.top >= sh - nbH)) { quiet++; continue }
            val dp = r.width() / density
            if (dp < 10f || dp > 52f) { quiet++; continue }
            if (r.height() > r.width() * 1.5f || r.width() > r.height() * 1.5f) { quiet++; continue }
            val z = zones.firstOrNull { it.contains(r.centerX(), r.centerY()) || overlapFraction(r, it) >= 0.15f }
            if (z != null) { log.add(head); log.add("  rejected: overlaps forbidden control ${z.flattenToString()}"); continue }
            val t = textRects.firstOrNull { overlapFraction(r, it) >= 0.22f }
            if (t != null) { quiet++; continue }
            val panel = app?.panel
            val fx = if (sw > 0) r.centerX().toFloat() / sw else 0.5f
            val fy = if (sh > 0) r.centerY().toFloat() / sh else 0.5f
            val nearSheetHeaderX = panel != null && fy in 0.14f..0.58f && (fx <= 0.24f || fx >= 0.76f)
            val kind = when {
                (panel != null && panel.contains(r.centerX(), r.centerY())) || nearSheetHeaderX -> Kind.PANEL_X
                adScore >= 0.62f && isCornerOrTopBar(r, sw, sh) -> Kind.AD_X
                else -> Kind.UNRELATED
            }
            if (kind == Kind.UNRELATED) {
                quiet++
                continue
            }
            val n = prevCount(counts, r)
            val seenTimes = if (fresh) n + 1 else maxOf(1, n)
            // Fast 1-frame pass ONLY for very strong corner circular X/skip icons inside a confirmed fullscreen AdActivity.
            val instantOk = strongFsActivity && adScore >= 0.80f && kind == Kind.AD_X && c.score >= 0.84f
            log.add(head)
            if (!instantOk && seenTimes < 2) {
                log.add("  classified: ${kind.name}, waiting: seen once, needs 2 consecutive frames")
                continue
            }
            val isSkip = c.label.startsWith("Skip")
            val label = if (isSkip) "Skip icon (ad)" else if (kind == Kind.PANEL_X) "X icon (app-install panel)" else "X icon (ad)"
            val s = c.score * (if (kind == Kind.PANEL_X) 1.0f else 0.96f)
            log.add("  classified: ${kind.name}, VERIFIED${if (instantOk && seenTimes < 2) " (instant SDK)" else ""} conf=${"%.2f".format(s)}")
            out.add(Candidate(Source.VISUAL, label, Rect(r), s, note = c.note + " kind=${kind.name}"))
        }
        if (out.any { it.note.contains("kind=PANEL_X") } && out.any { it.note.contains("kind=AD_X") }) {
            log.add("Stage order: closing the app-install panel first, the advertisement's own close/skip control after it")
            out.removeAll { it.note.contains("kind=AD_X") }
        }
        if (fresh && raw.isNotEmpty()) log.add("Visual scan: ${raw.size} shape(s), $quiet silently rejected, ${out.size} verified (ad=${"%.2f".format(adScore)})")
        if (fresh && log.isNotEmpty()) {
            val joined = log.joinToString("\n")
            if (joined != lastLog) {
                lastLog = joined
                for (l in log.take(24)) DebugLog.add(l)
            }
        }
        return out
    }
}
