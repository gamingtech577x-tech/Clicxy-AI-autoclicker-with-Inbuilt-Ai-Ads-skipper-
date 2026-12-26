package com.aiautoclicker

import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.engine.AdContextAnalyzer
import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.engine.SkipIconDetector
import com.aiautoclicker.engine.SkipTextClassifier
import com.aiautoclicker.engine.XIconDetector
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AutoSkipEnhancedTest {

    private fun rgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    @Test
    fun contextAwareCloseOnlyAcceptedInsideAdContext() {
        val strict = SkipTextClassifier.classifyWithContext("Close", allowGenericClose = false)
        assertFalse(strict.accepted)

        val adCtx = SkipTextClassifier.classifyWithContext("Close", allowGenericClose = true)
        assertTrue(adCtx.accepted)

        val glyphStrict = SkipTextClassifier.classifyWithContext("×", allowGenericClose = false)
        assertFalse(glyphStrict.accepted)

        val glyphAd = SkipTextClassifier.classifyWithContext("×", allowGenericClose = true)
        assertTrue(glyphAd.accepted)

        val hindiSkip = SkipTextClassifier.classify("विज्ञापन छोड़ें", isFromAccessibility = true)
        assertTrue(hindiSkip.accepted)

        val countdown = SkipTextClassifier.classifyWithContext("5s to skip", allowGenericClose = true)
        assertFalse(countdown.accepted)
        assertTrue(countdown.kind == SkipTextClassifier.Kind.COUNTDOWN)
    }

    @Test
    fun adContextScoresAdSdkAndBlocksPayments() {
        val score = AdContextAnalyzer.score(
            texts = listOf("Ad", "Install Now", "Watch video to earn"),
            viewIds = listOf("com.google.android.gms.ads:id/interstitial_close"),
            sdkHint = true,
            windowClass = "com.google.android.gms.ads.AdActivity",
            hasCountdown = false,
            stickyAfterTap = false
        )
        assertTrue(score.score >= 0.8f)

        assertNotNull(AdContextAnalyzer.blockReason("com.google.android.apps.nbu.paisa.user", ""))
        assertNotNull(AdContextAnalyzer.blockReason("com.example.shop", "enter your upi pin to pay"))
        assertNull(AdContextAnalyzer.blockReason("com.example.game", "skip ad"))

        assertTrue(AdContextAnalyzer.isForbiddenActionLabel("Install Now"))
        assertTrue(AdContextAnalyzer.isForbiddenActionLabel("Download"))
        assertTrue(
            AdContextAnalyzer.overlapsForbiddenZone(
                PixelRect(100, 100, 200, 200),
                listOf(PixelRect(120, 120, 280, 240))
            )
        )
    }

    @Test
    fun detectsVisualXCloseIconInCorner() {
        val w = 480
        val h = 320
        val bg = rgb(30, 35, 45)
        val disc = rgb(20, 20, 20)
        val fg = rgb(245, 245, 245)
        val px = IntArray(w * h) { bg }

        // Draw circular dark badge with crisp white thin X in top-right corner
        val cx = 430
        val cy = 40
        val radius = 16
        for (y in (cy - radius)..(cy + radius)) {
            for (x in (cx - radius)..(cx + radius)) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy <= radius * radius) {
                    px[y * w + x] = disc
                }
            }
        }
        for (i in -9..9) {
            px[(cy + i) * w + (cx + i)] = fg
            px[(cy + i) * w + (cx + i + 1)] = fg
            px[(cy + i) * w + (cx - i)] = fg
            px[(cy + i) * w + (cx - i - 1)] = fg
        }

        val hits = XIconDetector.detect(PixelFrame(w, h, px), w, h)
        assertTrue("Expected visual X icon detection, got none", hits.isNotEmpty())
        val hit = hits.first()
        assertTrue("Expected hit near (430,40), got (${hit.bounds.centerX()},${hit.bounds.centerY()})",
            abs(hit.bounds.centerX() - cx) < 25 && abs(hit.bounds.centerY() - cy) < 25
        )
    }

    @Test
    fun detectsVisualSkipNextDiscIcon() {
        val w = 480
        val h = 320
        val bg = rgb(190, 195, 205)
        val disc = rgb(30, 30, 30)
        val fg = rgb(250, 250, 250)
        val px = IntArray(w * h) { bg }

        // Draw dark circular disc with white |> (triangle + bar) at (420, 48)
        val cx = 420
        val cy = 48
        val radius = 19
        for (y in (cy - radius)..(cy + radius)) {
            for (x in (cx - radius)..(cx + radius)) {
                val dx = x - cx
                val dy = y - cy
                if (dx * dx + dy * dy <= radius * radius) {
                    px[y * w + x] = disc
                }
            }
        }
        // Triangle on left (-8..1), gap (2..3), vertical bar (4..6)
        for (tx in 0..9) {
            val halfH = ((9 - tx) * 8) / 9
            for (dy in -halfH..halfH) {
                px[(cy + dy) * w + (cx - 8 + tx)] = fg
            }
        }
        for (dy in -8..8) {
            for (bx in 4..6) {
                px[(cy + dy) * w + (cx + bx)] = fg
            }
        }

        val hits = SkipIconDetector.detect(PixelFrame(w, h, px), w, h)
        assertTrue("Expected visual |> skip icon detection, got none", hits.isNotEmpty())
        val hit = hits.first()
        assertTrue("Expected hit near (420,48), got (${hit.bounds.centerX()},${hit.bounds.centerY()})",
            abs(hit.bounds.centerX() - cx) < 25 && abs(hit.bounds.centerY() - cy) < 25
        )
    }
}
