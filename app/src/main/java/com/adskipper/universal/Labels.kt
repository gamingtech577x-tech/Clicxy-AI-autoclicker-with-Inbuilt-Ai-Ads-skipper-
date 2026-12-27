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
        "close", "close ad", "close ads", "close advertisement", "dismiss", "dismiss ad",
        "बंद करें", "बंद", "cerrar", "cerrar anuncio", "fermer", "schließen", "fechar", "tutup"
    )
    private val weak = setOf(
        "continue", "no thanks", "no thank you", "not now", "maybe later",
        "skip for now", "continue to app", "continue to site", "continue to video"
    )
    private val glyphs = setOf("x", "✕", "✖", "×", "╳", "✗", "⨯", "❌", "ⓧ", "✘")

    private val junk = Regex("[^\\p{L}\\p{M}\\p{N}: ]")
    private val spaces = Regex("\\s+")
    private val countdown1 = Regex("(skip|close|dismiss|reward|continue|closes|ends|remaining|grant|granted|स्किप|बंद)\\D{0,18}\\d+")
    private val countdown2 = Regex("\\d+\\s*(s|sec|secs|seconds)?\\s*(to skip|to close|until|left|remaining)")
    private val countdownTimer = Regex("^(ad|video|reward)?\\s*\\d{1,2}:\\d{2}$|^in\\s+\\d{1,2}\\s*(s|sec|secs|seconds)?$|^\\d{1,2}\\s*(s|sec|secs|seconds)$")

    fun normalize(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        val cleaned = junk.replace(lower, " ")
        return spaces.replace(cleaned, " ").trim()
    }

    fun isTimerText(raw: String): Boolean {
        val n = normalize(raw)
        if (n.isEmpty() || n.length > 24) return false
        return countdownTimer.matches(n)
    }

    fun classify(raw: String): Kind? {
        val t = raw.trim()
        if (t.isEmpty() || t.length > 40) return null
        if (t.lowercase(Locale.ROOT) in glyphs) return Kind.GLYPH
        val n = normalize(t)
        if (n.isEmpty()) return null
        if (countdown1.containsMatchIn(n) || countdown2.containsMatchIn(n) || countdownTimer.matches(n)) return Kind.COUNTDOWN
        val alphaOnly = n.replace(":", " ").trim()
        if (alphaOnly in skip) return Kind.SKIP
        if (alphaOnly in close) return Kind.CLOSE
        if (alphaOnly in weak) return Kind.WEAK
        return null
    }
}
