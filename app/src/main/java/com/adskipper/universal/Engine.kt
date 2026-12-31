package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.aiautoclicker.core.AutoSkipStatus
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.SkipReference
import com.aiautoclicker.engine.GeometryUtils
import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.engine.TemplateMatcher
import com.aiautoclicker.service.ScreenCaptureService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class EngineState { STOPPED, RUNNING, PAUSED }

/**
 * The unified Ad Skipper detection engine in Clicxy-AI-autoclicker.
 *
 * Uses Clicxy-AI-autoclicker's shared [ScreenCaptureService] (single MediaProjection) and unified
 * [AdAccessibilityService] bridge so Auto Clicker and Ad Skipper can run simultaneously
 * without revoking each other's screen capture.
 *
 * Also supports optional user-cropped reference templates via [TemplateMatcher].
 */
object Engine {
    @Volatile var state = EngineState.STOPPED
        private set
    @Volatile var status = "Stopped"
        private set
    @Volatile var adsDetected = 0
        private set
    @Volatile var taps = 0
        private set
    @Volatile var dismissed = 0
        private set
    @Volatile var scans = 0
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val pendingNotify = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null

    private class Session(val startedAt: Long) {
        var taps = 0
        var lowScans = 0
    }

    private class TapRec(var count: Int, var at: Long, var sig: IntArray?)
    private class Cache(val ocr: OcrDetector.OcrResult, val icons: List<Candidate>, val visual: List<Candidate>)

    private var session: Session? = null
    private var cooldownUntil = 0L
    private var hotUntil = 0L
    private var lastHeavyAt = 0L
    private var lastTapAt = 0L
    private var lastTapSig: IntArray? = null
    private var lastFrameSeq = -1L
    private var lastIdleSig: IntArray? = null
    @Volatile private var windowDirty = false
    private var adConfirmCount = 0
    private var lastAiSig: IntArray? = null
    private var aiNotAdSig: IntArray? = null
    private var lastAiVerdict: com.aiautoclicker.ai.AiAdVerdict? = null
    @Volatile private var aiWaitUntilMs = 0L
    private var lastAiTapAtMs = 0L
    private var lastNonVendingAtMs = 0L
    private var offlineNoCandScans = 0
    private var offlineTapStuck = false
    private var cache: Cache? = null
    private val history = HashMap<String, TapRec>()
    private var lastBlock: String? = null
    private var lastOcrLog = ""
    private var lastVerdictLog = ""
    private var warnedNoFrame = false
    private var warnedBlank = false
    private var lastCoordLog = ""
    private var lastAppLog = ""
    private var lastVendingLog = ""
    private var lastBlankLogAt = 0L

    private val templateCache = LinkedHashMap<String, PixelFrame>()

    /** Called immediately on TYPE_WINDOW_STATE_CHANGED to wake the loop with near-zero latency. */
    fun onWindowChanged(pkg: String, cls: String) {
        if (state != EngineState.RUNNING) return
        windowDirty = true
        lastFrameSeq = -1L
        cache = null
        // Clear pending timer ONLY if the window actually switched away from an active ad session or into a fresh ad activity.
        if (session == null || AdContext.hasFullscreenSdkActivity(cls)) {
            aiWaitUntilMs = 0L
        }
        hotUntil = max(hotUntil, SystemClock.elapsedRealtime() + 3500L)
        if (AdContext.hasFullscreenSdkActivity(cls)) {
            DebugLog.add("Instant wake: fullscreen ad activity ($cls)")
        }
        wakeChannel.trySend(Unit)
    }

    fun invalidateTemplateCache() {
        synchronized(templateCache) {
            templateCache.clear()
        }
    }

