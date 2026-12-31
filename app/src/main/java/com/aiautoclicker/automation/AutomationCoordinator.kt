package com.aiautoclicker.automation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.core.AppRepository
import com.aiautoclicker.core.AutomationState
import com.aiautoclicker.core.HighlightBox
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.SkipReference
import com.aiautoclicker.engine.GeometryUtils
import com.aiautoclicker.engine.OcrEngine
import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.service.AutoClickerAccessibilityService
import com.aiautoclicker.service.ScreenCaptureService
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

/**
 * Central asynchronous coordinator unifying all 5 upgraded automation engines while reusing
 * the existing [ScreenCaptureService], [AutoClickerAccessibilityService], and single [OcrEngine].
 *
 * All heavy work runs off the main thread. Zero duplicate Accessibility or capture services!
 */
class AutomationCoordinator(
    private val context: Context,
    private val repository: AppRepository,
    private val sharedOcrEngine: OcrEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val recoveryEngine = ErrorRecoveryEngine()

    private var activeJob: Job? = null
    private val templateCache = LinkedHashMap<String, PixelFrame>()

    fun recordEvent(
        source: String,
        actionName: String,
        detectionResult: String,
        confidence: Float? = null,
        status: EventStatus,
        recoveryAttempt: Int = 0,
        finalResult: String
    ) {
        if (!RuntimeState.settings.value.historyLoggingEnabled) return
        val ev = AutomationEvent(
            source = source,
            actionName = actionName,
            detectionResult = detectionResult,
            confidence = confidence,
            status = status,
            recoveryAttempt = recoveryAttempt,
            finalResult = finalResult
        )
        val updated = repository.appendHistory(ev)
        RuntimeState.setAutomationHistory(updated)
    }

    private fun recoverySettings(): RecoverySettings {
        val s = RuntimeState.settings.value
        return RecoverySettings(
            maxRetries = s.recoveryMaxRetries,
            retryIntervalMs = s.recoveryRetryIntervalMs,
            maxWaitMs = s.recoveryMaxWaitMs,
            autoPauseOnFailure = s.recoveryAutoPause,
            notifyOnError = s.recoveryNotifyOnError,
            logRecoveryAttempts = s.recoveryLogAttempts
        )
    }

    fun stopActiveJob() {
        activeJob?.cancel()
        activeJob = null
        recoveryEngine.reset()
        RuntimeState.clearHighlights()
    }

    /**
     * Scans the current live screen once for a [TrackedTarget] using the shared [OcrEngine],
     * [TemplateMatcher], or existing Gemini Vision client — updates target coordinates & overlay!
     */
    suspend fun scanTargetOnce(target: TrackedTarget): TrackResult {
        if (!RuntimeState.settings.value.dynamicTrackingEnabled) {
            return TrackResult.NotFound("Dynamic Tracking is switched OFF")
        }
        val capSvc = ScreenCaptureService.instance
        if (capSvc == null || !RuntimeState.screenCaptureActive.value) {
            return TrackResult.NotFound("Grant Screen Capture permission first")
        }
        val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false)
            ?: return TrackResult.NotFound("No screen frame available")

        return try {
            val res = when (target.method) {
                TrackingMethod.MANUAL_REGION -> DynamicElementTracker.trackManualRegion(target, cap.realWidth, cap.realHeight)
                TrackingMethod.OCR_TEXT -> {
                    val ocr = sharedOcrEngine.recognizeFull(cap.bitmap, scaleX = cap.scaleX, scaleY = cap.scaleY)
                    DynamicElementTracker.trackByOcr(
                        target = target,
                        elements = ocr.elements,
                        screenW = cap.realWidth,
                        screenH = cap.realHeight,
                        excludedRects = RuntimeState.overlayExclusionRects.value
                    )
                }
                TrackingMethod.IMAGE_TEMPLATE -> {
                    val ref = findReference(target.templateRefId)
                    val tpl = ref?.let { loadTemplate(it) }
                    if (tpl == null) {
                        TrackResult.NotFound("Saved image template not found")
                    } else {
                        DynamicElementTracker.trackByTemplate(
                            target = target,
                            screen = bitmapToPixelFrame(cap.bitmap),
                            template = tpl,
                            screenW = cap.realWidth,
                            screenH = cap.realHeight,
                            scaleX = cap.scaleX,
                            scaleY = cap.scaleY
                        )
                    }
                }
                TrackingMethod.AI_VISION -> {
                    val s = RuntimeState.settings.value
                    val keyStore = AiAutoClickerApp.instance.aiKeyStore
                    if (!s.aiEnabled || !keyStore.hasApiKey()) {
                        TrackResult.NotFound("Enable Gemini AI & save key in Settings first")
                    } else {
                        val aiRes = com.aiautoclicker.ai.GeminiVisionClient.findSmartClickTarget(
                            bitmap = cap.bitmap,
                            userGoal = target.aiPrompt.ifBlank { target.textQuery.ifBlank { target.name } },
                            apiKey = keyStore.getApiKey(),
                            modelId = s.aiModelId
                        )
                        when (aiRes) {
                            is com.aiautoclicker.ai.AiCallResult.Success -> {
                                keyStore.recordCall()
                                val t = aiRes.value
                                val pt = t.toPixelPoint(cap.realWidth, cap.realHeight)
                                if (t.found && pt != null) {
                                    val half = 34
                                    val rect = com.aiautoclicker.core.PixelRect(
                                        (pt.first - half).coerceAtLeast(0),
                                        (pt.second - half).coerceAtLeast(0),
                                        (pt.first + half).coerceAtMost(cap.realWidth),
                                        (pt.second + half).coerceAtMost(cap.realHeight)
                                    )
                                    val norm = DynamicElementTracker.toNormalized(rect, cap.realWidth, cap.realHeight)
                                    TrackResult.Found(
                                        TrackCandidate(t.label, rect, norm, t.confidence, TrackingMethod.AI_VISION, t.reason),
                                        moved = DynamicElementTracker.hasMoved(target.lastNormRect, norm)
                                    )
                                } else {
                                    TrackResult.NotFound(t.reason)
                                }
                            }
                            is com.aiautoclicker.ai.AiCallResult.RateLimited -> TrackResult.NotFound(aiRes.message)
                            is com.aiautoclicker.ai.AiCallResult.Error -> TrackResult.NotFound(aiRes.message)
                        }
                    }
                }
            }

            // Persist latest coordinates & show bounding box in floating overlay
            when (res) {
                is TrackResult.Found -> {
                    val updated = target.copy(
                        lastNormRect = res.candidate.normRect,
                        lastConfidence = res.candidate.confidence,
                        lastStatus = "${if (res.moved) "Moved" else "Locked"} ${(res.candidate.confidence * 100).toInt()}%",
                        lastSeenAt = System.currentTimeMillis()
                    )
                    RuntimeState.setTrackedTargets(repository.upsertTrackedTarget(updated))
                    RuntimeState.setHighlights(
                        listOf(
                            HighlightBox(
                                rect = res.candidate.rect,
                                label = "${target.name} ${(res.candidate.confidence * 100).toInt()}%${if (res.moved) " [MOVED]" else ""}",
                                isTestMode = false
                            )
                        )
                    )
                    recordEvent(
                        source = "Tracking",
                        actionName = "Track '${target.name}'",
                        detectionResult = res.candidate.reason,
                        confidence = res.candidate.confidence,
                        status = EventStatus.SUCCESS,
                        finalResult = "Locked at (${res.candidate.rect.centerX()},${res.candidate.rect.centerY()})"
                    )
                }
                is TrackResult.Ambiguous -> {
                    val updated = target.copy(lastStatus = "Ambiguous (${res.candidates.size} matches)")
                    RuntimeState.setTrackedTargets(repository.upsertTrackedTarget(updated))
                    RuntimeState.setHighlights(
                        res.candidates.mapIndexed { idx, c ->
                            HighlightBox(c.rect, "#${idx + 1} ${c.label} ${(c.confidence * 100).toInt()}%", isTestMode = true, isAmbiguous = true)
                        }
                    )
                    RuntimeState.setPendingAmbiguityMessage(res.reason)
                    recordEvent(
                        source = "Tracking",
                        actionName = "Track '${target.name}'",
                        detectionResult = res.reason,
                        status = EventStatus.WARNING,
                        finalResult = "Waiting for user selection"
                    )
                }
                is TrackResult.NotFound -> {
                    val updated = target.copy(lastStatus = "Not found: ${res.reason.take(36)}")
                    RuntimeState.setTrackedTargets(repository.upsertTrackedTarget(updated))
                }
            }
            res
        } finally {
            cap.bitmap.recycle()
        }
    }

    /**
     * Executes a validated [AutomationWorkflow] (Feature 2) asynchronously, integrating
     * Dynamic Tracking, Smart OCR, Accessibility gestures, Error Recovery, and History.
     */
    fun runWorkflow(workflow: AutomationWorkflow, onProgress: (AutomationWorkflow) -> Unit = {}) {
        val s = RuntimeState.settings.value
        if (!s.nlAutomationEnabled) {
            onProgress(workflow.copy(warnings = listOf("Natural Language Automation is switched OFF.")))
            return
        }
        val errors = NaturalLanguageParser.validate(workflow)
        if (errors.isNotEmpty()) {
            recordEvent("NL Workflow", workflow.name, "Validation blocked", status = EventStatus.WARNING, finalResult = errors.first())
            onProgress(workflow.copy(warnings = errors))
            return
        }
        if (!RuntimeState.accessibilityConnected.value) {
            val d = recoveryEngine.decide(workflow.id, RecoveryCondition.ACCESSIBILITY_DISCONNECTED, recoverySettings(), s.errorRecoveryEnabled)
            recordEvent("NL Workflow", workflow.name, d.message, status = EventStatus.FAILED, finalResult = d.action.label)
            if (s.recoveryNotifyOnError) AutomationNotifier.notify(context, "Clicxy Recovery", d.message)
            onProgress(workflow.copy(warnings = listOf(d.message)))
            return
        }

        activeJob?.cancel()
        recoveryEngine.reset()
        val gen = RuntimeState.bumpGeneration()
        RuntimeState.setAutomationState(AutomationState.RUNNING)
        val mutableSteps = workflow.steps.map { it.copy(lastStatus = "Pending") }.toMutableList()
        var currentWf = workflow.copy(steps = mutableSteps)
        RuntimeState.setActiveWorkflow(currentWf)
        onProgress(currentWf)

        activeJob = scope.launch {
            try {
                val totalRepeats = workflow.repeatCount.coerceAtLeast(1)
                for (cycle in 1..totalRepeats) {
                    for (i in mutableSteps.indices) {
                        if (!RuntimeState.canExecuteTap(gen) || !isActive) return@launch
                        val step = mutableSteps[i]
                        if (!step.enabled) {
                            mutableSteps[i] = step.copy(lastStatus = "Skipped")
                            currentWf = workflow.copy(steps = mutableSteps.toList())
                            RuntimeState.setActiveWorkflow(currentWf)
                            onProgress(currentWf)
                            continue
                        }
                        mutableSteps[i] = step.copy(lastStatus = "Running ($cycle/$totalRepeats)")
                        currentWf = workflow.copy(steps = mutableSteps.toList())
                        RuntimeState.setActiveWorkflow(currentWf)
                        onProgress(currentWf)

                        val ok = executeWorkflowStep(step, gen)
                        if (!RuntimeState.canExecuteTap(gen)) return@launch

                        if (step.type == WorkflowStepType.STOP_AUTOMATION) {
                            mutableSteps[i] = step.copy(lastStatus = "Stopped")
                            currentWf = workflow.copy(steps = mutableSteps.toList())
                            RuntimeState.setActiveWorkflow(currentWf)
                            onProgress(currentWf)
                            RuntimeState.setAutomationState(AutomationState.STOPPED)
                            recordEvent("NL Workflow", workflow.name, "Stop condition reached", status = EventStatus.STOPPED, finalResult = "Completed stop rule")
                            return@launch
                        }

                        if (ok) {
                            recoveryEngine.recordSuccess(step.id)
                            mutableSteps[i] = step.copy(lastStatus = "Done")
                            currentWf = workflow.copy(steps = mutableSteps.toList())
                            RuntimeState.setActiveWorkflow(currentWf)
                            onProgress(currentWf)
                        } else {
                            val dec = recoveryEngine.decide(
                                stepKey = step.id,
                                condition = RecoveryCondition.TARGET_NOT_FOUND,
                                settings = recoverySettings(),
                                recoveryEnabled = RuntimeState.settings.value.errorRecoveryEnabled
                            )
                            mutableSteps[i] = step.copy(lastStatus = dec.message.take(36))
                            currentWf = workflow.copy(steps = mutableSteps.toList())
                            RuntimeState.setActiveWorkflow(currentWf)
                            onProgress(currentWf)
                            recordEvent(
                                source = "NL Workflow",
                                actionName = step.title,
                                detectionResult = dec.message,
                                status = EventStatus.FAILED,
                                recoveryAttempt = dec.attempt,
                                finalResult = dec.action.label
                            )
                            if (RuntimeState.settings.value.recoveryNotifyOnError) {
                                AutomationNotifier.notify(context, "Workflow paused", dec.message)
                            }
                            RuntimeState.setAutomationState(
                                if (dec.action == RecoveryActionType.PAUSE) AutomationState.PAUSED else AutomationState.STOPPED
                            )
                            return@launch
                        }
                    }
                }
                RuntimeState.setAutomationState(AutomationState.STOPPED)
                RuntimeState.clearHighlights()
                recordEvent("NL Workflow", workflow.name, "All steps completed", status = EventStatus.SUCCESS, finalResult = "Finished ($totalRepeats cycle)")
            } catch (_: CancellationException) {
                // Clean cancellation
            } catch (t: Throwable) {
                RuntimeState.setAutomationState(AutomationState.STOPPED)
                recordEvent("NL Workflow", workflow.name, t.message ?: "Error", status = EventStatus.FAILED, finalResult = "Exception")
            }
        }
    }

    private suspend fun executeWorkflowStep(step: WorkflowStep, gen: Long): Boolean {
        val accSvc = AutoClickerAccessibilityService.instance ?: return false
        val metrics = DisplayHelper.getMetrics(context)
        return when (step.type) {
            WorkflowStepType.MONITOR, WorkflowStepType.COMPLETE, WorkflowStepType.REPEAT, WorkflowStepType.STOP_AUTOMATION -> true
            WorkflowStepType.DELAY -> {
                delay(step.durationMs.coerceIn(100L, 60_000L))
                true
            }
            WorkflowStepType.SWIPE -> {
                accSvc.performSwipe(
                    step.normX * metrics.width,
                    step.normY * metrics.height,
                    step.endNormX * metrics.width,
                    step.endNormY * metrics.height,
                    step.durationMs.coerceIn(150L, 2000L),
                    gen
                )
            }
            WorkflowStepType.LONG_PRESS -> {
                val rect = waitForOcrOrTemplate(step.targetText, step.templateName, step.method, step.timeoutMs, gen)
                    ?: return false
                accSvc.performLongPress(rect.centerX().toFloat(), rect.centerY().toFloat(), step.durationMs.coerceAtLeast(500L), gen)
            }
            WorkflowStepType.DETECT_TARGET, WorkflowStepType.VERIFY_TARGET, WorkflowStepType.WAIT_TEXT -> {
                waitForOcrOrTemplate(step.targetText, step.templateName, step.method, step.timeoutMs, gen) != null
            }
            WorkflowStepType.WAIT_IMAGE -> {
                waitForOcrOrTemplate("", step.templateName, TrackingMethod.IMAGE_TEMPLATE, step.timeoutMs, gen) != null
            }
            WorkflowStepType.TAP_TARGET -> {
                val rect = waitForOcrOrTemplate(step.targetText, step.templateName, step.method, step.timeoutMs, gen)
                    ?: return false
                if (ConditionalRulesEngine.isUnsafeText(step.targetText)) {
                    recordEvent("NL Workflow", step.title, "Blocked unsafe label", status = EventStatus.WARNING, finalResult = "Refused")
                    return false
                }
                val ok = accSvc.performTap(rect.centerX().toFloat(), rect.centerY().toFloat(), RuntimeState.settings.value.tapDurationMs, gen)
                delay(280L)
                RuntimeState.clearHighlights()
                ok
            }
            WorkflowStepType.WAIT_DISAPPEAR, WorkflowStepType.WAIT_LOADING -> {
                val query = step.targetText.ifBlank { "Loading" }
                val start = System.currentTimeMillis()
                while (RuntimeState.canExecuteTap(gen) && System.currentTimeMillis() - start < step.timeoutMs.coerceAtLeast(3_000L)) {
                    val found = scanOcrTargetOnce(query, TrackingMethod.OCR_TEXT)
                    if (found == null) {
                        recordEvent("NL Workflow", step.title, "'$query' is gone", status = EventStatus.SUCCESS, finalResult = "Proceeded")
                        return true
                    }
                    delay(550L)
                }
                false
            }
        }
    }

    private suspend fun waitForOcrOrTemplate(
        targetText: String,
        templateName: String,
        method: TrackingMethod,
        timeoutMs: Long,
        gen: Long
    ): com.aiautoclicker.core.PixelRect? {
        val start = System.currentTimeMillis()
        val key = "${method.name}_${targetText}_$templateName"
        val limit = timeoutMs.coerceIn(2_000L, 120_000L)
        while (RuntimeState.canExecuteTap(gen) && System.currentTimeMillis() - start < limit) {
            val found = if (method == TrackingMethod.IMAGE_TEMPLATE && templateName.isNotBlank()) {
                scanImageTemplateOnce(templateName)
            } else {
                scanOcrTargetOnce(targetText, method)
            }
            if (found != null) {
                if (found is TrackResult.Ambiguous) {
                    val dec = recoveryEngine.decide(key, RecoveryCondition.MULTIPLE_TARGETS, recoverySettings(), RuntimeState.settings.value.errorRecoveryEnabled)
                    RuntimeState.setPendingAmbiguityMessage(dec.message)
                    recordEvent("Tracking", targetText.ifBlank { templateName }, dec.message, status = EventStatus.WARNING, finalResult = "Ambiguous — halted")
                    return null
                }
                if (found is TrackResult.Found) {
                    recoveryEngine.recordSuccess(key)
                    RuntimeState.setHighlights(listOf(HighlightBox(found.candidate.rect, "${found.candidate.label} ${(found.candidate.confidence * 100).toInt()}%", false)))
                    recordEvent("Tracking", targetText.ifBlank { templateName }, found.candidate.reason, found.candidate.confidence, EventStatus.SUCCESS, finalResult = "Verified")
                    return found.candidate.rect
                }
            }
            val dec = recoveryEngine.decide(key, RecoveryCondition.TARGET_NOT_FOUND, recoverySettings(), RuntimeState.settings.value.errorRecoveryEnabled)
            if (RuntimeState.settings.value.recoveryLogAttempts && dec.attempt > 0) {
                recordEvent("Recovery", targetText.ifBlank { templateName }, dec.message, status = EventStatus.RECOVERY, recoveryAttempt = dec.attempt, finalResult = dec.action.label)
            }
            if (dec.action == RecoveryActionType.PAUSE || dec.action == RecoveryActionType.STOP) {
                return null
            }
            delay(dec.waitMs.coerceAtLeast(350L))
        }
        return null
    }

    private suspend fun scanOcrTargetOnce(query: String, method: TrackingMethod): TrackResult? {
        if (query.isBlank()) return null
        val capSvc = ScreenCaptureService.instance ?: return null
        val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false) ?: return null
        return try {
            val ocr = sharedOcrEngine.recognizeFull(cap.bitmap, scaleX = cap.scaleX, scaleY = cap.scaleY)
            val tmp = TrackedTarget(name = query, method = method, textQuery = query, matchMode = TextMatchMode.PARTIAL, minConfidence = 0.80f)
            val res = DynamicElementTracker.trackByOcr(tmp, ocr.elements, cap.realWidth, cap.realHeight, RuntimeState.overlayExclusionRects.value)
            if (res is TrackResult.NotFound) null else res
        } finally {
            cap.bitmap.recycle()
        }
    }

    private suspend fun scanImageTemplateOnce(nameOrId: String): TrackResult? {
        val ref = findReference(nameOrId) ?: return null
        val tpl = loadTemplate(ref) ?: return null
        val capSvc = ScreenCaptureService.instance ?: return null
        val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false) ?: return null
        return try {
            val tmp = TrackedTarget(name = ref.name, method = TrackingMethod.IMAGE_TEMPLATE, templateRefId = ref.id, minConfidence = ref.confidenceThreshold)
            val res = DynamicElementTracker.trackByTemplate(tmp, bitmapToPixelFrame(cap.bitmap), tpl, cap.realWidth, cap.realHeight, cap.scaleX, cap.scaleY)
            if (res is TrackResult.NotFound) null else res
        } finally {
            cap.bitmap.recycle()
        }
    }

    /**
     * Runs active Conditional OCR / Image Rules (Feature 4) asynchronously using the single shared [OcrEngine].
     */
    fun startConditionalRules(onStatus: (String) -> Unit = {}) {
        val s = RuntimeState.settings.value
        if (!s.smartOcrRulesEnabled) {
            onStatus("Smart OCR Rules are switched OFF")
            return
        }
        val activeRules = RuntimeState.automationRules.value.filter { it.enabled }
        if (activeRules.isEmpty()) {
            onStatus("Enable at least one rule first")
            return
        }
        if (!RuntimeState.screenCaptureActive.value) {
            onStatus("Grant Screen Capture permission first")
            return
        }

        activeJob?.cancel()
        val gen = RuntimeState.bumpGeneration()
        RuntimeState.setAutomationState(AutomationState.RUNNING)
        val states = activeRules.associate { it.id to ConditionalRulesEngine.RuleRuntimeState() }

        activeJob = scope.launch {
            var prevSig: IntArray? = null
            try {
                while (RuntimeState.canExecuteTap(gen) && isActive) {
                    val settingsNow = RuntimeState.settings.value
                    if (!settingsNow.smartOcrRulesEnabled) {
                        onStatus("Smart OCR Rules turned OFF")
                        return@launch
                    }
                    val capSvc = ScreenCaptureService.instance
                    if (capSvc == null) {
                        delay(600L)
                        continue
                    }
                    val cap = capSvc.captureFrameInfo(hideOverlaysTemporarily = false)
                    if (cap == null) {
                        delay(500L)
                        continue
                    }
                    try {
                        val sig = smallSig(cap.bitmap)
                        val diff = prevSig?.let { sigDiff(sig, it) } ?: 99f
                        prevSig = sig

                        val ocr = sharedOcrEngine.recognizeFull(cap.bitmap, scaleX = cap.scaleX, scaleY = cap.scaleY)
                        val framePx = if (activeRules.any { it.conditionType == RuleConditionType.IMAGE_DETECTED }) {
                            bitmapToPixelFrame(cap.bitmap)
                        } else null

                        for (rule in RuntimeState.automationRules.value.filter { it.enabled }) {
                            if (!RuntimeState.canExecuteTap(gen)) return@launch
                            val rState = states[rule.id] ?: ConditionalRulesEngine.RuleRuntimeState()
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - rState.lastTriggeredAtMs < rule.recheckIntervalMs.coerceAtLeast(450L)) continue

                            val regionArea = rule.regionAreaId?.let { id -> RuntimeState.targetAreas.value.firstOrNull { it.id == id } }
                            val tpl = if (rule.conditionType == RuleConditionType.IMAGE_DETECTED) {
                                findReference(rule.templateRefId)?.let { loadTemplate(it) }
                            } else null
                            val trackedMatch = if (rule.conditionType == RuleConditionType.TARGET_AVAILABLE) {
                                RuntimeState.trackedTargets.value.firstOrNull { it.id == rule.trackedTargetId }?.let { tgt ->
                                    DynamicElementTracker.trackByOcr(tgt, ocr.elements, cap.realWidth, cap.realHeight)
                                }
                            } else null

                            val eval = ConditionalRulesEngine.evaluate(
                                rule = rule,
                                elements = ocr.elements,
                                screenW = cap.realWidth,
                                screenH = cap.realHeight,
                                regionNorm = regionArea?.rect,
                                state = rState,
                                nowMs = nowMs,
                                screenFrame = framePx,
                                templateFrame = tpl,
                                trackedMatch = trackedMatch,
                                screenDiff = diff
                            )
                            onStatus("${rule.name}: ${eval.reason}")

                            if (eval.triggered) {
                                rState.lastTriggeredAtMs = nowMs
                                rState.triggerCount++
                                executeRuleAction(rule, eval, gen)
                                recordEvent(
                                    source = "OCR Rule",
                                    actionName = rule.name,
                                    detectionResult = eval.reason,
                                    confidence = eval.confidence,
                                    status = EventStatus.SUCCESS,
                                    finalResult = rule.actionType.label
                                )
                            } else if (eval.ambiguous) {
                                recordEvent(
                                    source = "OCR Rule",
                                    actionName = rule.name,
                                    detectionResult = eval.reason,
                                    status = EventStatus.WARNING,
                                    finalResult = "Ambiguous — skipped"
                                )
                            }
                        }
                    } finally {
                        cap.bitmap.recycle()
                    }
                    delay(activeRules.minOf { it.recheckIntervalMs }.coerceIn(400L, 4_000L))
                }
            } catch (_: CancellationException) {
                // clean stop
            }
        }
    }

    private suspend fun executeRuleAction(rule: AutomationRule, eval: RuleEvaluation, gen: Long) {
        when (rule.actionType) {
            RuleActionType.TAP_TARGET -> {
                val rect = eval.targetRect ?: return
                RuntimeState.setHighlights(listOf(HighlightBox(rect, rule.name, false)))
                AutoClickerAccessibilityService.instance?.performTap(
                    rect.centerX().toFloat(),
                    rect.centerY().toFloat(),
                    RuntimeState.settings.value.tapDurationMs,
                    gen
                )
                delay(280L)
                RuntimeState.clearHighlights()
            }
            RuleActionType.RUN_MACRO -> {
                val id = rule.macroId ?: return
                val updated = repository.updateSettings { it.copy(activeMacroId = id, activeMode = com.aiautoclicker.core.AutomationMode.MACRO) }
                RuntimeState.setSettings(updated)
                activeJob?.cancel()
                AiAutoClickerApp.instance.automationEngine.startOrResume()
            }
            RuleActionType.PAUSE_AUTOMATION -> RuntimeState.setAutomationState(AutomationState.PAUSED)
            RuleActionType.STOP_AUTOMATION -> RuntimeState.setAutomationState(AutomationState.STOPPED)
            RuleActionType.NOTIFY_USER -> {
                AutomationNotifier.notify(context, "Rule Triggered: ${rule.name}", rule.notifyMessage.ifBlank { eval.reason }, 2010)
            }
        }
    }

    private fun findReference(idOrName: String?): SkipReference? {
        if (idOrName.isNullOrBlank()) return null
        val refs = RuntimeState.skipReferences.value
        return refs.firstOrNull { it.id == idOrName }
            ?: refs.firstOrNull { it.name.equals(idOrName, ignoreCase = true) }
    }

    private fun loadTemplate(ref: SkipReference): PixelFrame? {
        synchronized(templateCache) {
            templateCache[ref.id]?.let { return it }
            val bmp = runCatching { BitmapFactory.decodeFile(ref.imagePath) }.getOrNull() ?: return null
            return try {
                val f = bitmapToPixelFrame(bmp)
                templateCache[ref.id] = f
                f
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun bitmapToPixelFrame(bmp: Bitmap): PixelFrame {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return PixelFrame(w, h, px)
    }

    private fun smallSig(bmp: Bitmap): IntArray {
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

    private fun sigDiff(a: IntArray, b: IntArray): Float {
        val n = min(a.size, b.size)
        if (n == 0) return 0f
        var sum = 0L
        for (i in 0 until n) sum += abs(a[i] - b[i])
        return sum.toFloat() / n
    }

    fun clearTemplateCache() {
        synchronized(templateCache) { templateCache.clear() }
    }
}
