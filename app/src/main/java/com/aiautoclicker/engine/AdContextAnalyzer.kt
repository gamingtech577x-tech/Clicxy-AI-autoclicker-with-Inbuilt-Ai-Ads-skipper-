package com.aiautoclicker.engine

import com.aiautoclicker.core.PixelRect
import java.util.Locale

/**
 * Scores whether the current foreground screen looks like an advertisement, and blocks
 * protected/payment/security apps and Install/Buy/Download controls from ever being tapped.
 */
object AdContextAnalyzer {

    data class ContextScore(
        val score: Float,
        val reasons: List<String>,
        val hasCountdown: Boolean
    )

    private val sdkHints = listOf(
        "com.google.android.gms.ads", "com.google.ads", "com.applovin", "com.unity3d.ads",
        "com.unity3d.services.ads", "com.vungle", "com.ironsource", "com.bytedance.sdk.openadsdk",
        "com.pangle", "com.facebook.ads", "com.mbridge", "com.chartboost", "com.inmobi",
        "com.adcolony", "com.fyber", "com.digitalturbine", "com.moloco", "com.startapp",
        "com.smaato", "com.pubmatic", "com.yandex.mobile.ads", "net.pubnative", "com.tapjoy",
        "interstitial", "rewardedad", "fullscreenad", "admob", "adview"
    )

    private val blockedPackages = listOf(
        "vending", "paisa", "phonepe", "paytm", "bank", "wallet", "settings",
        "packageinstaller", "permissioncontroller", "systemui", "com.aiautoclicker"
    )

    private val blockedScreenText = Regex(
        "\\b(card number|cvv|cvc|upi pin|enter pin|otp|payment method|pay now|place order|confirm payment|complete purchase|billing|password)\\b"
    )

    private val adViewIdRegex = Regex("(^|[_:/.])(ad|ads|advert\\w*|interstitial\\w*|admob\\w*|adview\\w*)([_:/.]|$)")

    private val forbiddenActionLabels = setOf(
        "install", "install now", "open", "open app", "buy", "buy now", "download", "download now",
        "subscribe", "get", "get app", "get it", "update", "update now", "learn more", "shop now",
        "sign up", "play now", "visit site", "visit website", "purchase", "order now", "book now",
        "try free", "try now", "start free trial"
    )

    fun hasSdkHint(classNameOrId: String): Boolean {
        if (classNameOrId.isEmpty()) return false
        val l = classNameOrId.lowercase(Locale.ROOT)
        return sdkHints.any { l.contains(it) }
    }

    fun blockReason(packageName: String, joinedNormalizedText: String): String? {
        val pkg = packageName.lowercase(Locale.ROOT)
        for (b in blockedPackages) {
            if (pkg.contains(b)) return "Protected app ($packageName)"
        }
        val match = blockedScreenText.find(joinedNormalizedText)
        if (match != null) return "Protected payment/security text ('${match.value}')"
        return null
    }

    fun isForbiddenActionLabel(raw: String): Boolean {
        val n = TextMatcher.normalize(raw)
        if (n.isEmpty() || n.length > 32) return false
        return n in forbiddenActionLabels ||
            n.contains("sponsored") ||
            n.contains("adchoices") ||
            n.contains("ad choices")
    }

    fun overlapsForbiddenZone(rect: PixelRect, forbiddenZones: List<PixelRect>): Boolean {
        val area = rect.area()
        if (area <= 0L) return false
        val cx = rect.centerX()
        val cy = rect.centerY()
        for (z in forbiddenZones) {
            if (z.containsPoint(cx, cy)) return true
            if (rect.overlapArea(z).toFloat() / area.toFloat() >= 0.25f) return true
        }
        return false
    }

    fun score(
        texts: List<String>,
        viewIds: List<String>,
        sdkHint: Boolean,
        windowClass: String,
        hasCountdown: Boolean,
        stickyAfterTap: Boolean
    ): ContextScore {
        var s = 0f
        val reasons = mutableListOf<String>()

        if (sdkHint || hasSdkHint(windowClass)) {
            s += 0.65f
            reasons.add("ad SDK")
        }

        var adLabel = false
        var sponsored = false
        var skipLabel = false
        var cta = false
        var reward = false

        for (raw in texts) {
            val n = TextMatcher.normalize(raw)
            if (n.isEmpty() || n.length > 60) continue
            when {
                n == "ad" || n == "ads" || (n.startsWith("ad ") && n.length <= 24 && n.any { it.isDigit() }) -> adLabel = true
                n.contains("advertisement") || n.contains("sponsored") || n.contains("adchoices") ||
                    n.contains("ad choices") || n.contains("why this ad") || n.startsWith("ads by") ||
                    n.startsWith("ads served by") || n.contains("विज्ञापन") || n.contains("anuncio") || n.contains("werbung") -> sponsored = true
                n == "skip ad" || n == "skip ads" || n == "close ad" || n == "close ads" || n == "skip advertisement" -> skipLabel = true
                n == "install" || n == "install now" || n == "learn more" || n == "download" || n == "play now" || n == "shop now" -> cta = true
                n.contains("to earn") || n.contains("reward") || n.contains("watch video") || n.contains("watch ad") -> reward = true
            }
        }

        if (adLabel) { s += 0.40f; reasons.add("Ad label") }
        if (sponsored) { s += 0.45f; reasons.add("sponsored text") }
        if (skipLabel) { s += 0.40f; reasons.add("skip/close ad text") }
        if (hasCountdown) { s += 0.50f; reasons.add("countdown") }
        if (reward) { s += 0.20f; reasons.add("reward text") }
        if (cta) { s += 0.15f; reasons.add("CTA button") }
        if (viewIds.any { adViewIdRegex.containsMatchIn(it.lowercase(Locale.ROOT)) }) {
            s += 0.30f
            reasons.add("ad view ID")
        }
        if (stickyAfterTap) { s += 0.25f; reasons.add("active ad session") }

        return ContextScore(minOf(1f, s), reasons, hasCountdown)
    }
}