    fun addListener(l: () -> Unit) { listeners.addIfAbsent(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun notifyChanged() {
        RuntimeState.setAdDetectedActive(state == EngineState.RUNNING && session != null)
        if (pendingNotify.compareAndSet(false, true)) {
            main.post {
                pendingNotify.set(false)
                for (l in listeners) l()
            }
        }
    }

    fun resetStats() {
        adsDetected = 0
        taps = 0
        dismissed = 0
        scans = 0
        notifyChanged()
    }

    private fun setStatus(
        s: String,
        diagStatus: AutoSkipStatus = if (state == EngineState.RUNNING) AutoSkipStatus.SCANNING else AutoSkipStatus.DISABLED,
        conf: Float = 0f,
        rect: PixelRect? = null,
        source: String = ""
    ) {
        if (s != status) {
            status = s
            RuntimeState.updateDiagnostics {
                it.copy(
                    autoSkipStatus = diagStatus,
                    autoSkipDetail = s,
                    autoSkipConfidence = conf,
                    autoSkipRect = rect,
                    autoSkipSource = source
                )
            }
            notifyChanged()
        }
    }

    private fun resetSessionState() {
        session = null
        cooldownUntil = 0L
        hotUntil = 0L
        lastHeavyAt = 0L
        lastTapAt = 0L
        lastTapSig = null
        lastFrameSeq = -1L
        lastIdleSig = null
        windowDirty = false
        adConfirmCount = 0
        lastAiSig = null
        aiNotAdSig = null
        lastAiVerdict = null
        aiWaitUntilMs = 0L
        lastAiTapAtMs = 0L
        offlineNoCandScans = 0
        offlineTapStuck = false
        cache = null
        history.clear()
        lastBlock = null
        lastOcrLog = ""
        lastVerdictLog = ""
        warnedNoFrame = false
        warnedBlank = false
        lastCoordLog = ""
        lastAppLog = ""
        DismissVerifier.reset()
        Safety.resetLog()
        RuntimeState.setAdDetectedActive(false)
    }

    @Volatile var isAutoGuardMode: Boolean = false
        private set

    fun isAdSessionActive(): Boolean = state == EngineState.RUNNING && session != null
    fun isRunningOrWatching(): Boolean = state != EngineState.STOPPED

    // ---------- controls (used by the floating toolbar Skip button, Ad Guard & AutoSkipActivity) ----------

    /**
     * Starts passive Ad Guard monitoring when Auto Clicker is running in BOTH_AUTO mode.
     * Stays quiet in standby until a real ad is confirmed, then pauses Auto Clicker and skips the ad.
     * Does NOT start in CLICKER_ONLY mode and does NOT overwrite standalone SKIPPER_ONLY mode.
     */
    @Synchronized
    fun startGuardWatch(): Boolean {
        val settings = RuntimeState.settings.value
        if (settings.runMode == com.aiautoclicker.core.AppRunMode.CLICKER_ONLY) {
            return false
        }
        if (state == EngineState.RUNNING) {
            RuntimeState.setAdGuardWatching(isAutoGuardMode)
            return true
        }
        if (state == EngineState.PAUSED) {
            return true
        }
        resetSessionState()
        isAutoGuardMode = true
        RuntimeState.setAdGuardWatching(true)
        state = EngineState.RUNNING
        status = "Standby — watching for ads"
        RuntimeState.updateDiagnostics {
            it.copy(
                autoSkipStatus = AutoSkipStatus.SCANNING,
                autoSkipDetail = status
            )
        }
        DebugLog.add("AD GUARD STANDBY started (auto-switch ON)")
        job = scope.launch { runLoop() }
        notifyChanged()
        return true
    }

    /**
     * Stops Ad Guard ONLY if it was started automatically by Auto Clicker and the user
     * is not in standalone Ad Skipper mode.
     */
    @Synchronized
    fun stopGuardWatch() {
        val settings = RuntimeState.settings.value
        if (settings.runMode == com.aiautoclicker.core.AppRunMode.SKIPPER_ONLY) return
        if (!isAutoGuardMode && settings.autoSkipEnabled && settings.runMode != com.aiautoclicker.core.AppRunMode.CLICKER_ONLY) return
        isAutoGuardMode = false
        RuntimeState.setAdGuardWatching(false)
        stop()
    }

    @Synchronized
    fun start(): Boolean {
        if (RuntimeState.settings.value.runMode == com.aiautoclicker.core.AppRunMode.CLICKER_ONLY) {
            DebugLog.add("Ad Skipper blocked: mode is Auto Clicker Only")
            return false
        }
        isAutoGuardMode = false
        RuntimeState.setAdGuardWatching(false)
        if (state == EngineState.PAUSED) { resume(); return true }
        if (state == EngineState.RUNNING) {
            DebugLog.add("Ad Skipper switched to standalone ON")
            notifyChanged()
            return true
        }
        resetSessionState()
        state = EngineState.RUNNING
        status = "Monitoring - no advertisement"
        RuntimeState.updateDiagnostics {
            it.copy(
                autoSkipStatus = AutoSkipStatus.SCANNING,
                autoSkipDetail = status
            )
        }
        DebugLog.add("START (test mode: ${Prefs.testMode}, threshold ${Prefs.threshold}%)")
        job = scope.launch { runLoop() }
        notifyChanged()
        return true
    }

    @Synchronized
    fun pause() {
        if (state != EngineState.RUNNING) return
        state = EngineState.PAUSED
        adConfirmCount = 0
        RuntimeState.setAdDetectedActive(false)
        status = "Paused"
        RuntimeState.updateDiagnostics {
            it.copy(
                autoSkipStatus = AutoSkipStatus.DISABLED,
                autoSkipDetail = "Paused"
            )
        }
        DebugLog.add("PAUSE")
        notifyChanged()
    }

    @Synchronized
    fun resume() {
        if (state != EngineState.PAUSED) return
        state = EngineState.RUNNING
        status = if (isAutoGuardMode) "Standby — watching for ads" else "Monitoring - no advertisement"
        RuntimeState.updateDiagnostics {
            it.copy(
                autoSkipStatus = AutoSkipStatus.SCANNING,
                autoSkipDetail = status
            )
        }
        DebugLog.add("RESUME")
        notifyChanged()
    }

    @Synchronized
    fun stop() {
        if (state == EngineState.STOPPED) return
        state = EngineState.STOPPED
        isAutoGuardMode = false
        adConfirmCount = 0
        RuntimeState.setAdGuardWatching(false)
        job?.cancel()
        job = null
        session = null
        val shouldResumeClick = RuntimeState.pausedForAd.value &&
            RuntimeState.settings.value.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO
        RuntimeState.setAdDetectedActive(false)
        status = "Stopped"
        RuntimeState.updateDiagnostics {
            it.copy(
                autoSkipStatus = AutoSkipStatus.DISABLED,
                autoSkipDetail = "Disabled",
                autoSkipConfidence = 0f,
                autoSkipRect = null,
                autoSkipSource = ""
            )
        }
        DebugLog.add("STOP")
        notifyChanged()
        if (shouldResumeClick) {
            scope.launch {
                runCatching { com.aiautoclicker.AiAutoClickerApp.instance.automationEngine.resumeAfterAd() }
            }
        }
    }

    // ---------- loop ----------

    private suspend fun runLoop() {
        while (currentCoroutineContext().isActive) {
            if (state == EngineState.STOPPED) return
            if (state == EngineState.PAUSED) { delay(300); continue }
            val wait = try {
                tick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.add("Error: ${e.javaClass.simpleName} ${e.message}")
                1500L
            }
            withTimeoutOrNull(max(120L, wait)) { wakeChannel.receive() }
        }
    }

    private fun sticky(now: Long): Boolean = session != null && now - lastTapAt < 5000L

    private fun toolbarMenuRect(): Rect? {
        val r = RuntimeState.toolbarOverlayRect ?: return null
        return Rect(r.left - 10, r.top - 10, r.right + 10, r.bottom + 10)
    }

    private suspend fun tick(): Long {
        val now = SystemClock.elapsedRealtime()
        val settings = RuntimeState.settings.value
        if (settings.runMode == com.aiautoclicker.core.AppRunMode.CLICKER_ONLY) {
            scope.launch { stop() }
            return 500L
        }
        val svc = AdAccessibilityService.instance
        if (svc == null) {
            setStatus("Accessibility service is not connected", AutoSkipStatus.WAITING_FOR_PERMISSION)
            return 1500L
        }
        scans++
        val capSvc = ScreenCaptureService.instance
        var sw = capSvc?.realWidth?.takeIf { it > 0 } ?: App.instance.resources.displayMetrics.widthPixels
        var sh = capSvc?.realHeight?.takeIf { it > 0 } ?: App.instance.resources.displayMetrics.heightPixels
        val menu = toolbarMenuRect()

        // ---- Layer 1 (cheap, every tick) ----
        val snap = AccessibilityDetector.scan(svc, menu, sw, sh)
        val winClass = if (AdAccessibilityService.lastPkg == snap.pkg) AdAccessibilityService.lastClass else ""

        // ---- Safety: never act on payment / password / protected apps ----
        // Exclude ALL Clicxy overlays (toolbar + Ad Monitor + tap markers) from taps!
        if (snap.pkg.isNotEmpty() && !snap.pkg.lowercase().contains("vending") &&
            !snap.pkg.startsWith("com.clicxy") && snap.pkg != "com.aiautoclicker"
        ) {
            lastNonVendingAtMs = now
        }
        val recentNonVending = session != null || (lastNonVendingAtMs > 0L && now - lastNonVendingAtMs <= 15_000L)
        val playOverlay = AdContext.isLikelyPlayOverlay(
            pkg = snap.pkg,
            texts = snap.texts,
            distinctPkgsCount = snap.pkgs.distinct().size,
            windowClass = winClass,
            recentNonVendingApp = recentNonVending
        )
        if (snap.pkg.contains("vending")) {
            val m = if (playOverlay) "Play Store window is an overlay on another app (packages: ${snap.pkgs.distinct().joinToString()}, class: $winClass) - scanning it"
                    else "Play Store window is the full Play Store app (packages: ${snap.pkgs.distinct().joinToString()}, class: $winClass) - ignoring it"
            if (m != lastVendingLog) { DebugLog.add(m); lastVendingLog = m }
        }
        val block = AdContext.blockReason(snap.pkg, Labels.normalize(snap.texts.joinToString(" ")), playOverlay)
        if (block != null) {
            if (block != lastBlock) { DebugLog.add("Not scanning: $block"); lastBlock = block }
            setStatus("Ignoring protected screen", AutoSkipStatus.REJECTED)
            return 1200L
        }
        lastBlock = null

        val aiKeyStore = com.aiautoclicker.AiAutoClickerApp.instance.aiKeyStore
        val aiLimiter = com.aiautoclicker.AiAutoClickerApp.instance.aiRateLimiter
        val liveWatchReady = settings.aiEnabled && settings.aiLiveWatchAds && aiKeyStore.hasApiKey() &&
            capSvc != null && RuntimeState.screenCaptureActive.value
        if (liveWatchReady) {
            val liveWait = runGeminiLiveTick(
                svc = svc,
                capSvc = capSvc!!,
                snap = snap,
                winClass = winClass,
                playOverlay = playOverlay,
                settings = settings,
                aiKeyStore = aiKeyStore,
                aiLimiter = aiLimiter,
                now = now,
                initialW = sw,
                initialH = sh
            )
            if (liveWait != null) return liveWait
        }

        val accAd = AdContext.score(snap.texts, snap.ids, snap.sdkHint, winClass, snap.countdown, sticky(now))

        // Respect user's accessibility toggle for candidates (still keeps safety/ad context!)
        var cands: List<Candidate> = if (settings.autoSkipUseAccessibility) snap.candidates else emptyList()
        var adResult = accAd
        var sig: IntArray? = null
        var scannedHeavy = false
        val zones = ArrayList<Rect>(snap.forbidden)
        for (ov in RuntimeState.overlayExclusionRects.value) {
            zones.add(Rect(ov.left - 8, ov.top - 8, ov.right + 8, ov.bottom + 8))
        }

        val isFsSdk = AdContext.hasFullscreenSdkActivity(winClass)
        val fastA11ySafe = if (isFsSdk && !accAd.countdown && cands.isNotEmpty()) {
            val safeA11y = Safety.filter(cands, zones, sw, sh)
            Decision.evaluate(safeA11y, accAd.score, Prefs.threshold, countdownActive = false).chosen != null
        } else {
            false
        }
        val triggeredByWindow = windowDirty
        windowDirty = false

        val needHeavy = !fastA11ySafe && (settings.autoSkipUseOcr || settings.autoSkipUseTemplateMatching) &&
            (triggeredByWindow || session != null || playOverlay || accAd.score >= 0.25f || now < hotUntil || now - lastHeavyAt >= Prefs.idleMs)

        var aiVetoed = false
        var aiConfirmedAd = false
        var aiCountdown = false
        var aiFallbackLocal = true
        var aiWaitingCooldown = false
        val aiReady = settings.aiEnabled && settings.aiVerifyAds && aiKeyStore.hasApiKey()

        if (needHeavy) {
            if (capSvc == null || !RuntimeState.screenCaptureActive.value) {
                if (!warnedNoFrame) {
                    DebugLog.add("Screen capture not active yet — using Accessibility only until granted")
                    warnedNoFrame = true
                }
            } else {
                val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false)
                if (cap == null) {
                    if (!warnedNoFrame) { DebugLog.add("No screen frame available yet"); warnedNoFrame = true }
                } else {
                    try {
                        warnedNoFrame = false
                        lastHeavyAt = now
                        val s = signature(cap.bitmap)
                        sig = s
                        if (isBlank(s)) {
                            if (!warnedBlank || now - lastBlankLogAt > 8000L) {
                                DebugLog.add("Blank/black frame: protected content or capture limited. OCR and icon scan skipped - only the accessibility tree can be used for this screen")
                                warnedBlank = true
                                lastBlankLogAt = now
                            }
                        } else {
                            warnedBlank = false
                            reportTransition(s)
                            val idleDiff = lastIdleSig?.let { sigDiff(s, it) } ?: 99f
                            lastIdleSig = s
                            sw = cap.realWidth
                            sh = cap.realHeight
                            val bw = cap.bitmap.width
                            val bh = cap.bitmap.height
                            val coordMsg = "Coordinates: real screen ${sw}x$sh, capture bitmap ${bw}x$bh, scale x=${"%.3f".format(sw.toFloat() / bw)} y=${"%.3f".format(sh.toFloat() / bh)}, density ${"%.2f".format(App.instance.resources.displayMetrics.density)}. All candidate/tap coordinates below are REAL screen pixels"
                            if (coordMsg != lastCoordLog) { DebugLog.add(coordMsg); lastCoordLog = coordMsg }
                            if (!Coords.aspectMatches(bw, bh, sw, sh)) {
                                DebugLog.add("Coordinate mismatch: capture ${bw}x$bh does not match screen ${sw}x$sh. Skipping this frame instead of guessing")
                                return Prefs.activeMs
                            }
                            scannedHeavy = true
                            val isFresh = triggeredByWindow || idleDiff >= 4.0f || cap.frameSequence != lastFrameSeq || cache == null || (session != null && (session?.taps ?: 0) > 0 && lastTapSig == null)
                            lastFrameSeq = cap.frameSequence
                            val old = cache
                            val ocr = if (settings.autoSkipUseOcr) {
                                if (!isFresh && old != null) old.ocr
                                else OcrDetector.analyze(Frame(cap.bitmap, 1f / cap.scaleX, isFresh), menu, sw, sh)
                            } else {
                                OcrDetector.OcrResult(emptyList(), emptyList(), false, emptyList())
                            }
                            adResult = AdContext.score(
                                snap.texts + ocr.texts, snap.ids, snap.sdkHint, winClass,
                                snap.countdown || ocr.countdown, sticky(now)
                            )
                            // ---- Layer 3c: app-install advertisement recognition ----
                            val app = AppInstallDetector.analyze(snap.texts + ocr.texts, ocr.lines, sw, sh)
                            if (app.isAd) {
                                adResult = AdContext.Result(
                                    minOf(1f, adResult.score + app.boost),
                                    adResult.reasons + "app-install ad (${app.indicators.joinToString("+")})",
                                    adResult.countdown
                                )
                                val m = AppInstallDetector.describe(app)
                                if (m != lastAppLog) { DebugLog.add(m); lastAppLog = m }
                            } else lastAppLog = ""

                            // Only run heavy pixel detectors when we actually have ad context, an active session, or a Play overlay!
                            val runPixelDetectors = settings.autoSkipUseTemplateMatching &&
                                (session != null || playOverlay || isFsSdk || adResult.score >= 0.55f || app.isAd)
                            val c: Cache = if (!isFresh && old != null && (!runPixelDetectors || old.visual.isNotEmpty() || old.icons.isNotEmpty())) {
                                old
                            } else {
                                val frame = Frame(cap.bitmap, 1f / cap.scaleX, isFresh)
                                val icons = if (runPixelDetectors) {
                                    IconDetector.analyze(frame, menu, sw, sh)
                                } else {
                                    emptyList()
                                }
                                val visualList = ArrayList<Candidate>()
                                if (runPixelDetectors) {
                                    visualList.addAll(XIconDetector.analyze(frame, menu, sw, sh))
                                    visualList.addAll(SkipIconDetector.analyze(frame, menu, sw, sh))
                                    visualList.addAll(matchCustomTemplates(cap.bitmap, cap.scaleX, cap.scaleY, sw, sh, menu))
                                } else if (settings.autoSkipUseTemplateMatching && RuntimeState.skipReferences.value.any { it.enabled }) {
                                    visualList.addAll(matchCustomTemplates(cap.bitmap, cap.scaleX, cap.scaleY, sw, sh, menu))
                                }
                                val fresh = Cache(ocr, icons, visualList)
                                cache = fresh
                                fresh
                            }
                            for (l in c.ocr.lines) if (Safety.isForbiddenLabel(l.text)) zones.add(l.rect)
                            val textRects = ArrayList<Rect>()
                            for (ln in c.ocr.lines) {
                                if (Labels.classify(ln.text) != null) continue
                                if (ln.words.isEmpty()) textRects.add(ln.rect)
                                else for (w in ln.words) if (w.text.trim().length >= 2) textRects.add(w.rect)
                            }
                            // Route ALL visual candidates (including legacy IconDetector shapes!) through DismissVerifier
                            val builtInVisual = c.visual.filter { it.note != "custom template" } + c.icons
                            val customVisual = c.visual.filter { it.note == "custom template" }
                            val verified = DismissVerifier.verify(
                                builtInVisual,
                                isFresh,
                                adResult.score,
                                app,
                                zones,
                                textRects,
                                sw,
                                sh,
                                countdownActive = adResult.countdown,
                                strongFsActivity = isFsSdk
                            )
                            cands = cands + c.ocr.cands + verified + customVisual

                            // ---- Layer 3d: Offline-First check → call Gemini ONLY when uncertain! ----
                            val localSafeCands = Safety.filter(cands, zones, sw, sh)
                            val localPreVerdict = Decision.evaluate(
                                localSafeCands,
                                adResult.score,
                                Prefs.threshold,
                                countdownActive = adResult.countdown
                            )
                            val offlineCanSkipCleanly = adResult.score >= 0.65f &&
                                !adResult.countdown &&
                                localPreVerdict.chosen != null &&
                                localPreVerdict.chosen.confidence >= 0.72f &&
                                !offlineTapStuck

                            if (offlineCanSkipCleanly) {
                                offlineNoCandScans = 0
                                aiFallbackLocal = true
                                if (aiReady) {
                                    RuntimeState.setAiStatusSummary("Offline skip (0 AI calls)")
                                }
                            } else if (aiReady) {
                                val sameVetoed = aiNotAdSig?.let { sigDiff(s, it) < 6.0f } == true
                                val sameAsLastAi = lastAiSig?.let { sigDiff(s, it) < 5.0f } == true
                                val prevWait = lastAiVerdict?.action == "wait"

                                if (localPreVerdict.chosen == null && !adResult.countdown && (session != null || adResult.score >= 0.60f || playOverlay)) {
                                    offlineNoCandScans++
                                } else {
                                    offlineNoCandScans = 0
                                }

                                val aiReason: String? = when {
                                    session == null && sameVetoed -> null
                                    sameAsLastAi && !prevWait && !offlineTapStuck -> null
                                    offlineTapStuck -> "offline tap didn't close ad"
                                    playOverlay && localPreVerdict.chosen == null -> "Play Store overlay close X"
                                    session != null && localPreVerdict.chosen == null && !adResult.countdown && offlineNoCandScans >= 2 -> "ad has no offline skip button"
                                    session == null && adResult.score in 0.35f..0.79f && !adResult.countdown -> "uncertain ad (${"%.2f".format(adResult.score)})"
                                    session == null && adResult.score >= 0.80f && localPreVerdict.chosen == null && !adResult.countdown && offlineNoCandScans >= 2 -> "no skip button found offline"
                                    else -> null
                                }

                                if (sameVetoed && session == null) {
                                    aiVetoed = true
                                    aiFallbackLocal = false
                                } else if (aiReason != null) {
                                    val wallNow = System.currentTimeMillis()
                                    val gate = aiLimiter.canCall(
                                        wallNow,
                                        settings.aiMinCooldownSec,
                                        aiKeyStore.getCallsToday(),
                                        settings.aiDailyCallLimit
                                    )
                                    if (gate != null) {
                                        if (gate == "Cooldown") {
                                            aiWaitingCooldown = true
                                            aiFallbackLocal = false
                                        } else {
                                            RuntimeState.setAiStatusSummary("AI paused: $gate")
                                            aiFallbackLocal = true
                                        }
                                    } else {
                                        aiFallbackLocal = false
                                        offlineTapStuck = false
                                        offlineNoCandScans = 0
                                        RuntimeState.setAiStatusSummary("AI checking: $aiReason")
                                        DebugLog.add("Calling Gemini AI ($aiReason)")
                                        val res = com.aiautoclicker.ai.GeminiVisionClient.analyzeAdScreen(
                                            bitmap = cap.bitmap,
                                            apiKey = aiKeyStore.getApiKey(),
                                            modelId = settings.aiModelId
                                        )
                                        when (res) {
                                            is com.aiautoclicker.ai.AiCallResult.Success -> {
                                                val v = res.value
                                                aiKeyStore.recordCall()
                                                aiLimiter.markCalled(wallNow)
                                                lastAiSig = s
                                                lastAiVerdict = v
                                                if (!v.isFullscreenAd && v.confidence >= 0.55f) {
                                                    aiNotAdSig = s
                                                    aiVetoed = true
                                                    RuntimeState.setAiStatusSummary("AI: Not an ad (${v.reason})")
                                                    DebugLog.add("AI VETO (not ad, conf=${"%.2f".format(v.confidence)}): ${v.reason}")
                                                } else if (v.isFullscreenAd) {
                                                    aiNotAdSig = null
                                                    aiConfirmedAd = true
                                                    aiCountdown = v.countdownActive
                                                    adResult = AdContext.Result(
                                                        maxOf(adResult.score, v.confidence.coerceAtLeast(0.80f)),
                                                        adResult.reasons + "AI:${v.adType}",
                                                        adResult.countdown || v.countdownActive
                                                    )
                                                    val pt = v.toPixelPoint(sw, sh)
                                                    if (v.action == "tap" && !v.countdownActive && pt != null) {
                                                        val half = (24 * App.instance.resources.displayMetrics.density).toInt().coerceAtLeast(18)
                                                        val rect = Rect(
                                                            (pt.first - half).coerceAtLeast(0),
                                                            (pt.second - half).coerceAtLeast(0),
                                                            (pt.first + half).coerceAtMost(sw - 1),
                                                            (pt.second + half).coerceAtMost(sh - 1)
                                                        )
                                                        cands = cands + Candidate(
                                                            Source.VISUAL,
                                                            v.label.ifBlank { "AI Skip" },
                                                            rect,
                                                            v.confidence.coerceAtLeast(0.90f),
                                                            note = "gemini ai"
                                                        )
                                                        RuntimeState.setAiStatusSummary("AI: ${v.adType} → Tap ${v.label}")
                                                        DebugLog.add("AI AD + TAP '${v.label}' @(${pt.first},${pt.second}) conf=${"%.2f".format(v.confidence)} — ${v.reason}")
                                                    } else {
                                                        RuntimeState.setAiStatusSummary(
                                                            if (v.countdownActive) "AI: Ad countdown — waiting"
                                                            else "AI: Ad (${v.adType}) — ${v.reason}"
                                                        )
                                                        DebugLog.add("AI AD (${v.adType}, wait=${v.countdownActive}): ${v.reason}")
                                                    }
                                                } else {
                                                    aiFallbackLocal = true
                                                }
                                            }
                                            is com.aiautoclicker.ai.AiCallResult.RateLimited -> {
                                                aiLimiter.markRateLimited(wallNow, res.retryAfterMs)
                                                RuntimeState.setAiStatusSummary("AI 429 — local fallback (60s)")
                                                DebugLog.add("AI rate limited: ${res.message}")
                                                aiFallbackLocal = true
                                            }
                                            is com.aiautoclicker.ai.AiCallResult.Error -> {
                                                RuntimeState.setAiStatusSummary("AI err: ${res.message.take(36)}")
                                                DebugLog.add("AI error (local fallback): ${res.message}")
                                                aiFallbackLocal = true
                                            }
                                        }
                                    }
                                }
                            }
                            logOcr(c)
                        }
                    } finally {
                        cap.bitmap.recycle()
                    }
                }
            }
        }

        // Apply optional user-selected Auto Skip scan region
        val regionNorm = settings.autoSkipRegion
        if (regionNorm != null) {
            val pr = GeometryUtils.toPixelRect(regionNorm, sw, sh)
            val rr = Rect(pr.left, pr.top, pr.right, pr.bottom)
            cands = cands.filter { it.pending || rr.contains(it.tapRect.centerX(), it.tapRect.centerY()) }
        }

        // ---- Safety gate ----
        cands = Safety.filter(cands, zones, sw, sh)

        // ---- Session state machine ----
        val ad = adResult.score
        val hasStrongFsSignal = playOverlay || isFsSdk || adResult.reasons.any {
            it.contains("fullscreen") || it.contains("skip/close") || it.contains("countdown") ||
                it.contains("reward granted") || it.startsWith("AI:")
        }
        val existing = session
        val s: Session
        if (existing == null) {
            if (aiVetoed) {
                adConfirmCount = 0
                RuntimeState.setAdDetectedActive(false)
                setStatus(
                    if (isAutoGuardMode) "Standby — AI verified normal app" else "Monitoring — AI verified normal app"
                )
                notifyChanged()
                return 450L
            }
            if (aiWaitingCooldown && !aiConfirmedAd) {
                adConfirmCount = 0
                RuntimeState.setAdDetectedActive(false)
                setStatus("Verifying screen with AI...")
                notifyChanged()
                return 450L
            }
            val startSession = when {
                aiConfirmedAd && now >= cooldownUntil -> true
                isFsSdk && ad >= 0.70f && now >= cooldownUntil -> true
                (!aiReady || aiFallbackLocal) && ad >= 0.62f && hasStrongFsSignal && now >= cooldownUntil -> {
                    adConfirmCount++
                    if (adConfirmCount < 2) {
                        hotUntil = max(hotUntil, now + 2200L)
                        RuntimeState.setAdDetectedActive(false)
                        setStatus("Confirming ad (${adConfirmCount}/2)...")
                        notifyChanged()
                        return Prefs.activeMs
                    }
                    true
                }
                else -> false
            }
            if (startSession) {
                adConfirmCount = 0
                s = Session(now)
                session = s
                adsDetected++
                hotUntil = now + 4500L
                RuntimeState.setAdDetectedActive(true)
                if (settings.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO && settings.autoSwitchOnAd) {
                    scope.launch {
                        runCatching { com.aiautoclicker.AiAutoClickerApp.instance.automationEngine.pauseForAd() }
                    }
                    DebugLog.add("AD CONFIRMED (${if (aiConfirmedAd) "Gemini AI" else if (isFsSdk) "SDK instant" else "offline=${"%.2f".format(ad)}"}) — pausing Auto Clicker")
                } else {
                    DebugLog.add("AD CONFIRMED (${if (aiConfirmedAd) "Gemini AI" else if (isFsSdk) "SDK instant" else "offline=${"%.2f".format(ad)}"})")
                }
                notifyChanged()
            } else {
                adConfirmCount = 0
                RuntimeState.setAdDetectedActive(false)
                if (ad >= 0.35f) hotUntil = max(hotUntil, now + 2000L)
                setStatus(
                    when {
                        ad >= 0.35f && hasStrongFsSignal -> "Possible ad - watching"
                        isAutoGuardMode -> "Standby — watching for ads"
                        else -> "Monitoring - no advertisement"
                    }
                )
                notifyChanged()
                return if (hotUntil > now) Prefs.activeMs else 380L
            }
        } else {
            adConfirmCount = 0
            s = existing
            if (aiVetoed) {
                finishSession(s)
                return 1000L
            }
            RuntimeState.setAdDetectedActive(true)
            if (scannedHeavy || capSvc == null || !RuntimeState.screenCaptureActive.value) {
                if (ad < 0.2f && !adResult.countdown && !sticky(now)) s.lowScans++ else s.lowScans = 0
                // Wait 5 consecutive non-ad scans so multi-step ads (Ad 1 -> Ad 2 -> X) never exit early!
                if (s.lowScans >= 5) {
                    finishSession(s)
                    return 1000L
                }
                if (now - s.startedAt > Prefs.timeoutSec * 1000L) {
                    abortSession("timeout after ${Prefs.timeoutSec}s", now)
                    return 1000L
                }
            }
        }
        if (s.taps >= Prefs.maxTaps) {
            abortSession("max taps (${Prefs.maxTaps}) reached", now)
            return 1000L
        }

        // ---- Layer 4: decide ----
        val verdict = Decision.evaluate(cands, ad, Prefs.threshold, countdownActive = adResult.countdown || aiCountdown)
        logVerdict(verdict, ad)
        val chosen = verdict.chosen
        if (chosen == null) {
            val waiting = adResult.countdown || aiCountdown || cands.any { it.pending }
            setStatus(
                if (waiting) "Ad detected - waiting for Skip button" else "Ad detected - looking for a safe dismiss control",
                AutoSkipStatus.CANDIDATE_FOUND
            )
            notifyChanged()
            return Prefs.activeMs
        }
        notifyChanged()
        return attemptTap(svc, chosen, sig, now, s, capSvc)
    }

    /**
     * Gemini Live-Style AI Ad Watcher:
     * - Gemini is the single source of truth for full-screen ad detection, timer reading, and Skip/Close/X taps.
     * - Disables offline pixel X-icon guessing so game/video graphics cannot trigger random misclicks.
     * - Reads exact `wait_seconds` countdowns and sleeps cleanly with a live AD MONITOR countdown (0 wasted API calls).
     * - Returns `null` ONLY to fall back to the fixed offline engine when rate-limited (429) or daily limit is hit.
     */
    private suspend fun runGeminiLiveTick(
        svc: AdAccessibilityService,
        capSvc: ScreenCaptureService,
        snap: ScreenSnapshot,
        winClass: String,
        playOverlay: Boolean,
        settings: com.aiautoclicker.core.AppSettings,
        aiKeyStore: com.aiautoclicker.ai.AiKeyStore,
        aiLimiter: com.aiautoclicker.ai.AiRateLimiter,
        now: Long,
        initialW: Int,
        initialH: Int
    ): Long? {
        // 1. Honor active Gemini-detected ad countdown timer — zero taps & zero API calls while waiting!
        val waitUntil = aiWaitUntilMs
        if (waitUntil > 0L && now < waitUntil) {
            val remSec = ((waitUntil - now + 999L) / 1000L).coerceAtLeast(1L)
            val adType = lastAiVerdict?.adType?.takeIf { it.isNotBlank() && it != "none" } ?: "ad"
            RuntimeState.setAdDetectedActive(session != null)
            setStatus("AI: $adType timer — waiting ${remSec}s", AutoSkipStatus.CANDIDATE_FOUND, source = "AI")
            RuntimeState.setAiStatusSummary("AI timer: ${remSec}s left")
            return 500L
        }
        val waitJustExpired = waitUntil > 0L && now >= waitUntil
        if (waitJustExpired) {
            aiWaitUntilMs = 0L
        }

        // 2. Capture one lightweight frame for screen-change comparison
        val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false) ?: return 400L
        val triggeredByWindow = windowDirty
        windowDirty = false

        val sw = cap.realWidth.takeIf { it > 0 } ?: initialW
        val sh = cap.realHeight.takeIf { it > 0 } ?: initialH
        val bw = cap.bitmap.width
        val bh = cap.bitmap.height
        if (!Coords.aspectMatches(bw, bh, sw, sh)) {
            cap.bitmap.recycle()
            return 350L
        }

        val s: IntArray
        try {
            s = signature(cap.bitmap)
            if (isBlank(s)) {
                cap.bitmap.recycle()
                if (!warnedBlank || now - lastBlankLogAt > 8000L) {
                    DebugLog.add("AI Live Watch: blank/protected frame skipped")
                    warnedBlank = true
                    lastBlankLogAt = now
                }
                return 600L
            }
            warnedBlank = false

            val prevSig = lastAiSig
            val diff = prevSig?.let { sigDiff(s, it) } ?: 99f
            val isFsSdk = AdContext.hasFullscreenSdkActivity(winClass)
            val postTapCheck = session != null && lastAiTapAtMs > 0L && now - lastAiTapAtMs >= 800L

            val shouldCall = triggeredByWindow || waitJustExpired || postTapCheck ||
                isFsSdk && session == null ||
                prevSig == null ||
                diff >= 6.5f ||
                (session != null && diff >= 4.0f)

            if (!shouldCall) {
                cap.bitmap.recycle()
                if (session == null) {
                    setStatus(
                        if (isAutoGuardMode) "AI Live: Standby — watching" else "AI Live: Watching screen",
                        AutoSkipStatus.SCANNING,
                        source = "AI"
                    )
                }
                return 400L
            }

            // 3. Enforce free-tier rate limits safely (prevents 429 deadlocks)
            val wallNow = System.currentTimeMillis()
            val gate = aiLimiter.canCall(
                wallNow,
                settings.aiMinCooldownSec,
                aiKeyStore.getCallsToday(),
                settings.aiDailyCallLimit
            )
            if (gate != null) {
                cap.bitmap.recycle()
                if (gate == "Cooldown") {
                    setStatus("AI Live: Checking shortly...", AutoSkipStatus.SCANNING, source = "AI")
                    return 350L
                }
                RuntimeState.setAiStatusSummary("AI paused: $gate")
                DebugLog.add("AI Live Watch paused ($gate) — using fixed offline fallback")
                return null
            }

            RuntimeState.setAiStatusSummary(
                when {
                    waitJustExpired -> "AI: Timer done — finding Skip/X"
                    playOverlay -> "AI: Checking Play overlay"
                    isFsSdk -> "AI: Ad activity detected"
                    session != null -> "AI: Checking next ad stage"
                    else -> "AI: Analyzing screen..."
                }
            )
            setStatus("AI Live: Analyzing screen...", AutoSkipStatus.SCANNING, source = "AI")

            val res = com.aiautoclicker.ai.GeminiVisionClient.analyzeAdScreen(
                bitmap = cap.bitmap,
                apiKey = aiKeyStore.getApiKey(),
                modelId = settings.aiModelId
            )
            cap.bitmap.recycle()

            when (res) {
                is com.aiautoclicker.ai.AiCallResult.RateLimited -> {
                    aiLimiter.markRateLimited(wallNow, res.retryAfterMs)
                    RuntimeState.setAiStatusSummary("AI 429 — offline fallback (60s)")
                    DebugLog.add("AI Live Watch 429: ${res.message}")
                    return null
                }
                is com.aiautoclicker.ai.AiCallResult.Error -> {
                    RuntimeState.setAiStatusSummary("AI err: ${res.message.take(36)}")
                    DebugLog.add("AI Live Watch error: ${res.message}")
                    lastAiSig = s
                    return 1200L
                }
                is com.aiautoclicker.ai.AiCallResult.Success -> {
                    val v = res.value
                    aiKeyStore.recordCall()
                    aiLimiter.markCalled(wallNow)
                    lastAiSig = s
                    lastAiVerdict = v
                    lastAiTapAtMs = 0L

                    // Case A: Normal app / quiz / embedded banner / standalone Play Store
                    if (!v.isFullscreenAd) {
                        val existing = session
                        if (existing != null) {
                            finishSession(existing)
                        } else {
                            RuntimeState.setAdDetectedActive(false)
                            setStatus("AI Live: Normal app — watching", AutoSkipStatus.SCANNING, source = "AI")
                        }
                        RuntimeState.setAiStatusSummary("AI: Not an ad (${v.reason.take(34)})")
                        DebugLog.add("AI LIVE: Normal screen (${v.reason})")
                        return 450L
                    }

                    // Ensure active ad session & pause Auto Clicker in BOTH_AUTO mode
                    val activeSession = session ?: Session(now).also {
                        session = it
                        adsDetected++
                        hotUntil = now + 5000L
                        RuntimeState.setAdDetectedActive(true)
                        if (settings.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO && settings.autoSwitchOnAd) {
                            scope.launch {
                                runCatching { com.aiautoclicker.AiAutoClickerApp.instance.automationEngine.pauseForAd() }
                            }
                            DebugLog.add("AI LIVE AD CONFIRMED (${v.adType}) — pausing Auto Clicker")
                        } else {
                            DebugLog.add("AI LIVE AD CONFIRMED (${v.adType})")
                        }
                    }

                    if (now - activeSession.startedAt > Prefs.timeoutSec * 1000L) {
                        abortSession("timeout after ${Prefs.timeoutSec}s", now)
                        return 800L
                    }
                    if (activeSession.taps >= Prefs.maxTaps) {
                        abortSession("max taps (${Prefs.maxTaps}) reached", now)
                        return 800L
                    }

                    // Case B: Countdown timer or video still running -> WAIT cleanly (zero taps!)
                    if (v.countdownActive || v.action == "wait") {
                        val waitSec = v.waitSeconds.coerceIn(2, 45)
                        aiWaitUntilMs = SystemClock.elapsedRealtime() + waitSec * 1000L
                        setStatus("AI: ${v.adType} timer — waiting ${waitSec}s", AutoSkipStatus.CANDIDATE_FOUND, source = "AI")
                        RuntimeState.setAiStatusSummary("AI: ${v.adType} — wait ${waitSec}s")
                        DebugLog.add("AI LIVE WAIT ${waitSec}s (${v.adType}): ${v.reason}")
                        notifyChanged()
                        return 500L
                    }

                    // Case C: Real unlocked Skip / Close / X button ready -> strict safety check & tap!
                    val pt = v.toPixelPoint(sw, sh)
                    if (v.action == "tap" && pt != null) {
                        val tx = pt.first
                        val ty = pt.second
                        val half = (22 * App.instance.resources.displayMetrics.density).toInt().coerceAtLeast(18)
                        val rect = Rect(
                            (tx - half).coerceAtLeast(0),
                            (ty - half).coerceAtLeast(0),
                            (tx + half).coerceAtMost(sw - 1),
                            (ty + half).coerceAtMost(sh - 1)
                        )
                        val badCoord = Coords.check(rect, tx, ty, sw, sh)
                        val hitsOwnOverlay = RuntimeState.overlayExclusionRects.value.any { ov ->
                            tx in (ov.left - 8)..(ov.right + 8) && ty in (ov.top - 8)..(ov.bottom + 8)
                        }
                        val hitsHardTrap = snap.forbidden.any { z -> z.contains(tx, ty) }
                        // Note: for Play Store inline overlay `×`, DO NOT reject because of "Google Play" header text!
                        val blockedByTrap = hitsHardTrap && v.adType != "play_overlay"

                        if (badCoord != null || hitsOwnOverlay || blockedByTrap) {
                            val why = when {
                                badCoord != null -> badCoord
                                hitsOwnOverlay -> "over Clicxy overlay"
                                else -> "over forbidden trap button"
                            }
                            DebugLog.add("AI LIVE REFUSED tap '${v.label}' @($tx,$ty): $why")
                            setStatus("AI: Rejected unsafe tap ($why)", AutoSkipStatus.REJECTED, source = "AI")
                            return 800L
                        }

                        if (Prefs.testMode) {
                            DebugLog.add("AI LIVE TEST — would tap '${v.label}' @($tx,$ty) [${v.adType}] — ${v.reason}")
                            setStatus("TEST AI: '${v.label}' @($tx,$ty)", AutoSkipStatus.CANDIDATE_FOUND, v.confidence, PixelRect(rect.left, rect.top, rect.right, rect.bottom), "AI")
                            return 1000L
                        }

                        val ok = svc.tap(tx, ty)
                        val t = SystemClock.elapsedRealtime()
                        if (ok) {
                            taps++
                            activeSession.taps++
                            lastTapAt = t
                            lastAiTapAtMs = t
                            lastAiSig = null // Force fresh Gemini check on next stage (multi-skip!)
                            aiWaitUntilMs = 0L
                            hotUntil = t + 4500L
                            DebugLog.add("AI LIVE TAP #$taps '${v.label}' @($tx,$ty) [${v.adType}] stage=${activeSession.taps} — ${v.reason}")
                            RuntimeState.setAiStatusSummary("AI tapped '${v.label}' (stage ${activeSession.taps})")
                            setStatus("AI tapped '${v.label}' (stage ${activeSession.taps})", AutoSkipStatus.TAPPED, v.confidence, PixelRect(rect.left, rect.top, rect.right, rect.bottom), "AI")
                            notifyChanged()
                            return 850L
                        } else {
                            DebugLog.add("AI LIVE TAP FAILED @($tx,$ty)")
                            setStatus("AI tap failed", AutoSkipStatus.ERROR, source = "AI")
                            return 600L
                        }
                    }

                    // Action == "none" while still marked as ad -> check again gently
                    setStatus("AI: Ad visible — waiting for Skip/X", AutoSkipStatus.CANDIDATE_FOUND, source = "AI")
                    return 1200L
                }
            }
        } catch (t: Throwable) {
            runCatching { cap.bitmap.recycle() }
            DebugLog.add("AI Live Watch error: ${t.javaClass.simpleName} ${t.message}")
            return 1000L
        }
    }

