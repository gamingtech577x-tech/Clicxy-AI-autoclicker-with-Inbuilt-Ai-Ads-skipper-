package com.adskipper.universal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdDetectionFalsePositiveTest {

    @Test
    fun quizAndOfferScreensDoNotTriggerCountdowns() {
        assertFalse(Labels.isTimerText("Reward 11/25"))
        assertFalse(Labels.isTimerText("11/25"))
        assertFalse(Labels.isTimerText("10:10"))
        assertFalse(Labels.isTimerText("Select the correct number (3 attempts left)"))
        assertFalse(Labels.isTimerText("Super Offer"))
        assertFalse(Labels.isTimerText("My Offers"))
        assertFalse(Labels.isTimerText("Watch video to earn reward"))
        assertFalse(Labels.isTimerText("Continue in 5"))
    }

    @Test
    fun realAdCountdownsStillMatch() {
        assertTrue(Labels.isTimerText("Skip in 5s"))
        assertTrue(Labels.isTimerText("Close in 3 seconds"))
        assertTrue(Labels.isTimerText("5s to skip"))
        assertTrue(Labels.isTimerText("Ad 0:15"))
        assertTrue(Labels.isTimerText("Video ad: 12s"))
        assertTrue(Labels.isTimerText("स्किप 5"))
        assertEquals(Labels.Kind.COUNTDOWN, Labels.classify("Skip in 5s"))
    }

    @Test
    fun quizScreenScoreStaysWellBelowAdThreshold() {
        val texts = listOf(
            "7784",
            "Select the correct number (3 attempts left)",
            "Super Offer",
            "11/25",
            "My Offers",
            "Watch video to earn reward",
            "Install",
            "10:10"
        )
        val res = AdContext.score(
            texts = texts,
            ids = listOf("com.earn.money.online.cash.earning:id/tv_offer", "id/banner_ad_container"),
            sdkHint = false,
            windowClass = "android.widget.FrameLayout",
            countdown = false,
            sticky = false
        )
        assertTrue("Expected score < 0.60f for quiz screen, got ${res.score} (${res.reasons})", res.score < 0.60f)
    }

    @Test
    fun realFullscreenAdScoresAboveThreshold() {
        val res1 = AdContext.score(
            texts = listOf("Ad", "Sponsored", "Skip Ad", "Install"),
            ids = emptyList(),
            sdkHint = false,
            windowClass = "android.widget.FrameLayout",
            countdown = false,
            sticky = false
        )
        assertTrue("Expected score >= 0.60f for explicit ad screen, got ${res1.score}", res1.score >= 0.60f)

        val res2 = AdContext.score(
            texts = emptyList(),
            ids = emptyList(),
            sdkHint = false,
            windowClass = "com.google.android.gms.ads.AdActivity",
            countdown = false,
            sticky = false
        )
        assertTrue("Expected score >= 0.60f for AdActivity, got ${res2.score}", res2.score >= 0.60f)
    }

    @Test
    fun bannerAdAloneStaysBelowOfflineConfirmThreshold() {
        val res = AdContext.score(
            texts = listOf("Ad", "Sponsored", "AdChoices", "Install", "My Quiz"),
            ids = emptyList(),
            sdkHint = false,
            windowClass = "android.widget.FrameLayout",
            countdown = false,
            sticky = false
        )
        assertTrue(
            "Expected banner-only score < 0.60f (uncertain zone), got ${res.score} (${res.reasons})",
            res.score < 0.60f
        )
    }

    @Test
    fun detectsPlayStoreInlineOverlayButIgnoresFullPlayStoreApp() {
        val overlayTexts = listOf(
            "Google Play",
            "NAVER WEBTOON",
            "WEBTOON: Manga, Comics, Manhwa",
            "3.8",
            "4M reviews",
            "Rated for 12+",
            "Install",
            "Contains ads • In-app purchases"
        )
        assertTrue(
            AdContext.isLikelyPlayOverlay(
                pkg = "com.android.vending",
                texts = overlayTexts,
                distinctPkgsCount = 1,
                windowClass = "android.widget.FrameLayout",
                recentNonVendingApp = true
            )
        )
        assertFalse(
            AdContext.isLikelyPlayOverlay(
                pkg = "com.android.vending",
                texts = listOf("Games", "Apps", "Books", "Offers", "Install"),
                distinctPkgsCount = 1,
                windowClass = "android.widget.FrameLayout",
                recentNonVendingApp = true
            )
        )
        assertEquals(
            null,
            AdContext.blockReason("com.android.vending", "google play install", playOverlay = true)
        )
    }
}
