package com.aiautoclicker

import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.engine.GeometryUtils
import com.aiautoclicker.engine.StabilityGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryAndStabilityTest {

    @Test
    fun clampsRectAndEnforcesMinimumSize() {
        val clamped = GeometryUtils.clampRectWithinBounds(
            leftInput = -50,
            topInput = -20,
            rightInput = -30,
            bottomInput = -10,
            boundLeft = 0,
            boundTop = 50,
            boundRight = 1080,
            boundBottom = 2200,
            minWidthPx = 100,
            minHeightPx = 80
        )
        assertEquals(0, clamped.left)
        assertEquals(50, clamped.top)
        assertEquals(100, clamped.width())
        assertEquals(80, clamped.height())
    }

    @Test
    fun normalizedRectPreservesRatioAcrossRotation() {
        val portraitRect = PixelRect(270, 500, 810, 800)
        val norm = GeometryUtils.toNormalizedRect(portraitRect, 1080, 2000)
        val landscapeRect = GeometryUtils.toPixelRect(norm, 2000, 1080)
        assertEquals(500, landscapeRect.left)
        assertEquals(1500, landscapeRect.right)
        assertTrue(landscapeRect.width() == 1000)
    }

    @Test
    fun stabilityGuardRequiresFramesCooldownAndPreventsUnchangedRepeat() {
        val guard = StabilityGuard()
        val key = StabilityGuard.CandidateKey("OCR", "skip ad", PixelRect(800, 900, 1000, 980))

        assertEquals(
            StabilityGuard.Decision.WAIT_FOR_STABILITY,
            guard.evaluate(key, nowMs = 1000L, requiredStableFrames = 2, cooldownMs = 2000L)
        )
        assertEquals(
            StabilityGuard.Decision.READY_TO_TAP,
            guard.evaluate(key, nowMs = 1300L, requiredStableFrames = 2, cooldownMs = 2000L)
        )

        guard.recordTap(key, nowMs = 1300L)

        // Cooldown immediately after tap
        assertEquals(
            StabilityGuard.Decision.COOLDOWN,
            guard.evaluate(key, nowMs = 2000L, requiredStableFrames = 2, cooldownMs = 2000L)
        )
        // After cooldown, same unchanged button must NOT be tapped again
        assertEquals(
            StabilityGuard.Decision.UNCHANGED_BUTTON,
            guard.evaluate(key, nowMs = 4000L, requiredStableFrames = 2, cooldownMs = 2000L)
        )
        // Once button disappears and reappears later, it can trigger again
        guard.onNoCandidate()
        assertEquals(
            StabilityGuard.Decision.WAIT_FOR_STABILITY,
            guard.evaluate(key, nowMs = 5000L, requiredStableFrames = 2, cooldownMs = 2000L)
        )
    }
}
