package com.aiautoclicker.automation

import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.RepeatMode

/**
 * Pure-Kotlin Natural Language Automation parser & validator (Feature 2).
 *
 * Converts ordinary English instructions into typed, editable [AutomationWorkflow] steps
 * WITHOUT executing arbitrary AI-generated code and WITHOUT requiring any paid API key.
 * Flags ambiguous or sensitive instructions (payments/UPI/OTP/passwords) so they are never
 * executed automatically without explicit user review.
 */
object NaturalLanguageParser {

    private val sensitiveKeywords = listOf(
        "pay", "payment", "upi", "bank", "transfer", "withdraw", "purchase",
        "buy", "checkout", "card", "cvv", "otp", "pin", "password", "passcode",
        "uninstall", "factory reset", "delete account", "send money"
    )

    private val repeatRegex = Regex("""(?:repeat|do\s+it|run)\s+(?:this\s+|it\s+)?(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\s+times?""", RegexOption.IGNORE_CASE)
    private val timeoutRegex = Regex("""(?:timeout|max\s+wait|for\s+up\s+to)\s+(\d+)\s*(ms|s|sec|secs|seconds?|m|min|mins|minutes?)?""", RegexOption.IGNORE_CASE)
    private val delayRegex = Regex("""(?:wait|pause|sleep|delay)\s+(\d+)\s*(ms|milliseconds?|s|sec|secs|seconds?|m|min|mins|minutes?)""", RegexOption.IGNORE_CASE)
    private val stopWhenDisappearRegex = Regex("""(?:stop|exit|end)\s+when\s+(?:the\s+)?["']?([a-zA-Z0-9 _+\-]{2,40}?)["']?\s+(?:text\s+|button\s+|element\s+)?disappears?""", RegexOption.IGNORE_CASE)
    private val waitUntilAppearRegex = Regex("""(?:wait\s+(?:until|for)|until)\s+(?:the\s+)?["']?([a-zA-Z0-9 _+\-]{2,40}?)["']?\s+(?:text\s+|button\s+|label\s+|screen\s+)?(?:appears?|shows?\s+up|is\s+visible|becomes?\s+available)""", RegexOption.IGNORE_CASE)
    private val waitUntilDisappearRegex = Regex("""(?:wait\s+(?:until|for)|until)\s+(?:the\s+)?["']?([a-zA-Z0-9 _+\-]{2,40}?)["']?\s+(?:text\s+|button\s+|screen\s+|indicator\s+)?(?:disappears?|is\s+gone|vanishes?)""", RegexOption.IGNORE_CASE)
    private val detectImageRegex = Regex("""(?:detect|find|spot|look\s+for)\s+(?:the\s+)?(?:image|icon|template|picture)\s+(?:called\s+|named\s+)?["']?([a-zA-Z0-9 _+\-]{2,40}?)["']?(?:\s+and\s+|\s*,|\s*$)""", RegexOption.IGNORE_CASE)
    private val findClickRegex = Regex("""(?:find|detect|when|click|tap|press)\s+(?:on\s+)?(?:the\s+)?["']?([a-zA-Z0-9 _+\-]{2,40}?)["']?\s+(?:button|label|text|icon|link|tab|control)?(?:\s*(?:appears?|is\s+visible|becomes?\s+available))?(?:\s*,?\s*(?:and\s+)?(?:click|tap|press)\s+(?:it|on\s+it)?)?""", RegexOption.IGNORE_CASE)
    private val quotedRegex = Regex("""["']([^"']{1,40})["']""")

    private fun wordToInt(raw: String): Int? = when (raw.lowercase()) {
        "one" -> 1
        "two" -> 2
        "three" -> 3
        "four" -> 4
        "five" -> 5
        "six" -> 6
        "seven" -> 7
        "eight" -> 8
        "nine" -> 9
        "ten" -> 10
        else -> raw.toIntOrNull()
    }

    private fun toMillis(amount: Long, unit: String?): Long = when (unit?.lowercase()) {
        "ms", "millisecond", "milliseconds" -> amount
        "m", "min", "mins", "minute", "minutes" -> amount * 60_000L
        else -> amount * 1_000L
    }.coerceIn(200L, 300_000L)

