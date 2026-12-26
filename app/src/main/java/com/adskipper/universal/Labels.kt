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

    private val junk = Regex("[^\\p{L}\\p{M}\\p{N} ]")
    private val spaces = Regex("\\s+")
    private val countdown1 = Regex("(skip|close|dismiss|reward|continue|स्किप|बंद)\\D{0,16}\\d+")
    private val countdown2 = Regex("\\d+\\s*(s|sec|secs|seconds)?\\s*(to skip|to close|until)")

    fun normalize(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        val cleaned = junk.replace(lower, " ")
        return spaces.replace(cleaned, " ").trim()
    }

    fun classify(raw: String): Kind? {
        val t = raw.trim()
        if (t.isEmpty() || t.length > 40) return null
        if (t.lowercase(Locale.ROOT) in glyphs) return Kind.GLYPH
        val n = normalize(t)
        if (n.isEmpty()) return null
        if (countdown1.containsMatchIn(n) || countdown2.containsMatchIn(n)) return Kind.COUNTDOWN
        if (n in skip) return Kind.SKIP
        if (n in close) return Kind.CLOSE
        if (n in weak) return Kind.WEAK
        return null
    }
}
