package com.adskipper.universal

import android.graphics.Rect
import java.util.Locale

/**
 * Specialised layer for full-screen app-install advertisements (Google Play style panels).
 * It only combines text indicators (accessibility text + OCR). A screen is called an app-install ad only when an
 * Install button AND at least two other independent indicators are present, so an ordinary app page with
 * one "Install" button is never classified on a single indicator.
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
        if (n == "ad" || n == "ads" || n.contains("sponsored") || n.contains("advertisement") ||
            n.contains("adchoices") || n.contains("ad choices") || (n.startsWith("ad ") && n.length <= 24 && n.any { it.isDigit() })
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
        val isAd = (mask and INSTALL != 0) && names.size >= 3
        var panel: Rect? = null
        if (isAd && rects.isNotEmpty() && sw > 0 && sh > 0) {
            val u = Rect(rects[0])
            for (r in rects) u.union(r)
            val mx = (sw * 0.12f).toInt()
            val my = (sh * 0.10f).toInt()
            u.set(maxOf(0, u.left - mx), maxOf(0, u.top - my), minOf(sw, u.right + mx), minOf(sh, u.bottom + my))
            panel = u
        }
        return Result(isAd, names, panel, if (isAd) 0.5f else 0f)
    }

    fun describe(r: Result): String =
        "App-install advertisement detected: ${r.indicators.joinToString(" + ")} (${r.indicators.size} indicators)" +
            (r.panel?.let { ", panel area ${it.flattenToString()}" } ?: "")

    @Suppress("unused")
    private fun lower(s: String) = s.lowercase(Locale.ROOT)
}
