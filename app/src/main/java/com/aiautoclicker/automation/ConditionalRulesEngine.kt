package com.aiautoclicker.automation

import com.aiautoclicker.core.NormalizedRect
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.engine.AdContextAnalyzer
import com.aiautoclicker.engine.OcrElement
import com.aiautoclicker.engine.PixelFrame
import com.aiautoclicker.engine.TemplateMatcher

data class RuleEvaluation(
    val triggered: Boolean,
    val matchedText: String = "",
    val targetRect: PixelRect? = null,
    val confidence: Float = 0f,
    val ambiguous: Boolean = false,
    val reason: String
)

/**
 * Pure-Kotlin Conditional OCR + Image Automation Rule Evaluator (Feature 4).
 *
 * Reuses [DynamicElementTracker] text scoring & [TemplateMatcher] visual matching so there is
 * zero duplicated OCR or CV logic. Never activates unsafe/payment/install controls purely on text.
 */
object ConditionalRulesEngine {

    private val unsafeWords = setOf(
        "pay", "payment", "upi", "otp", "pin", "password", "passcode",
        "purchase", "checkout", "card", "cvv", "uninstall", "transfer", "send money"
    )

    class RuleRuntimeState(
        var lastSeenText: String = "",
        var screenUnchangedSinceMs: Long = 0L,
        var lastFrameSig: IntArray? = null,
        var wasPresent: Boolean = false,
        var lastTriggeredAtMs: Long = 0L,
        var triggerCount: Int = 0
    )

