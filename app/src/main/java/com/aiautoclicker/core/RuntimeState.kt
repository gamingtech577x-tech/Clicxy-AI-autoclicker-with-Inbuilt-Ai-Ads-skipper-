package com.aiautoclicker.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Shared reactive runtime state between Activities, Floating Toolbar, Overlays,
 * ScreenCaptureService, AccessibilityService, and AutomationEngine.
 *
 * The monotonic [generationToken] guarantees that paused/stopped/exited runs
 * immediately invalidate any in-flight OCR or template matching callbacks so
 * delayed or stale callbacks can never trigger runaway taps.
 */
object RuntimeState {

    private val _automationState = MutableStateFlow(AutomationState.STOPPED)
    val automationState: StateFlow<AutomationState> = _automationState.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _overlayMenuVisible = MutableStateFlow(false)
    val overlayMenuVisible: StateFlow<Boolean> = _overlayMenuVisible.asStateFlow()

    private val _screenCaptureActive = MutableStateFlow(false)
    val screenCaptureActive: StateFlow<Boolean> = _screenCaptureActive.asStateFlow()

    private val _selectionActive = MutableStateFlow(false)
    val selectionActive: StateFlow<Boolean> = _selectionActive.asStateFlow()

    private val _tapMarkersVisible = MutableStateFlow(false)
    val tapMarkersVisible: StateFlow<Boolean> = _tapMarkersVisible.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _targetAreas = MutableStateFlow<List<TargetArea>>(emptyList())
    val targetAreas: StateFlow<List<TargetArea>> = _targetAreas.asStateFlow()

    private val _macros = MutableStateFlow<List<Macro>>(emptyList())
    val macros: StateFlow<List<Macro>> = _macros.asStateFlow()

    private val _skipReferences = MutableStateFlow<List<SkipReference>>(emptyList())
    val skipReferences: StateFlow<List<SkipReference>> = _skipReferences.asStateFlow()

    private val _diagnostics = MutableStateFlow(DiagnosticSnapshot())
    val diagnostics: StateFlow<DiagnosticSnapshot> = _diagnostics.asStateFlow()

    private val _highlights = MutableStateFlow<List<HighlightBox>>(emptyList())
    val highlights: StateFlow<List<HighlightBox>> = _highlights.asStateFlow()

    private val _overlayExclusionRects = MutableStateFlow<List<PixelRect>>(emptyList())
    val overlayExclusionRects: StateFlow<List<PixelRect>> = _overlayExclusionRects.asStateFlow()

    private val _adDetectedActive = MutableStateFlow(false)
    val adDetectedActive: StateFlow<Boolean> = _adDetectedActive.asStateFlow()

    private val _pausedForAd = MutableStateFlow(false)
    val pausedForAd: StateFlow<Boolean> = _pausedForAd.asStateFlow()

    private val _adGuardWatching = MutableStateFlow(false)
    val adGuardWatching: StateFlow<Boolean> = _adGuardWatching.asStateFlow()

    private val _aiStatusSummary = MutableStateFlow("AI Off (local mode)")
    val aiStatusSummary: StateFlow<String> = _aiStatusSummary.asStateFlow()

    private val _aiCallsToday = MutableStateFlow(0)
    val aiCallsToday: StateFlow<Int> = _aiCallsToday.asStateFlow()

    private val _trackedTargets = MutableStateFlow<List<com.aiautoclicker.automation.TrackedTarget>>(emptyList())
    val trackedTargets: StateFlow<List<com.aiautoclicker.automation.TrackedTarget>> = _trackedTargets.asStateFlow()

    private val _automationRules = MutableStateFlow<List<com.aiautoclicker.automation.AutomationRule>>(emptyList())
    val automationRules: StateFlow<List<com.aiautoclicker.automation.AutomationRule>> = _automationRules.asStateFlow()

    private val _automationHistory = MutableStateFlow<List<com.aiautoclicker.automation.AutomationEvent>>(emptyList())
    val automationHistory: StateFlow<List<com.aiautoclicker.automation.AutomationEvent>> = _automationHistory.asStateFlow()

    private val _activeWorkflow = MutableStateFlow<com.aiautoclicker.automation.AutomationWorkflow?>(null)
    val activeWorkflow: StateFlow<com.aiautoclicker.automation.AutomationWorkflow?> = _activeWorkflow.asStateFlow()

