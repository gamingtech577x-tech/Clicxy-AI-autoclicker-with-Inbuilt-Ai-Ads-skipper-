package com.aiautoclicker.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.aiautoclicker.core.AppRepository
import com.aiautoclicker.core.AutomationMode
import com.aiautoclicker.core.AutomationState
import com.aiautoclicker.core.AutoSkipStatus
import com.aiautoclicker.core.HighlightBox
import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.SkipReference
import com.aiautoclicker.core.TargetArea
import com.aiautoclicker.engine.AdContextAnalyzer
import com.aiautoclicker.engine.GeometryUtils
import com.aiautoclicker.engine.MacroExecutorHooks
import com.aiautoclicker.engine.MacroExitReason
import com.aiautoclicker.engine.MacroRunner
import com.aiautoclicker.engine.OcrEngine
import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.engine.SkipIconDetector
import com.aiautoclicker.engine.SkipTextClassifier
import com.aiautoclicker.engine.StabilityGuard
import com.aiautoclicker.engine.TemplateMatcher
import com.aiautoclicker.engine.TextMatchResult
import com.aiautoclicker.engine.TextMatcher
import com.aiautoclicker.engine.XIconDetector
import com.aiautoclicker.util.DisplayHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class AutomationEngine(
    private val context: Context,
    private val repository: AppRepository
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val ocrEngine = OcrEngine()
    private val macroRunner = MacroRunner()
    private val stabilityGuard = StabilityGuard()

    private var mainJob: Job? = null
    private var autoSkipJob: Job? = null
    private var pausedFromRunning = false
    private var pausedForAd = false
    private var lastAutoSkipTapAtMs = 0L

    private val templateCache = LinkedHashMap<String, PixelFrame>()

    @Synchronized
    fun startOrResume() {
        val currentState = RuntimeState.automationState.value
        if (currentState == AutomationState.RUNNING) return

        val settings = RuntimeState.settings.value
        if (settings.runMode == com.aiautoclicker.core.AppRunMode.SKIPPER_ONLY) {
            RuntimeState.updateDiagnostics {
                it.copy(
                    lastAction = "Skipper-only mode",
                    statusMessage = "Mode is Ad Skipper Only — switch to Clicker or Both"
                )
            }
            return
        }
        if (!RuntimeState.accessibilityConnected.value) {
            RuntimeState.updateDiagnostics {
                it.copy(
                    lastAction = "Missing Accessibility",
                    statusMessage = "Enable Accessibility Service first"
                )
            }
            return
        }

        val allowAutoSwitch = settings.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO && settings.autoSwitchOnAd

        // If an ad is actively on screen right now and auto-switch is enabled, queue Auto Clicker
        // instead of fighting Ad Skipper or tapping inside the ad!
        if (allowAutoSwitch &&
            (com.adskipper.universal.Engine.isAdSessionActive() || RuntimeState.adDetectedActive.value)
        ) {
            pausedForAd = true
            pausedFromRunning = true
            RuntimeState.setPausedForAd(true)
            RuntimeState.setAutomationState(AutomationState.PAUSED)
            RuntimeState.updateDiagnostics {
                it.copy(
                    lastAction = "Waiting for ad",
                    statusMessage = "Ad active — will auto-start when ad closes"
                )
            }
            return
        }

        val resume = currentState == AutomationState.PAUSED && pausedFromRunning
        val gen = RuntimeState.bumpGeneration()
        pausedForAd = false
        RuntimeState.setPausedForAd(false)
        RuntimeState.setAutomationState(AutomationState.RUNNING)
        pausedFromRunning = false

        mainJob?.cancel()
        mainJob = scope.launch {
            try {
                when (settings.activeMode) {
                    AutomationMode.MACRO -> runMacroLoop(gen, resume)
                    AutomationMode.OCR_MATCH -> runOcrLoop(gen)
                    AutomationMode.AI_SMART_CLICK -> runAiSmartClickLoop(gen)
                }
            } catch (_: CancellationException) {
                // Clean cancellation
            } catch (t: Throwable) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "Error",
                        statusMessage = t.message ?: "Automation error"
                    )
                }
                RuntimeState.setAutomationState(AutomationState.STOPPED)
            }
        }

        // Start passive Ad Guard watching ONLY in BOTH_AUTO mode (never in CLICKER_ONLY!)
        if (allowAutoSwitch) {
            scope.launch { com.adskipper.universal.Engine.startGuardWatch() }
        } else if (settings.runMode == com.aiautoclicker.core.AppRunMode.CLICKER_ONLY) {
            scope.launch { com.adskipper.universal.Engine.stopGuardWatch() }
        }
    }

    /**
     * Called automatically by [com.adskipper.universal.Engine] the moment an ad is detected.
     * Immediately halts Auto Clicker (cancels in-flight jobs & bumps generation token) while
     * remembering its exact macro/OCR position so [resumeAfterAd] restores it once closed.
     */
    @Synchronized
    fun pauseForAd() {
        if (RuntimeState.automationState.value != AutomationState.RUNNING) return
        pausedForAd = true
        pausedFromRunning = true
        RuntimeState.setPausedForAd(true)
        RuntimeState.setAutomationState(AutomationState.PAUSED)
        mainJob?.cancel()
        mainJob = null
        RuntimeState.clearHighlights()
        RuntimeState.updateDiagnostics {
            it.copy(
                lastAction = "Paused for ad",
                statusMessage = "Ad detected — Auto Clicker paused, Ad Skipper active"
            )
        }
    }

    /**
     * Called automatically by [com.adskipper.universal.Engine] once the ad closes/dismisses.
     * Resumes Auto Clicker ONLY if it was paused automatically by [pauseForAd] (never overrides
     * a manual Pause or Stop by the user).
     */
    @Synchronized
    fun resumeAfterAd() {
        if (!pausedForAd) return
        pausedForAd = false
        RuntimeState.setPausedForAd(false)
        if (RuntimeState.automationState.value != AutomationState.PAUSED) return
        startOrResume()
        RuntimeState.updateDiagnostics {
            it.copy(
                lastAction = "Auto-resumed",
                statusMessage = "Ad closed — Auto Clicker resumed"
            )
        }
    }

    @Synchronized
    fun pause() {
        val wasRunning = RuntimeState.automationState.value == AutomationState.RUNNING
        val wasPausedForAd = pausedForAd
        if (!wasRunning && !wasPausedForAd) return
        pausedForAd = false
        pausedFromRunning = true
        RuntimeState.setPausedForAd(false)
        RuntimeState.setAutomationState(AutomationState.PAUSED)
        mainJob?.cancel()
        mainJob = null
        RuntimeState.clearHighlights()
        RuntimeState.updateDiagnostics {
            it.copy(
                lastAction = "Paused",
                statusMessage = "Paused — pending taps cancelled"
            )
        }
        val settings = RuntimeState.settings.value
        if (settings.runMode != com.aiautoclicker.core.AppRunMode.SKIPPER_ONLY && !settings.autoSkipEnabled) {
            scope.launch { com.adskipper.universal.Engine.stopGuardWatch() }
        }
    }

    @Synchronized
    fun stop(releaseCapture: Boolean = true) {
        pausedForAd = false
        pausedFromRunning = false
        RuntimeState.setPausedForAd(false)
        RuntimeState.setAutomationState(AutomationState.STOPPED)
        mainJob?.cancel()
        mainJob = null
        macroRunner.reset()
        RuntimeState.clearHighlights()
        val settings = RuntimeState.settings.value
        val keepSkipper = settings.runMode == com.aiautoclicker.core.AppRunMode.SKIPPER_ONLY ||
            (settings.runMode != com.aiautoclicker.core.AppRunMode.CLICKER_ONLY && settings.autoSkipEnabled)
        if (!keepSkipper) {
            scope.launch { com.adskipper.universal.Engine.stopGuardWatch() }
        }
        if (releaseCapture && !keepSkipper) {
            ScreenCaptureService.stop(context)
        }
        RuntimeState.updateDiagnostics {
            it.copy(
                lastAction = "Stopped",
                statusMessage = "Stopped — menu remains available",
                currentActionIndex = 0,
                currentCycle = 0
            )
        }
    }

    @Synchronized
    fun startAutoSkipIfEnabled() {
        val settings = RuntimeState.settings.value
        if (settings.runMode == com.aiautoclicker.core.AppRunMode.CLICKER_ONLY) {
            stopAutoSkip()
            return
        }
        if (settings.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO && !settings.autoSkipEnabled) {
            // In BOTH_AUTO mode, Ad Skipper stays in quiet standby until Auto Clicker starts and an ad appears.
            return
        }
        if (!settings.autoSkipEnabled && settings.runMode != com.aiautoclicker.core.AppRunMode.SKIPPER_ONLY) {
            stopAutoSkip()
            return
        }
        scope.launch { com.adskipper.universal.Engine.start() }
    }

    @Synchronized
    fun stopAutoSkip() {
        RuntimeState.bumpAutoSkipGeneration()
        autoSkipJob?.cancel()
        autoSkipJob = null
        stabilityGuard.reset()
        invalidateTemplateCache()
        lastAutoSkipTapAtMs = 0L
        val resumeClick = pausedForAd && RuntimeState.settings.value.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO
        scope.launch {
            com.adskipper.universal.Engine.stop()
            if (resumeClick) {
                resumeAfterAd()
            }
        }
        if (RuntimeState.automationState.value != AutomationState.RUNNING) {
            RuntimeState.clearHighlights()
        }
    }

    @Synchronized
    fun shutdownAll() {
        stopAutoSkip()
        stop(releaseCapture = true)
        ScreenCaptureService.stop(context)
        RuntimeState.clearHighlights()
        RuntimeState.clearAllExclusionRects()
    }

    fun invalidateTemplateCache() {
        synchronized(templateCache) {
            templateCache.clear()
        }
        com.adskipper.universal.Engine.invalidateTemplateCache()
    }

    private suspend fun runOcrLoop(generation: Long) {
        RuntimeState.updateDiagnostics {
            it.copy(statusMessage = "OCR matching active", lastAction = "Scanning...")
        }

        while (RuntimeState.canExecuteTap(generation) && scope.isActive) {
            val settings = RuntimeState.settings.value
            if (settings.autoSkipEnabled && RuntimeState.adDetectedActive.value) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "Yielded for ad",
                        statusMessage = "Waiting for Auto Skip to dismiss ad..."
                    )
                }
                delay(180L)
                continue
            }
            val enabledAreas = RuntimeState.targetAreas.value.filter { it.enabled }
            if (enabledAreas.isEmpty()) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "No enabled area",
                        statusMessage = "Select and enable a target area first"
                    )
                }
                delay(700L)
                continue
            }

            val captureSvc = ScreenCaptureService.instance
            if (captureSvc == null || !RuntimeState.screenCaptureActive.value) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "Waiting for capture",
                        statusMessage = "Grant screen capture permission to scan OCR"
                    )
                }
                delay(700L)
                continue
            }

            val cap = captureSvc.captureFrameInfo(hideOverlaysTemporarily = false)
            if (cap == null) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "No frame",
                        statusMessage = "Screen frame unavailable or protected"
                    )
                }
                delay(settings.ocrScanIntervalMs.coerceAtLeast(300L))
                continue
            }

            try {
                if (isProtectedOrBlankFrame(cap.bitmap)) {
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            lastAction = "Protected screen",
                            statusMessage = "Frame is blank or protected (FLAG_SECURE)"
                        )
                    }
                    delay(settings.ocrScanIntervalMs.coerceAtLeast(500L))
                    continue
                }

                val fullOcr = ocrEngine.recognizeFull(
                    bitmap = cap.bitmap,
                    scaleX = cap.scaleX,
                    scaleY = cap.scaleY
                )
                if (!RuntimeState.canExecuteTap(generation)) return

                val allTargetRects = enabledAreas.map {
                    GeometryUtils.toPixelRect(it.rect, cap.realWidth, cap.realHeight)
                }
                val excluded = ArrayList<PixelRect>(allTargetRects.size + 4).apply {
                    addAll(allTargetRects)
                    addAll(RuntimeState.overlayExclusionRects.value)
                }

                val highlights = mutableListOf<HighlightBox>()
                var tappedAny = false

                for (area in enabledAreas) {
                    if (!RuntimeState.canExecuteTap(generation)) return
                    val areaRect = GeometryUtils.toPixelRect(area.rect, cap.realWidth, cap.realHeight)
                    val targetText = TextMatcher.extractTextInRect(fullOcr.elements, areaRect)
                        .ifBlank { settings.lastTargetText }

                    if (targetText.isBlank()) {
                        RuntimeState.updateDiagnostics {
                            it.copy(
                                targetText = "",
                                candidateText = "",
                                similarity = 0f,
                                lastAction = "No text in '${area.name}'",
                                isTestMode = settings.ocrTestMode,
                                timestamp = System.currentTimeMillis(),
                                source = "OCR"
                            )
                        }
                        continue
                    }

                    val result = TextMatcher.findMatch(
                        targetText = targetText,
                        screenElements = fullOcr.elements,
                        excludedRects = excluded,
                        thresholdPercent = settings.ocrFuzzyThreshold
                    )

                    when (result) {
                        is TextMatchResult.Matched -> {
                            val cand = result.candidate
                            val cx = cand.bounds.centerX()
                            val cy = cand.bounds.centerY()
                            val label = "${area.name}: ${"%.1f".format(cand.similarity)}%"
                            highlights.add(
                                HighlightBox(
                                    rect = cand.bounds,
                                    label = if (settings.ocrTestMode) "TEST $label" else label,
                                    isTestMode = settings.ocrTestMode
                                )
                            )

                            if (settings.ocrTestMode) {
                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = targetText,
                                        candidateText = cand.text,
                                        similarity = cand.similarity,
                                        tapX = cx,
                                        tapY = cy,
                                        ambiguousCount = 0,
                                        isTestMode = true,
                                        lastAction = "TEST MATCH (no tap)",
                                        statusMessage = "Test mode highlighted '${cand.text}'",
                                        timestamp = System.currentTimeMillis(),
                                        source = "OCR"
                                    )
                                }
                            } else {
                                if (!RuntimeState.canExecuteTap(generation)) return
                                val tapped = AutoClickerAccessibilityService.instance?.performTap(
                                    x = cx.toFloat(),
                                    y = cy.toFloat(),
                                    durationMs = settings.tapDurationMs,
                                    expectedGeneration = generation
                                ) == true

                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = targetText,
                                        candidateText = cand.text,
                                        similarity = cand.similarity,
                                        tapX = cx,
                                        tapY = cy,
                                        ambiguousCount = 0,
                                        isTestMode = false,
                                        lastAction = if (tapped) "Tapped ($cx, $cy)" else "Tap cancelled",
                                        statusMessage = if (tapped) "Matched & tapped '${cand.text}'" else "Gesture cancelled",
                                        timestamp = System.currentTimeMillis(),
                                        source = "OCR"
                                    )
                                }
                                if (tapped) {
                                    tappedAny = true
                                    break
                                }
                            }
                        }

                        is TextMatchResult.Ambiguous -> {
                            for (c in result.candidates) {
                                highlights.add(
                                    HighlightBox(
                                        rect = c.bounds,
                                        label = "Ambiguous ${"%.0f".format(c.similarity)}%",
                                        isTestMode = true,
                                        isAmbiguous = true
                                    )
                                )
                            }
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    targetText = targetText,
                                    candidateText = result.candidates.joinToString(" | ") { it.text },
                                    similarity = result.candidates.firstOrNull()?.similarity ?: 0f,
                                    tapX = -1,
                                    tapY = -1,
                                    ambiguousCount = result.candidates.size,
                                    isTestMode = settings.ocrTestMode,
                                    lastAction = "Ambiguous (${result.candidates.size}) — no tap",
                                    statusMessage = "Ambiguous match refused (${result.candidates.size} candidates)",
                                    timestamp = System.currentTimeMillis(),
                                    source = "OCR"
                                )
                            }
                        }

                        is TextMatchResult.NoMatch -> {
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    targetText = targetText,
                                    candidateText = result.bestCandidate?.text.orEmpty(),
                                    similarity = result.bestCandidate?.similarity ?: 0f,
                                    tapX = -1,
                                    tapY = -1,
                                    ambiguousCount = 0,
                                    isTestMode = settings.ocrTestMode,
                                    lastAction = "No match",
                                    statusMessage = result.reason,
                                    timestamp = System.currentTimeMillis(),
                                    source = "OCR"
                                )
                            }
                        }
                    }
                }

                RuntimeState.setHighlights(highlights)
                delay(settings.ocrScanIntervalMs.coerceAtLeast(if (tappedAny) 220L else 180L))
            } finally {
                cap.bitmap.recycle()
            }
        }
    }

    private suspend fun runMacroLoop(generation: Long, resume: Boolean) {
        val settings = RuntimeState.settings.value
        val macros = RuntimeState.macros.value
        val macro: Macro? = macros.firstOrNull { it.id == settings.activeMacroId } ?: macros.firstOrNull()
        if (macro == null) {
            RuntimeState.updateDiagnostics {
                it.copy(lastAction = "No macro", statusMessage = "Create and select a macro first")
            }
            RuntimeState.setAutomationState(AutomationState.STOPPED)
            return
        }

        val hooks = object : MacroExecutorHooks {
            override fun isRunning(): Boolean = RuntimeState.canExecuteTap(generation)

            override suspend fun delayInterruptible(ms: Long): Boolean {
                var remaining = ms
                while (remaining > 0L) {
                    if (!RuntimeState.canExecuteTap(generation)) return false
                    val slice = remaining.coerceAtMost(50L)
                    delay(slice)
                    remaining -= slice
                }
                return RuntimeState.canExecuteTap(generation)
            }

            override suspend fun executeFixedTap(action: MacroAction): Boolean {
                if (!RuntimeState.canExecuteTap(generation)) return false
                while (RuntimeState.settings.value.autoSkipEnabled && RuntimeState.adDetectedActive.value) {
                    if (!RuntimeState.canExecuteTap(generation)) return false
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            lastAction = "Yielded for ad",
                            statusMessage = "Waiting for Auto Skip to dismiss ad..."
                        )
                    }
                    delay(150L)
                }
                val metrics = DisplayHelper.getMetrics(context)
                val x = (action.normX.coerceIn(0f, 1f) * metrics.width).roundToInt()
                val y = (action.normY.coerceIn(0f, 1f) * metrics.height).roundToInt()
                val ok = AutoClickerAccessibilityService.instance?.performTap(
                    x = x.toFloat(),
                    y = y.toFloat(),
                    durationMs = RuntimeState.settings.value.tapDurationMs,
                    expectedGeneration = generation
                ) == true
                RuntimeState.updateDiagnostics {
                    it.copy(
                        tapX = x,
                        tapY = y,
                        lastAction = if (ok) "Macro tap ($x, $y)" else "Tap cancelled",
                        statusMessage = action.label,
                        timestamp = System.currentTimeMillis(),
                        source = "MACRO"
                    )
                }
                return ok
            }

            override suspend fun executeOcrMatch(action: MacroAction): Boolean {
                if (!RuntimeState.canExecuteTap(generation)) return false
                while (RuntimeState.settings.value.autoSkipEnabled && RuntimeState.adDetectedActive.value) {
                    if (!RuntimeState.canExecuteTap(generation)) return false
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            lastAction = "Yielded for ad",
                            statusMessage = "Waiting for Auto Skip to dismiss ad..."
                        )
                    }
                    delay(150L)
                }
                val s = RuntimeState.settings.value
                val captureSvc = ScreenCaptureService.instance ?: return false
                if (!RuntimeState.screenCaptureActive.value) {
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            lastAction = "OCR action skipped",
                            statusMessage = "Screen capture permission required"
                        )
                    }
                    return false
                }
                val cap = captureSvc.captureFrameInfo(hideOverlaysTemporarily = false) ?: return false
                return try {
                    if (isProtectedOrBlankFrame(cap.bitmap)) return false
                    val full = ocrEngine.recognizeFull(cap.bitmap, scaleX = cap.scaleX, scaleY = cap.scaleY)
                    if (!RuntimeState.canExecuteTap(generation)) return false

                    val area: TargetArea? = action.targetAreaId?.let { id ->
                        RuntimeState.targetAreas.value.firstOrNull { it.id == id }
                    }
                    val targetRect = area?.let {
                        GeometryUtils.toPixelRect(it.rect, cap.realWidth, cap.realHeight)
                    }
                    val targetText = when {
                        !action.fixedText.isNullOrBlank() -> action.fixedText
                        targetRect != null -> TextMatcher.extractTextInRect(full.elements, targetRect)
                        else -> ""
                    }
                    val excluded = mutableListOf<PixelRect>().apply {
                        if (targetRect != null) add(targetRect)
                        addAll(RuntimeState.overlayExclusionRects.value)
                    }
                    val res = TextMatcher.findMatch(
                        targetText = targetText,
                        screenElements = full.elements,
                        excludedRects = excluded,
                        thresholdPercent = s.ocrFuzzyThreshold
                    )
                    when (res) {
                        is TextMatchResult.Matched -> {
                            val cx = res.candidate.bounds.centerX()
                            val cy = res.candidate.bounds.centerY()
                            if (s.ocrTestMode) {
                                RuntimeState.setHighlights(
                                    listOf(HighlightBox(res.candidate.bounds, "TEST OCR", true))
                                )
                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = targetText,
                                        candidateText = res.candidate.text,
                                        similarity = res.candidate.similarity,
                                        tapX = cx,
                                        tapY = cy,
                                        isTestMode = true,
                                        lastAction = "TEST MATCH (no tap)",
                                        source = "MACRO-OCR"
                                    )
                                }
                                false
                            } else {
                                val tapped = AutoClickerAccessibilityService.instance?.performTap(
                                    x = cx.toFloat(),
                                    y = cy.toFloat(),
                                    durationMs = s.tapDurationMs,
                                    expectedGeneration = generation
                                ) == true
                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = targetText,
                                        candidateText = res.candidate.text,
                                        similarity = res.candidate.similarity,
                                        tapX = cx,
                                        tapY = cy,
                                        isTestMode = false,
                                        lastAction = if (tapped) "Macro OCR tap ($cx, $cy)" else "Tap cancelled",
                                        source = "MACRO-OCR"
                                    )
                                }
                                tapped
                            }
                        }

                        is TextMatchResult.Ambiguous -> {
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    targetText = targetText,
                                    ambiguousCount = res.candidates.size,
                                    lastAction = "Ambiguous (${res.candidates.size}) — skipped",
                                    source = "MACRO-OCR"
                                )
                            }
                            false
                        }

                        is TextMatchResult.NoMatch -> {
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    targetText = targetText,
                                    candidateText = res.bestCandidate?.text.orEmpty(),
                                    similarity = res.bestCandidate?.similarity ?: 0f,
                                    lastAction = "No match",
                                    source = "MACRO-OCR"
                                )
                            }
                            false
                        }
                    }
                } finally {
                    cap.bitmap.recycle()
                }
            }

            override suspend fun executeLongPress(action: MacroAction): Boolean {
                if (!RuntimeState.canExecuteTap(generation)) return false
                val metrics = DisplayHelper.getMetrics(context)
                val x = (action.normX.coerceIn(0f, 1f) * metrics.width).roundToInt()
                val y = (action.normY.coerceIn(0f, 1f) * metrics.height).roundToInt()
                val ok = AutoClickerAccessibilityService.instance?.performLongPress(
                    x = x.toFloat(),
                    y = y.toFloat(),
                    durationMs = action.durationMs.coerceAtLeast(500L),
                    expectedGeneration = generation
                ) == true
                com.aiautoclicker.AiAutoClickerApp.instance.coordinator.recordEvent(
                    source = "Macro",
                    actionName = action.label,
                    detectionResult = "Long press ($x,$y)",
                    status = if (ok) com.aiautoclicker.automation.EventStatus.SUCCESS else com.aiautoclicker.automation.EventStatus.FAILED,
                    finalResult = if (ok) "Completed" else "Cancelled"
                )
                return ok
            }

            override suspend fun executeSwipe(action: MacroAction): Boolean {
                if (!RuntimeState.canExecuteTap(generation)) return false
                val metrics = DisplayHelper.getMetrics(context)
                val ok = AutoClickerAccessibilityService.instance?.performSwipe(
                    x1 = action.normX.coerceIn(0f, 1f) * metrics.width,
                    y1 = action.normY.coerceIn(0f, 1f) * metrics.height,
                    x2 = action.endNormX.coerceIn(0f, 1f) * metrics.width,
                    y2 = action.endNormY.coerceIn(0f, 1f) * metrics.height,
                    durationMs = action.durationMs.coerceIn(150L, 2000L),
                    expectedGeneration = generation
                ) == true
                com.aiautoclicker.AiAutoClickerApp.instance.coordinator.recordEvent(
                    source = "Macro",
                    actionName = action.label,
                    detectionResult = "Swipe gesture",
                    status = if (ok) com.aiautoclicker.automation.EventStatus.SUCCESS else com.aiautoclicker.automation.EventStatus.FAILED,
                    finalResult = if (ok) "Completed" else "Cancelled"
                )
                return ok
            }

            override suspend fun executeWaitText(action: MacroAction): Boolean {
                val query = action.fixedText.orEmpty().trim()
                if (query.isEmpty()) return false
                val mode = runCatching { com.aiautoclicker.automation.TextMatchMode.valueOf(action.matchModeName) }
                    .getOrDefault(com.aiautoclicker.automation.TextMatchMode.PARTIAL)
                val deadline = System.currentTimeMillis() + action.timeoutMs.coerceIn(2_000L, 120_000L)
                val areaRect = action.targetAreaId?.let { id ->
                    RuntimeState.targetAreas.value.firstOrNull { it.id == id }?.rect
                }
                while (RuntimeState.canExecuteTap(generation) && System.currentTimeMillis() < deadline) {
                    val capSvc = ScreenCaptureService.instance
                    if (capSvc == null) {
                        delay(400L)
                        continue
                    }
                    val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false)
                    if (cap == null) {
                        delay(350L)
                        continue
                    }
                    val found = try {
                        val ocr = ocrEngine.recognizeFull(cap.bitmap, scaleX = cap.scaleX, scaleY = cap.scaleY)
                        val tmp = com.aiautoclicker.automation.TrackedTarget(
                            name = action.label,
                            textQuery = query,
                            region = areaRect,
                            matchMode = mode,
                            caseSensitive = action.caseSensitive,
                            minConfidence = action.confidenceThreshold
                        )
                        com.aiautoclicker.automation.DynamicElementTracker.trackByOcr(
                            tmp, ocr.elements, cap.realWidth, cap.realHeight, RuntimeState.overlayExclusionRects.value
                        ) is com.aiautoclicker.automation.TrackResult.Found
                    } finally {
                        cap.bitmap.recycle()
                    }
                    if (found) {
                        com.aiautoclicker.AiAutoClickerApp.instance.coordinator.recordEvent(
                            source = "Macro",
                            actionName = action.label,
                            detectionResult = "Matched '$query'",
                            status = com.aiautoclicker.automation.EventStatus.SUCCESS,
                            finalResult = "Condition met"
                        )
                        return true
                    }
                    delay(450L)
                }
                com.aiautoclicker.AiAutoClickerApp.instance.coordinator.recordEvent(
                    source = "Macro",
                    actionName = action.label,
                    detectionResult = "Timed out waiting for '$query'",
                    status = com.aiautoclicker.automation.EventStatus.FAILED,
                    finalResult = "Timeout"
                )
                return false
            }

            override suspend fun executeWaitImage(action: MacroAction): Boolean {
                val refKey = action.templateRefId.orEmpty()
                val ref = RuntimeState.skipReferences.value.firstOrNull { it.id == refKey || it.name.equals(refKey, ignoreCase = true) }
                    ?: return false
                val tpl = loadReferenceFrame(ref) ?: return false
                val deadline = System.currentTimeMillis() + action.timeoutMs.coerceIn(2_000L, 120_000L)
                while (RuntimeState.canExecuteTap(generation) && System.currentTimeMillis() < deadline) {
                    val capSvc = ScreenCaptureService.instance
                    if (capSvc == null) {
                        delay(400L)
                        continue
                    }
                    val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false)
                    if (cap == null) {
                        delay(350L)
                        continue
                    }
                    val found = try {
                        val m = TemplateMatcher.match(
                            screen = bitmapToPixelFrame(cap.bitmap),
                            template = tpl,
                            threshold = action.confidenceThreshold.coerceIn(0.55f, 0.99f)
                        )
                        m.matched
                    } finally {
                        cap.bitmap.recycle()
                    }
                    if (found) {
                        com.aiautoclicker.AiAutoClickerApp.instance.coordinator.recordEvent(
                            source = "Macro",
                            actionName = action.label,
                            detectionResult = "Matched image '${ref.name}'",
                            status = com.aiautoclicker.automation.EventStatus.SUCCESS,
                            finalResult = "Condition met"
                        )
                        return true
                    }
                    delay(500L)
                }
                return false
            }

            override fun onStepStatus(actionId: String, status: String) {
                RuntimeState.updateMacroStepStatus(actionId, status)
            }

            override fun onProgress(
                macroName: String,
                actionIndex: Int,
                totalActions: Int,
                actionLabel: String,
                cycle: Int,
                targetCycles: Int
            ) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        currentMacroName = macroName,
                        currentActionIndex = actionIndex,
                        totalActions = totalActions,
                        currentActionLabel = actionLabel,
                        currentCycle = cycle,
                        targetCycles = targetCycles,
                        statusMessage = "Running $macroName • Action $actionIndex/$totalActions • Cycle $cycle"
                    )
                }
            }
        }

        RuntimeState.clearMacroStepStatuses()
        val exitReason = macroRunner.run(macro, hooks, resumeIfPaused = resume)
        when (exitReason) {
            MacroExitReason.COMPLETED -> {
                pausedFromRunning = false
                RuntimeState.setAutomationState(AutomationState.STOPPED)
                RuntimeState.updateDiagnostics {
                    it.copy(lastAction = "Macro completed", statusMessage = "Macro '${macro.name}' completed")
                }
            }

            MacroExitReason.EMPTY_MACRO -> {
                RuntimeState.setAutomationState(AutomationState.STOPPED)
                RuntimeState.updateDiagnostics {
                    it.copy(lastAction = "Macro empty", statusMessage = "Add actions to '${macro.name}' first")
                }
            }

            MacroExitReason.PAUSED, MacroExitReason.STOPPED -> Unit
        }
    }

    private data class SkipCandidate(
        val key: StabilityGuard.CandidateKey,
        val label: String,
        val rect: PixelRect,
        val tapRect: PixelRect,
        val confidence: Float,
        val sourceLabel: String,
        val requiresAdContext: Boolean
    )

    /**
     * Multi-layer Auto Skip loop modeled after proven Universal-Ad-Skipper detection:
     * 1. Multi-window Accessibility scan (all TYPE_APPLICATION windows top-layer first)
     * 2. Safety check blocking payment/security/banking apps and Install/Buy/Download zones
     * 3. Downscaled on-device OCR (lines + split words like "Ad 0:12 | Skip >")
     * 4. Built-in pure-pixel visual detectors: [SkipIconDetector] (|>) & [XIconDetector] (X)
     * 5. Optional custom user-cropped [TemplateMatcher] references
     * 6. Ad-context gating (explicit Skip Ad works directly; Close/X requires real ad context)
     * 7. Frame stability, cooldown, unchanged-button protection, and real gesture callback check
     */
    private suspend fun runAutoSkipLoop(autoSkipGen: Long) {
        while (RuntimeState.settings.value.autoSkipEnabled &&
            RuntimeState.currentAutoSkipGeneration() == autoSkipGen &&
            scope.isActive
        ) {
            val s = RuntimeState.settings.value
            val accSvc = AutoClickerAccessibilityService.instance
            if (accSvc == null || !RuntimeState.accessibilityConnected.value) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        autoSkipStatus = AutoSkipStatus.WAITING_FOR_PERMISSION,
                        autoSkipDetail = "Enable Accessibility Service for Auto Skip"
                    )
                }
                delay(900L)
                continue
            }

            if (RuntimeState.selectionActive.value) {
                delay(500L)
                continue
            }

            val metrics = DisplayHelper.getMetrics(context)
            val scanRegion: PixelRect? = s.autoSkipRegion?.let {
                GeometryUtils.toPixelRect(it, metrics.width, metrics.height)
            }
            val excludedOverlays = RuntimeState.overlayExclusionRects.value
            val nowMs = System.currentTimeMillis()
            val stickyAfterTap = lastAutoSkipTapAtMs > 0L && (nowMs - lastAutoSkipTapAtMs) <= 8000L

            // Layer 1: Multi-window Accessibility snapshot (fast, zero capture needed!)
            val snapshot = accSvc.scanScreenForAutoSkip(
                screenWidth = metrics.width,
                screenHeight = metrics.height,
                scanRegion = scanRegion,
                excludedRects = excludedOverlays
            )

            // Ignore our own app UI cleanly
            if (snapshot.packageName == context.packageName) {
                stabilityGuard.onNoCandidate()
                RuntimeState.updateDiagnostics {
                    it.copy(
                        autoSkipStatus = AutoSkipStatus.SCANNING,
                        autoSkipDetail = "Waiting — switch to another app to scan"
                    )
                }
                delay(700L)
                continue
            }

            val allTexts = ArrayList<String>(snapshot.texts)
            val forbiddenZones = ArrayList<PixelRect>(snapshot.forbiddenZones)
            val rawCandidates = mutableListOf<SkipCandidate>()
            var hasCountdown = snapshot.hasCountdown
            var rejectionReason: String? = null

            // Check protected package immediately
            val earlyBlock = AdContextAnalyzer.blockReason(snapshot.packageName, "")
            if (earlyBlock != null) {
                stabilityGuard.onNoCandidate()
                RuntimeState.updateDiagnostics {
                    it.copy(
                        autoSkipStatus = AutoSkipStatus.REJECTED,
                        autoSkipDetail = earlyBlock
                    )
                }
                delay(900L)
                continue
            }

            if (s.autoSkipUseAccessibility) {
                for (c in snapshot.candidates) {
                    val needsAdCtx = c.kind == SkipTextClassifier.Kind.CLOSE_GENERIC ||
                        c.kind == SkipTextClassifier.Kind.GLYPH
                    rawCandidates.add(
                        SkipCandidate(
                            key = StabilityGuard.CandidateKey("A11Y", TextMatcher.normalize(c.label), c.tapBounds),
                            label = c.label,
                            rect = c.bounds,
                            tapRect = c.tapBounds,
                            confidence = c.confidence,
                            sourceLabel = "Accessibility",
                            requiresAdContext = needsAdCtx
                        )
                    )
                }
            }

            // Layer 2 & 3: Screen capture OCR + built-in visual Skip/X icons + user templates
            val captureSvc = ScreenCaptureService.instance
            val captureReady = captureSvc != null && RuntimeState.screenCaptureActive.value
            val needsCapture = s.autoSkipUseOcr || s.autoSkipUseTemplateMatching

            if (captureReady && needsCapture) {
                val cap = captureSvc!!.captureFrameInfo(hideOverlaysTemporarily = false)
                if (cap != null) {
                    try {
                        if (isProtectedOrBlankFrame(cap.bitmap)) {
                            rejectionReason = "Protected or blank screen (FLAG_SECURE)"
                        } else {
                            val frameRegion = s.autoSkipRegion?.let {
                                GeometryUtils.toPixelRect(it, cap.realWidth, cap.realHeight)
                            }

                            // Layer 2: On-device OCR (lines + first/last words for split ad headers)
                            if (s.autoSkipUseOcr) {
                                val ocrFull = ocrEngine.recognizeFull(
                                    bitmap = cap.bitmap,
                                    scaleX = cap.scaleX,
                                    scaleY = cap.scaleY
                                )
                                for (ln in ocrFull.lines) {
                                    allTexts.add(ln.text.take(80))
                                    if (AdContextAnalyzer.isForbiddenActionLabel(ln.text)) {
                                        forbiddenZones.add(ln.bounds)
                                    }
                                    if (GeometryUtils.overlapsAnySignificantly(ln.bounds, excludedOverlays)) continue
                                    if (frameRegion != null && !frameRegion.containsPoint(ln.bounds.centerX(), ln.bounds.centerY())) continue

                                    val lineCls = SkipTextClassifier.classifyWithContext(
                                        rawText = ln.text,
                                        isFromAccessibility = false,
                                        allowGenericClose = true
                                    )
                                    if (lineCls.kind == SkipTextClassifier.Kind.COUNTDOWN) {
                                        hasCountdown = true
                                        rejectionReason = lineCls.reason
                                        continue
                                    }
                                    if (lineCls.accepted) {
                                        rawCandidates.add(
                                            SkipCandidate(
                                                key = StabilityGuard.CandidateKey("OCR", TextMatcher.normalize(ln.text), ln.bounds),
                                                label = ln.text.trim(),
                                                rect = ln.bounds,
                                                tapRect = ln.bounds,
                                                confidence = lineCls.confidence,
                                                sourceLabel = "OCR",
                                                requiresAdContext = lineCls.kind == SkipTextClassifier.Kind.CLOSE_GENERIC ||
                                                    lineCls.kind == SkipTextClassifier.Kind.GLYPH
                                            )
                                        )
                                    } else if (ln.words.size in 2..6) {
                                        // Handle single-line banners like "Ad 0:12 | Skip >"
                                        for (w in listOf(ln.words.first(), ln.words.last())) {
                                            val wCls = SkipTextClassifier.classifyWithContext(
                                                rawText = w.text,
                                                isFromAccessibility = false,
                                                allowGenericClose = true
                                            )
                                            if (wCls.accepted) {
                                                rawCandidates.add(
                                                    SkipCandidate(
                                                        key = StabilityGuard.CandidateKey("OCR", TextMatcher.normalize(w.text), w.bounds),
                                                        label = w.text.trim(),
                                                        rect = w.bounds,
                                                        tapRect = w.bounds,
                                                        confidence = wCls.confidence * 0.94f,
                                                        sourceLabel = "OCR word",
                                                        requiresAdContext = wCls.kind == SkipTextClassifier.Kind.CLOSE_GENERIC ||
                                                            wCls.kind == SkipTextClassifier.Kind.GLYPH
                                                    )
                                                )
                                                break
                                            }
                                        }
                                    }
                                }
                            }

                            // Layer 3: Visual detectors (built-in SkipIcon + XIcon + user templates)
                            if (s.autoSkipUseTemplateMatching) {
                                val pixelFrame = bitmapToPixelFrame(cap.bitmap)

                                // 3a. User-saved cropped reference templates (highest priority)
                                val refs = RuntimeState.skipReferences.value.filter { it.enabled }
                                for (ref in refs) {
                                    val tplFrame = loadReferenceFrame(ref) ?: continue
                                    val scaledRegion = frameRegion?.let {
                                        PixelRect(
                                            (it.left / cap.scaleX).toInt(),
                                            (it.top / cap.scaleY).toInt(),
                                            (it.right / cap.scaleX).toInt(),
                                            (it.bottom / cap.scaleY).toInt()
                                        )
                                    }
                                    val match = TemplateMatcher.match(
                                        screen = pixelFrame,
                                        template = tplFrame,
                                        searchRegion = scaledRegion,
                                        threshold = maxOf(s.autoSkipTemplateThreshold, ref.confidenceThreshold)
                                    )
                                    if (match.matched && match.bounds != null) {
                                        val realRect = PixelRect(
                                            (match.bounds.left * cap.scaleX).toInt(),
                                            (match.bounds.top * cap.scaleY).toInt(),
                                            (match.bounds.right * cap.scaleX).toInt(),
                                            (match.bounds.bottom * cap.scaleY).toInt()
                                        )
                                        if (!GeometryUtils.overlapsAnySignificantly(realRect, excludedOverlays)) {
                                            rawCandidates.add(
                                                SkipCandidate(
                                                    key = StabilityGuard.CandidateKey("TEMPLATE", ref.id, realRect),
                                                    label = ref.name,
                                                    rect = realRect,
                                                    tapRect = realRect,
                                                    confidence = match.confidence,
                                                    sourceLabel = "Template (${ref.name})",
                                                    requiresAdContext = false
                                                )
                                            )
                                        }
                                    } else if (match.ambiguous) {
                                        rejectionReason = match.reason
                                    }
                                }

                                // 3b. Built-in pixel detector for round "|>" Skip-Next video ad icons
                                val skipIcons = SkipIconDetector.detect(
                                    frame = pixelFrame,
                                    screenWidth = cap.realWidth,
                                    screenHeight = cap.realHeight,
                                    searchRegion = frameRegion,
                                    excludedRects = excludedOverlays
                                )
                                for (ic in skipIcons) {
                                    rawCandidates.add(
                                        SkipCandidate(
                                            key = StabilityGuard.CandidateKey("VISUAL_SKIP", "skip_icon", ic.bounds),
                                            label = ic.label,
                                            rect = ic.bounds,
                                            tapRect = ic.bounds,
                                            confidence = ic.confidence,
                                            sourceLabel = "Visual Skip Icon",
                                            requiresAdContext = true
                                        )
                                    )
                                }

                                // 3c. Built-in pixel detector for thin/circular "X" close icons
                                val xIcons = XIconDetector.detect(
                                    frame = pixelFrame,
                                    screenWidth = cap.realWidth,
                                    screenHeight = cap.realHeight,
                                    searchRegion = frameRegion,
                                    excludedRects = excludedOverlays
                                )
                                for (ic in xIcons) {
                                    rawCandidates.add(
                                        SkipCandidate(
                                            key = StabilityGuard.CandidateKey("VISUAL_X", "x_icon", ic.bounds),
                                            label = ic.label,
                                            rect = ic.bounds,
                                            tapRect = ic.bounds,
                                            confidence = ic.confidence,
                                            sourceLabel = "Visual X Icon",
                                            requiresAdContext = true
                                        )
                                    )
                                }
                            }
                        }
                    } finally {
                        cap.bitmap.recycle()
                    }
                }
            } else if (!captureReady && needsCapture && rawCandidates.isEmpty()) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        autoSkipStatus = AutoSkipStatus.WAITING_FOR_PERMISSION,
                        autoSkipDetail = "A11y scanning active — grant Screen Capture for OCR/visual icons"
                    )
                }
                delay(750L)
                continue
            }

            // Re-check text-level payment/security block across all Accessibility + OCR texts
            val joinedLower = allTexts.joinToString(" ") { TextMatcher.normalize(it) }
            val textBlock = AdContextAnalyzer.blockReason(snapshot.packageName, joinedLower)
            if (textBlock != null) {
                stabilityGuard.onNoCandidate()
                RuntimeState.updateDiagnostics {
                    it.copy(
                        autoSkipStatus = AutoSkipStatus.REJECTED,
                        autoSkipDetail = textBlock
                    )
                }
                delay(850L)
                continue
            }

            val adContext = AdContextAnalyzer.score(
                texts = allTexts,
                viewIds = snapshot.viewIds,
                sdkHint = snapshot.sdkHint,
                windowClass = snapshot.windowClass,
                hasCountdown = hasCountdown,
                stickyAfterTap = stickyAfterTap
            )

            // Final safety & ad-context filter
            val validCandidates = rawCandidates.filter { cand ->
                if (AdContextAnalyzer.isForbiddenActionLabel(cand.label)) {
                    rejectionReason = "Blocked forbidden label '${cand.label}'"
                    return@filter false
                }
                if (AdContextAnalyzer.overlapsForbiddenZone(cand.tapRect, forbiddenZones)) {
                    rejectionReason = "Blocked '${cand.label}' overlapping Install/Buy control"
                    return@filter false
                }
                if (cand.requiresAdContext && adContext.score < 0.35f) {
                    rejectionReason = "Waiting for ad context (${(adContext.score * 100).toInt()}%) before tapping '${cand.label}'"
                    return@filter false
                }
                // Explicit non-ad-gated Skip matches still respect minimum confidence
                cand.confidence >= if (cand.requiresAdContext) 0.65f else 0.80f
            }.sortedByDescending { cand ->
                // Prefer Accessibility & exact Skip labels when confidence ties
                val bonus = when {
                    !cand.requiresAdContext && cand.sourceLabel == "Accessibility" -> 0.12f
                    !cand.requiresAdContext -> 0.06f
                    else -> 0f
                }
                cand.confidence + bonus
            }

            val chosen = validCandidates.firstOrNull()
            if (!RuntimeState.canExecuteAutoSkipTap(autoSkipGen)) return

            if (chosen == null) {
                stabilityGuard.onNoCandidate()
                val status = if (rejectionReason != null) AutoSkipStatus.REJECTED else AutoSkipStatus.SCANNING
                val detail = rejectionReason
                    ?: if (adContext.score >= 0.35f) {
                        "Ad detected (${(adContext.score * 100).toInt()}%) — waiting for Skip/X"
                    } else {
                        "Scanning visible screen (A11y${if (captureReady) "+OCR+Visual" else ""})"
                    }
                RuntimeState.updateDiagnostics {
                    it.copy(
                        autoSkipStatus = status,
                        autoSkipDetail = detail,
                        autoSkipConfidence = 0f,
                        autoSkipRect = null,
                        autoSkipSource = ""
                    )
                }
                if (RuntimeState.automationState.value != AutomationState.RUNNING) {
                    RuntimeState.clearHighlights()
                }
                delay(if (adContext.score >= 0.35f) 450L else 650L)
                continue
            }

            // Use 1 frame requirement for ultra-clear explicit "Skip Ad" Accessibility clicks,
            // and configured stability frames for OCR / visual icon buttons to avoid false taps.
            val effectiveStability = if (!chosen.requiresAdContext && chosen.sourceLabel == "Accessibility") {
                min(1, s.autoSkipStabilityFrames)
            } else {
                s.autoSkipStabilityFrames
            }

            val decision = stabilityGuard.evaluate(
                candidate = chosen.key,
                nowMs = System.currentTimeMillis(),
                requiredStableFrames = effectiveStability,
                cooldownMs = s.autoSkipCooldownMs
            )

            val highlight = HighlightBox(
                rect = chosen.tapRect,
                label = "${if (s.autoSkipTestMode) "TEST " else ""}${chosen.label} ${(chosen.confidence * 100).toInt()}%",
                isTestMode = s.autoSkipTestMode,
                isAutoSkip = true
            )

            when (decision) {
                StabilityGuard.Decision.WAIT_FOR_STABILITY -> {
                    RuntimeState.setHighlights(listOf(highlight))
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            autoSkipStatus = AutoSkipStatus.CANDIDATE_FOUND,
                            autoSkipDetail = "Confirming '${chosen.label}' (${chosen.sourceLabel})...",
                            autoSkipConfidence = chosen.confidence,
                            autoSkipRect = chosen.tapRect,
                            autoSkipSource = chosen.sourceLabel
                        )
                    }
                    delay(280L)
                }

                StabilityGuard.Decision.COOLDOWN -> {
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            autoSkipStatus = AutoSkipStatus.SCANNING,
                            autoSkipDetail = "Cooldown active after last tap",
                            autoSkipConfidence = chosen.confidence,
                            autoSkipRect = chosen.tapRect,
                            autoSkipSource = chosen.sourceLabel
                        )
                    }
                    delay(450L)
                }

                StabilityGuard.Decision.UNCHANGED_BUTTON -> {
                    RuntimeState.updateDiagnostics {
                        it.copy(
                            autoSkipStatus = AutoSkipStatus.REJECTED,
                            autoSkipDetail = "Already tapped unchanged '${chosen.label}'",
                            autoSkipConfidence = chosen.confidence,
                            autoSkipRect = chosen.tapRect,
                            autoSkipSource = chosen.sourceLabel
                        )
                    }
                    delay(600L)
                }

                StabilityGuard.Decision.READY_TO_TAP -> {
                    if (s.autoSkipTestMode) {
                        RuntimeState.setHighlights(listOf(highlight))
                        RuntimeState.updateDiagnostics {
                            it.copy(
                                autoSkipStatus = AutoSkipStatus.CANDIDATE_FOUND,
                                autoSkipDetail = "TEST MODE: would tap '${chosen.label}' (${chosen.sourceLabel})",
                                autoSkipConfidence = chosen.confidence,
                                autoSkipRect = chosen.tapRect,
                                autoSkipSource = chosen.sourceLabel
                            )
                        }
                        delay(500L)
                    } else {
                        if (!RuntimeState.canExecuteAutoSkipTap(autoSkipGen)) return
                        val cx = chosen.tapRect.centerX()
                        val cy = chosen.tapRect.centerY()
                        val tapped = AutoClickerAccessibilityService.instance?.performTap(
                            x = cx.toFloat(),
                            y = cy.toFloat(),
                            durationMs = s.tapDurationMs.coerceAtLeast(50L),
                            isAutoSkip = true,
                            expectedAutoSkipGen = autoSkipGen
                        ) == true

                        if (tapped) {
                            val t = System.currentTimeMillis()
                            lastAutoSkipTapAtMs = t
                            stabilityGuard.recordTap(chosen.key, t)
                            RuntimeState.setHighlights(listOf(highlight))
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    autoSkipStatus = AutoSkipStatus.TAPPED,
                                    autoSkipDetail = "Tapped '${chosen.label}' (${chosen.sourceLabel}) at ($cx, $cy)",
                                    autoSkipConfidence = chosen.confidence,
                                    autoSkipRect = chosen.tapRect,
                                    autoSkipSource = chosen.sourceLabel,
                                    lastAction = "Auto Skip tapped '${chosen.label}' ($cx, $cy)",
                                    timestamp = t,
                                    source = "AUTO_SKIP"
                                )
                            }
                            delay(600L)
                            RuntimeState.clearHighlights()
                        } else {
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    autoSkipStatus = AutoSkipStatus.REJECTED,
                                    autoSkipDetail = "Gesture cancelled for '${chosen.label}' at ($cx, $cy)",
                                    autoSkipConfidence = chosen.confidence,
                                    autoSkipRect = chosen.tapRect,
                                    autoSkipSource = chosen.sourceLabel
                                )
                            }
                            delay(450L)
                        }
                    }
                }
            }
        }
    }

    private fun loadReferenceFrame(ref: SkipReference): PixelFrame? {
        synchronized(templateCache) {
            templateCache[ref.id]?.let { return it }
            val bmp = runCatching { BitmapFactory.decodeFile(ref.imagePath) }.getOrNull() ?: return null
            return try {
                val frame = bitmapToPixelFrame(bmp)
                templateCache[ref.id] = frame
                frame
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun bitmapToPixelFrame(bitmap: Bitmap): PixelFrame {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return PixelFrame(w, h, pixels)
    }

    /**
     * Detects completely black/uniform frames typical of FLAG_SECURE protected windows.
     */
    private fun isProtectedOrBlankFrame(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 16 || h < 16) return true
        val stepX = (w / 12).coerceAtLeast(1)
        val stepY = (h / 12).coerceAtLeast(1)
        var nonBlackCount = 0
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                if (r > 6 || g > 6 || b > 6) {
                    nonBlackCount++
                    if (nonBlackCount >= 3) return false
                }
                x += stepX
            }
            y += stepY
        }
        return true
    }

    private suspend fun runAiSmartClickLoop(generation: Long) {
        val app = com.aiautoclicker.AiAutoClickerApp.instance
        val keyStore = app.aiKeyStore
        val limiter = app.aiRateLimiter
        var lastAiSig: IntArray? = null
        var lastGoalUsed = ""
        var lastSeenPkg = ""
        var cachedReusableText = ""
        var cachedMissCount = 0
        var lastTapAtMs = 0L
        var lastTappedNorm = ""
        var lastTapX = -1
        var lastTapY = -1
        var sameTargetTapCount = 0

        val blockedChooserPkgs = setOf(
            "android",
            "com.android.vending",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.intentresolver",
            context.packageName
        )
        val unsafeFastWords = setOf(
            "install", "download", "buy", "purchase", "pay", "upi", "otp",
            "password", "uninstall", "delete", "sponsored", "advertisement",
            "chrome", "brave", "firefox", "cancel", "open with", "remember my choice"
        )

        fun clearFastCache() {
            cachedReusableText = ""
            cachedMissCount = 0
            lastTappedNorm = ""
            sameTargetTapCount = 0
        }

        RuntimeState.updateDiagnostics {
            it.copy(
                lastAction = "AI Smart Click",
                statusMessage = "AI Smart Click ready",
                source = "AI"
            )
        }

        while (RuntimeState.canExecuteTap(generation) && scope.isActive) {
            val s = RuntimeState.settings.value
            val adActive = com.adskipper.universal.Engine.isAdSessionActive() ||
                (s.autoSkipEnabled && RuntimeState.adDetectedActive.value) ||
                (s.runMode == com.aiautoclicker.core.AppRunMode.BOTH_AUTO && RuntimeState.adDetectedActive.value)
            if (adActive) {
                clearFastCache()
                RuntimeState.clearHighlights()
                delay(220L)
                continue
            }

            // Never click inside system choosers ("Open with"), Play Store, installers, Clicxy, or fullscreen ad SDK activities
            val fgPkg = AutoClickerAccessibilityService.lastPkg
            val fgClass = AutoClickerAccessibilityService.lastClass
            if (fgPkg.isNotEmpty() && fgPkg != lastSeenPkg) {
                if (lastSeenPkg.isNotEmpty()) {
                    // Foreground app changed — drop cached fast-tap text so we never tap it in another app/ad
                    clearFastCache()
                    lastAiSig = null
                    RuntimeState.clearHighlights()
                }
                lastSeenPkg = fgPkg
            }
            if (fgPkg in blockedChooserPkgs ||
                com.adskipper.universal.AdContext.hasFullscreenSdkActivity(fgClass)
            ) {
                clearFastCache()
                RuntimeState.clearHighlights()
                RuntimeState.setAiStatusSummary(
                    if (fgPkg == "android" || fgPkg == "com.android.intentresolver") "AI paused on system chooser"
                    else if (fgPkg == "com.android.vending") "AI paused on Play Store"
                    else "AI paused (ad/protected screen)"
                )
                delay(450L)
                continue
            }

            if (!s.aiEnabled || !keyStore.hasApiKey()) {
                RuntimeState.setAiStatusSummary("AI Smart Click needs API key in Settings")
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "Missing AI key",
                        statusMessage = "Enable Gemini AI & save free API key in Settings",
                        source = "AI"
                    )
                }
                delay(900L)
                continue
            }
            val goal = s.aiSmartClickPrompt.trim()
            if (goal.isEmpty()) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "Empty AI goal",
                        statusMessage = "Enter what AI should tap on the main screen",
                        source = "AI"
                    )
                }
                delay(900L)
                continue
            }
            if (goal != lastGoalUsed) {
                lastGoalUsed = goal
                clearFastCache()
                lastAiSig = null
            }

            // Enforce minimum post-tap cooldown so animated/slow screens never get double-clicked rapidly
            val elapsedSinceTap = System.currentTimeMillis() - lastTapAtMs
            if (lastTapAtMs > 0L && elapsedSinceTap < 900L) {
                delay((900L - elapsedSinceTap).coerceIn(120L, 450L))
                continue
            }

            val captureSvc = ScreenCaptureService.instance
            if (captureSvc == null || !RuntimeState.screenCaptureActive.value) {
                RuntimeState.updateDiagnostics {
                    it.copy(
                        lastAction = "Waiting for capture",
                        statusMessage = "Grant screen capture permission for AI Smart Click",
                        source = "AI"
                    )
                }
                delay(600L)
                continue
            }
            val cap = captureSvc.captureFrameInfo(hideOverlaysTemporarily = false)
            if (cap == null) {
                delay(280L)
                continue
            }
            try {
                if (isProtectedOrBlankFrame(cap.bitmap)) {
                    RuntimeState.clearHighlights()
                    delay(400L)
                    continue
                }
                val sig = computeSmallSignature(cap.bitmap)
                val sameScreen = lastAiSig?.let { signatureDiff(sig, it) < 5.0f } == true
                if (sameScreen) {
                    delay(220L)
                    continue
                }

                // FAST PATH: Only reuse a cached Gemini button label when it matches STRICTLY (92%+),
                // isn't on an ad/forbidden screen, and respects a safe cooldown against rapid misclicks!
                if (cachedReusableText.isNotBlank() && cachedMissCount < 2) {
                    val full = ocrEngine.recognizeFull(cap.bitmap, scaleX = cap.scaleX, scaleY = cap.scaleY)
                    if (!RuntimeState.canExecuteTap(generation)) return

                    val ocrTexts = full.lines.map { it.text.take(80) }
                    val adCtx = AdContextAnalyzer.score(
                        texts = ocrTexts,
                        viewIds = emptyList(),
                        sdkHint = false,
                        windowClass = fgClass,
                        hasCountdown = ocrTexts.any { SkipTextClassifier.classifyWithContext(it, false, false).kind == SkipTextClassifier.Kind.COUNTDOWN },
                        stickyAfterTap = false
                    )
                    if (adCtx.score >= 0.55f || adCtx.hasCountdown) {
                        clearFastCache()
                        RuntimeState.clearHighlights()
                        RuntimeState.setAiStatusSummary("AI paused — ad detected on screen")
                        delay(450L)
                        continue
                    }

                    val normCached = TextMatcher.normalize(cachedReusableText)
                    val match = TextMatcher.findMatch(
                        targetText = cachedReusableText,
                        screenElements = full.elements,
                        excludedRects = RuntimeState.overlayExclusionRects.value,
                        thresholdPercent = 92
                    )
                    val safeMatch = (match as? TextMatchResult.Matched)?.takeIf { m ->
                        val candNorm = m.candidate.normalizedText
                        val lenOk = abs(candNorm.length - normCached.length) <= 2
                        val notUnsafe = unsafeFastWords.none { bad -> candNorm.contains(bad) } &&
                            !AdContextAnalyzer.isForbiddenActionLabel(m.candidate.text)
                        lenOk && notUnsafe
                    }

                    if (safeMatch != null) {
                        val cx = safeMatch.candidate.bounds.centerX()
                        val cy = safeMatch.candidate.bounds.centerY()
                        val nowWall = System.currentTimeMillis()
                        val sameSpot = lastTappedNorm == normCached &&
                            lastTapX >= 0 && lastTapY >= 0 &&
                            abs(cx - lastTapX) < 60 && abs(cy - lastTapY) < 60

                        if (sameSpot && nowWall - lastTapAtMs < 1400L) {
                            delay(240L)
                            continue
                        }
                        if (sameSpot && sameTargetTapCount >= 2) {
                            // Button stayed unchanged after 2 taps — stop hammering it & re-ask Gemini!
                            clearFastCache()
                            RuntimeState.clearHighlights()
                            RuntimeState.setAiStatusSummary("Fast-tap paused — re-verifying with AI")
                        } else {
                            cachedMissCount = 0
                            lastAiSig = sig
                            RuntimeState.setHighlights(
                                listOf(HighlightBox(safeMatch.candidate.bounds, if (s.ocrTestMode) "TEST FAST: $cachedReusableText" else "⚡ $cachedReusableText", s.ocrTestMode))
                            )
                            if (s.ocrTestMode) {
                                RuntimeState.setAiStatusSummary("⚡ Fast match '$cachedReusableText' (0 AI call)")
                                delay(380L)
                                RuntimeState.clearHighlights()
                            } else {
                                // Re-verify foreground app didn't flip to an ad/chooser right before dispatching tap
                                val latestPkg = AutoClickerAccessibilityService.lastPkg
                                val latestCls = AutoClickerAccessibilityService.lastClass
                                val safeNow = latestPkg !in blockedChooserPkgs &&
                                    !com.adskipper.universal.AdContext.hasFullscreenSdkActivity(latestCls) &&
                                    !com.adskipper.universal.Engine.isAdSessionActive()
                                val tapped = if (safeNow) {
                                    AutoClickerAccessibilityService.instance?.performTap(
                                        x = cx.toFloat(),
                                        y = cy.toFloat(),
                                        durationMs = s.tapDurationMs,
                                        expectedGeneration = generation
                                    ) == true
                                } else false

                                if (tapped) {
                                    val tNow = System.currentTimeMillis()
                                    lastTapAtMs = tNow
                                    sameTargetTapCount = if (sameSpot) sameTargetTapCount + 1 else 1
                                    lastTappedNorm = normCached
                                    lastTapX = cx
                                    lastTapY = cy
                                }
                                RuntimeState.setAiStatusSummary(
                                    if (tapped) "⚡ Fast tap '$cachedReusableText'"
                                    else if (!safeNow) "Fast-tap blocked (ad/chooser)"
                                    else "Tap cancelled"
                                )
                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = goal,
                                        candidateText = safeMatch.candidate.text,
                                        similarity = safeMatch.candidate.similarity,
                                        tapX = cx,
                                        tapY = cy,
                                        isTestMode = false,
                                        lastAction = if (tapped) "AI-Fast tap ($cx, $cy)" else "Tap cancelled",
                                        statusMessage = "Guarded cached tap",
                                        timestamp = System.currentTimeMillis(),
                                        source = "AI-FAST"
                                    )
                                }
                                delay(320L)
                                RuntimeState.clearHighlights()
                            }
                            continue
                        }
                    } else {
                        cachedMissCount++
                        if (cachedMissCount >= 2) {
                            clearFastCache()
                        }
                        RuntimeState.clearHighlights()
                    }
                }

                val wallNow = System.currentTimeMillis()
                val gate = limiter.canCall(wallNow, s.aiMinCooldownSec, keyStore.getCallsToday(), s.aiDailyCallLimit)
                if (gate != null) {
                    RuntimeState.setAiStatusSummary("AI waiting: $gate")
                    delay(if (gate == "Cooldown") 180L else 1200L)
                    continue
                }

                RuntimeState.setAiStatusSummary("AI scanning...")
                val res = com.aiautoclicker.ai.GeminiVisionClient.findSmartClickTarget(
                    bitmap = cap.bitmap,
                    userGoal = goal,
                    apiKey = keyStore.getApiKey(),
                    modelId = s.aiModelId
                )
                if (!RuntimeState.canExecuteTap(generation)) return

                when (res) {
                    is com.aiautoclicker.ai.AiCallResult.Success -> {
                        val t = res.value
                        keyStore.recordCall()
                        limiter.markCalled(wallNow)
                        lastAiSig = sig
                        val matchNorm = TextMatcher.normalize(t.matchText)
                        val matchSafe = t.reusable &&
                            matchNorm.length >= 3 &&
                            unsafeFastWords.none { bad -> matchNorm.contains(bad) } &&
                            !AdContextAnalyzer.isForbiddenActionLabel(t.matchText)
                        if (matchSafe) {
                            cachedReusableText = t.matchText
                            cachedMissCount = 0
                        } else {
                            clearFastCache()
                        }
                        val pt = t.toPixelPoint(cap.realWidth, cap.realHeight)
                        if (t.found && pt != null) {
                            val (tx, ty) = pt
                            val hitsOverlay = RuntimeState.overlayExclusionRects.value.any { it.containsPoint(tx, ty) }
                            val rect = PixelRect(
                                (tx - 32).coerceAtLeast(0),
                                (ty - 32).coerceAtLeast(0),
                                (tx + 32).coerceAtMost(cap.realWidth),
                                (ty + 32).coerceAtMost(cap.realHeight)
                            )
                            RuntimeState.setHighlights(
                                listOf(HighlightBox(rect, if (s.ocrTestMode) "TEST AI: ${t.label}" else "AI: ${t.label}", s.ocrTestMode))
                            )
                            if (hitsOverlay) {
                                RuntimeState.setAiStatusSummary("AI refused (over Clicxy menu)")
                                delay(260L)
                                RuntimeState.clearHighlights()
                            } else if (s.ocrTestMode) {
                                RuntimeState.setAiStatusSummary("AI TEST → ${t.label} ($tx,$ty)")
                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = goal,
                                        candidateText = t.label,
                                        similarity = t.confidence * 100f,
                                        tapX = tx,
                                        tapY = ty,
                                        isTestMode = true,
                                        lastAction = "TEST AI ($tx, $ty)",
                                        statusMessage = t.reason,
                                        timestamp = System.currentTimeMillis(),
                                        source = "AI"
                                    )
                                }
                                delay(420L)
                                RuntimeState.clearHighlights()
                            } else {
                                val latestPkg = AutoClickerAccessibilityService.lastPkg
                                val latestCls = AutoClickerAccessibilityService.lastClass
                                val safeNow = latestPkg !in blockedChooserPkgs &&
                                    !com.adskipper.universal.AdContext.hasFullscreenSdkActivity(latestCls) &&
                                    !com.adskipper.universal.Engine.isAdSessionActive()
                                val tapped = if (safeNow) {
                                    AutoClickerAccessibilityService.instance?.performTap(
                                        x = tx.toFloat(),
                                        y = ty.toFloat(),
                                        durationMs = s.tapDurationMs,
                                        expectedGeneration = generation
                                    ) == true
                                } else false

                                if (tapped) {
                                    lastTapAtMs = System.currentTimeMillis()
                                    val lblNorm = TextMatcher.normalize(t.label)
                                    val sameSpot = lastTappedNorm == lblNorm && abs(tx - lastTapX) < 60 && abs(ty - lastTapY) < 60
                                    sameTargetTapCount = if (sameSpot) sameTargetTapCount + 1 else 1
                                    lastTappedNorm = lblNorm
                                    lastTapX = tx
                                    lastTapY = ty
                                }
                                RuntimeState.setAiStatusSummary(
                                    if (tapped) (if (matchSafe) "AI tapped '${t.label}' (cached ⚡)" else "AI tapped '${t.label}'")
                                    else if (!safeNow) "AI tap blocked (ad/chooser)"
                                    else "AI tap cancelled"
                                )
                                RuntimeState.updateDiagnostics {
                                    it.copy(
                                        targetText = goal,
                                        candidateText = t.label,
                                        similarity = t.confidence * 100f,
                                        tapX = tx,
                                        tapY = ty,
                                        isTestMode = false,
                                        lastAction = if (tapped) "AI tap ($tx, $ty)" else "Tap cancelled",
                                        statusMessage = t.reason,
                                        timestamp = System.currentTimeMillis(),
                                        source = "AI"
                                    )
                                }
                                delay(320L)
                                RuntimeState.clearHighlights()
                            }
                        } else {
                            RuntimeState.clearHighlights()
                            RuntimeState.setAiStatusSummary("AI: Target not found (${t.reason})")
                            RuntimeState.updateDiagnostics {
                                it.copy(
                                    targetText = goal,
                                    candidateText = "",
                                    similarity = 0f,
                                    tapX = -1,
                                    tapY = -1,
                                    lastAction = "AI: no target",
                                    statusMessage = t.reason,
                                    timestamp = System.currentTimeMillis(),
                                    source = "AI"
                                )
                            }
                        }
                    }
                    is com.aiautoclicker.ai.AiCallResult.RateLimited -> {
                        limiter.markRateLimited(wallNow, res.retryAfterMs)
                        RuntimeState.clearHighlights()
                        RuntimeState.setAiStatusSummary("AI 429 — paused 60s")
                        delay(1500L)
                    }
                    is com.aiautoclicker.ai.AiCallResult.Error -> {
                        RuntimeState.clearHighlights()
                        RuntimeState.setAiStatusSummary("AI err: ${res.message.take(36)}")
                        delay(900L)
                    }
                }
                delay(260L)
            } finally {
                cap.bitmap.recycle()
            }
        }
        RuntimeState.clearHighlights()
    }

    private fun computeSmallSignature(bmp: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bmp, 12, 24, true)
        val px = IntArray(12 * 24)
        small.getPixels(px, 0, 12, 0, 0, 12, 24)
        if (small !== bmp) small.recycle()
        val out = IntArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            out[i] = ((((c shr 16) and 0xFF) * 299) + (((c shr 8) and 0xFF) * 587) + ((c and 0xFF) * 114)) / 1000
        }
        return out
    }

    private fun signatureDiff(a: IntArray, b: IntArray): Float {
        val n = min(a.size, b.size)
        if (n == 0) return 0f
        var sum = 0L
        for (i in 0 until n) sum += abs(a[i] - b[i])
        return sum.toFloat() / n
    }

    fun release() {
        shutdownAll()
        ocrEngine.close()
    }
}
