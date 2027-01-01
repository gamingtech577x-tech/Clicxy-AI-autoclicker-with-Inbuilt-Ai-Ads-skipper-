package com.aiautoclicker.core

import java.util.UUID

enum class AutomationState {
    STOPPED,
    RUNNING,
    PAUSED
}

enum class AutomationMode {
    OCR_MATCH,
    MACRO,
    AI_SMART_CLICK
}

enum class AppRunMode {
    CLICKER_ONLY,
    SKIPPER_ONLY,
    BOTH_AUTO
}

enum class AutoSkipStatus(val displayLabel: String) {
    DISABLED("Disabled"),
    WAITING_FOR_PERMISSION("Waiting for permission"),
    SCANNING("Scanning"),
    CANDIDATE_FOUND("Candidate found"),
    REJECTED("Rejected"),
    TAPPED("Tapped"),
    ERROR("Error")
}

enum class ToolbarLayout {
    VERTICAL,
    TWO_COLUMN,
    THREE_COLUMN,
    HORIZONTAL
}

enum class RepeatMode {
    ONCE,
    COUNT,
    INFINITE
}

enum class MacroActionType {
    FIXED_TAP,
    OCR_MATCH,
    DELAY,
    REPEAT,
    LONG_PRESS,
    SWIPE,
    WAIT_TEXT,
    WAIT_IMAGE
}

data class NormalizedRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun width(): Float = (right - left).coerceAtLeast(0f)
    fun height(): Float = (bottom - top).coerceAtLeast(0f)
    fun centerX(): Float = (left + right) / 2f
    fun centerY(): Float = (top + bottom) / 2f

    fun clamped(): NormalizedRect {
        val l = left.coerceIn(0f, 1f)
        val t = top.coerceIn(0f, 1f)
        val r = right.coerceIn(0f, 1f)
        val b = bottom.coerceIn(0f, 1f)
        return NormalizedRect(
            left = minOf(l, r),
            top = minOf(t, b),
            right = maxOf(l, r),
            bottom = maxOf(t, b)
        )
    }
}

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    fun width(): Int = (right - left).coerceAtLeast(0)
    fun height(): Int = (bottom - top).coerceAtLeast(0)
    fun centerX(): Int = left + width() / 2
    fun centerY(): Int = top + height() / 2
    fun isEmpty(): Boolean = width() <= 0 || height() <= 0

    fun containsPoint(x: Int, y: Int): Boolean =
        x >= left && x <= right && y >= top && y <= bottom

    fun overlapArea(other: PixelRect): Long {
        val ix1 = maxOf(left, other.left)
        val iy1 = maxOf(top, other.top)
        val ix2 = minOf(right, other.right)
        val iy2 = minOf(bottom, other.bottom)
        if (ix2 <= ix1 || iy2 <= iy1) return 0L
        return (ix2 - ix1).toLong() * (iy2 - iy1).toLong()
    }

    fun area(): Long = width().toLong() * height().toLong()

    fun iou(other: PixelRect): Float {
        val inter = overlapArea(other).toFloat()
        if (inter <= 0f) return 0f
        val union = (area() + other.area()).toFloat() - inter
        return if (union > 0f) inter / union else 0f
    }
}

