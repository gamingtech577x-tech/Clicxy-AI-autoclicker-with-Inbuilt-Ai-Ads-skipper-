package com.aiautoclicker.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.engine.AdContextAnalyzer
import com.aiautoclicker.engine.GeometryUtils
import com.aiautoclicker.engine.SkipTextClassifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

data class AccessibilitySkipCandidate(
    val label: String,
    val bounds: PixelRect,
    val tapBounds: PixelRect,
    val confidence: Float,
    val kind: SkipTextClassifier.Kind?,
    val isClickable: Boolean,
    val reason: String
)

data class AccessibilityScanSnapshot(
    val packageName: String,
    val windowClass: String,
    val texts: List<String>,
    val viewIds: List<String>,
    val sdkHint: Boolean,
    val hasCountdown: Boolean,
    val forbiddenZones: List<PixelRect>,
    val candidates: List<AccessibilitySkipCandidate>
)

class AutoClickerAccessibilityService : AccessibilityService() {

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var lastSourceAppPkg: String = ""
    @Volatile private var lastSourceAppAtMs: Long = 0L
    @Volatile private var lastPlayReturnAtMs: Long = 0L
    @Volatile private var playReturnBurstCount: Int = 0

    override fun onServiceConnected() {
        super.onServiceConnected()
        intentionalShutdown = false
        instance = this
        RuntimeState.setAccessibilityConnected(true)
        com.adskipper.universal.AdAccessibilityService.attach(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg == packageName || pkg.contains("systemui") || pkg.contains("inputmethod") || pkg.contains("keyboard")) {
                return
            }
            val cls = event.className?.toString().orEmpty()
            lastPkg = pkg
            lastClass = cls
            com.adskipper.universal.AdAccessibilityService.onWindowStateChanged(pkg, cls)

            val now = android.os.SystemClock.elapsedRealtime()
            val isLauncher = pkg.contains("launcher") || pkg.contains("trebuchet") || pkg.contains("home")
            if (pkg != "com.android.vending" && !isLauncher) {
                lastSourceAppPkg = pkg
                lastSourceAppAtMs = now
                if (now - lastPlayReturnAtMs > 10_000L) playReturnBurstCount = 0
                return
            }

            if (pkg == "com.android.vending") {
                val automationActive = RuntimeState.automationState.value == com.aiautoclicker.core.AutomationState.RUNNING ||
                    RuntimeState.pausedForAd.value ||
                    com.adskipper.universal.Engine.isRunningOrWatching()
                val clsLower = cls.lowercase()
                val looksLikeInlineOverlay = clsLower.contains("inline") || clsLower.contains("bottomsheet") || clsLower.contains("dialog")
                val srcPkg = lastSourceAppPkg
                val cameFromRecentApp = srcPkg.isNotEmpty() && (now - lastSourceAppAtMs <= 45_000L)
                if (automationActive && cameFromRecentApp && !looksLikeInlineOverlay &&
                    now - lastPlayReturnAtMs >= 1_400L && playReturnBurstCount < 3
                ) {
                    lastPlayReturnAtMs = now
                    playReturnBurstCount++
                    com.adskipper.universal.DebugLog.add("Play Store redirect detected from $srcPkg — returning automatically")
                    RuntimeState.setAiStatusSummary("Bounced back from Play Store")
                    mainHandler.postDelayed({
                        val stillInStore = lastPkg == "com.android.vending"
                        if (stillInStore) {
                            performGlobalAction(GLOBAL_ACTION_BACK)
                            // If Back didn't exit the Play Store task, bring the source app straight back to front.
                            mainHandler.postDelayed({
                                if (lastPkg == "com.android.vending" && srcPkg.isNotEmpty()) {
                                    relaunchApp(srcPkg)
                                }
                            }, 450L)
                        }
                    }, 220L)
                }
            }
        }
    }

    fun performBackAction(): Boolean = runCatching {
        performGlobalAction(GLOBAL_ACTION_BACK)
    }.getOrDefault(false)

    fun relaunchSourceApp(): Boolean {
        val src = lastSourceAppPkg
        return if (src.isNotEmpty()) relaunchApp(src) else false
    }

    private fun relaunchApp(targetPkg: String): Boolean = runCatching {
        val launch = packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        } ?: return false
        startActivity(launch)
        true
    }.getOrDefault(false)

    override fun onInterrupt() {
        // Do NOT mark disconnected here! onInterrupt() only signals a transient system
        // feedback interruption, NOT service termination or user disabling.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) {
            instance = null
            RuntimeState.setAccessibilityConnected(false)
            com.adskipper.universal.AdAccessibilityService.detach()
            if (!intentionalShutdown && RuntimeState.settings.value.accessibilityProtectionEnabled) {
                com.aiautoclicker.automation.AutomationNotifier.notify(
                    this,
                    getString(com.aiautoclicker.R.string.acc_protection_title),
                    getString(com.aiautoclicker.R.string.acc_protection_stopped_msg)
                )
            }
        }
        return super.onUnbind(intent)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        TaskCleanupService.performCompleteShutdown(applicationContext)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            RuntimeState.setAccessibilityConnected(false)
            com.adskipper.universal.AdAccessibilityService.detach()
        }
        super.onDestroy()
    }

    /**
     * Dispatches a single tap gesture on the MAIN thread with a real [GestureResultCallback]
     * so Android accepts it reliably without crashing the AccessibilityService process.
     */
    suspend fun performTap(
        x: Float,
        y: Float,
        durationMs: Long = 55L,
        expectedGeneration: Long? = null,
        isAutoSkip: Boolean = false,
        expectedAutoSkipGen: Long? = null
    ): Boolean = withContext(Dispatchers.Main) {
        if (isAutoSkip) {
            if (expectedAutoSkipGen == null || !RuntimeState.canExecuteAutoSkipTap(expectedAutoSkipGen)) {
                return@withContext false
            }
        } else {
            if (expectedGeneration == null || !RuntimeState.canExecuteTap(expectedGeneration)) {
                return@withContext false
            }
        }

        if (x.isNaN() || y.isNaN() || x < 0f || y < 0f) return@withContext false

        suspendCancellableCoroutine<Boolean> { cont ->
            val started = try {
                val path = Path().apply { moveTo(x, y) }
                val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(25L, 2500L))
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }, null)
            } catch (_: Throwable) {
                false
            }
            if (!started && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    /** Dispatches a long-press gesture at (x, y) using the authorized AccessibilityService. */
    suspend fun performLongPress(
        x: Float,
        y: Float,
        durationMs: Long = 650L,
        expectedGeneration: Long? = null
    ): Boolean = performTap(
        x = x,
        y = y,
        durationMs = durationMs.coerceIn(450L, 2500L),
        expectedGeneration = expectedGeneration
    )

    /** Dispatches a smooth linear swipe gesture from (x1, y1) to (x2, y2). */
    suspend fun performSwipe(
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        durationMs: Long = 350L,
        expectedGeneration: Long? = null
    ): Boolean = withContext(Dispatchers.Main) {
        if (expectedGeneration == null || !RuntimeState.canExecuteTap(expectedGeneration)) {
            return@withContext false
        }
        if (x1.isNaN() || y1.isNaN() || x2.isNaN() || y2.isNaN()) return@withContext false
        if (x1 < 0f || y1 < 0f || x2 < 0f || y2 < 0f) return@withContext false

        suspendCancellableCoroutine<Boolean> { cont ->
            val started = try {
                val path = Path().apply {
                    moveTo(x1, y1)
                    lineTo(x2, y2)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(100L, 2500L))
                val gesture = GestureDescription.Builder().addStroke(stroke).build()
                dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(false)
                    }
                }, null)
            } catch (_: Throwable) {
                false
            }
            if (!started && cont.isActive) {
                cont.resume(false)
            }
        }
    }

    /**
     * Scans ALL visible TYPE_APPLICATION windows (sorted top-layer first so ad dialogs/overlays
     * sitting above games/apps are properly inspected!) with strict node/depth caps and full
     * [AccessibilityNodeInfo.recycle] cleanup to prevent binder leaks or crashes.
     */
    fun scanScreenForAutoSkip(
        screenWidth: Int,
        screenHeight: Int,
        scanRegion: PixelRect?,
        excludedRects: List<PixelRect>
    ): AccessibilityScanSnapshot {
        val ownPkg = packageName
        val screenArea = screenWidth.toLong() * screenHeight.toLong()
        val roots = ArrayList<AccessibilityNodeInfo>()

        try {
            val wins = windows
            if (wins != null) {
                for (w in wins.sortedByDescending { it.layer }) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = try { w.root } catch (_: Throwable) { null } ?: continue
                    val rPkg = try { r.packageName?.toString() } catch (_: Throwable) { null }
                    if (rPkg == ownPkg) {
                        safeRecycle(r)
                        continue
                    }
                    roots.add(r)
                }
            }
        } catch (_: Throwable) {
            // Fall back to rootInActiveWindow below
        }

        if (roots.isEmpty()) {
            val r = try { rootInActiveWindow } catch (_: Throwable) { null }
            if (r != null) {
                val rPkg = try { r.packageName?.toString() } catch (_: Throwable) { null }
                if (rPkg != ownPkg) {
                    roots.add(r)
                } else {
                    safeRecycle(r)
                }
            }
        }

        val state = WalkState(screenWidth, screenHeight, screenArea, scanRegion, excludedRects)
        var detectedPkg = ""

        for (root in roots) {
            try {
                if (detectedPkg.isEmpty()) {
                    detectedPkg = root.packageName?.toString().orEmpty()
                }
                walkNode(root, depth = 0, st = state, clickAncestor = null)
            } catch (_: Throwable) {
                // Ignore dying window during transition
            } finally {
                safeRecycle(root)
            }
        }

        return AccessibilityScanSnapshot(
            packageName = detectedPkg.ifEmpty { lastPkg },
            windowClass = lastClass,
            texts = state.texts,
            viewIds = state.viewIds,
            sdkHint = state.sdkHint,
            hasCountdown = state.hasCountdown,
            forbiddenZones = state.forbiddenZones,
            candidates = state.candidates
        )
    }

    private class WalkState(
        val screenWidth: Int,
        val screenHeight: Int,
        val screenArea: Long,
        val scanRegion: PixelRect?,
        val excludedRects: List<PixelRect>
    ) {
        val texts = ArrayList<String>()
        val viewIds = ArrayList<String>()
        val forbiddenZones = ArrayList<PixelRect>()
        val candidates = ArrayList<AccessibilitySkipCandidate>()
        var sdkHint = false
        var hasCountdown = false
        var visitedNodes = 0
    }

    private fun walkNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        st: WalkState,
        clickAncestor: PixelRect?
    ) {
        if (depth > 35 || st.visitedNodes > 2000) return
        st.visitedNodes++

        val visible = try { node.isVisibleToUser } catch (_: Throwable) { false }
        if (!visible) return

        val r = Rect()
        try { node.getBoundsInScreen(r) } catch (_: Throwable) { return }
        val pr = PixelRect(r.left, r.top, r.right, r.bottom)

        val cls = try { node.className?.toString().orEmpty() } catch (_: Throwable) { "" }
        val viewId = try { node.viewIdResourceName.orEmpty() } catch (_: Throwable) { "" }
        if (AdContextAnalyzer.hasSdkHint(cls) || AdContextAnalyzer.hasSdkHint(viewId)) {
            st.sdkHint = true
        }
        if (viewId.isNotEmpty() && st.viewIds.size < 250) {
            st.viewIds.add(viewId)
        }

        val isNodeClickable = try { node.isClickable } catch (_: Throwable) { false }
        val effClickRect: PixelRect? = if (isNodeClickable && !pr.isEmpty()) pr else clickAncestor

        val labels = ArrayList<String>(2)
        val t = try { node.text?.toString() } catch (_: Throwable) { null }
        if (!t.isNullOrBlank()) labels.add(t.trim())
        val d = try { node.contentDescription?.toString() } catch (_: Throwable) { null }
        if (!d.isNullOrBlank() && d.trim() != t?.trim()) labels.add(d.trim())

        for (label in labels) {
            if (st.texts.size < 350) st.texts.add(label.take(80))
            if (!pr.isEmpty() && st.forbiddenZones.size < 60 && AdContextAnalyzer.isForbiddenActionLabel(label)) {
                st.forbiddenZones.add(pr)
            }
            considerLabelCandidate(node, pr, effClickRect, label, viewId, st)
        }

        val childCount = try { node.childCount } catch (_: Throwable) { 0 }
        for (i in 0 until childCount) {
            val child = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
            try {
                walkNode(child, depth + 1, st, effClickRect)
            } finally {
                safeRecycle(child)
            }
        }
    }

    private fun considerLabelCandidate(
        node: AccessibilityNodeInfo,
        bounds: PixelRect,
        clickRect: PixelRect?,
        label: String,
        viewId: String,
        st: WalkState
    ) {
        // Test with allowGenericClose=true so we collect Close/X candidates too; AutomationEngine
        // will strictly gate generic Close/X behind confirmed ad context!
        val res = SkipTextClassifier.classifyWithContext(
            rawText = label,
            isFromAccessibility = true,
            allowGenericClose = true
        )

        if (res.kind == SkipTextClassifier.Kind.COUNTDOWN) {
            st.hasCountdown = true
            return
        }
        if (!res.accepted) return

        val editable = try { node.isEditable } catch (_: Throwable) { false }
        val enabled = try { node.isEnabled } catch (_: Throwable) { true }
        if (editable || !enabled) return
        if (bounds.isEmpty() || bounds.width() < 8 || bounds.height() < 8) return
        if (st.screenArea > 0L && bounds.area() > st.screenArea / 2L) return
        if (GeometryUtils.overlapsAnySignificantly(bounds, st.excludedRects)) return

        val tapRect = if (clickRect != null && !clickRect.isEmpty() &&
            (st.screenArea <= 0L || clickRect.area() <= st.screenArea * 15L / 100L)
        ) {
            clickRect
        } else {
            bounds
        }

        if (st.scanRegion != null && !st.scanRegion.containsPoint(tapRect.centerX(), tapRect.centerY())) {
            return
        }

        val idLower = viewId.lowercase()
        var score = res.confidence
        if (clickRect != null) {
            score = (score + 0.04f).coerceAtMost(1.0f)
        } else {
            // Text-only nodes (e.g. WebView/Unity overlays) get slightly lower confidence
            score *= 0.88f
        }
        if (idLower.contains("skip") || idLower.contains("close") || idLower.contains("dismiss")) {
            score = (score + 0.06f).coerceAtMost(1.0f)
        }

        st.candidates.add(
            AccessibilitySkipCandidate(
                label = label,
                bounds = bounds,
                tapBounds = tapRect,
                confidence = score,
                kind = res.kind,
                isClickable = clickRect != null,
                reason = res.reason
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun safeRecycle(node: AccessibilityNodeInfo) {
        try {
            node.recycle()
        } catch (_: Throwable) {
            // Already recycled or framework managed
        }
    }

    companion object {
        @Volatile
        var instance: AutoClickerAccessibilityService? = null
            private set

        @Volatile
        var lastPkg: String = ""

        @Volatile
        var lastClass: String = ""

        fun isEnabledInSystemSettings(context: Context): Boolean {
            return runCatching {
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                val expected = ComponentName(context, AutoClickerAccessibilityService::class.java)
                enabled.split(':').any { part ->
                    val cn = ComponentName.unflattenFromString(part)
                    cn != null && cn == expected
                }
            }.getOrDefault(false)
        }

        @Volatile
        var intentionalShutdown: Boolean = false

        /**
         * Cleanly turns off Clicxy's own Accessibility Service using Android's official
         * disableSelf() API (no root required). Next launch will ask to re-enable it.
         */
        fun disableAndShutdown() {
            intentionalShutdown = true
            val svc = instance
            instance = null
            RuntimeState.setAccessibilityConnected(false)
            com.adskipper.universal.AdAccessibilityService.detach()
            if (svc != null) {
                svc.mainHandler.post {
                    runCatching { svc.disableSelf() }
                }
            }
        }
    }
}