    private val _macroStepStatuses = MutableStateFlow<Map<String, String>>(emptyMap())
    val macroStepStatuses: StateFlow<Map<String, String>> = _macroStepStatuses.asStateFlow()

    private val _pendingAmbiguityMessage = MutableStateFlow<String?>(null)
    val pendingAmbiguityMessage: StateFlow<String?> = _pendingAmbiguityMessage.asStateFlow()

    private val _inAppAlerts = MutableStateFlow<List<com.aiautoclicker.automation.InAppAlert>>(emptyList())
    val inAppAlerts: StateFlow<List<com.aiautoclicker.automation.InAppAlert>> = _inAppAlerts.asStateFlow()

    private val _aiSmartGoals = MutableStateFlow<List<com.aiautoclicker.automation.AiSmartGoal>>(emptyList())
    val aiSmartGoals: StateFlow<List<com.aiautoclicker.automation.AiSmartGoal>> = _aiSmartGoals.asStateFlow()

    fun setAdDetectedActive(active: Boolean) {
        _adDetectedActive.value = active
    }

    fun setPausedForAd(paused: Boolean) {
        _pausedForAd.value = paused
    }

    fun setAdGuardWatching(watching: Boolean) {
        _adGuardWatching.value = watching
    }

    fun setAiStatusSummary(summary: String) {
        _aiStatusSummary.value = summary
    }

    fun setAiCallsToday(count: Int) {
        _aiCallsToday.value = count
    }

    fun setTrackedTargets(list: List<com.aiautoclicker.automation.TrackedTarget>) {
        _trackedTargets.value = list
    }

    fun setAutomationRules(list: List<com.aiautoclicker.automation.AutomationRule>) {
        _automationRules.value = list
    }

    fun setAutomationHistory(list: List<com.aiautoclicker.automation.AutomationEvent>) {
        _automationHistory.value = list
    }

    fun setActiveWorkflow(wf: com.aiautoclicker.automation.AutomationWorkflow?) {
        _activeWorkflow.value = wf
    }

    fun updateMacroStepStatus(actionId: String, status: String) {
        val next = _macroStepStatuses.value.toMutableMap()
        next[actionId] = status
        _macroStepStatuses.value = next
    }

    fun clearMacroStepStatuses() {
        _macroStepStatuses.value = emptyMap()
    }

    fun setPendingAmbiguityMessage(msg: String?) {
        _pendingAmbiguityMessage.value = msg
    }

    fun postInAppAlert(alert: com.aiautoclicker.automation.InAppAlert) {
        val next = ArrayList<com.aiautoclicker.automation.InAppAlert>(40)
        next.add(alert)
        for (item in _inAppAlerts.value) {
            if (next.size >= 40) break
            next.add(item)
        }
        _inAppAlerts.value = next
    }

    fun markAllAlertsRead() {
        _inAppAlerts.value = _inAppAlerts.value.map { it.copy(read = true) }
    }

    fun clearInAppAlerts() {
        _inAppAlerts.value = emptyList()
    }

    fun setAiSmartGoals(goals: List<com.aiautoclicker.automation.AiSmartGoal>) {
        _aiSmartGoals.value = goals
    }

    /**
     * Incremented whenever automation pauses, stops, exits, loses capture, or loses
     * accessibility. Every tap checks [canExecuteTap] with the token captured before
     * starting the OCR/matching work.
     */
    private val generationToken = AtomicLong(0L)
    private val autoSkipGenerationToken = AtomicLong(0L)

    @Volatile
    var toolbarOverlayRect: PixelRect? = null

    private val excludedRectMap = LinkedHashMap<String, PixelRect>()

    /** Callbacks registered by overlay windows so capture can temporarily hide them. */
    private val visibilityCallbacks = CopyOnWriteArrayList<(Boolean) -> Unit>()

    fun currentGeneration(): Long = generationToken.get()
    fun bumpGeneration(): Long = generationToken.incrementAndGet()

    fun currentAutoSkipGeneration(): Long = autoSkipGenerationToken.get()
    fun bumpAutoSkipGeneration(): Long = autoSkipGenerationToken.incrementAndGet()

