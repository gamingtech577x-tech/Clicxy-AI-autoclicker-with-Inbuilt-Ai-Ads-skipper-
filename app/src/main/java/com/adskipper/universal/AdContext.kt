package com.adskipper.universal

import java.util.Locale

/** Decides how likely it is that the current screen is an advertisement, and blocks protected screens. */
object AdContext {
    class Result(val score: Float, val reasons: List<String>, val countdown: Boolean)

    private val sdk = listOf(
        "com.google.android.gms.ads", "adactivity", "com.applovin", "com.unity3d.ads", "com.unity3d.services",
        "com.facebook.ads", "com.ironsource", "com.vungle", "com.chartboost", "com.mbridge", "com.inmobi",
        "com.bytedance.sdk.openadsdk", "com.mopub", "com.adcolony", "com.fyber", "com.startapp",
        "com.smaato", "com.pubmatic", "com.yandex.mobile.ads", "net.pubnative", "com.tapjoy",
        "interstitial", "rewardedad", "fullscreenad", "admob", "adview"
    )
    private val blockedPackages = listOf(
        "vending", "paisa", "phonepe", "paytm", "bank", "wallet", "settings",
        "packageinstaller", "permissioncontroller", "systemui",
        "com.adskipper.universal", "com.cliski", "com.aiautoclicker"
    )
    private val blockedText = Regex(
        "\\b(card number|cvv|cvc|upi pin|enter pin|otp|payment method|pay now|place order|confirm payment|complete purchase|billing|password)\\b"
    )
    private val idAd = Regex("(^|[_:/.])(ad|ads|advert\\w*|interstitial\\w*|admob\\w*|adview\\w*)([_:/.]|$)")

    fun hasSdkHint(s: String): Boolean {
        if (s.isEmpty()) return false
        val l = s.lowercase(Locale.ROOT)
        return sdk.any { l.contains(it) }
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
        if (sdkHint || hasSdkHint(windowClass)) { s += 0.65f; why.add("ad SDK window") }

        var adLabel = false
        var sponsored = false
        var cta = false
        var reward = false
        var skipLabel = false
        for (raw in texts) {
            val n = Labels.normalize(raw)
            if (n.isEmpty() || n.length > 60) continue
            if (n == "ad" || n == "ads" || (n.startsWith("ad ") && n.length <= 24 && n.any { it.isDigit() })) adLabel = true
            else if (n.contains("advertisement") || n.contains("sponsored") || n.contains("adchoices") ||
                n.contains("ad choices") || n.contains("why this ad") || n.startsWith("ads by") || n.startsWith("ads served by") ||
                n.contains("विज्ञापन") || n.contains("anuncio") || n.contains("werbung")
            ) sponsored = true
            else if (n == "skip ad" || n == "skip ads" || n == "close ad" || n == "close ads" || n == "skip advertisement") skipLabel = true
            else if (n == "install" || n == "install now" || n == "learn more" || n == "download" || n == "play now" || n == "shop now") cta = true
            else if (n.contains("to earn") || n.contains("reward") || n.contains("watch video") || n.contains("watch ad")) reward = true
        }
        if (adLabel) { s += 0.4f; why.add("'Ad' label") }
        if (sponsored) { s += 0.45f; why.add("sponsored/advertisement text") }
        if (skipLabel) { s += 0.4f; why.add("skip/close ad text") }
        if (countdown) { s += 0.5f; why.add("countdown") }
        if (reward) { s += 0.2f; why.add("reward text") }
        if (cta) { s += 0.15f; why.add("install/learn-more button") }
        if (ids.any { idAd.containsMatchIn(it.lowercase(Locale.ROOT)) }) { s += 0.3f; why.add("ad view id") }
        if (sticky) { s += 0.25f; why.add("just tapped") }
        return Result(minOf(1f, s), why, countdown)
    }
}
