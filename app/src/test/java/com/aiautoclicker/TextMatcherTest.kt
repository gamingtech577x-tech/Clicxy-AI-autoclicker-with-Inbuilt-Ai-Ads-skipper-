package com.aiautoclicker

import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.engine.OcrElement
import com.aiautoclicker.engine.TextMatchResult
import com.aiautoclicker.engine.TextMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextMatcherTest {

    @Test
    fun exactNormalizedMatchPreferredAndExcludesTargetArea() {
        val targetRect = PixelRect(10, 10, 210, 70)
        val elements = listOf(
            OcrElement("Play Now!", PixelRect(20, 20, 200, 60)), // Inside target rect (must exclude!)
            OcrElement("play  now", PixelRect(300, 500, 480, 560)), // Exact normalized match!
            OcrElement("Play N0w", PixelRect(300, 700, 480, 760))   // Fuzzy match
        )

        val result = TextMatcher.findMatch(
            targetText = "Play Now!",
            screenElements = elements,
            excludedRects = listOf(targetRect),
            thresholdPercent = 90
        )

        assertTrue(result is TextMatchResult.Matched)
        val matched = (result as TextMatchResult.Matched).candidate
        assertTrue(matched.isExact)
        assertEquals(390, matched.bounds.centerX())
        assertEquals(530, matched.bounds.centerY())
    }

    @Test
    fun mergesSplitAdjacentOcrElements() {
        val elements = listOf(
            OcrElement("Claim", PixelRect(100, 400, 200, 445)),
            OcrElement("Reward", PixelRect(212, 402, 340, 447))
        )

        val result = TextMatcher.findMatch(
            targetText = "Claim Reward",
            screenElements = elements,
            excludedRects = emptyList(),
            thresholdPercent = 99
        )

        assertTrue(result is TextMatchResult.Matched)
        val matched = (result as TextMatchResult.Matched).candidate
        assertEquals("Claim Reward", matched.text)
        assertEquals(220, matched.bounds.centerX())
    }

    @Test
    fun refusesAmbiguousDuplicateCandidates() {
        val elements = listOf(
            OcrElement("Submit", PixelRect(100, 200, 260, 260)),
            OcrElement("Submit", PixelRect(100, 600, 260, 660))
        )

        val result = TextMatcher.findMatch(
            targetText = "Submit",
            screenElements = elements,
            excludedRects = emptyList(),
            thresholdPercent = 99
        )

        assertTrue(result is TextMatchResult.Ambiguous)
        assertEquals(2, (result as TextMatchResult.Ambiguous).candidates.size)
    }

    @Test
    fun enforcesDefault99PercentThreshold() {
        val elements = listOf(
            OcrElement("Confirmm", PixelRect(100, 200, 300, 260))
        )

        val strict = TextMatcher.findMatch(
            targetText = "Confirm",
            screenElements = elements,
            excludedRects = emptyList(),
            thresholdPercent = 99
        )
        assertTrue(strict is TextMatchResult.NoMatch)

        val relaxed = TextMatcher.findMatch(
            targetText = "Confirm",
            screenElements = elements,
            excludedRects = emptyList(),
            thresholdPercent = 85
        )
        assertTrue(relaxed is TextMatchResult.Matched)
    }

    @Test
    fun excludesOverlayRects() {
        val toolbar = PixelRect(0, 0, 140, 500)
        val elements = listOf(
            OcrElement("Skip", PixelRect(10, 100, 110, 140)), // Inside toolbar overlay
            OcrElement("Skip", PixelRect(700, 800, 840, 850))
        )

        val result = TextMatcher.findMatch(
            targetText = "Skip",
            screenElements = elements,
            excludedRects = listOf(toolbar),
            thresholdPercent = 99
        )

        assertTrue(result is TextMatchResult.Matched)
        assertEquals(770, (result as TextMatchResult.Matched).candidate.bounds.centerX())
    }
}