    fun canExecuteTap(expectedGeneration: Long): Boolean {
        return _automationState.value == AutomationState.RUNNING &&
            generationToken.get() == expectedGeneration &&
            _accessibilityConnected.value
    }

    fun canExecuteAutoSkipTap(expectedAutoSkipGen: Long): Boolean {
        return _settings.value.autoSkipEnabled &&
            autoSkipGenerationToken.get() == expectedAutoSkipGen &&
            _accessibilityConnected.value &&
            !_selectionActive.value
    }

    fun setAutomationState(state: AutomationState) {
        if (state != AutomationState.RUNNING) {
            bumpGeneration()
        }
        _automationState.value = state
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
        if (!connected) {
            bumpGeneration()
            bumpAutoSkipGeneration()
            if (_automationState.value == AutomationState.RUNNING) {
                _automationState.value = AutomationState.STOPPED
                updateDiagnostics {
                    it.copy(
                        lastAction = "Accessibility disconnected",
                        statusMessage = "Accessibility service disconnected"
                    )
                }
            }
        }
    }

    fun setOverlayMenuVisible(visible: Boolean) {
        _overlayMenuVisible.value = visible
        if (!visible) {
            removeExclusionRect("toolbar")
        }
    }

    fun setScreenCaptureActive(active: Boolean) {
        _screenCaptureActive.value = active
        if (!active) {
            bumpGeneration()
            bumpAutoSkipGeneration()
        }
    }

    fun setSelectionActive(active: Boolean) {
        _selectionActive.value = active
        if (!active) {
            removeExclusionRect("selection")
        }
    }

    fun setTapMarkersVisible(visible: Boolean) {
        _tapMarkersVisible.value = visible
    }

    fun setSettings(settings: AppSettings) {
        val prevAutoSkip = _settings.value.autoSkipEnabled
        _settings.value = settings
        if (!settings.autoSkipEnabled && prevAutoSkip) {
            bumpAutoSkipGeneration()
            updateDiagnostics {
                it.copy(
                    autoSkipStatus = AutoSkipStatus.DISABLED,
                    autoSkipDetail = "Disabled",
                    autoSkipConfidence = 0f,
                    autoSkipRect = null,
                    autoSkipSource = ""
                )
            }
        } else if (settings.autoSkipEnabled && !prevAutoSkip) {
            bumpAutoSkipGeneration()
        }
    }

    fun setTargetAreas(areas: List<TargetArea>) {
        _targetAreas.value = areas
    }

    fun setMacros(macros: List<Macro>) {
        _macros.value = macros
    }

    fun setSkipReferences(refs: List<SkipReference>) {
        _skipReferences.value = refs
    }

    fun updateDiagnostics(transform: (DiagnosticSnapshot) -> DiagnosticSnapshot) {
        _diagnostics.update(transform)
    }

    fun setHighlights(boxes: List<HighlightBox>) {
        _highlights.value = boxes
    }

    fun clearHighlights() {
        _highlights.value = emptyList()
    }

    @Synchronized
    fun setExclusionRect(key: String, rect: PixelRect?) {
        if (rect == null || rect.isEmpty()) {
            excludedRectMap.remove(key)
        } else {
            excludedRectMap[key] = rect
        }
        if (key == "toolbar") {
            toolbarOverlayRect = rect
        }
        _overlayExclusionRects.value = excludedRectMap.values.toList()
    }

    @Synchronized
    fun removeExclusionRect(key: String) {
        excludedRectMap.remove(key)
        if (key == "toolbar") {
            toolbarOverlayRect = null
        }
        _overlayExclusionRects.value = excludedRectMap.values.toList()
    }

    @Synchronized
    fun clearAllExclusionRects() {
        excludedRectMap.clear()
        toolbarOverlayRect = null
        _overlayExclusionRects.value = emptyList()
    }

    fun registerOverlayVisibilityCallback(cb: (Boolean) -> Unit) {
        visibilityCallbacks.addIfAbsent(cb)
    }

    fun unregisterOverlayVisibilityCallback(cb: (Boolean) -> Unit) {
        visibilityCallbacks.remove(cb)
    }

    fun setAllOverlaysTemporarilyHidden(hidden: Boolean) {
        val visible = !hidden
        for (cb in visibilityCallbacks) {
            runCatching { cb(visible) }
        }
    }
}
