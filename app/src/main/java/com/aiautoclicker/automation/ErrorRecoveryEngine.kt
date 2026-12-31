package com.aiautoclicker.automation

/**
 * Pure-Kotlin AI Error Detection & Recovery Engine (Feature 5).
 *
 * Classifies failures across all 10 supported automation failure conditions and produces
 * bounded, deterministic recovery decisions respecting the user's retry, wait, auto-pause,
 * and feature On/Off settings.
 */
class ErrorRecoveryEngine {

    private val retryCounts = HashMap<String, Int>()
    private val firstWaitAt = HashMap<String, Long>()

    @Synchronized
    fun reset(key: String? = null) {
        if (key == null) {
            retryCounts.clear()
            firstWaitAt.clear()
        } else {
            retryCounts.remove(key)
            firstWaitAt.remove(key)
        }
    }

    @Synchronized
    fun decide(
        stepKey: String,
        condition: RecoveryCondition,
        settings: RecoverySettings,
        recoveryEnabled: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): RecoveryDecision {
        // When user turned Error Recovery OFF, fail cleanly and safely without retrying blindly
        if (!recoveryEnabled) {
            return RecoveryDecision(
                action = if (settings.autoPauseOnFailure) RecoveryActionType.PAUSE else RecoveryActionType.STOP,
                waitMs = 0L,
                attempt = 0,
                message = "Recovery disabled — ${condition.label}"
            )
        }

        // Conditions that should never be blindly retried
        if (condition == RecoveryCondition.ACCESSIBILITY_DISCONNECTED) {
            return RecoveryDecision(
                action = RecoveryActionType.STOP,
                waitMs = 0L,
                attempt = 0,
                message = "Accessibility service disconnected — re-enable to resume"
            )
        }

        if (condition == RecoveryCondition.MULTIPLE_TARGETS) {
            return RecoveryDecision(
                action = RecoveryActionType.ASK_USER,
                waitMs = 0L,
                attempt = 0,
                message = "Multiple matching targets found — user selection required"
            )
        }

        val maxRetries = settings.maxRetries.coerceIn(0, 10)
        val intervalMs = settings.retryIntervalMs.coerceIn(250L, 10_000L)
        val maxWaitMs = settings.maxWaitMs.coerceIn(2_000L, 120_000L)

        val waitStart = firstWaitAt.getOrPut(stepKey) { nowMs }
        val elapsedWait = nowMs - waitStart

        if (elapsedWait >= maxWaitMs || condition == RecoveryCondition.TIMEOUT) {
            return RecoveryDecision(
                action = if (settings.autoPauseOnFailure) RecoveryActionType.PAUSE else RecoveryActionType.STOP,
                waitMs = 0L,
                attempt = retryCounts[stepKey] ?: 0,
                message = "${condition.label} after ${elapsedWait / 1000}s — stopped safely"
            )
        }

        val attempt = (retryCounts[stepKey] ?: 0) + 1
        if (attempt > maxRetries) {
            return RecoveryDecision(
                action = if (settings.autoPauseOnFailure) RecoveryActionType.PAUSE else RecoveryActionType.STOP,
                waitMs = 0L,
                attempt = retryCounts[stepKey] ?: 0,
                message = "${condition.label} — exceeded $maxRetries retries"
            )
        }

        retryCounts[stepKey] = attempt
        val action = when (condition) {
            RecoveryCondition.TARGET_MOVED -> RecoveryActionType.RECHECK_SCREEN
            RecoveryCondition.TARGET_NOT_FOUND,
            RecoveryCondition.TARGET_DISAPPEARED,
            RecoveryCondition.LOW_CONFIDENCE -> RecoveryActionType.RECHECK_SCREEN
            RecoveryCondition.APP_UNRESPONSIVE,
            RecoveryCondition.SCREEN_CHANGED -> RecoveryActionType.WAIT_LOADING
            RecoveryCondition.ACTION_FAILED -> RecoveryActionType.RETRY
            RecoveryCondition.MULTIPLE_TARGETS -> RecoveryActionType.ASK_USER
            RecoveryCondition.ACCESSIBILITY_DISCONNECTED -> RecoveryActionType.STOP
            RecoveryCondition.TIMEOUT -> RecoveryActionType.STOP
        }
        val waitMs = when (action) {
            RecoveryActionType.WAIT_LOADING -> (intervalMs * 2L).coerceAtMost(4_000L)
            RecoveryActionType.RECHECK_SCREEN -> intervalMs
            else -> intervalMs
        }
        return RecoveryDecision(
            action = action,
            waitMs = waitMs,
            attempt = attempt,
            message = "${condition.label} — ${action.label} ($attempt/$maxRetries)"
        )
    }

    @Synchronized
    fun recordSuccess(stepKey: String) {
        retryCounts.remove(stepKey)
        firstWaitAt.remove(stepKey)
    }

    @Synchronized
    fun attemptCount(stepKey: String): Int = retryCounts[stepKey] ?: 0
}
