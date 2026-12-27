package com.aiautoclicker.ai

import kotlin.math.roundToInt

/**
 * Pure Kotlin models, JSON parser, coordinate mapper, and rate limiter for Gemini Vision.
 * Kept free of Android framework classes so every edge case can be covered by fast JVM unit tests.
 */
data class AiAdVerdict(
    val isFullscreenAd: Boolean,
    val confidence: Float,
    val countdownActive: Boolean,
    val adType: String,
    val action: String, // "tap" | "wait" | "none"
    val normX: Float?,  // 0..1 when action == "tap"
    val normY: Float?,  // 0..1 when action == "tap"
    val label: String,
    val reason: String
) {
    fun toPixelPoint(screenW: Int, screenH: Int): Pair<Int, Int>? {
        val nx = normX ?: return null
        val ny = normY ?: return null
        if (screenW <= 0 || screenH <= 0) return null
        val x = (nx.coerceIn(0f, 1f) * screenW).roundToInt().coerceIn(0, screenW - 1)
        val y = (ny.coerceIn(0f, 1f) * screenH).roundToInt().coerceIn(0, screenH - 1)
        return x to y
    }
}

data class AiClickTarget(
    val found: Boolean,
    val confidence: Float,
    val normX: Float?,
    val normY: Float?,
    val label: String,
    val reason: String
) {
    fun toPixelPoint(screenW: Int, screenH: Int): Pair<Int, Int>? {
        if (!found) return null
        val nx = normX ?: return null
        val ny = normY ?: return null
        if (screenW <= 0 || screenH <= 0) return null
        val x = (nx.coerceIn(0f, 1f) * screenW).roundToInt().coerceIn(0, screenW - 1)
        val y = (ny.coerceIn(0f, 1f) * screenH).roundToInt().coerceIn(0, screenH - 1)
        return x to y
    }
}

sealed class AiCallResult<out T> {
    data class Success<T>(val value: T) : AiCallResult<T>()
    data class RateLimited(val message: String, val retryAfterMs: Long = 60_000L) : AiCallResult<Nothing>()
    data class Error(val message: String) : AiCallResult<Nothing>()
}

class AiRateLimiter {
    @Volatile
    private var lastCallAtMs: Long = 0L

    @Volatile
    private var backoffUntilMs: Long = 0L

    @Synchronized
    fun canCall(nowMs: Long, minCooldownSec: Int, callsToday: Int, dailyLimit: Int): String? {
        if (callsToday >= dailyLimit) return "Daily AI limit reached ($callsToday/$dailyLimit)"
        if (nowMs < backoffUntilMs) {
            val sec = ((backoffUntilMs - nowMs) / 1000L).coerceAtLeast(1L)
            return "Rate-limit cooldown (${sec}s)"
        }
        val minGapMs = minCooldownSec.coerceIn(2, 60) * 1000L
        if (lastCallAtMs > 0L && nowMs - lastCallAtMs < minGapMs) {
            return "Cooldown"
        }
        return null
    }

    @Synchronized
    fun markCalled(nowMs: Long) {
        lastCallAtMs = nowMs
    }

    @Synchronized
    fun markRateLimited(nowMs: Long, retryAfterMs: Long = 60_000L) {
        backoffUntilMs = nowMs + retryAfterMs.coerceAtLeast(15_000L)
    }

    @Synchronized
    fun reset() {
        lastCallAtMs = 0L
        backoffUntilMs = 0L
    }
}

object GeminiResponseParser {

    /**
     * Extracts the raw JSON object even if the model wraps it in ```json ... ``` markdown fences
     * or includes leading/trailing commentary.
     */
    fun extractJsonObject(raw: String): String? {
        val trimmed = raw.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return trimmed.substring(start, end + 1)
    }

