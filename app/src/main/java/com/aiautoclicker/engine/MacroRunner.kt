package com.aiautoclicker.engine

import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.RepeatMode

/**
 * Callback interface decoupling macro execution from Android services so macro order,
 * repeat counts, pause/resume from exact paused action, and stop reset are 100% unit-testable.
 */
interface MacroExecutorHooks {
    fun isRunning(): Boolean
    suspend fun delayInterruptible(ms: Long): Boolean
    suspend fun executeFixedTap(action: MacroAction): Boolean
    suspend fun executeOcrMatch(action: MacroAction): Boolean
    fun onProgress(macroName: String, actionIndex: Int, totalActions: Int, actionLabel: String, cycle: Int, targetCycles: Int)
}

enum class MacroExitReason {
    COMPLETED,
    PAUSED,
    STOPPED,
    EMPTY_MACRO
}

class MacroRunner {

    var pausedActionIndex: Int = 0
        private set
    var pausedCycle: Int = 1
        private set
    private var pausedMacroId: String? = null
    private val localRepeatCounters = mutableMapOf<String, Int>()

    fun reset() {
        pausedActionIndex = 0
        pausedCycle = 1
        pausedMacroId = null
        localRepeatCounters.clear()
    }

    suspend fun run(macro: Macro, hooks: MacroExecutorHooks, resumeIfPaused: Boolean): MacroExitReason {
        val actions = macro.actions
        if (actions.isEmpty()) {
            reset()
            return MacroExitReason.EMPTY_MACRO
        }

        val targetCycles = when (macro.repeatMode) {
            RepeatMode.ONCE -> 1
            RepeatMode.COUNT -> macro.repeatCount.coerceAtLeast(1)
            RepeatMode.INFINITE -> 0 // 0 means unlimited
        }

        var cycle: Int
        var startIndex: Int
        if (resumeIfPaused && pausedMacroId == macro.id) {
            cycle = pausedCycle.coerceAtLeast(1)
            startIndex = pausedActionIndex.coerceIn(0, actions.lastIndex)
        } else {
            reset()
            cycle = 1
            startIndex = 0
            pausedMacroId = macro.id
        }

        while (targetCycles == 0 || cycle <= targetCycles) {
            var idx = startIndex
            startIndex = 0 // Subsequent cycles always start from index 0

            while (idx < actions.size) {
                if (!hooks.isRunning()) {
                    pausedActionIndex = idx
                    pausedCycle = cycle
                    pausedMacroId = macro.id
                    return MacroExitReason.PAUSED
                }

                val action = actions[idx]
                hooks.onProgress(
                    macroName = macro.name,
                    actionIndex = idx + 1,
                    totalActions = actions.size,
                    actionLabel = action.label,
                    cycle = cycle,
                    targetCycles = targetCycles
                )

                if (!action.enabled) {
                    idx++
                    continue
                }

                if (action.delayBeforeMs > 0L) {
                    if (!hooks.delayInterruptible(action.delayBeforeMs)) {
                        pausedActionIndex = idx
                        pausedCycle = cycle
                        pausedMacroId = macro.id
                        return MacroExitReason.PAUSED
                    }
                }

                when (action.type) {
                    MacroActionType.FIXED_TAP -> {
                        if (!hooks.isRunning()) {
                            pausedActionIndex = idx
                            pausedCycle = cycle
                            pausedMacroId = macro.id
                            return MacroExitReason.PAUSED
                        }
                        hooks.executeFixedTap(action)
                    }

                    MacroActionType.OCR_MATCH -> {
                        if (!hooks.isRunning()) {
                            pausedActionIndex = idx
                            pausedCycle = cycle
                            pausedMacroId = macro.id
                            return MacroExitReason.PAUSED
                        }
                        hooks.executeOcrMatch(action)
                    }

                    MacroActionType.DELAY -> {
                        if (action.durationMs > 0L) {
                            if (!hooks.delayInterruptible(action.durationMs)) {
                                pausedActionIndex = idx
                                pausedCycle = cycle
                                pausedMacroId = macro.id
                                return MacroExitReason.PAUSED
                            }
                        }
                    }

                    MacroActionType.REPEAT -> {
                        val done = localRepeatCounters.getOrDefault(action.id, 0)
                        val maxRepeats = action.repeatCount.coerceAtLeast(1)
                        if (done < maxRepeats && idx > 0) {
                            localRepeatCounters[action.id] = done + 1
                            val target = action.repeatFromIndex.coerceIn(0, idx - 1)
                            idx = target
                            continue
                        } else {
                            localRepeatCounters.remove(action.id)
                        }
                    }
                }

                if (action.delayAfterMs > 0L) {
                    if (!hooks.delayInterruptible(action.delayAfterMs)) {
                        pausedActionIndex = idx + 1
                        pausedCycle = cycle
                        pausedMacroId = macro.id
                        if (pausedActionIndex >= actions.size) {
                            pausedActionIndex = 0
                            pausedCycle = cycle + 1
                        }
                        return MacroExitReason.PAUSED
                    }
                }

                idx++
            }

            localRepeatCounters.clear()
            cycle++
            pausedActionIndex = 0
            pausedCycle = cycle
        }

        reset()
        return MacroExitReason.COMPLETED
    }
}
