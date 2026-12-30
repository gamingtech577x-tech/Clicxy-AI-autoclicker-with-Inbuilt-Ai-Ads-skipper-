package com.adskipper.universal

import android.graphics.Rect

/** Final safety gate: nothing is tapped if it is off-screen or sits on an Install/Open/Buy/Download/Claim-style control. */
object Safety {
    private val forbidden = setOf(
        "install", "install now", "open", "open app", "open store", "google play",
        "buy", "buy now", "download", "download now", "free download",
        "subscribe", "get", "get app", "get it", "get started", "update", "update now",
        "learn more", "read more", "view more", "shop now", "sign up", "play now", "play game",
        "visit site", "visit website", "purchase", "order now", "book now",
        "try free", "try now", "try it", "start free trial", "unlock",
        "claim", "claim reward", "rate", "rate now", "stars",
        "mute", "unmute", "sound", "sound on", "sound off", "volume", "audio",
        "info", "information", "about this ad", "why this ad", "ad privacy", "privacy", "terms", "feedback", "report",
        "pause", "play", "replay", "share", "like", "comment", "follow", "more", "menu", "settings", "search"
    )
    private val logged = HashSet<String>()

    fun isForbiddenLabel(raw: String): Boolean {
        val n = Labels.normalize(raw)
        if (n.isEmpty() || n.length > 34) return false
        return n in forbidden ||
            n.contains("sponsored") || n.contains("adchoices") || n.contains("ad choices") ||
            n.contains("why this ad") || n.contains("mute") || n.contains("unmute") ||
            n.contains("reward in") || n.contains("skip in") || n.contains("ends in") ||
            n.contains("close in")
    }

    private fun overlapFraction(c: Rect, z: Rect): Float {
        val area = c.width().toLong() * c.height().toLong()
        if (area <= 0L) return 0f
        val ix = maxOf(0, minOf(c.right, z.right) - maxOf(c.left, z.left))
        val iy = maxOf(0, minOf(c.bottom, z.bottom) - maxOf(c.top, z.top))
        return (ix.toLong() * iy.toLong()).toFloat() / area.toFloat()
    }

    fun resetLog() { logged.clear() }

    private fun note(msg: String) {
        if (logged.size > 80) logged.clear()
        if (logged.add(msg)) DebugLog.add(msg)
    }

    fun filter(cands: List<Candidate>, zones: List<Rect>, sw: Int, sh: Int): List<Candidate> {
        val out = ArrayList<Candidate>(cands.size)
        for (c in cands) {
            val tx = c.tapRect.centerX()
            val ty = c.tapRect.centerY()
            if (c.score > 0f && !c.pending) {
                val bad = Coords.check(c.tapRect, tx, ty, sw, sh)
                if (bad != null) {
                    note("REJECTED ${c.source.name} '${c.label}': $bad")
                    continue
                }
                if (isForbiddenLabel(c.label)) {
                    note("REJECTED ${c.source.name} '${c.label}': label is a forbidden/trap control")
                    continue
                }
                var hit: Rect? = null
                for (z in zones) {
                    if (z.contains(tx, ty) || overlapFraction(c.rect, z) >= 0.15f) { hit = z; break }
                }
                if (hit != null) {
                    note("REJECTED ${c.source.name} '${c.label}' at ($tx,$ty): overlaps forbidden control ${hit.flattenToString()}")
                    continue
                }
            }
            out.add(c)
        }
        return out
    }
}