    private fun matchCustomTemplates(
        bmp: Bitmap,
        scaleX: Float,
        scaleY: Float,
        sw: Int,
        sh: Int,
        menu: Rect?
    ): List<Candidate> {
        val refs = RuntimeState.skipReferences.value.filter { it.enabled }
        if (refs.isEmpty()) return emptyList()

        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val screenFrame = PixelFrame(w, h, px)
        val out = ArrayList<Candidate>()

        for (ref in refs) {
            val tplFrame = loadTemplateFrame(ref) ?: continue
            val res = TemplateMatcher.match(
                screen = screenFrame,
                template = tplFrame,
                threshold = ref.confidenceThreshold.coerceIn(0.60f, 0.99f)
            )
            if (res.matched && res.bounds != null) {
                val b = res.bounds
                val realRect = Rect(
                    (b.left * scaleX).toInt().coerceIn(0, sw),
                    (b.top * scaleY).toInt().coerceIn(0, sh),
                    (b.right * scaleX).toInt().coerceIn(0, sw),
                    (b.bottom * scaleY).toInt().coerceIn(0, sh)
                )
                if (menu != null && Rect.intersects(menu, realRect)) continue
                out.add(Candidate(Source.VISUAL, ref.name, realRect, res.confidence, note = "custom template"))
            }
        }
        return out
    }

