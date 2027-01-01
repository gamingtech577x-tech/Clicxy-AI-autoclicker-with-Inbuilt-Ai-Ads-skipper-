package com.aiautoclicker.automation

import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.NormalizedRect
import com.aiautoclicker.core.PixelRect
import com.aiautoclicker.core.RepeatMode
import com.aiautoclicker.engine.OcrElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationUpgradeTest {

    // ---------------- Feature 1: Dynamic Element Tracking ----------------

    @Test
    fun dynamicTrackerFindsMovedButtonAndDetectsAmbiguity() {
        val prevNorm = NormalizedRect(0.2f, 0.2f, 0.4f, 0.25f)
        val target = TrackedTarget(
            name = "Continue Button",
            method = TrackingMethod.OCR_TEXT,
            textQuery = "Continue",
            matchMode = TextMatchMode.PARTIAL,
            minConfidence = 0.80f,
            lastNormRect = prevNorm
        )
        val movedElements = listOf(
            OcrElement("Continue", PixelRect(400, 1400, 680, 1500))
        )
        val found = DynamicElementTracker.trackByOcr(target, movedElements, 1080, 2400)
        assertTrue("Expected Found for moved button, got $found", found is TrackResult.Found)
        found as TrackResult.Found
        assertTrue("Should detect that element moved", found.moved)
        assertEquals(540, found.candidate.rect.centerX())

        // Two equally matching "Claim" buttons -> MUST return Ambiguous instead of randomly picking one
        val claimTarget = TrackedTarget(
            name = "Claim",
            textQuery = "Claim",
            matchMode = TextMatchMode.EXACT,
            minConfidence = 0.85f
        )
        val dupes = listOf(
            OcrElement("Claim", PixelRect(100, 400, 320, 480)),
            OcrElement("Claim", PixelRect(700, 1200, 920, 1280))
        )
        val amb = DynamicElementTracker.trackByOcr(claimTarget, dupes, 1080, 2400)
        assertTrue("Multiple identical matches must return Ambiguous, got $amb", amb is TrackResult.Ambiguous)
        assertEquals(2, (amb as TrackResult.Ambiguous).candidates.size)
    }

    @Test
    fun dynamicTrackerHonorsCaseSensitivityAndExactMode() {
        val t = TrackedTarget(
            name = "OK",
            textQuery = "OK",
            matchMode = TextMatchMode.EXACT,
            caseSensitive = true,
            minConfidence = 0.90f
        )
        val lowerOnly = listOf(OcrElement("ok", PixelRect(100, 100, 200, 150)))
        assertTrue(DynamicElementTracker.trackByOcr(t, lowerOnly, 1080, 2400) is TrackResult.NotFound)

        val exactUpper = listOf(OcrElement("OK", PixelRect(100, 100, 200, 150)))
        assertTrue(DynamicElementTracker.trackByOcr(t, exactUpper, 1080, 2400) is TrackResult.Found)
    }

    // ---------------- Feature 2: Natural Language Automation ----------------

    @Test
    fun naturalLanguageParserBuildsOrderedWorkflowAndDetectsSensitiveOrAmbiguousInput() {
        val wf = NaturalLanguageParser.parseOffline(
            "When the Next button appears, click it and wait until the Done text appears. Repeat three times."
        )
        assertFalse("Valid instruction should not be ambiguous: ${wf.warnings}", wf.isAmbiguous)
        assertEquals(3, wf.repeatCount)
        assertTrue(wf.steps.any { it.type == WorkflowStepType.MONITOR })
        assertTrue(wf.steps.any { it.type == WorkflowStepType.DETECT_TARGET && it.targetText.equals("Next", true) })
        assertTrue(wf.steps.any { it.type == WorkflowStepType.VERIFY_TARGET })
        assertTrue(wf.steps.any { it.type == WorkflowStepType.TAP_TARGET })
        assertTrue(wf.steps.any { it.type == WorkflowStepType.WAIT_TEXT && it.targetText.equals("Done", true) })
        assertTrue(wf.steps.any { it.type == WorkflowStepType.COMPLETE })
        assertTrue(NaturalLanguageParser.validate(wf).isEmpty())

        val sensitive = NaturalLanguageParser.parseOffline("Find Pay Now button and click it")
        assertTrue("Payment command must be flagged sensitive", sensitive.isSensitive)

        val vague = NaturalLanguageParser.parseOffline("Click that button maybe")
        assertTrue("Vague instruction must be flagged ambiguous", vague.isAmbiguous)
        assertTrue(NaturalLanguageParser.validate(vague).isNotEmpty())
    }

    @Test
    fun naturalLanguageWorkflowConvertsToMacroCleanly() {
        val wf = NaturalLanguageParser.parseOffline("Find the Continue button and click it. Swipe up. Timeout 20s.")
        val macro = NaturalLanguageParser.toMacro(wf)
        assertEquals(20_000L, wf.timeoutMs)
        assertTrue(macro.actions.any { it.type == MacroActionType.OCR_MATCH })
        assertTrue(macro.actions.any { it.type == MacroActionType.SWIPE })
    }

    // ---------------- Feature 3: Macro Import/Export Codec ----------------

    @Test
    fun macroCodecRoundTripsUpgradedActionsAndValidatesSteps() {
        val original = Macro(
            name = "Upgraded Flow",
            repeatMode = RepeatMode.COUNT,
            repeatCount = 4,
            actions = listOf(
                MacroAction(type = MacroActionType.LONG_PRESS, label = "Hold Card", normX = 0.3f, normY = 0.4f, durationMs = 700L),
                MacroAction(type = MacroActionType.SWIPE, label = "Scroll Up", normX = 0.5f, normY = 0.8f, endNormX = 0.5f, endNormY = 0.2f, durationMs = 350L),
                MacroAction(type = MacroActionType.WAIT_TEXT, label = "Wait Ready", fixedText = "Ready", timeoutMs = 10_000L),
                MacroAction(type = MacroActionType.WAIT_IMAGE, label = "Wait Badge", templateRefId = "badge_ref", timeoutMs = 12_000L)
            )
        )
        val json = MacroFormatCodec.exportToJson(original)
        val imported = MacroFormatCodec.importFromJson(json).getOrThrow()
        assertEquals("Upgraded Flow", imported.name)
        assertEquals(4, imported.repeatCount)
        assertEquals(4, imported.actions.size)
        assertEquals(MacroActionType.LONG_PRESS, imported.actions[0].type)
        assertEquals(MacroActionType.SWIPE, imported.actions[1].type)
        assertEquals("Ready", imported.actions[2].fixedText)
        assertEquals("badge_ref", imported.actions[3].templateRefId)

        val badWait = MacroAction(type = MacroActionType.WAIT_IMAGE, label = "Missing Ref", templateRefId = null)
        assertNotNull(MacroFormatCodec.validateStep(badWait))
    }

    // ---------------- Feature 4: Smart OCR + Conditional Rules ----------------

    @Test
    fun conditionalRuleHandlesTextAppearsDisappearsChangedUnchangedAndSafety() {
        val state = ConditionalRulesEngine.RuleRuntimeState()
        val appearRule = AutomationRule(
            name = "Tap Next",
            conditionType = RuleConditionType.TEXT_APPEARS,
            targetPhrases = "Next, Proceed",
            matchMode = TextMatchMode.PARTIAL,
            confidenceThreshold = 0.80f,
            actionType = RuleActionType.TAP_TARGET
        )
        val els = listOf(OcrElement("Proceed Now", PixelRect(200, 900, 500, 980)))
        val r1 = ConditionalRulesEngine.evaluate(appearRule, els, 1080, 2400, null, state, 1_000L)
        assertTrue(r1.triggered)

        // Unsafe payment text must be blocked from TAP_TARGET
        val payEls = listOf(OcrElement("Pay UPI Now", PixelRect(200, 900, 500, 980)))
        val payRule = appearRule.copy(targetPhrases = "Pay")
        val rPay = ConditionalRulesEngine.evaluate(payRule, payEls, 1080, 2400, null, ConditionalRulesEngine.RuleRuntimeState(), 1_000L)
        assertFalse("Must refuse tapping sensitive payment label", rPay.triggered)

        // Disappear transition
        val disState = ConditionalRulesEngine.RuleRuntimeState()
        val disRule = AutomationRule(name = "Loading Done", conditionType = RuleConditionType.TEXT_DISAPPEARS, targetPhrases = "Loading")
        assertFalse(ConditionalRulesEngine.evaluate(disRule, listOf(OcrElement("Loading", PixelRect(10, 10, 90, 40))), 1080, 2400, null, disState, 1_000L).triggered)
        assertTrue(ConditionalRulesEngine.evaluate(disRule, emptyList(), 1080, 2400, null, disState, 2_000L).triggered)

        // Static unchanged screen trigger
        val stState = ConditionalRulesEngine.RuleRuntimeState()
        val staticRule = AutomationRule(name = "Idle Alert", conditionType = RuleConditionType.SCREEN_UNCHANGED, unchangedDurationMs = 3_000L)
        assertFalse(ConditionalRulesEngine.evaluate(staticRule, emptyList(), 1080, 2400, null, stState, 1_000L, screenDiff = 0.5f).triggered)
        assertTrue(ConditionalRulesEngine.evaluate(staticRule, emptyList(), 1080, 2400, null, stState, 4_500L, screenDiff = 0.5f).triggered)
    }

    // ---------------- Feature 5: AI Error Recovery Engine ----------------

    @Test
    fun errorRecoveryHandlesAllConditionsRetryCapAmbiguityAndOffSwitch() {
        val engine = ErrorRecoveryEngine()
        val cfg = RecoverySettings(maxRetries = 2, retryIntervalMs = 500L, maxWaitMs = 10_000L, autoPauseOnFailure = true)

        assertEquals(RecoveryActionType.RECHECK_SCREEN, engine.decide("s1", RecoveryCondition.TARGET_NOT_FOUND, cfg, true, 1000L).action)
        assertEquals(RecoveryActionType.RECHECK_SCREEN, engine.decide("s1", RecoveryCondition.TARGET_MOVED, cfg, true, 2000L).action)
        assertEquals(RecoveryActionType.PAUSE, engine.decide("s1", RecoveryCondition.TARGET_NOT_FOUND, cfg, true, 3000L).action)

        engine.recordSuccess("s1")
        assertEquals(0, engine.attemptCount("s1"))

        assertEquals(RecoveryActionType.STOP, engine.decide("s2", RecoveryCondition.ACCESSIBILITY_DISCONNECTED, cfg, true, 1000L).action)
        assertEquals(RecoveryActionType.ASK_USER, engine.decide("s3", RecoveryCondition.MULTIPLE_TARGETS, cfg, true, 1000L).action)
        assertEquals(RecoveryActionType.WAIT_LOADING, engine.decide("s4", RecoveryCondition.APP_UNRESPONSIVE, cfg, true, 1000L).action)

        // Recovery OFF -> never retries blindly
        assertEquals(RecoveryActionType.PAUSE, engine.decide("s5", RecoveryCondition.ACTION_FAILED, cfg, recoveryEnabled = false, 1000L).action)
    }

    // ---------------- Protection, In-App Alerts, Multi-Goal AI, Language ----------------

    @Test
    fun inAppAlertsAreCappedMarkReadAndClearCleanly() {
        com.aiautoclicker.core.RuntimeState.clearInAppAlerts()
        for (i in 1..55) {
            com.aiautoclicker.core.RuntimeState.postInAppAlert(
                InAppAlert(title = "Alert $i", message = "Body $i")
            )
        }
        val capped = com.aiautoclicker.core.RuntimeState.inAppAlerts.value
        assertEquals("In-app alerts must be capped at 40", 40, capped.size)
        assertEquals("Alert 55", capped.first().title)
        assertTrue(capped.all { !it.read })

        com.aiautoclicker.core.RuntimeState.markAllAlertsRead()
        assertTrue(com.aiautoclicker.core.RuntimeState.inAppAlerts.value.all { it.read })

        com.aiautoclicker.core.RuntimeState.clearInAppAlerts()
        assertTrue(com.aiautoclicker.core.RuntimeState.inAppAlerts.value.isEmpty())
    }

    @Test
    fun aiSmartGoalsStoreMultiplePresetsIndependently() {
        val g1 = AiSmartGoal(id = "g1", name = "Gift Box", prompt = "Tap Gift Box")
        val g2 = AiSmartGoal(id = "g2", name = "Add Bonus", prompt = "Tap Add Bonus")
        com.aiautoclicker.core.RuntimeState.setAiSmartGoals(listOf(g1, g2))
        val stored = com.aiautoclicker.core.RuntimeState.aiSmartGoals.value
        assertEquals(2, stored.size)
        assertEquals("Gift Box", stored[0].name)
        assertEquals("Add Bonus", stored[1].name)
        com.aiautoclicker.core.RuntimeState.setAiSmartGoals(emptyList())
    }

    @Test
    fun languageManagerSupportsTenUniqueLocalesWithFallback() {
        val langs = com.aiautoclicker.util.LanguageManager.supportedLanguages
        assertEquals(10, langs.size)
        assertEquals(10, langs.map { it.code }.toSet().size)
        assertEquals("hi", com.aiautoclicker.util.LanguageManager.optionFor("hi-IN").code)
        assertEquals("es", com.aiautoclicker.util.LanguageManager.optionFor("ES-mx").code)
        assertEquals("en", com.aiautoclicker.util.LanguageManager.optionFor("xx-unknown").code)
        assertEquals("en", com.aiautoclicker.util.LanguageManager.optionFor("").code)
    }
}
