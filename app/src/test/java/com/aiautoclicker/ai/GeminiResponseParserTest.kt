package com.aiautoclicker.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiResponseParserTest {

    @Test
    fun parsesRealAdVerdictWithMarkdownFenceAndMapsCoords() {
        val raw = """
            ```json
            {"is_fullscreen_ad":true,"confidence":0.94,"countdown_active":false,"ad_type":"video","action":"tap","x":920,"y":75,"label":"Skip Ad","reason":"White X ready in top-right corner"}
            ```
        """.trimIndent()
        val v = GeminiResponseParser.parseAdVerdict(raw)
        assertNotNull(v)
        assertTrue(v!!.isFullscreenAd)
        assertFalse(v.countdownActive)
        assertEquals("tap", v.action)
        assertEquals("Skip Ad", v.label)
        assertEquals(994 to 180, v.toPixelPoint(1080, 2400))
    }

    @Test
    fun parsesQuizScreenVetoAndNeverAllowsTap() {
        val raw = """
            {"is_fullscreen_ad":false,"confidence":0.97,"countdown_active":false,"ad_type":"none","action":"tap","x":500,"y":500,"label":"Offer","reason":"Normal quiz app screen with banner"}
        """.trimIndent()
        val v = GeminiResponseParser.parseAdVerdict(raw)!!
        assertFalse(v.isFullscreenAd)
        assertEquals("none", v.action)
        assertNull(v.normX)
        assertNull(v.toPixelPoint(1080, 2400))
    }

    @Test
    fun blocksTapWhenCountdownIsActive() {
        val raw = """
            {"is_fullscreen_ad":true,"confidence":0.90,"countdown_active":true,"ad_type":"video","action":"tap","x":900,"y":80,"label":"Skip 4s","reason":"Countdown still running"}
        """.trimIndent()
        val v = GeminiResponseParser.parseAdVerdict(raw)!!
        assertTrue(v.isFullscreenAd)
        assertTrue(v.countdownActive)
        assertEquals("wait", v.action)
        assertNull(v.normX)
    }

    @Test
    fun rejectsOutOfRangeAndInvalidCoords() {
        assertNull(GeminiResponseParser.normalizeCoord(-5.0))
        assertNull(GeminiResponseParser.normalizeCoord(1250.0))
        assertNull(GeminiResponseParser.normalizeCoord(Double.NaN))
        assertEquals(0.5f, GeminiResponseParser.normalizeCoord(500.0)!!, 0.0001f)
        assertEquals(0.5f, GeminiResponseParser.normalizeCoord(0.5)!!, 0.0001f)
    }

    @Test
    fun parsesSmartClickTargetAccurately() {
        val raw = """{"found":true,"confidence":0.91,"x":250,"y":750,"label":"7784","reason":"Matches target number at top"}"""
        val t = GeminiResponseParser.parseClickTarget(raw)!!
        assertTrue(t.found)
        assertEquals(270 to 1800, t.toPixelPoint(1080, 2400))
    }

    @Test
    fun rateLimiterEnforcesCooldownDailyCapAnd429Backoff() {
        val rl = AiRateLimiter()
        assertNull(rl.canCall(nowMs = 10_000L, minCooldownSec = 4, callsToday = 0, dailyLimit = 250))
        rl.markCalled(10_000L)
        assertEquals("Cooldown", rl.canCall(nowMs = 12_000L, minCooldownSec = 4, callsToday = 1, dailyLimit = 250))
        assertNull(rl.canCall(nowMs = 14_500L, minCooldownSec = 4, callsToday = 1, dailyLimit = 250))
        assertTrue(rl.canCall(nowMs = 20_000L, minCooldownSec = 4, callsToday = 250, dailyLimit = 250)!!.contains("Daily AI limit"))
        rl.markRateLimited(20_000L, retryAfterMs = 60_000L)
        assertTrue(rl.canCall(nowMs = 25_000L, minCooldownSec = 4, callsToday = 10, dailyLimit = 250)!!.contains("Rate-limit"))
        assertNull(rl.canCall(nowMs = 81_000L, minCooldownSec = 4, callsToday = 10, dailyLimit = 250))
    }

    @Test
    fun parsesPromptGeneratedMacroWithMultipleActionTypes() {
        val raw = """
            ```json
            {
              "name": "Daily Claim",
              "repeat_mode": "COUNT",
              "repeat_count": 5,
              "actions": [
                {"type": "FIXED_TAP", "label": "Open Chest", "x": 500, "y": 600, "delay_before_ms": 150, "delay_after_ms": 400},
                {"type": "DELAY", "label": "Wait Reward", "duration_ms": 2000},
                {"type": "OCR_MATCH", "label": "Tap Claim", "text": "Claim", "delay_before_ms": 100, "delay_after_ms": 300}
              ]
            }
            ```
        """.trimIndent()
        val m = GeminiResponseParser.parseGeneratedMacro(raw)
        assertNotNull(m)
        assertEquals("Daily Claim", m!!.name)
        assertEquals("COUNT", m.repeatMode)
        assertEquals(5, m.repeatCount)
        assertEquals(3, m.actions.size)
        assertEquals("FIXED_TAP", m.actions[0].type)
        assertEquals(0.5f, m.actions[0].normX, 0.001f)
        assertEquals(0.6f, m.actions[0].normY, 0.001f)
        assertEquals("DELAY", m.actions[1].type)
        assertEquals(2000L, m.actions[1].durationMs)
        assertEquals("OCR_MATCH", m.actions[2].type)
        assertEquals("Claim", m.actions[2].fixedText)
    }

    @Test
    fun parsesPlayOverlayCloseVerdict() {
        val raw = """
            {"is_fullscreen_ad":true,"confidence":0.95,"countdown_active":false,"ad_type":"play_overlay","action":"tap","x":920,"y":260,"label":"Close Play","reason":"Play Store sheet X on header bar"}
        """.trimIndent()
        val v = GeminiResponseParser.parseAdVerdict(raw)!!
        assertTrue(v.isFullscreenAd)
        assertEquals("play_overlay", v.adType)
        assertEquals("tap", v.action)
        assertEquals(994 to 624, v.toPixelPoint(1080, 2400))
    }

    @Test
    fun parsesReusableFastTapHintAndSupports1sCooldown() {
        val raw = """
            {"found":true,"confidence":0.96,"x":500,"y":820,"label":"Claim","reusable":true,"match_text":"Claim","reason":"Static Claim button"}
        """.trimIndent()
        val t = GeminiResponseParser.parseClickTarget(raw)!!
        assertTrue(t.found)
        assertTrue(t.reusable)
        assertEquals("Claim", t.matchText)

        val rl = AiRateLimiter()
        rl.markCalled(10_000L)
        assertEquals("Cooldown", rl.canCall(10_500L, minCooldownSec = 1, callsToday = 1, dailyLimit = 250))
        assertNull(rl.canCall(11_100L, minCooldownSec = 1, callsToday = 1, dailyLimit = 250))
    }

    @Test
    fun parsesAdTimerWaitSecondsAndClearsTapCoords() {
        val raw = """
            {"is_fullscreen_ad":true,"confidence":0.94,"countdown_active":true,"wait_seconds":12,"ad_type":"video","action":"tap","x":930,"y":80,"label":"Skip","reason":"12s countdown active"}
        """.trimIndent()
        val v = GeminiResponseParser.parseAdVerdict(raw)!!
        assertTrue(v.isFullscreenAd)
        assertTrue(v.countdownActive)
        assertEquals("wait", v.action)
        assertEquals(12, v.waitSeconds)
        assertNull(v.normX)
        assertNull(v.normY)

        val fallbackRaw = """
            {"is_fullscreen_ad":true,"confidence":0.90,"countdown_active":true,"ad_type":"interstitial","action":"wait","reason":"Timer ring running"}
        """.trimIndent()
        val v2 = GeminiResponseParser.parseAdVerdict(fallbackRaw)!!
        assertTrue(v2.countdownActive)
        assertEquals("wait", v2.action)
        assertEquals(4, v2.waitSeconds)
        assertNull(v2.normX)
        assertNull(v2.normY)
    }
}