    private fun loadTemplateFrame(ref: SkipReference): PixelFrame? {
        synchronized(templateCache) {
            templateCache[ref.id]?.let { return it }
        }
        val bmp = runCatching { BitmapFactory.decodeFile(ref.imagePath) }.getOrNull() ?: return null
        return try {
            val w = bmp.width
            val h = bmp.height
            if (w < 6 || h < 6) return null
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val pf = PixelFrame(w, h, px)
            synchronized(templateCache) { templateCache[ref.id] = pf }
            pf
        } finally {
            bmp.recycle()
        }
    }

    private suspend fun attemptTap(
        svc: AdAccessibilityService,
        f: Decision.Fused,
        sig: IntArray?,
        now: Long,
        s: Session,
        capNow: ScreenCaptureService?
    ): Long {
        val key = "${f.tapX / 48}_${f.tapY / 48}_${Labels.normalize(f.label).take(10)}"
        val rec = history[key]
        if (rec != null) {
            val recSig = rec.sig
            val elapsed = now - rec.at
            val structuralChange = sig != null && recSig != null &&
                (sigDiff(sig, recSig) >= 9.5f || cornerSigDiff(sig, recSig) >= 11.0f)
            if (elapsed >= 1_400L && structuralChange) {
                // Multi-skip stage genuinely advanced! Allow tapping the next Skip/Close button even in the same corner.
                history.remove(key)
                offlineTapStuck = false
                offlineNoCandScans = 0
            } else {
                if (elapsed < 1_400L) {
                    setStatus("Waiting for next ad stage", AutoSkipStatus.SCANNING)
                    return Prefs.activeMs
                }
                if (rec.count >= 2) {
                    val m = "Not tapping '${f.label}' again: already tapped ${rec.count}x and control unchanged"
                    if (m != lastVerdictLog) { DebugLog.add(m); lastVerdictLog = m }
                    if (f.parts.none { it.note == "gemini ai" }) {
                        offlineTapStuck = true
                    }
                    setStatus("Ad detected - dismiss control not responding", AutoSkipStatus.REJECTED)
                    return Prefs.activeMs
                }
            }
        }

        val realW = capNow?.realWidth ?: App.instance.resources.displayMetrics.widthPixels
        val realH = capNow?.realHeight ?: App.instance.resources.displayMetrics.heightPixels
        val capW = capNow?.captureWidth ?: 0
        val capH = capNow?.captureHeight ?: 0

        val badCoord = Coords.check(f.rect, f.tapX, f.tapY, realW, realH)
        if (badCoord != null) {
            val m = "REFUSED to tap '${f.label}': $badCoord"
            if (m != lastVerdictLog) { DebugLog.add(m); lastVerdictLog = m }
            setStatus("Ad detected - rejected an out-of-bounds control", AutoSkipStatus.REJECTED)
            return Prefs.activeMs
        }
        val where = "(${f.tapX},${f.tapY}) [${Coords.describe(f.tapX, f.tapY, realW, realH, capW, capH)}]"
        val why = f.parts.joinToString("+") { "${it.source.name.take(3)}:${"%.2f".format(it.score)}" }
        val conf = "%.2f".format(f.confidence)
        val pxRect = PixelRect(f.rect.left, f.rect.top, f.rect.right, f.rect.bottom)

        if (Prefs.testMode) {
            history[key] = TapRec(rec?.count ?: 0, now, sig)
            DebugLog.add("TEST MODE - would tap '${f.label}' at $where conf=$conf [$why] stage=${s.taps + 1}")
            setStatus("TEST: would tap '${f.label}'", AutoSkipStatus.CANDIDATE_FOUND, f.confidence, pxRect, why)
            return Prefs.activeMs
        }

        val ok = svc.tap(f.tapX, f.tapY)
        val t = SystemClock.elapsedRealtime()
        history[key] = TapRec((history[key]?.count ?: 0) + 1, t, sig)
        if (ok) {
            taps++
            s.taps++
            lastTapAt = t
            lastTapSig = sig
            hotUntil = t + 5000L
            // Always force fresh OCR & visual detection after a tap so multi-skip stages are caught immediately!
            cache = null
            DismissVerifier.reset()
            DebugLog.add("TAP #$taps '${f.label}' at $where conf=$conf [$why] (stage ${s.taps})")
            setStatus("Tapped '${f.label}' (stage ${s.taps}) - checking next", AutoSkipStatus.TAPPED, f.confidence, pxRect, why)
            notifyChanged()
        } else {
            DebugLog.add("TAP FAILED at $where (gesture cancelled or not accepted)")
            setStatus("Tap failed", AutoSkipStatus.ERROR)
        }
        return 650L
    }

