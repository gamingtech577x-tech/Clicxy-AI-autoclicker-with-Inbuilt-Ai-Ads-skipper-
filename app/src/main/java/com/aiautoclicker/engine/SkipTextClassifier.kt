package com.aiautoclicker.engine

import java.util.Locale

/**
 * Classifier for Auto Skip labels (used by both Accessibility node inspection and OCR).
 *
 * Explicitly rejects countdown phrases ("skip in 5s"), next-track, fast-forward, install,
 * purchase, playback, and confirmation controls so unrelated buttons are never tapped.
 *
 * Close/glyph labels ("close", "×", "✕") are ONLY accepted through [classifyWithContext] when
 * strong ad context is confirmed on screen — never on normal app screens.
 */
object SkipTextClassifier {

    enum class Kind { SKIP, CLOSE_AD, CLOSE_GENERIC, GLYPH, COUNTDOWN }

    data class ClassificationResult(
        val accepted: Boolean,
        val confidence: Float,
        val reason: String,
        val kind: Kind? = null
    )

    private val exactSkipPhrases = setOf(
        "skip",
        "skip ad",
        "skip ads",
        "skip now",
        "skip video",
        "skip intro",
        "skip recap",
        "skip trailer",
        "skip preview",
        "skip credits",
        "skip opening",
        "skip ending",
        "skip advertisement",
        "skip sponsorship",
        "skip segment",
        "स्किप",
        "छोड़ें",
        "विज्ञापन छोड़ें",
        "saltar",
        "saltar anuncio",
        "omitir",
        "omitir anuncio",
        "pular",
        "pular anuncio",
        "passer",
        "ignorer",
        "uberspringen",
        "werbung uberspringen",
        "lewati"
    )

    private val exactCloseAdPhrases = setOf(
        "close ad",
        "close ads",
        "close advertisement",
        "dismiss ad",
        "dismiss ads",
        "बंद करें"
    )

    private val exactCloseGenericPhrases = setOf(
        "close",
        "dismiss",
        "बंद",
        "cerrar",
        "fermer",
        "schliessen",
        "fechar",
        "tutup"
    )

    private val closeGlyphs = setOf("x", "✕", "✖", "×", "╳", "✗", "⨯", "❌", "ⓧ", "✘")

    private val countdownRegex1 = Regex("(skip|close|dismiss|reward|continue|स्किप|बंद)\\D{0,16}\\d+")
    private val countdownRegex2 = Regex("\\b(in\\s*\\d+|\\d+\\s*(s|sec|secs|second|seconds)?\\s*(to skip|to close|until|left|remaining)|wait|after\\s*\\d+)\\b")
    private val arrowSkipRegex = Regex("^skip(\\s+ads?)?\\s*[>»›→▶|]+$")

    private val deniedKeywords = setOf(
        "next",
        "track",
        "episode",
        "song",
        "chapter",
        "fast",
        "forward",
        "rewind",
        "back",
        "previous",
        "prev",
        "cancel",
        "install",
        "download",
        "get app",
        "open app",
        "play",
        "pause",
        "resume",
        "replay",
        "stop",
        "mute",
        "unmute",
        "volume",
        "subscribe",
        "buy",
        "purchase",
        "pay",
        "upgrade",
        "trial",
        "learn more",
        "shop",
        "accept",
        "allow",
        "agree",
        "continue",
        "proceed",
        "retry",
        "settings",
        "share",
        "like",
        "dislike",
        "comment",
        "save",
        "report",
        "feedback",
        "help",
        "login",
        "sign in",
        "sign up",
        "register"
    )

    /**
     * Strict default classifier (without ad-context gating): accepts explicit Skip / Skip Ad /
     * Close Ad labels only. Rejects generic Close/X, countdowns, and unrelated buttons.
     */
    fun classify(rawText: String, isFromAccessibility: Boolean = false): ClassificationResult {
        return classifyWithContext(rawText, isFromAccessibility = isFromAccessibility, allowGenericClose = false)
    }

