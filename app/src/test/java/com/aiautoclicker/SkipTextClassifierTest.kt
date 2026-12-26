package com.aiautoclicker

import com.aiautoclicker.engine.SkipTextClassifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipTextClassifierTest {

    @Test
    fun acceptsValidSkipLabels() {
        val positives = listOf(
            "Skip",
            "Skip Ad",
            "SKIP ADS",
            "Skip Intro",
            "Skip Recap",
            "Skip Video",
            "Skip >",
            "Skip Ad ›"
        )
        for (label in positives) {
            val res = SkipTextClassifier.classify(label, isFromAccessibility = true)
            assertTrue("Expected '$label' to be accepted, got: ${res.reason}", res.accepted)
        }
    }

    @Test
    fun rejectsUnrelatedAndCountdownControls() {
        val negatives = listOf(
            "Skip in 5",
            "Skip ad in 4s",
            "You can skip in 3",
            "Next",
            "Next Track",
            "Fast Forward",
            "Rewind",
            "Close",
            "Dismiss",
            "Install",
            "Download",
            "Open App",
            "Play",
            "Pause",
            "Replay",
            "Stop",
            "Subscribe",
            "Buy Now",
            "Upgrade",
            "Continue",
            "Allow",
            "Accept"
        )
        for (label in negatives) {
            val res = SkipTextClassifier.classify(label, isFromAccessibility = false)
            assertFalse("Expected '$label' to be rejected!", res.accepted)
        }
    }
}
