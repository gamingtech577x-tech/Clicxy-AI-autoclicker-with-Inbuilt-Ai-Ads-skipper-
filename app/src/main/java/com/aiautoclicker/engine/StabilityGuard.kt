package com.aiautoclicker.engine

import com.aiautoclicker.core.PixelRect

/**
 * Prevents jittery or repeated Auto Skip taps:
 * - Requires [requiredStableFrames] consecutive detections of the same candidate region.
 * - Enforces [cooldownMs] after each tap.
 * - Refuses to tap the same unchanged button repeatedly until it disappears from at least one frame.
 */
class StabilityGuard {

    data class CandidateKey(
        val source: String,
        val labelOrRefId: String,
        val rect: PixelRect
    ) {
        fun isSameTarget(other: CandidateKey): Boolean {
            if (source != other.source || labelOrRefId != other.labelOrRefId) return false
            if (rect.iou(other.rect) >= 0.4f) return true
            val dx = rect.centerX() - other.rect.centerX()
            val dy = rect.centerY() - other.rect.centerY()
            val tol = maxOf(rect.width(), rect.height(), 48) * 0.6f
            return (dx * dx + dy * dy) <= tol * tol
        }
    }

    enum class Decision {
        WAIT_FOR_STABILITY,
        READY_TO_TAP,
        COOLDOWN,
        UNCHANGED_BUTTON
    }

    private var lastCandidate: CandidateKey? = null
    private var consecutiveCount: Int = 0
    private var lastTappedCandidate: CandidateKey? = null
    private var lastTapTimestampMs: Long = 0L

    @Synchronized
    fun reset() {
        lastCandidate = null
        consecutiveCount = 0
        lastTappedCandidate = null
        lastTapTimestampMs = 0L
    }

    @Synchronized
    fun onNoCandidate() {
        lastCandidate = null
        consecutiveCount = 0
        // Candidate disappeared — clear unchanged lock so a future distinct skip button can tap
        lastTappedCandidate = null
    }

    @Synchronized
    fun evaluate(
        candidate: CandidateKey,
        nowMs: Long,
        requiredStableFrames: Int,
        cooldownMs: Long
    ): Decision {
        val needed = requiredStableFrames.coerceIn(1, 5)
        if (lastTapTimestampMs > 0L && nowMs - lastTapTimestampMs < cooldownMs) {
            return Decision.COOLDOWN
        }

        val tapped = lastTappedCandidate
        if (tapped != null && tapped.isSameTarget(candidate)) {
            return Decision.UNCHANGED_BUTTON
        }

        val prev = lastCandidate
        if (prev != null && prev.isSameTarget(candidate)) {
            consecutiveCount++
        } else {
            lastCandidate = candidate
            consecutiveCount = 1
        }

        return if (consecutiveCount >= needed) {
            Decision.READY_TO_TAP
        } else {
            Decision.WAIT_FOR_STABILITY
        }
    }

    @Synchronized
    fun recordTap(candidate: CandidateKey, nowMs: Long) {
        lastTappedCandidate = candidate
        lastTapTimestampMs = nowMs
        consecutiveCount = 0
        lastCandidate = null
    }
}
