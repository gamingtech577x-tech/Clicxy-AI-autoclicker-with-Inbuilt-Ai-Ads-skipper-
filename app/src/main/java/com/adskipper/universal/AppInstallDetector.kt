package com.adskipper.universal

import android.graphics.Rect
import java.util.Locale

/**
 * Specialised layer for full-screen app-install advertisements (Google Play style panels).
 * Only calls a screen an app-install ad when an Install button AND at least two other strong
 * independent indicators are present, preventing ordinary app pages with a tiny banner from
 * triggering false ad detections.
 */
object AppInstallDetector {
    class Result(val isAd: Boolean, val indicators: List<String>, val panel: Rect?, val boost: Float)

    private const val PLAY = 1
    private const val INSTALL = 2
    private const val RATING = 4
    private const val SPONSORED = 8

    private val installSet = setOf("install", "install now", "get", "get app", "download", "download now")
    private val dlCount = Regex("\\d+(\\.\\d+)?\\s*[KkMmBb]\\+")
    private val shortRating = Regex("^[1-5]\\.\\d$")

    private fun cats(raw: String): Int {
        val t = raw.trim()
        if (t.isEmpty() || t.length > 60) return 0
        var m = 0
        val n = Labels.normalize(t)
        if (n.contains("google play") || n == "play store" || (n.contains("get it on") && n.contains("play"))) m = m or PLAY
        if (n in installSet) m = m or INSTALL
        if (t.contains('★') || t.contains('⭐') || n.contains("reviews") || n.contains("ratings") ||
            n.contains("downloads") || n.startsWith("rated for") || dlCount.containsMatchIn(t) ||
            (t.length <= 5 && shortRating.matches(t))
        ) m = m or RATING
        if (n.contains("sponsored") || n.contains("advertisement") ||
            n.contains("adchoices") || n.contains("ad choices") ||
            Regex("^ad\\s+\\d+\\s+of\\s+\\d+$").matches(n)
        ) m = m or SPONSORED
        return m
    }

    fun analyze(texts: List<String>, lines: List<OcrLine>, sw: Int, sh: Int): Result {
        var mask = 0
        for (t in texts) mask = mask or cats(t)
        val rects = ArrayList<Rect>()
        for (l in lines) {
            val c = cats(l.text)
            mask = mask or c
            if (c != 0 && !l.rect.isEmpty) rects.add(l.rect)
        }
        val names = ArrayList<String>()
        if (mask and PLAY != 0) names.add("Google Play branding")
        if (mask and INSTALL != 0) names.add("Install button")
        if (mask and RATING != 0) names.add("ratings/reviews/downloads")
        if (mask and SPONSORED != 0) names.add("sponsored/ad label")
        // Require explicit SPONSORED indicator + INSTALL + at least one more (PLAY or RATING)
        // so normal app listings showing "Google Play" + "Install" + "4.5" NEVER trigger a false ad!
        val isAd = (mask and INSTALL != 0) && (mask and SPONSORED != 0) && names.size >= 3
        var panel: Rect? = null
        if (isAd && rects.isNotEmpty() && sw > 0 && sh > 0) {
            val u = Rect(rects[0])
            for (r in rects) u.union(r)
            val mx = (sw * 0.12f).toInt()
            val my = (sh * 0.10f).toInt()
            u.set(maxOf(0, u.left - mx), maxOf(0, u.top - my), minOf(sw, u.right + mx), minOf(sh, u.bottom + my))
            panel = u
        }
        val boost = when {
            !isAd -> 0f
            names.size >= 4 -> 0.55f
            else -> 0.35f
        }
        return Result(isAd, names, panel, boost)
    }

    fun describe(r: Result): String =
        "App-install advertisement detected: ${r.indicators.joinToString(" + ")} (${r.indicators.size} indicators)" +
            (r.panel?.let { ", panel area ${it.flattenToString()}" } ?: "")

    @Suppress("unused")
    private fun lower(s: String) = s.lowercase(Locale.ROOT)
}
