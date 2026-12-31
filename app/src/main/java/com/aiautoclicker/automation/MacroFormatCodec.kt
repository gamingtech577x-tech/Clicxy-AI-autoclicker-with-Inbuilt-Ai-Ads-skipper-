package com.aiautoclicker.automation

import com.aiautoclicker.core.Macro
import com.aiautoclicker.core.MacroAction
import com.aiautoclicker.core.MacroActionType
import com.aiautoclicker.core.RepeatMode
import com.google.gson.GsonBuilder
import java.util.UUID

/**
 * Validated JSON Import / Export codec for Clicxy macros (Feature 3).
 * Uses versioned envelope so future macro upgrades remain backward-compatible.
 */
object MacroFormatCodec {

    private const val FORMAT_ID = "clicxy-macro-v1"
    private val gson = GsonBuilder().setPrettyPrinting().create()

    private data class MacroEnvelope(
        val format: String = FORMAT_ID,
        val exportedAt: Long = System.currentTimeMillis(),
        val macro: Macro
    )

    fun exportToJson(macro: Macro): String {
        return gson.toJson(MacroEnvelope(macro = macro))
    }

    fun importFromJson(rawJson: String): Result<Macro> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "Macro file is empty" }
        val macro = if (trimmed.contains("\"format\"")) {
            val env = gson.fromJson(trimmed, MacroEnvelope::class.java)
                ?: error("Could not parse macro envelope")
            require(env.format.startsWith("clicxy-macro")) { "Unsupported macro format: ${env.format}" }
            env.macro
        } else {
            gson.fromJson(trimmed, Macro::class.java)
                ?: error("Could not parse macro JSON")
        }
        require(macro.name.isNotBlank()) { "Macro name is missing" }
        val sanitizedActions = macro.actions.mapIndexed { idx, a ->
            val safeType = runCatching { a.type }.getOrDefault(MacroActionType.FIXED_TAP)
            MacroAction(
                id = a.id.ifBlank { UUID.randomUUID().toString() },
                type = safeType,
                label = a.label.ifBlank { "Step ${idx + 1}" }.take(60),
                enabled = a.enabled,
                delayBeforeMs = a.delayBeforeMs.coerceIn(0L, 60_000L),
                delayAfterMs = a.delayAfterMs.coerceIn(0L, 60_000L),
                normX = a.normX.coerceIn(0f, 1f),
                normY = a.normY.coerceIn(0f, 1f),
                endNormX = a.endNormX.coerceIn(0f, 1f),
                endNormY = a.endNormY.coerceIn(0f, 1f),
                targetAreaId = a.targetAreaId,
                fixedText = a.fixedText,
                templateRefId = a.templateRefId,
                matchModeName = a.matchModeName.ifBlank { "PARTIAL" },
                caseSensitive = a.caseSensitive,
                timeoutMs = a.timeoutMs.coerceIn(1_000L, 120_000L),
                confidenceThreshold = a.confidenceThreshold.coerceIn(0.55f, 0.99f),
                durationMs = a.durationMs.coerceIn(50L, 60_000L),
                repeatCount = a.repeatCount.coerceIn(1, 999),
                repeatFromIndex = a.repeatFromIndex.coerceAtLeast(0)
            )
        }
        Macro(
            id = UUID.randomUUID().toString(),
            name = macro.name.trim().take(50),
            actions = sanitizedActions,
            repeatMode = runCatching { macro.repeatMode }.getOrDefault(RepeatMode.ONCE),
            repeatCount = macro.repeatCount.coerceIn(1, 9999),
            updatedAt = System.currentTimeMillis()
        )
    }

    fun validateStep(action: MacroAction): String? {
        if (action.label.isBlank()) return "Step label cannot be empty"
        return when (action.type) {
            MacroActionType.FIXED_TAP, MacroActionType.LONG_PRESS -> {
                if (action.normX !in 0f..1f || action.normY !in 0f..1f) "Tap coordinates out of range" else null
            }
            MacroActionType.SWIPE -> {
                if (action.normX !in 0f..1f || action.normY !in 0f..1f || action.endNormX !in 0f..1f || action.endNormY !in 0f..1f) {
                    "Swipe coordinates out of range"
                } else null
            }
            MacroActionType.OCR_MATCH, MacroActionType.WAIT_TEXT -> {
                if (action.fixedText.isNullOrBlank() && action.targetAreaId.isNullOrBlank()) {
                    "Provide target text or select a target region"
                } else null
            }
            MacroActionType.WAIT_IMAGE -> {
                if (action.templateRefId.isNullOrBlank()) "Select a saved image template" else null
            }
            MacroActionType.DELAY -> if (action.durationMs < 0L) "Delay must be non-negative" else null
            MacroActionType.REPEAT -> if (action.repeatCount < 1) "Repeat count must be >= 1" else null
        }
    }
}