    fun parseAdVerdict(rawText: String): AiAdVerdict? {
        val json = extractJsonObject(rawText) ?: return null
        val map = parseFlatJsonMap(json) ?: return null
        val isAd = map.bool("is_fullscreen_ad") ?: return null
        val conf = (map.double("confidence") ?: if (isAd) 0.8 else 0.2).toFloat().coerceIn(0f, 1f)
        val countdown = map.bool("countdown_active") ?: false
        val adType = map.str("ad_type").ifBlank { if (isAd) "ad" else "none" }
        var action = map.str("action").lowercase().ifBlank { "none" }
        val xRaw = map.double("x")
        val yRaw = map.double("y")
        val normX = normalizeCoord(xRaw)
        val normY = normalizeCoord(yRaw)
        if (!isAd || countdown || normX == null || normY == null || action != "tap") {
            action = if (isAd && countdown) "wait" else "none"
        }
        val label = map.str("label").ifBlank { if (action == "tap") "AI Dismiss" else "" }.take(40)
        val reason = map.str("reason").ifBlank {
            if (isAd) "Confirmed full-screen ad" else "Normal app screen"
        }.take(120)
        return AiAdVerdict(
            isFullscreenAd = isAd,
            confidence = conf,
            countdownActive = countdown,
            adType = adType,
            action = action,
            normX = if (action == "tap") normX else null,
            normY = if (action == "tap") normY else null,
            label = label,
            reason = reason
        )
    }

    fun parseClickTarget(rawText: String): AiClickTarget? {
        val json = extractJsonObject(rawText) ?: return null
        val map = parseFlatJsonMap(json) ?: return null
        val found = map.bool("found") ?: return null
        val conf = (map.double("confidence") ?: 0.0).toFloat().coerceIn(0f, 1f)
        val normX = normalizeCoord(map.double("x"))
        val normY = normalizeCoord(map.double("y"))
        val valid = found && normX != null && normY != null
        val label = map.str("label").ifBlank { "AI Target" }.take(40)
        val reason = map.str("reason").ifBlank {
            if (valid) "Located target" else "Target not visible"
        }.take(120)
        return AiClickTarget(
            found = valid,
            confidence = conf,
            normX = if (valid) normX else null,
            normY = if (valid) normY else null,
            label = label,
            reason = reason
        )
    }

    /**
     * Converts Gemini's 0..1000 coordinate scale (or 0..1 if already normalized) into 0f..1f.
     * Rejects negative, NaN, or out-of-range coordinates.
     */
    internal fun normalizeCoord(raw: Double?): Float? {
        if (raw == null || raw.isNaN() || raw.isInfinite()) return null
        if (raw < 0.0) return null
        return when {
            raw <= 1.0 -> raw.toFloat()
            raw <= 1000.0 -> (raw / 1000.0).toFloat()
            else -> null
        }
    }

    /**
     * Dependency-free flat JSON parser so unit tests run identically on JVM without Android org.json stubs.
     */
    private fun parseFlatJsonMap(json: String): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        var i = json.indexOf('{') + 1
        val n = json.length
        while (i < n) {
            while (i < n && (json[i].isWhitespace() || json[i] == ',')) i++
            if (i >= n || json[i] == '}') break
            if (json[i] != '"') return null
            val keyPair = readQuotedString(json, i) ?: return null
            val key = keyPair.first
            i = keyPair.second
            while (i < n && json[i].isWhitespace()) i++
            if (i >= n || json[i] != ':') return null
            i++
            while (i < n && json[i].isWhitespace()) i++
            if (i >= n) break
            val value: String
            when (json[i]) {
                '"' -> {
                    val vp = readQuotedString(json, i) ?: return null
                    value = vp.first
                    i = vp.second
                }
                '{', '[' -> {
                    val open = json[i]
                    val close = if (open == '{') '}' else ']'
                    var depth = 0
                    val start = i
                    while (i < n) {
                        if (json[i] == open) depth++
                        else if (json[i] == close) {
                            depth--
                            if (depth == 0) { i++; break }
                        }
                        i++
                    }
                    value = json.substring(start, i)
                }
                else -> {
                    val start = i
                    while (i < n && json[i] != ',' && json[i] != '}' && !json[i].isWhitespace()) i++
                    value = json.substring(start, i)
                }
            }
            out[key] = value
        }
        return out
    }

    private fun readQuotedString(s: String, startQuote: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var i = startQuote + 1
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                val next = s[i + 1]
                when (next) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(next)
                }
                i += 2
            } else if (c == '"') {
                return sb.toString() to (i + 1)
            } else {
                sb.append(c)
                i++
            }
        }
        return null
    }

    private fun Map<String, String>.str(key: String): String {
        val v = this[key] ?: return ""
        return if (v == "null") "" else v.trim()
    }

    private fun Map<String, String>.bool(key: String): Boolean? {
        return when (this[key]?.trim()?.lowercase()) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun Map<String, String>.double(key: String): Double? {
        val v = this[key]?.trim() ?: return null
        if (v.isEmpty() || v == "null") return null
        return v.toDoubleOrNull()
    }
}