    private fun finishSession(s: Session) {
        val bothAuto = RuntimeState.settings.value.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO
        if (s.taps > 0) {
            dismissed++
            DebugLog.add(
                if (bothAuto) "Ad dismissed after ${s.taps} tap(s): stopping skipper & resuming Auto Clicker"
                else "Ad dismissed after ${s.taps} tap(s): returning to monitoring"
            )
            setStatus(
                if (bothAuto) "Standby — ad closed, Auto Clicker resumed" else "Ad dismissed - monitoring",
                AutoSkipStatus.SCANNING
            )
        } else {
            DebugLog.add("Ad is no longer visible (no tap was needed)")
            setStatus(
                if (bothAuto || isAutoGuardMode) "Standby — watching for ads" else "Monitoring - no advertisement",
                AutoSkipStatus.SCANNING
            )
        }
        session = null
        adConfirmCount = 0
        lastAiSig = null
        lastAiVerdict = null
        aiWaitUntilMs = 0L
        lastAiTapAtMs = 0L
        RuntimeState.setAdDetectedActive(false)
        history.clear()
        hotUntil = 0L
        notifyChanged()
        if (bothAuto) {
            scope.launch {
                runCatching { com.aiautoclicker.AiAutoClickerApp.instance.automationEngine.resumeAfterAd() }
            }
        }
    }