data class TargetArea(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rect: NormalizedRect,
    val enabled: Boolean = true,
    val savedDisplayWidth: Int = 0,
    val savedDisplayHeight: Int = 0,
    val savedRotation: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

data class MacroAction(
    val id: String = UUID.randomUUID().toString(),
    val type: MacroActionType,
    val label: String,
    val enabled: Boolean = true,
    val delayBeforeMs: Long = 100L,
    val delayAfterMs: Long = 200L,
    val normX: Float = 0.5f,
    val normY: Float = 0.5f,
    val endNormX: Float = 0.5f,
    val endNormY: Float = 0.25f,
    val targetAreaId: String? = null,
    val fixedText: String? = null,
    val templateRefId: String? = null,
    val matchModeName: String = "PARTIAL",
    val caseSensitive: Boolean = false,
    val timeoutMs: Long = 15_000L,
    val confidenceThreshold: Float = 0.85f,
    val durationMs: Long = 500L,
    val repeatCount: Int = 2,
    val repeatFromIndex: Int = 0
)

data class Macro(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val actions: List<MacroAction> = emptyList(),
    val repeatMode: RepeatMode = RepeatMode.ONCE,
    val repeatCount: Int = 1,
    val updatedAt: Long = System.currentTimeMillis()
)

data class SkipReference(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val imagePath: String,
    val roi: NormalizedRect = NormalizedRect(0f, 0f, 1f, 1f),
    val width: Int,
    val height: Int,
    val enabled: Boolean = true,
    val confidenceThreshold: Float = 0.85f,
    val createdAt: Long = System.currentTimeMillis()
)

data class AppSettings(
    val ocrFuzzyThreshold: Int = 99,
    val ocrTestMode: Boolean = false,
    val ocrScanIntervalMs: Long = 650L,
    val showFloatingDiagnostics: Boolean = false,
    val autoSkipEnabled: Boolean = false,
    val autoSkipUseAccessibility: Boolean = true,
    val autoSkipUseOcr: Boolean = true,
    val autoSkipUseTemplateMatching: Boolean = true,
    val autoSkipTemplateThreshold: Float = 0.85f,
    val autoSkipCooldownMs: Long = 2500L,
    val autoSkipStabilityFrames: Int = 2,
    val autoSkipRegion: NormalizedRect? = null,
    val autoSkipTestMode: Boolean = true,
    val toolbarLayout: ToolbarLayout = ToolbarLayout.TWO_COLUMN,
    val toolbarCollapsed: Boolean = false,
    val toolbarScale: Float = 0.82f,
    val toolbarShowLabels: Boolean = true,
    val toolbarOrder: List<String> = DEFAULT_TOOLBAR_ORDER,
    val toolbarX: Int = -1,
    val toolbarY: Int = -1,
    val showAdMonitor: Boolean = true,
    val adMonitorExpanded: Boolean = true,
    val adMonitorX: Int = -1,
    val adMonitorY: Int = -1,
    val autoSwitchOnAd: Boolean = true,
    val runMode: AppRunMode = AppRunMode.BOTH_AUTO,
    val aiEnabled: Boolean = false,
    val aiVerifyAds: Boolean = true,
    val aiModelId: String = DEFAULT_AI_MODEL,
    val aiMinCooldownSec: Int = 2,
    val aiDailyCallLimit: Int = 250,
    val aiSmartClickPrompt: String = "",
    // Per-feature On/Off toggles for the Advanced AI Automation Engine upgrade
    val dynamicTrackingEnabled: Boolean = true,
    val nlAutomationEnabled: Boolean = true,
    val advancedMacroEnabled: Boolean = true,
    val smartOcrRulesEnabled: Boolean = true,
    val errorRecoveryEnabled: Boolean = true,
    val historyLoggingEnabled: Boolean = true,
    val recoveryMaxRetries: Int = 3,
    val recoveryRetryIntervalMs: Long = 800L,
    val recoveryMaxWaitMs: Long = 15_000L,
    val recoveryAutoPause: Boolean = true,
    val recoveryNotifyOnError: Boolean = true,
    val recoveryLogAttempts: Boolean = true,
    val accessibilityProtectionEnabled: Boolean = true,
    val activeAiGoalId: String? = null,
    val languageCode: String = "",
    val settingsSchemaVersion: Int = 8,
    val activeMacroId: String? = null,
    val activeMode: AutomationMode = AutomationMode.OCR_MATCH,
    val lastTargetText: String = "",
    val tapDurationMs: Long = 45L,
    val onboardingCompleted: Boolean = false
) {
    companion object {
        const val DEFAULT_AI_MODEL: String = "gemini-3.5-flash-lite"
        val DEFAULT_TOOLBAR_ORDER: List<String> = listOf(
            "play", "stop", "area", "point", "macro", "skip", "settings", "hide", "exit"
        )
    }
}

data class DiagnosticSnapshot(
    val targetText: String = "",
    val candidateText: String = "",
    val similarity: Float = 0f,
    val tapX: Int = -1,
    val tapY: Int = -1,
    val lastAction: String = "Idle",
    val ambiguousCount: Int = 0,
    val isTestMode: Boolean = false,
    val timestamp: Long = 0L,
    val source: String = "OCR",
    val autoSkipStatus: AutoSkipStatus = AutoSkipStatus.DISABLED,
    val autoSkipDetail: String = "Disabled",
    val autoSkipConfidence: Float = 0f,
    val autoSkipRect: PixelRect? = null,
    val autoSkipSource: String = "",
    val currentMacroName: String = "",
    val currentActionIndex: Int = 0,
    val totalActions: Int = 0,
    val currentActionLabel: String = "",
    val currentCycle: Int = 0,
    val targetCycles: Int = 0,
    val statusMessage: String = "Ready"
)

data class HighlightBox(
    val rect: PixelRect,
    val label: String,
    val isTestMode: Boolean,
    val isAmbiguous: Boolean = false,
    val isAutoSkip: Boolean = false
)

data class TapMarker(
    val id: String = UUID.randomUUID().toString(),
    val number: Int,
    val normX: Float,
    val normY: Float,
    val label: String = "Point $number"
)
