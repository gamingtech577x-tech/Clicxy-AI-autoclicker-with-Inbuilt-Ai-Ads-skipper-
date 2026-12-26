package com.aiautoclicker

import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.RepeatMode
import com.aiautoclicker.engine.MacroExecutorHooks
import com.aiautoclicker.engine.MacroExitReason
import com.aiautoclicker.engine.MacroRunner
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class MacroRunnerTest {

    @Test
    fun executesActionsInOrderAndHonorsCycleRepeatCount() = runTest {
        val log = mutableListOf<String>()
        val macro = Macro(
            name = "Test",
            repeatMode = RepeatMode.COUNT,
            repeatCount = 2,
            actions = listOf(
                MacroAction(type = MacroActionType.FIXED_TAP, label = "A", delayBeforeMs = 0, delayAfterMs = 0),
                MacroAction(type = MacroActionType.FIXED_TAP, label = "B", enabled = false, delayBeforeMs = 0, delayAfterMs = 0),
                MacroAction(type = MacroActionType.OCR_MATCH, label = "C", delayBeforeMs = 0, delayAfterMs = 0)
            )
        )

        val hooks = object : MacroExecutorHooks {
            override fun isRunning() = true
            override suspend fun delayInterruptible(ms: Long) = true
            override suspend fun executeFixedTap(action: MacroAction): Boolean {
                log.add(action.label)
                return true
            }
            override suspend fun executeOcrMatch(action: MacroAction): Boolean {
                log.add(action.label)
                return true
            }
            override fun onProgress(macroName: String, actionIndex: Int, totalActions: Int, actionLabel: String, cycle: Int, targetCycles: Int) = Unit
        }

        val runner = MacroRunner()
        val reason = runner.run(macro, hooks, resumeIfPaused = false)
        assertEquals(MacroExitReason.COMPLETED, reason)
        assertEquals(listOf("A", "C", "A", "C"), log)
    }

    @Test
    fun pausesAndResumesFromExactPausedActionAndResetClearsIt() = runTest {
        val log = mutableListOf<String>()
        var running = true
        val macro = Macro(
            name = "PauseTest",
            repeatMode = RepeatMode.ONCE,
            actions = listOf(
                MacroAction(type = MacroActionType.FIXED_TAP, label = "Step1", delayBeforeMs = 0, delayAfterMs = 0),
                MacroAction(type = MacroActionType.FIXED_TAP, label = "Step2", delayBeforeMs = 0, delayAfterMs = 0),
                MacroAction(type = MacroActionType.FIXED_TAP, label = "Step3", delayBeforeMs = 0, delayAfterMs = 0)
            )
        )

        val hooks = object : MacroExecutorHooks {
            override fun isRunning() = running
            override suspend fun delayInterruptible(ms: Long) = running
            override suspend fun executeFixedTap(action: MacroAction): Boolean {
                log.add(action.label)
                if (action.label == "Step1") running = false // Simulate Pause right after Step1!
                return true
            }
            override suspend fun executeOcrMatch(action: MacroAction) = true
            override fun onProgress(macroName: String, actionIndex: Int, totalActions: Int, actionLabel: String, cycle: Int, targetCycles: Int) = Unit
        }

        val runner = MacroRunner()
        val pauseRes = runner.run(macro, hooks, resumeIfPaused = false)
        assertEquals(MacroExitReason.PAUSED, pauseRes)
        assertEquals(1, runner.pausedActionIndex)
        assertEquals(listOf("Step1"), log)

        running = true
        val resumeRes = runner.run(macro, hooks, resumeIfPaused = true)
        assertEquals(MacroExitReason.COMPLETED, resumeRes)
        assertEquals(listOf("Step1", "Step2", "Step3"), log)

        runner.reset()
        assertEquals(0, runner.pausedActionIndex)
    }

    @Test
    fun localRepeatActionHandlesIndexZeroSafely() = runTest {
        val log = mutableListOf<String>()
        val macro = Macro(
            name = "RepeatSafe",
            repeatMode = RepeatMode.ONCE,
            actions = listOf(
                MacroAction(type = MacroActionType.REPEAT, label = "BadIndex0", repeatCount = 2, repeatFromIndex = 0, delayBeforeMs = 0, delayAfterMs = 0),
                MacroAction(type = MacroActionType.FIXED_TAP, label = "Hit", delayBeforeMs = 0, delayAfterMs = 0)
            )
        )

        val hooks = object : MacroExecutorHooks {
            override fun isRunning() = true
            override suspend fun delayInterruptible(ms: Long) = true
            override suspend fun executeFixedTap(action: MacroAction): Boolean {
                log.add(action.label)
                return true
            }
            override suspend fun executeOcrMatch(action: MacroAction) = true
            override fun onProgress(macroName: String, actionIndex: Int, totalActions: Int, actionLabel: String, cycle: Int, targetCycles: Int) = Unit
        }

        val res = MacroRunner().run(macro, hooks, resumeIfPaused = false)
        assertEquals(MacroExitReason.COMPLETED, res)
        assertEquals(listOf("Hit"), log)
    }
}