    private fun abortSession(reason: String, now: Long) {
        val bothAuto = RuntimeState.settings.value.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO
        DebugLog.add("Ad session ended: $reason. Pausing ad detection for 10s" + if (bothAuto) " & resuming Auto Clicker" else "")
        session = null
        adConfirmCount = 0
        lastAiSig = null
        lastAiVerdict = null
        aiWaitUntilMs = 0L
        lastAiTapAtMs = 0L
        RuntimeState.setAdDetectedActive(false)
        history.clear()
        cooldownUntil = now + 10_000L
        setStatus("Ad could not be dismissed - watching", AutoSkipStatus.SCANNING)
        notifyChanged()
        if (bothAuto) {
            scope.launch {
                runCatching { com.aiautoclicker.AiAutoClickerApp.instance.automationEngine.resumeAfterAd() }
            }
        }
    }

    // ---------- logging helpers ----------

    private fun logOcr(c: Cache) {
        val ocr = c.ocr.cands.joinToString { "'${it.label}'${if (it.pending) "(countdown)" else ""}@${it.rect.centerX()},${it.rect.centerY()}" }
        val icons = c.icons.take(3).joinToString { "X@${it.rect.centerX()},${it.rect.centerY()}:${"%.2f".format(it.score)}" }
        val line = "OCR ${c.ocr.texts.size} lines | hits: ${ocr.ifEmpty { "none" }} | icons: ${icons.ifEmpty { "none" }}"
        if (line != lastOcrLog && (session != null || ocr.isNotEmpty())) {
            DebugLog.add(line)
            lastOcrLog = line
        }
    }