    /**
     * Context-aware classifier: when [allowGenericClose] is true (only after ad context is
     * confirmed on screen), generic Close / dismiss / X glyphs are also accepted.
     */
    fun classifyWithContext(
        rawText: String,
        isFromAccessibility: Boolean = false,
        allowGenericClose: Boolean = false
    ): ClassificationResult {
        val cleaned = rawText
            .trim()
            .lowercase(Locale.ROOT)
            .replace('\u00A0', ' ')
            .replace(Regex("\\s+"), " ")

        if (cleaned.isEmpty()) {
            return ClassificationResult(false, 0f, "Empty text")
        }

        if (cleaned.length > 36) {
            return ClassificationResult(false, 0f, "Text too long to be a skip button")
        }

        if (cleaned in closeGlyphs) {
            return if (allowGenericClose) {
                ClassificationResult(true, if (isFromAccessibility) 0.72f else 0.62f, "Close glyph in ad context", Kind.GLYPH)
            } else {
                ClassificationResult(false, 0f, "Close glyph rejected without ad context", Kind.GLYPH)
            }
        }

        val stripped = TextMatcher.normalize(cleaned)
        if (stripped.isEmpty()) {
            return ClassificationResult(false, 0f, "No alphanumeric label")
        }

        // Countdown check ("Skip in 5", "Skip ad in 4s", "5s to skip")
        if (countdownRegex1.containsMatchIn(stripped) || countdownRegex2.containsMatchIn(cleaned)) {
            return ClassificationResult(false, 0f, "Countdown active, not skippable yet", Kind.COUNTDOWN)
        }

        // Reject known unrelated button labels
        for (denied in deniedKeywords) {
            if (stripped == denied || stripped.contains(" $denied") || stripped.startsWith("$denied ")) {
                return ClassificationResult(false, 0f, "Rejected unrelated control ('$denied')")
            }
        }

        if (arrowSkipRegex.matches(cleaned)) {
            val conf = if (isFromAccessibility) 0.99f else 0.96f
            return ClassificationResult(true, conf, "Exact skip phrase with arrow", Kind.SKIP)
        }

        if (exactSkipPhrases.contains(stripped)) {
            val conf = if (stripped == "skip ad" || stripped == "skip ads" || stripped == "skip intro" || stripped == "skip advertisement") {
                if (isFromAccessibility) 1.0f else 0.98f
            } else {
                if (isFromAccessibility) 0.96f else 0.94f
            }
            return ClassificationResult(true, conf, "Matched skip phrase '$stripped'", Kind.SKIP)
        }

        if (exactCloseAdPhrases.contains(stripped)) {
            val conf = if (isFromAccessibility) 0.95f else 0.90f
            return ClassificationResult(true, conf, "Matched close-ad phrase '$stripped'", Kind.CLOSE_AD)
        }

        if (exactCloseGenericPhrases.contains(stripped)) {
            return if (allowGenericClose) {
                val conf = if (isFromAccessibility) 0.86f else 0.78f
                ClassificationResult(true, conf, "Matched close button in ad context", Kind.CLOSE_GENERIC)
            } else {
                ClassificationResult(false, 0f, "Rejected unrelated control ('close')", Kind.CLOSE_GENERIC)
            }
        }

        // Slight OCR tolerance for "skip ad" / "skip ads"
        if (!isFromAccessibility) {
            if (stripped == "skipad" || stripped == "skipads" || stripped == "skipintro") {
                return ClassificationResult(true, 0.95f, "Matched compact skip phrase '$stripped'", Kind.SKIP)
            }
            val simAd = TextMatcher.similarityPercent("skip ad", stripped)
            if (simAd >= 86f && stripped.startsWith("sk")) {
                return ClassificationResult(true, simAd / 100f * 0.95f, "Fuzzy skip ad match (${simAd.toInt()}%)", Kind.SKIP)
            }
        }

        return ClassificationResult(false, 0f, "Not a recognized Skip label")
    }
}
