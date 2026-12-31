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

    @Test
    fun rewardedVideoCountdownsBlockPrematureTaps() {
        assertTrue(Labels.isTimerText("Reward in 5s"))
        assertTrue(Labels.isTimerText("You can skip in 4 seconds"))
        assertTrue(Labels.isTimerText("You can close in 3s"))
        assertTrue(Labels.isTimerText("Ad ends in 8"))
        assertTrue(Labels.isTimerText("5s left"))
        assertEquals(Labels.Kind.CLOSE, Labels.classify("Close Video"))
        assertEquals(Labels.Kind.CLOSE, Labels.classify("Dismiss Video"))
    }

    @Test
    fun mediationSdkActivitiesDetectedInstantly() {
        assertTrue(AdContext.hasFullscreenSdkActivity("com.bytedance.sdk.openadsdk.activity.TTFullScreenVideoActivity"))
        assertTrue(AdContext.hasFullscreenSdkActivity("com.mbridge.msdk.reward.player.MBRewardVideoActivity"))
        assertTrue(AdContext.hasFullscreenSdkActivity("io.bidmachine.rendering.ad.fullscreen.FullScreenActivity"))
        assertTrue(AdContext.hasFullscreenSdkActivity("com.moloco.sdk.xenoss.sdkdevkit.android.adrenderer.internal.vast.render.ad.VastAdActivity"))
        assertTrue(AdContext.hasFullscreenSdkActivity("com.digitalturbine.ignite.AdActivity"))
        assertFalse(AdContext.hasFullscreenSdkActivity("com.example.myapp.MainActivity"))
    }

    @Test
    fun trapLabelsAreBlockedBySafetyGate() {
        assertTrue(Safety.isForbiddenLabel("Claim Reward"))
        assertTrue(Safety.isForbiddenLabel("Claim"))
        assertTrue(Safety.isForbiddenLabel("Play Game"))
        assertTrue(Safety.isForbiddenLabel("Get Started"))
        assertTrue(Safety.isForbiddenLabel("Reward in 5s"))
        assertTrue(Safety.isForbiddenLabel("Open Store"))
        assertFalse(Safety.isForbiddenLabel("Skip Ad"))
        assertFalse(Safety.isForbiddenLabel("Close"))
    }

    @Test
    fun genericAdBadgeDoesNotTurnAppListingIntoFakeAppInstallAd() {
        val res = AppInstallDetector.analyze(
            texts = listOf("Google Play", "Install", "4.5", "Ad"),
            lines = emptyList(),
            sw = 1080,
            sh = 2400
        )
        assertFalse("Generic 'Ad' badge alone should not count as SPONSORED indicator", res.isAd)

        val realAd = AppInstallDetector.analyze(
            texts = listOf("Google Play", "Install", "4.5", "Sponsored"),
            lines = emptyList(),
            sw = 1080,
            sh = 2400
        )
        assertTrue("Sponsored Play install card must still be detected", realAd.isAd)
    }

    @Test
    fun explicitOcrSkipPassesWhileWeakVisualXIsBlocked() {
        val ocrSkip = Candidate(
            Source.OCR,
            "Skip Ad",
            android.graphics.Rect(850, 100, 1040, 170),
            0.86f,
            note = "ocr text"
        )
        val pass = Decision.evaluate(listOf(ocrSkip), adScore = 0.62f, thresholdPct = 68, countdownActive = false)
        assertTrue("Explicit OCR 'Skip Ad' on real ad MUST pass Decision threshold, got ${pass.reason}", pass.chosen != null)

        val bannerVisualX = Candidate(
            Source.VISUAL,
            "X icon (ad)",
            android.graphics.Rect(960, 80, 1030, 150),
            0.88f,
            note = "visual circular X"
        )
        val block = Decision.evaluate(listOf(bannerVisualX), adScore = 0.60f, thresholdPct = 68, countdownActive = false)
        assertEquals("Uncorroborated visual X below 0.72 adScore must be blocked", null, block.chosen)
    }
}