    private fun logVerdict(v: Decision.Verdict, ad: Float) {
        val msg = if (v.fused.isEmpty()) {
            "No tap: ${v.reason} (ad=${"%.2f".format(ad)})"
        } else {
            val top = v.fused.take(3).joinToString("; ") {
                "'${it.label}'@(${it.tapX},${it.tapY}) conf=${"%.2f".format(it.confidence)}"
            }
            if (v.chosen != null) "Candidates: $top (ad=${"%.2f".format(ad)})"
            else "No tap: ${v.reason} | $top (ad=${"%.2f".format(ad)})"
        }
        if (msg != lastVerdictLog) {
            DebugLog.add(msg)
            lastVerdictLog = msg
        }
    }

    private fun reportTransition(sig: IntArray) {
        val ts = lastTapSig ?: return
        if (SystemClock.elapsedRealtime() - lastTapAt < 250L) return
        val d = sigDiff(sig, ts)
        DebugLog.add("Screen after tap: ${if (d >= 6f) "CHANGED" else "UNCHANGED"} (diff=${"%.1f".format(d)})")
        lastTapSig = null
    }

    // ---------- tiny screen fingerprint (16x32 brightness grid) ----------

    private fun signature(bmp: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bmp, 16, 32, true)
        val px = IntArray(16 * 32)
        small.getPixels(px, 0, 16, 0, 0, 16, 32)
        if (small !== bmp) small.recycle()
        val out = IntArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            out[i] = ((((c shr 16) and 0xFF) * 299) + (((c shr 8) and 0xFF) * 587) + ((c and 0xFF) * 114)) / 1000
        }
        return out
    }

    private fun sigDiff(a: IntArray, b: IntArray): Float {
        val n = min(a.size, b.size)
        if (n == 0) return 0f
        var s = 0L
        for (i in 0 until n) s += abs(a[i] - b[i])
        return s.toFloat() / n
    }

    /** Measures brightness change specifically in the top-left & top-right corner bands of the 16x32 grid. */
    private fun cornerSigDiff(a: IntArray, b: IntArray): Float {
        if (a.size < 16 * 32 || b.size < 16 * 32) return sigDiff(a, b)
        var s = 0L
        var cnt = 0
        for (row in 0 until 8) {
            for (col in 0 until 16) {
                if (col <= 4 || col >= 11) {
                    val idx = row * 16 + col
                    s += abs(a[idx] - b[idx])
                    cnt++
                }
            }
        }
        return if (cnt == 0) 0f else s.toFloat() / cnt
    }

    private fun isBlank(sig: IntArray): Boolean {
        var lo = 255
        var hi = 0
        var sum = 0L
        for (v in sig) {
            if (v < lo) lo = v
            if (v > hi) hi = v
            sum += v
        }
        return hi - lo < 6 && sum / sig.size < 12
    }
}
