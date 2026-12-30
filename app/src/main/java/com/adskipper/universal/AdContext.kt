package com.adskipper.universal

import java.util.Locale

/** Decides how likely it is that the current screen is a FULL-SCREEN advertisement, and blocks protected screens. */
object AdContext {
    class Result(val score: Float, val reasons: List<String>, val countdown: Boolean)

    // Full-screen ad activity/SDK signatures (avoid overly generic 'adview' which matches tiny embedded banners!)
    private val fullscreenSdkActivities = listOf(
        "adactivity", "interstitial", "rewardedad", "rewardedvideo", "fullscreenad",
        "fullscreenvideo", "ttfullscreenvideo", "ttrewardvideo", "applovinfullscreen",
        "maxfullscreen", "vungleactivity", "unityads", "unity3d.services.ads",
        "chartboost", "inmobi.ads", "ironsource.sdk.controller", "facebook.ads.audience",
        "mbridge.msdk.reward", "mintegral", "pangle", "bytedance.sdk.openadsdk",
        "digitalturbine", "bidmachine", "moloco", "adcolonyactivity", "fyber", "endcard"
    )
    private val sdkContainerHints = listOf(
        "com.google.android.gms.ads", "com.applovin", "com.unity3d.ads", "com.unity3d.services",
        "com.facebook.ads", "com.ironsource", "com.vungle", "com.chartboost", "com.mbridge",
        "com.inmobi", "com.bytedance.sdk.openadsdk", "com.mopub", "com.adcolony", "com.fyber",
        "com.startapp", "com.smaato", "com.pubmatic", "com.yandex.mobile.ads", "net.pubnative",
        "com.tapjoy", "com.digitalturbine", "io.bidmachine", "com.moloco",
        "adactivity", "interstitial", "rewardedad", "fullscreenad", "admob"
    )
    private val blockedPackages = listOf(
        "vending", "paisa", "phonepe", "paytm", "bank", "wallet", "settings",
        "packageinstaller", "permissioncontroller", "systemui",
        "com.adskipper.universal", "com.clicxy", "com.aiautoclicker"
    )
    private val blockedText = Regex(
        "\\b(card number|cvv|cvc|upi pin|enter pin|otp|payment method|pay now|place order|confirm payment|complete purchase|billing|password)\\b"
    )
    private val idAd = Regex("(^|[_:/.])(interstitial\\w*|rewarded_ad\\w*|rewarded_video\\w*|admob_interstitial\\w*|full_?screen_?ad\\w*)([_:/.]|$)")

    fun hasFullscreenSdkActivity(windowClass: String): Boolean {
        if (windowClass.isEmpty()) return false
        val l = windowClass.lowercase(Locale.ROOT)
        return fullscreenSdkActivities.any { l.contains(it) }
    }

    fun hasSdkHint(s: String): Boolean {
        if (s.isEmpty()) return false
        val l = s.lowercase(Locale.ROOT)
        return sdkContainerHints.any { l.contains(it) }
    }

    fun blockReason(pkg: String, joinedNormalized: String, playOverlay: Boolean = false): String? {
        val p = pkg.lowercase(Locale.ROOT)
        for (b in blockedPackages) {
            if (b == "vending" && playOverlay) continue   // Play install sheet shown on top of another app (inside an ad)
            if (p.contains(b)) return "protected app ($pkg)"
        }
        val m = blockedText.find(joinedNormalized)
        if (m != null) return "payment/security screen (\"${m.value}\")"
        return null
    }

    fun isLikelyPlayOverlay(
        pkg: String,
        texts: List<String>,
        distinctPkgsCount: Int,
        windowClass: String,
        recentNonVendingApp: Boolean
    ): Boolean {
        if (!pkg.lowercase(Locale.ROOT).contains("vending")) return false
        val cls = windowClass.lowercase(Locale.ROOT)
        if (distinctPkgsCount >= 2 || cls.contains("inline") || cls.contains("bottomsheet") || cls.contains("dialog")) {
            return true
        }
        val norm = texts.map { Labels.normalize(it) }.filter { it.isNotEmpty() }
        val hasStoreNav = norm.count { it == "games" || it == "apps" || it == "books" || it == "offers" || it == "kids" } >= 3
        if (hasStoreNav) return false
        val hasInstall = norm.any { it == "install" || it == "install now" || it == "update" || it == "get" }
        val hasPlayHeader = norm.any { it.contains("google play") || it.contains("rated for") || it.contains("in app purchases") || it.contains("contains ads") || it.contains("reviews") }
        return hasInstall && hasPlayHeader && recentNonVendingApp
    }

    fun score(
        texts: List<String>,
        ids: List<String>,
        sdkHint: Boolean,
        windowClass: String,
        countdown: Boolean,
        sticky: Boolean
    ): Result {
        var s = 0f
        val why = ArrayList<String>()
        val isFsActivity = hasFullscreenSdkActivity(windowClass)
        if (isFsActivity || sdkHint) {
            s += 0.72f
            why.add(if (isFsActivity) "fullscreen ad activity" else "fullscreen ad container")
        }

        var adLabel = false
        var sponsored = false
        var cta = false
        var skipLabel = false
        var rewardGranted = false
        for (raw in texts) {
            val n = Labels.normalize(raw)
            if (n.isEmpty() || n.length > 60) continue
            if (n == "ad" || n == "ads" || Regex("^ad\\s+\\d+\\s+of\\s+\\d+$").matches(n)) adLabel = true
            else if (n.contains("advertisement") || n.contains("sponsored") || n.contains("adchoices") ||
                n.contains("ad choices") || n.contains("why this ad") || n.startsWith("ads by") || n.startsWith("ads served by") ||
                n.contains("विज्ञापन") || n.contains("anuncio") || n.contains("werbung")
            ) sponsored = true
            else if (n == "skip ad" || n == "skip ads" || n == "close ad" || n == "close ads" ||
                n == "close video" || n == "dismiss ad" || n == "skip advertisement"
            ) skipLabel = true
            else if (n == "reward granted" || n == "you can now close" || n == "ad finished") rewardGranted = true
            else if (n == "install" || n == "install now" || n == "learn more" || n == "download" || n == "play now" || n == "shop now") cta = true
        }
        // Small embedded banners commonly show "Ad" + "Sponsored"/"AdChoices" inside normal apps.
        // Keep adLabel + sponsored alone safely below 0.60f so offline mode NEVER falsely pauses Auto Clicker.
        val hasStrongFs = isFsActivity || sdkHint || skipLabel || countdown || rewardGranted
        if (adLabel) { s += 0.18f; why.add("'Ad' badge") }
        if (sponsored) { s += 0.22f; why.add("sponsored/advertisement text") }
        if (skipLabel) { s += 0.62f; why.add("skip/close ad text") }
        if (rewardGranted) { s += 0.55f; why.add("reward granted / ad finished") }
        if (countdown) { s += 0.50f; why.add("ad skip countdown") }
        if (cta && hasStrongFs) {
            s += 0.15f; why.add("install/learn-more button")
        }
        if (ids.any { idAd.containsMatchIn(it.lowercase(Locale.ROOT)) }) { s += 0.35f; why.add("fullscreen ad view id") }
        if (sticky) { s += 0.25f; why.add("just tapped") }
        return Result(minOf(1f, s), why, countdown)
    }
}