    fun evaluate(
        rule: AutomationRule,
        elements: List<OcrElement>,
        screenW: Int,
        screenH: Int,
        regionNorm: NormalizedRect?,
        state: RuleRuntimeState,
        nowMs: Long,
        screenFrame: PixelFrame? = null,
        templateFrame: PixelFrame? = null,
        trackedMatch: TrackResult? = null,
        screenDiff: Float = 99f
    ): RuleEvaluation {
        if (!rule.enabled) {
            return RuleEvaluation(false, reason = "Rule disabled")
        }

        val regionPx = regionNorm?.let { DynamicElementTracker.toPixels(it, screenW, screenH) }
        val filtered = elements.filter { el ->
            el.text.isNotBlank() &&
                !el.bounds.isEmpty() &&
                (regionPx == null || regionPx.containsPoint(el.bounds.centerX(), el.bounds.centerY()))
        }

        val result: RuleEvaluation = when (rule.conditionType) {
            RuleConditionType.TEXT_APPEARS -> {
                val track = matchPhrases(rule, filtered, screenW, screenH, regionNorm)
                when (track) {
                    is TrackResult.Found -> {
                        state.wasPresent = true
                        val unsafe = isUnsafeText(track.candidate.label)
                        if (unsafe && rule.actionType == RuleActionType.TAP_TARGET) {
                            RuleEvaluation(false, track.candidate.label, track.candidate.rect, track.candidate.confidence, reason = "Blocked unsafe/sensitive label '${track.candidate.label}'")
                        } else {
                            RuleEvaluation(true, track.candidate.label, track.candidate.rect, track.candidate.confidence, reason = "Text '${track.candidate.label}' appeared")
                        }
                    }
                    is TrackResult.Ambiguous -> RuleEvaluation(false, ambiguous = true, reason = track.reason)
                    is TrackResult.NotFound -> {
                        state.wasPresent = false
                        RuleEvaluation(false, reason = "Waiting for '${rule.targetPhrases}'")
                    }
                }
            }

            RuleConditionType.TEXT_DISAPPEARS -> {
                val track = matchPhrases(rule, filtered, screenW, screenH, regionNorm)
                when (track) {
                    is TrackResult.Found -> {
                        state.wasPresent = true
                        RuleEvaluation(false, track.candidate.label, track.candidate.rect, track.candidate.confidence, reason = "'${track.candidate.label}' still visible")
                    }
                    is TrackResult.Ambiguous -> {
                        state.wasPresent = true
                        RuleEvaluation(false, ambiguous = true, reason = "Multiple matches still visible")
                    }
                    is TrackResult.NotFound -> {
                        val disappeared = state.wasPresent
                        state.wasPresent = false
                        if (disappeared) {
                            RuleEvaluation(true, rule.targetPhrases, reason = "'${rule.targetPhrases}' disappeared")
                        } else {
                            RuleEvaluation(false, reason = "Waiting for '${rule.targetPhrases}' to appear first")
                        }
                    }
                }
            }

            RuleConditionType.TEXT_CHANGED -> {
                val combined = filtered.sortedWith(compareBy({ it.bounds.top / 20 }, { it.bounds.left }))
                    .joinToString(" ") { it.text.trim() }
                    .take(200)
                val normalized = if (rule.caseSensitive) combined else combined.lowercase()
                val prev = state.lastSeenText
                state.lastSeenText = normalized
                when {
                    prev.isEmpty() -> RuleEvaluation(false, combined, reason = "Baseline text recorded")
                    normalized != prev -> {
                        val safeFirst = filtered.firstOrNull()
                        RuleEvaluation(true, combined.take(60), safeFirst?.bounds, 1.0f, reason = "Region text changed")
                    }
                    else -> RuleEvaluation(false, combined.take(60), reason = "Text unchanged")
                }
            }

            RuleConditionType.IMAGE_DETECTED -> {
                if (screenFrame == null || templateFrame == null) {
                    RuleEvaluation(false, reason = "No image reference or frame available")
                } else {
                    val scaleX = screenW.toFloat() / screenFrame.width.coerceAtLeast(1)
                    val scaleY = screenH.toFloat() / screenFrame.height.coerceAtLeast(1)
                    val searchPx = regionPx?.let {
                        PixelRect(
                            (it.left / scaleX).toInt().coerceIn(0, screenFrame.width - 1),
                            (it.top / scaleY).toInt().coerceIn(0, screenFrame.height - 1),
                            (it.right / scaleX).toInt().coerceIn(1, screenFrame.width),
                            (it.bottom / scaleY).toInt().coerceIn(1, screenFrame.height)
                        )
                    }
                    val match = TemplateMatcher.match(
                        screen = screenFrame,
                        template = templateFrame,
                        searchRegion = searchPx,
                        threshold = rule.confidenceThreshold.coerceIn(0.55f, 0.99f)
                    )
                    if (match.matched && match.bounds != null) {
                        val real = PixelRect(
                            (match.bounds.left * scaleX).toInt(),
                            (match.bounds.top * scaleY).toInt(),
                            (match.bounds.right * scaleX).toInt(),
                            (match.bounds.bottom * scaleY).toInt()
                        )
                        RuleEvaluation(true, rule.name, real, match.confidence, reason = "Image matched (${(match.confidence * 100).toInt()}%)")
                    } else {
                        RuleEvaluation(false, ambiguous = match.ambiguous, reason = match.reason)
                    }
                }
            }

            RuleConditionType.TARGET_AVAILABLE -> {
                when (trackedMatch) {
                    is TrackResult.Found -> RuleEvaluation(true, trackedMatch.candidate.label, trackedMatch.candidate.rect, trackedMatch.candidate.confidence, reason = "Tracked target ready")
                    is TrackResult.Ambiguous -> RuleEvaluation(false, ambiguous = true, reason = trackedMatch.reason)
                    is TrackResult.NotFound -> RuleEvaluation(false, reason = trackedMatch.reason)
                    null -> RuleEvaluation(false, reason = "No tracked target linked")
                }
            }

            RuleConditionType.SCREEN_UNCHANGED -> {
                if (screenDiff < 3.5f) {
                    if (state.screenUnchangedSinceMs == 0L) state.screenUnchangedSinceMs = nowMs
                    val elapsed = nowMs - state.screenUnchangedSinceMs
                    if (elapsed >= rule.unchangedDurationMs.coerceAtLeast(1_000L)) {
                        state.screenUnchangedSinceMs = nowMs // reset so it doesn't spam every tick
                        RuleEvaluation(true, "Static ${elapsed / 1000}s", confidence = 1.0f, reason = "Screen unchanged for ${elapsed / 1000}s")
                    } else {
                        RuleEvaluation(false, reason = "Static ${elapsed / 1000}s / ${rule.unchangedDurationMs / 1000}s")
                    }
                } else {
                    state.screenUnchangedSinceMs = nowMs
                    RuleEvaluation(false, reason = "Screen still changing")
                }
            }
        }
        return result
    }

    private fun matchPhrases(
        rule: AutomationRule,
        elements: List<OcrElement>,
        screenW: Int,
        screenH: Int,
        regionNorm: NormalizedRect?
    ): TrackResult {
        val tempTarget = TrackedTarget(
            id = rule.id,
            name = rule.name,
            method = TrackingMethod.OCR_TEXT,
            textQuery = rule.targetPhrases,
            region = regionNorm,
            matchMode = rule.matchMode,
            caseSensitive = rule.caseSensitive,
            minConfidence = rule.confidenceThreshold
        )
        return DynamicElementTracker.trackByOcr(tempTarget, elements, screenW, screenH)
    }

    fun isUnsafeText(text: String): Boolean {
        val lower = text.lowercase()
        return unsafeWords.any { kw -> Regex("""\b${Regex.escape(kw)}\b""").containsMatchIn(lower) } ||
            AdContextAnalyzer.isForbiddenActionLabel(text)
    }
}
