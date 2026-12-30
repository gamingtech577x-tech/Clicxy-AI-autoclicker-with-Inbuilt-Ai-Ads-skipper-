package com.adskipper.universal

import java.util.Locale

object Labels {
    enum class Kind { SKIP, CLOSE, GLYPH, WEAK, COUNTDOWN }

    private val skip = setOf(
        "skip", "skip ad", "skip ads", "skip video", "skip now", "skip advertisement",
        "स्किप", "छोड़ें", "विज्ञापन छोड़ें",
        "saltar", "saltar anuncio", "omitir", "omitir anuncio", "pular", "pular anúncio",
        "passer", "ignorer", "überspringen", "werbung überspringen", "lewati"
    )
    private val close = setOf(
        "close", "close ad", "close ads", "close video", "close advertisement",
        "dismiss", "dismiss ad", "dismiss video",
        "बंद करें", "बंद", "cerrar", "cerrar anuncio", "fermer", "schließen", "fechar", "tutup"
    )
    private val weak = setOf(
        "continue", "no thanks", "no thank you", "not now", "maybe later",
        "skip for now", "continue to app", "continue to site", "continue to video"
    )
    private val glyphs = setOf("x", "✕", "✖", "×", "╳", "✗", "⨯", "❌", "ⓧ", "✘")

    private val junk = Regex("[^\\p{L}\\p{M}\\p{N}: ]")
    private val spaces = Regex("\\s+")

    // Strict ad-specific countdowns ONLY — never match generic app text like "Reward 11/25", "10:10" clock, or "3 attempts left"!
    private val countdownSkipClose = Regex("(?<!\\p{L})(skip|close|dismiss|स्किप|बंद)(?!\\p{L})\\D{0,14}\\d+\\s*(s|sec|secs|seconds)?(?!\\p{L})")
    private val countdownToSkip = Regex("\\b\\d+\\s*(s|sec|secs|seconds)\\s*(to skip|to close|until skip|until close|left)\\b")
    private val countdownRewardOrEnd = Regex("\\b(reward|get reward|ad ends|video will end|ends|you can skip|you can close|skip after|close after)\\s+in\\s+\\d+\\s*(s|sec|secs|seconds)?\\b")
    private val countdownAdTimer = Regex("^(?:ad|video ad|advert)\\b\\s*[:•-]?\\s*(\\d{1,2}:\\d{2}|\\d{1,2}\\s*(s|sec|secs|seconds))\\b")

    fun normalize(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        val cleaned = junk.replace(lower, " ")
        return spaces.replace(cleaned, " ").trim()
    }

    fun isTimerText(raw: String): Boolean {
        val n = normalize(raw)
        if (n.isEmpty() || n.length > 38) return false
        return countdownSkipClose.containsMatchIn(n) ||
            countdownToSkip.containsMatchIn(n) ||
            countdownRewardOrEnd.containsMatchIn(n) ||
            countdownAdTimer.containsMatchIn(n)
    }

    fun classify(raw: String): Kind? {
        val t = raw.trim()
        if (t.isEmpty() || t.length > 40) return null
        if (t.lowercase(Locale.ROOT) in glyphs) return Kind.GLYPH
        val n = normalize(t)
        if (n.isEmpty()) return null
        if (isTimerText(n)) return Kind.COUNTDOWN
        val alphaOnly = n.replace(":", " ").trim()
        if (alphaOnly in skip) return Kind.SKIP
        if (alphaOnly in close) return Kind.CLOSE
        if (alphaOnly in weak) return Kind.WEAK
        return null
    }
}
