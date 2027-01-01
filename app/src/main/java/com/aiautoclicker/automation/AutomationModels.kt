package com.aiautoclicker.automation

import com.aiautoclicker.core.NormalizedRect
import com.aiautoclicker.core.PixelRect
import java.util.UUID

// ---------------- Feature 1: Dynamic Element Tracking ----------------

enum class TrackingMethod(val label: String) {
    OCR_TEXT("OCR Text"),
    AI_VISION("AI Vision"),
    MANUAL_REGION("Manual Region"),
    IMAGE_TEMPLATE("Image Template")
}

enum class TextMatchMode(val label: String) {
    EXACT("Exact"),
    PARTIAL("Partial"),
    APPROXIMATE("Approximate")
}

data class TrackedTarget(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val method: TrackingMethod = TrackingMethod.OCR_TEXT,
    val textQuery: String = "",
    val aiPrompt: String = "",
    val region: NormalizedRect? = null,
    val templateRefId: String? = null,
    val matchMode: TextMatchMode = TextMatchMode.PARTIAL,
    val caseSensitive: Boolean = false,
    val minConfidence: Float = 0.80f,
    val enabled: Boolean = true,
    val savedDisplayWidth: Int = 0,
    val savedDisplayHeight: Int = 0,
    val lastNormRect: NormalizedRect? = null,
    val lastConfidence: Float = 0f,
    val lastStatus: String = "Idle",
    val lastSeenAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)

data class TrackCandidate(
    val label: String,
    val rect: PixelRect,
    val normRect: NormalizedRect,
    val confidence: Float,
    val method: TrackingMethod,
    val reason: String
)

sealed class TrackResult {
    data class Found(val candidate: TrackCandidate, val moved: Boolean) : TrackResult()
    data class Ambiguous(val candidates: List<TrackCandidate>, val reason: String) : TrackResult()
    data class NotFound(val reason: String) : TrackResult()
}

// ---------------- Feature 2: Natural Language Automation ----------------

enum class WorkflowStepType(val label: String) {
    MONITOR("Monitor screen"),
    DETECT_TARGET("Detect target"),
    WAIT_TEXT("Wait for text"),
    WAIT_DISAPPEAR("Wait until disappears"),
    WAIT_LOADING("Wait for loading"),
    WAIT_IMAGE("Wait for image"),
    VERIFY_TARGET("Verify target"),
    TAP_TARGET("Click / tap target"),
    LONG_PRESS("Long press"),
    SWIPE("Swipe"),
    DELAY("Wait / delay"),
    REPEAT("Repeat steps"),
    STOP_AUTOMATION("Stop automation"),
    COMPLETE("Report completion")
}

data class WorkflowStep(
    val id: String = UUID.randomUUID().toString(),
    val type: WorkflowStepType,
    val title: String,
    val targetText: String = "",
    val templateName: String = "",
    val method: TrackingMethod = TrackingMethod.OCR_TEXT,
    val timeoutMs: Long = 15_000L,
    val durationMs: Long = 1_000L,
    val repeatCount: Int = 1,
    val repeatFromIndex: Int = 0,
    val normX: Float = 0.5f,
    val normY: Float = 0.5f,
    val endNormX: Float = 0.5f,
    val endNormY: Float = 0.25f,
    val enabled: Boolean = true,
    val lastStatus: String = "Pending"
)

data class AutomationWorkflow(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rawInstruction: String,
    val steps: List<WorkflowStep>,
    val repeatCount: Int = 1,
    val timeoutMs: Long = 30_000L,
    val stopConditionText: String = "",
    val source: String = "Offline Parser",
    val warnings: List<String> = emptyList(),
    val isAmbiguous: Boolean = false,
    val isSensitive: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

// ---------------- Feature 4: Smart OCR + Conditional Automation ----------------

enum class RuleConditionType(val label: String) {
    TEXT_APPEARS("Text appears"),
    TEXT_DISAPPEARS("Text disappears"),
    TEXT_CHANGED("Text changes"),
    IMAGE_DETECTED("Image detected"),
    TARGET_AVAILABLE("Tracked target ready"),
    SCREEN_UNCHANGED("Screen unchanged")
}

enum class RuleActionType(val label: String) {
    TAP_TARGET("Perform tap"),
    RUN_MACRO("Run saved macro"),
    PAUSE_AUTOMATION("Pause automation"),
    STOP_AUTOMATION("Stop automation"),
    NOTIFY_USER("Notify user")
}

data class AutomationRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val conditionType: RuleConditionType = RuleConditionType.TEXT_APPEARS,
    val targetPhrases: String = "",
    val matchMode: TextMatchMode = TextMatchMode.PARTIAL,
    val caseSensitive: Boolean = false,
    val regionAreaId: String? = null,
    val templateRefId: String? = null,
    val trackedTargetId: String? = null,
    val unchangedDurationMs: Long = 4_000L,
    val confidenceThreshold: Float = 0.85f,
    val timeoutMs: Long = 20_000L,
    val recheckIntervalMs: Long = 600L,
    val retryLimit: Int = 3,
    val actionType: RuleActionType = RuleActionType.TAP_TARGET,
    val macroId: String? = null,
    val notifyMessage: String = "",
    val lastStatus: String = "Idle",
    val updatedAt: Long = System.currentTimeMillis()
)

// ---------------- Feature 5: AI Error Recovery + Automation History ----------------

enum class RecoveryCondition(val label: String) {
    TARGET_NOT_FOUND("Target not found"),
    TARGET_MOVED("Target moved"),
    TARGET_DISAPPEARED("Target disappeared"),
    MULTIPLE_TARGETS("Multiple targets"),
    SCREEN_CHANGED("Unexpected screen change"),
    ACCESSIBILITY_DISCONNECTED("Accessibility disconnected"),
    ACTION_FAILED("Action failed"),
    LOW_CONFIDENCE("Low confidence"),
    APP_UNRESPONSIVE("App unresponsive"),
    TIMEOUT("Timed out")
}

enum class RecoveryActionType(val label: String) {
    RETRY("Retry safe action"),
    RECHECK_SCREEN("Recheck screen"),
    WAIT_LOADING("Wait for loading"),
    ASK_USER("Ask user to choose"),
    PAUSE("Pause automation"),
    STOP("Stop safely")
}

data class RecoverySettings(
    val maxRetries: Int = 3,
    val retryIntervalMs: Long = 800L,
    val maxWaitMs: Long = 15_000L,
    val autoPauseOnFailure: Boolean = true,
    val notifyOnError: Boolean = true,
    val logRecoveryAttempts: Boolean = true
)

data class RecoveryDecision(
    val action: RecoveryActionType,
    val waitMs: Long,
    val attempt: Int,
    val message: String
)

enum class EventStatus(val label: String) {
    SUCCESS("Success"),
    WAITING("Waiting"),
    RECOVERY("Recovery"),
    WARNING("Warning"),
    FAILED("Failed"),
    STOPPED("Stopped")
}

data class AutomationEvent(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val source: String,
    val actionName: String,
    val detectionResult: String,
    val confidence: Float? = null,
    val status: EventStatus,
    val recoveryAttempt: Int = 0,
    val finalResult: String
)

data class InAppAlert(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val title: String,
    val message: String,
    val read: Boolean = false
)

data class AiSmartGoal(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val prompt: String,
    val updatedAt: Long = System.currentTimeMillis()
)