    fun parseOffline(rawInstruction: String): AutomationWorkflow {
        val text = rawInstruction.trim()
        val warnings = ArrayList<String>()
        val lower = text.lowercase()

        if (text.isEmpty()) {
            return AutomationWorkflow(
                name = "Empty Instruction",
                rawInstruction = "",
                steps = emptyList(),
                warnings = listOf("Enter an instruction describing the automation task."),
                isAmbiguous = true
            )
        }

        val isSensitive = sensitiveKeywords.any { kw ->
            Regex("""\b${Regex.escape(kw)}\b""").containsMatchIn(lower)
        }
        if (isSensitive) {
            warnings.add("Sensitive/financial/security keyword detected — review carefully before running.")
        }

        val repeatMatch = repeatRegex.find(text)
        val repeatCount = repeatMatch?.groupValues?.get(1)?.let(::wordToInt)?.coerceIn(1, 999) ?: 1

        val timeoutMatch = timeoutRegex.find(text)
        val timeoutMs = timeoutMatch?.let {
            val n = it.groupValues[1].toLongOrNull() ?: 30L
            toMillis(n, it.groupValues.getOrNull(2))
        } ?: 30_000L

        val stopDisappearMatch = stopWhenDisappearRegex.find(text)
        val stopConditionText = stopDisappearMatch?.groupValues?.get(1)?.trim().orEmpty()

        val steps = ArrayList<WorkflowStep>()
        steps.add(
            WorkflowStep(
                type = WorkflowStepType.MONITOR,
                title = "Monitor screen",
                timeoutMs = timeoutMs
            )
        )

        val wantsLongPress = lower.contains("long press") || lower.contains("hold")
        val wantsSwipeUp = lower.contains("swipe up") || lower.contains("scroll down")
        val wantsSwipeDown = lower.contains("swipe down") || lower.contains("scroll up")
        val wantsClick = lower.contains("click") || lower.contains("tap") || lower.contains("press")
        val wantsLoading = lower.contains("loading screen") || lower.contains("loading to finish") || lower.contains("spinner") || lower.contains("please wait")

        val quotedTargets = quotedRegex.findAll(text).map { it.groupValues[1].trim() }.toList()

        // 1. Image detection target
        val imgMatch = detectImageRegex.find(text)
        if (imgMatch != null) {
            val imgName = cleanTarget(imgMatch.groupValues[1])
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.WAIT_IMAGE,
                    title = "Detect image '$imgName'",
                    templateName = imgName,
                    method = TrackingMethod.IMAGE_TEMPLATE,
                    timeoutMs = timeoutMs
                )
            )
            if (wantsClick || wantsLongPress) {
                steps.add(WorkflowStep(type = WorkflowStepType.VERIFY_TARGET, title = "Verify target '$imgName'", templateName = imgName, method = TrackingMethod.IMAGE_TEMPLATE))
                steps.add(
                    WorkflowStep(
                        type = if (wantsLongPress) WorkflowStepType.LONG_PRESS else WorkflowStepType.TAP_TARGET,
                        title = if (wantsLongPress) "Long press '$imgName'" else "Tap '$imgName'",
                        templateName = imgName,
                        method = TrackingMethod.IMAGE_TEMPLATE,
                        durationMs = if (wantsLongPress) 650L else 55L
                    )
                )
            }
        }

        // 2. Primary click/detect target (if not solely an image task)
        val primaryTarget = if (imgMatch == null) {
            extractPrimaryActionTarget(text, quotedTargets)
        } else ""

        if (primaryTarget.isNotEmpty() && !wantsLoading) {
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.DETECT_TARGET,
                    title = "Detect '$primaryTarget'",
                    targetText = primaryTarget,
                    method = TrackingMethod.OCR_TEXT,
                    timeoutMs = timeoutMs
                )
            )
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.VERIFY_TARGET,
                    title = "Verify target '$primaryTarget'",
                    targetText = primaryTarget,
                    method = TrackingMethod.OCR_TEXT
                )
            )
            if (wantsLongPress) {
                steps.add(
                    WorkflowStep(
                        type = WorkflowStepType.LONG_PRESS,
                        title = "Long press '$primaryTarget'",
                        targetText = primaryTarget,
                        method = TrackingMethod.OCR_TEXT,
                        durationMs = 650L
                    )
                )
            } else if (wantsClick) {
                steps.add(
                    WorkflowStep(
                        type = WorkflowStepType.TAP_TARGET,
                        title = "Perform click on '$primaryTarget'",
                        targetText = primaryTarget,
                        method = TrackingMethod.OCR_TEXT
                    )
                )
            }
        }

        // 3. Swipe action if requested
        if (wantsSwipeUp) {
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.SWIPE,
                    title = "Swipe up (scroll down)",
                    normX = 0.5f, normY = 0.78f,
                    endNormX = 0.5f, endNormY = 0.25f,
                    durationMs = 360L
                )
            )
        } else if (wantsSwipeDown) {
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.SWIPE,
                    title = "Swipe down (scroll up)",
                    normX = 0.5f, normY = 0.28f,
                    endNormX = 0.5f, endNormY = 0.78f,
                    durationMs = 360L
                )
            )
        }

        // 4. Explicit wait duration
        val delayMatch = delayRegex.find(text)
        if (delayMatch != null && !lower.contains("timeout") && !lower.contains("wait until") && !lower.contains("wait for")) {
            val ms = toMillis(delayMatch.groupValues[1].toLongOrNull() ?: 1L, delayMatch.groupValues.getOrNull(2))
            steps.add(WorkflowStep(type = WorkflowStepType.DELAY, title = "Wait ${ms}ms", durationMs = ms))
        }

        // 5. Wait for loading screen to finish
        if (wantsLoading) {
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.WAIT_LOADING,
                    title = "Wait for loading screen to finish",
                    targetText = "Loading",
                    timeoutMs = timeoutMs
                )
            )
        }

        // 6. Wait until text appears (avoid duplicating primaryTarget if already handled)
        val appearMatches = waitUntilAppearRegex.findAll(text)
        for (m in appearMatches) {
            val target = cleanTarget(m.groupValues[1])
            if (target.isEmpty()) continue
            val isSameAsPrimary = target.equals(primaryTarget, ignoreCase = true)
            if (isSameAsPrimary && steps.any { it.type == WorkflowStepType.DETECT_TARGET }) continue
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.WAIT_TEXT,
                    title = "Wait for '$target'",
                    targetText = target,
                    method = TrackingMethod.OCR_TEXT,
                    timeoutMs = timeoutMs
                )
            )
        }

        // 7. Wait until text disappears / stop condition
        val disappearMatch = waitUntilDisappearRegex.find(text)
        if (disappearMatch != null && stopDisappearMatch == null) {
            val target = cleanTarget(disappearMatch.groupValues[1])
            if (target.isNotEmpty()) {
                steps.add(
                    WorkflowStep(
                        type = WorkflowStepType.WAIT_DISAPPEAR,
                        title = "Wait until '$target' disappears",
                        targetText = target,
                        method = TrackingMethod.OCR_TEXT,
                        timeoutMs = timeoutMs
                    )
                )
            }
        }
        if (stopConditionText.isNotEmpty()) {
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.WAIT_DISAPPEAR,
                    title = "Stop when '$stopConditionText' disappears",
                    targetText = stopConditionText,
                    method = TrackingMethod.OCR_TEXT,
                    timeoutMs = timeoutMs
                )
            )
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.STOP_AUTOMATION,
                    title = "Stop automation",
                    targetText = stopConditionText
                )
            )
        }

        // 8. Repeat loop metadata step
        if (repeatCount > 1 && steps.size >= 2) {
            steps.add(
                WorkflowStep(
                    type = WorkflowStepType.REPEAT,
                    title = "Repeat $repeatCount times",
                    repeatCount = repeatCount,
                    repeatFromIndex = 1
                )
            )
        }

        // Check ambiguity: did we find at least one real actionable or wait step beyond MONITOR?
        val actionableCount = steps.count {
            it.type != WorkflowStepType.MONITOR && it.type != WorkflowStepType.COMPLETE && it.type != WorkflowStepType.REPEAT
        }
        val ambiguous = actionableCount == 0 ||
            (wantsClick && primaryTarget.isEmpty() && imgMatch == null && quotedTargets.isEmpty()) ||
            lower.contains("something") || lower.contains("that button") || lower.contains("maybe")

        if (ambiguous) {
            warnings.add("Instruction is ambiguous — specify exact button/text name (e.g. 'Find Continue button and click it').")
        }

        steps.add(WorkflowStep(type = WorkflowStepType.COMPLETE, title = "Report completion"))

        val title = text.take(36).let { if (text.length > 36) "$it…" else it }
        return AutomationWorkflow(
            name = title,
            rawInstruction = text,
            steps = steps,
            repeatCount = repeatCount,
            timeoutMs = timeoutMs,
            stopConditionText = stopConditionText,
            source = "Offline Parser",
            warnings = warnings,
            isAmbiguous = ambiguous,
            isSensitive = isSensitive
        )
    }

    private fun extractPrimaryActionTarget(text: String, quoted: List<String>): String {
        val m = findClickRegex.find(text)
        if (m != null) {
            val raw = cleanTarget(m.groupValues[1])
            if (raw.isNotEmpty() && raw.lowercase() !in setOf("it", "the", "a", "an", "loading", "screen", "button", "action", "this", "that", "particular", "something")) {
                return raw
            }
        }
        if (quoted.isNotEmpty()) {
            return cleanTarget(quoted.first())
        }
        // Handle "When X appears, click it" cleanly
        val whenAppear = Regex("""when\s+(?:the\s+)?([a-zA-Z0-9 _+\-]{2,32}?)\s+(?:button|label|text)?\s*(?:appears?|shows?)""", RegexOption.IGNORE_CASE).find(text)
        if (whenAppear != null) {
            return cleanTarget(whenAppear.groupValues[1])
        }
        return ""
    }

    private fun cleanTarget(raw: String): String {
        return raw.trim()
            .replace(Regex("""^(?:the|a|an)\s+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:button|text|label|element|icon|tab|link|control)$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .take(40)
    }

    fun validate(workflow: AutomationWorkflow): List<String> {
        val errs = ArrayList<String>()
        if (workflow.steps.none { it.enabled }) {
            errs.add("Enable at least one workflow step.")
        }
        if (workflow.isAmbiguous) {
            errs.add("Workflow is ambiguous — edit steps or clarify target names before running.")
        }
        for ((idx, s) in workflow.steps.withIndex()) {
            if (!s.enabled) continue
            when (s.type) {
                WorkflowStepType.DETECT_TARGET,
                WorkflowStepType.WAIT_TEXT,
                WorkflowStepType.WAIT_DISAPPEAR,
                WorkflowStepType.TAP_TARGET,
                WorkflowStepType.LONG_PRESS -> {
                    if (s.method == TrackingMethod.OCR_TEXT && s.targetText.isBlank()) {
                        errs.add("Step ${idx + 1} (${s.type.label}) needs target text.")
                    }
                }
                WorkflowStepType.WAIT_IMAGE -> {
                    if (s.templateName.isBlank()) {
                        errs.add("Step ${idx + 1} needs a saved image reference name.")
                    }
                }
                else -> Unit
            }
        }
        return errs
    }

    /**
     * Converts a validated [AutomationWorkflow] into a reusable persisted [Macro].
     */
    fun toMacro(workflow: AutomationWorkflow): Macro {
        val actions = ArrayList<MacroAction>()
        for (s in workflow.steps) {
            if (!s.enabled) continue
            when (s.type) {
                WorkflowStepType.TAP_TARGET -> {
                    if (s.method == TrackingMethod.IMAGE_TEMPLATE) {
                        actions.add(
                            MacroAction(
                                type = MacroActionType.WAIT_IMAGE,
                                label = s.title,
                                templateRefId = s.templateName,
                                timeoutMs = s.timeoutMs
                            )
                        )
                    } else {
                        actions.add(
                            MacroAction(
                                type = MacroActionType.OCR_MATCH,
                                label = s.title,
                                fixedText = s.targetText,
                                timeoutMs = s.timeoutMs
                            )
                        )
                    }
                }
                WorkflowStepType.LONG_PRESS -> {
                    actions.add(
                        MacroAction(
                            type = MacroActionType.LONG_PRESS,
                            label = s.title,
                            normX = s.normX,
                            normY = s.normY,
                            durationMs = s.durationMs.coerceAtLeast(450L)
                        )
                    )
                }
                WorkflowStepType.SWIPE -> {
                    actions.add(
                        MacroAction(
                            type = MacroActionType.SWIPE,
                            label = s.title,
                            normX = s.normX,
                            normY = s.normY,
                            endNormX = s.endNormX,
                            endNormY = s.endNormY,
                            durationMs = s.durationMs.coerceIn(150L, 2000L)
                        )
                    )
                }
                WorkflowStepType.WAIT_TEXT, WorkflowStepType.WAIT_LOADING -> {
                    actions.add(
                        MacroAction(
                            type = MacroActionType.WAIT_TEXT,
                            label = s.title,
                            fixedText = s.targetText.ifBlank { "Loading" },
                            timeoutMs = s.timeoutMs
                        )
                    )
                }
                WorkflowStepType.WAIT_IMAGE -> {
                    actions.add(
                        MacroAction(
                            type = MacroActionType.WAIT_IMAGE,
                            label = s.title,
                            templateRefId = s.templateName,
                            timeoutMs = s.timeoutMs
                        )
                    )
                }
                WorkflowStepType.DELAY -> {
                    actions.add(
                        MacroAction(
                            type = MacroActionType.DELAY,
                            label = s.title,
                            durationMs = s.durationMs
                        )
                    )
                }
                else -> Unit
            }
        }
        return Macro(
            name = workflow.name.ifBlank { "NL Workflow" },
            actions = actions,
            repeatMode = if (workflow.repeatCount > 1) RepeatMode.COUNT else RepeatMode.ONCE,
            repeatCount = workflow.repeatCount.coerceAtLeast(1)
        )
    }
}
