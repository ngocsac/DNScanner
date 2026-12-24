package com.example.docscan.engine

import com.example.docscan.model.DetectionResult
import com.example.docscan.model.DocumentQuad
import com.example.docscan.model.NormPoint
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Estimates inter-frame motion from compact luminance signatures.
 */
class MotionEstimator {
    private var previousSignature: FloatArray? = null

    fun estimateMotion(lumaSample: FloatArray): Float {
        val prev = previousSignature
        previousSignature = lumaSample.copyOf()
        if (prev == null || prev.size != lumaSample.size || lumaSample.isEmpty()) return 0f
        var diffSum = 0f
        for (i in lumaSample.indices) diffSum += abs(lumaSample[i] - prev[i])
        return (diffSum / (lumaSample.size * 255f)).coerceIn(0f, 1f)
    }

    fun reset() {
        previousSignature = null
    }
}

/**
 * Optical-shift-aware live document quad stabilizer adapted from Memento Read.
 *
 * - Transitions smoothly across SEARCHING -> ACQUIRING -> LOCKED / HOLDING.
 * - Uses global shift prediction (shiftX, shiftY), deadband anti-jitter, and per-corner outlier clamping.
 * - Confirms target switches over requiredSwitchFrames (3 static / 2 moving strong confidence).
 * - Accumulates stabilityScore by real elapsed time (targetSteadyMs = 650ms) so auto-capture feels
 *   identical at 15/30/60 fps, with cooldown protection after manual or auto capture.
 */
class LiveQuadStabilizer(
    val targetSteadyMs: Long = DEFAULT_TARGET_STEADY_MS,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    val requiredSwitchFrames: Int = DEFAULT_REQUIRED_SWITCH_FRAMES
) {
    enum class StabilizerPhase {
        SEARCHING,
        ACQUIRING,
        LOCKED,
        HOLDING
    }

    data class StabilizedState(
        val phase: StabilizerPhase,
        val displayQuad: DocumentQuad?,
        val confidence: Float,
        val stabilityScore: Float,
        val shouldAutoCapture: Boolean,
        val isInCooldown: Boolean
    )

    private var smoothedQuad: DocumentQuad? = null
    private var currentConfidence: Float = 0f
    private var pendingSwitchQuad: DocumentQuad? = null
    private var pendingSwitchCount: Int = 0
    private var missedFrames: Int = 0
    private var steadyAccumMs: Long = 0L
    private var lastTimestampMs: Long = 0L
    private var cooldownUntilMs: Long = 0L
    private var phase: StabilizerPhase = StabilizerPhase.SEARCHING
    private var isMoving: Boolean = false

    fun updateDetection(
        detection: DetectionResult,
        nowMs: Long,
        autoCaptureEnabled: Boolean
    ): StabilizedState {
        val dt = if (lastTimestampMs == 0L) 0L else (nowMs - lastTimestampMs).coerceIn(0L, 250L)
        lastTimestampMs = nowMs
        val inCooldown = nowMs < cooldownUntilMs
        isMoving = hypot(detection.shiftX, detection.shiftY) > MOVING_SHIFT_THRESHOLD

        if (!detection.isConfident) {
            missedFrames++
            val maxHold = if (isMoving) HOLD_FRAMES_MOVING else HOLD_FRAMES_STATIC
            steadyAccumMs = (steadyAccumMs - dt * 2L).coerceAtLeast(0L)
            pendingSwitchQuad = null
            pendingSwitchCount = 0

            val existing = smoothedQuad
            return if (existing != null && missedFrames <= maxHold) {
                val predicted = if (isMoving) existing.translated(detection.shiftX, detection.shiftY) else existing
                smoothedQuad = predicted
                phase = StabilizerPhase.HOLDING
                StabilizedState(
                    phase = phase,
                    displayQuad = predicted,
                    confidence = currentConfidence * 0.9f,
                    stabilityScore = (steadyAccumMs.toFloat() / targetSteadyMs).coerceIn(0f, 1f),
                    shouldAutoCapture = false,
                    isInCooldown = inCooldown
                )
            } else {
                smoothedQuad = null
                currentConfidence = 0f
                steadyAccumMs = 0L
                phase = StabilizerPhase.SEARCHING
                StabilizedState(
                    phase = phase,
                    displayQuad = null,
                    confidence = 0f,
                    stabilityScore = 0f,
                    shouldAutoCapture = false,
                    isInCooldown = inCooldown
                )
            }
        }

        missedFrames = 0
        val existing = smoothedQuad
        if (existing == null) {
            smoothedQuad = detection.quad
            currentConfidence = detection.confidence
            steadyAccumMs = 0L
            pendingSwitchQuad = null
            pendingSwitchCount = 0
            phase = StabilizerPhase.ACQUIRING
            return StabilizedState(phase, smoothedQuad, currentConfidence, 0f, false, inCooldown)
        }

        val predicted = if (isMoving) existing.translated(detection.shiftX, detection.shiftY) else existing
        val maxShift = predicted.maxCornerDelta(detection.quad)
        val avgShift = predicted.avgCornerDelta(detection.quad)
        val isSwitch = avgShift > SWITCH_AVG_THRESHOLD || maxShift > SWITCH_MAX_THRESHOLD
        val neededFrames = if (detection.confidence >= STRONG_SWITCH_CONF && isMoving) {
            (requiredSwitchFrames - 1).coerceAtLeast(1)
        } else requiredSwitchFrames

        val updatedQuad: DocumentQuad
        if (isSwitch) {
            val prevPending = pendingSwitchQuad
            pendingSwitchCount = if (prevPending != null && prevPending.avgCornerDelta(detection.quad) < PENDING_MATCH_TOL) {
                pendingSwitchCount + 1
            } else 1
            pendingSwitchQuad = detection.quad

            if (pendingSwitchCount >= neededFrames) {
                updatedQuad = detection.quad
                pendingSwitchQuad = null
                pendingSwitchCount = 0
                steadyAccumMs = 0L
                phase = StabilizerPhase.ACQUIRING
            } else {
                updatedQuad = predicted
                steadyAccumMs = (steadyAccumMs - dt).coerceAtLeast(0L)
                phase = StabilizerPhase.HOLDING
            }
        } else {
            pendingSwitchQuad = null
            pendingSwitchCount = 0
            updatedQuad = smoothWithDeadbandAndClamp(predicted, detection.quad)
            currentConfidence = currentConfidence * 0.6f + detection.confidence * 0.4f

            val frameMotion = existing.maxCornerDelta(updatedQuad)
            if (autoCaptureEnabled && !inCooldown && frameMotion <= STEADY_CORNER_TOL && !isMoving) {
                steadyAccumMs = (steadyAccumMs + dt).coerceAtMost(targetSteadyMs)
                phase = if (steadyAccumMs >= targetSteadyMs * 0.35f) StabilizerPhase.LOCKED else StabilizerPhase.ACQUIRING
            } else {
                steadyAccumMs = if (inCooldown || !autoCaptureEnabled) 0L else (steadyAccumMs - dt).coerceAtLeast(0L)
                phase = if (frameMotion <= STEADY_CORNER_TOL * 1.4f) StabilizerPhase.LOCKED else StabilizerPhase.ACQUIRING
            }
        }

        smoothedQuad = updatedQuad
        val score = (steadyAccumMs.toFloat() / targetSteadyMs).coerceIn(0f, 1f)
        val shouldCapture = autoCaptureEnabled && !inCooldown && score >= 1f
        if (shouldCapture) {
            cooldownUntilMs = nowMs + cooldownMs
            steadyAccumMs = 0L
        }
        return StabilizedState(
            phase = phase,
            displayQuad = updatedQuad,
            confidence = currentConfidence,
            stabilityScore = if (inCooldown) 0f else score,
            shouldAutoCapture = shouldCapture,
            isInCooldown = inCooldown
        )
    }

    private fun smoothWithDeadbandAndClamp(predicted: DocumentQuad, target: DocumentQuad): DocumentQuad {
        val corners = Array(4) { i ->
            val p = predicted[i]
            val t = target[i]
            val dist = p.distanceTo(t)
            when {
                dist < DEADBAND_TOL -> p
                dist > MAX_CORNER_STEP -> {
                    val scale = MAX_CORNER_STEP / dist
                    NormPoint(p.x + (t.x - p.x) * scale, p.y + (t.y - p.y) * scale).coerceInUnit()
                }
                else -> {
                    val alpha = if (dist > 0.04f) 0.48f else 0.30f
                    NormPoint(p.x + (t.x - p.x) * alpha, p.y + (t.y - p.y) * alpha).coerceInUnit()
                }
            }
        }
        return DocumentQuad(corners[0], corners[1], corners[2], corners[3], currentConfidence).orderedAndClamped()
    }

    fun markManualCapture(nowMs: Long) {
        cooldownUntilMs = nowMs + cooldownMs
        steadyAccumMs = 0L
    }

    fun reset() {
        smoothedQuad = null
        currentConfidence = 0f
        pendingSwitchQuad = null
        pendingSwitchCount = 0
        missedFrames = 0
        steadyAccumMs = 0L
        lastTimestampMs = 0L
        cooldownUntilMs = 0L
        phase = StabilizerPhase.SEARCHING
        isMoving = false
    }

    companion object {
        const val DEFAULT_TARGET_STEADY_MS = 650L
        const val DEFAULT_COOLDOWN_MS = 1_800L
        const val DEFAULT_REQUIRED_SWITCH_FRAMES = 3

        private const val HOLD_FRAMES_STATIC = 6
        private const val HOLD_FRAMES_MOVING = 3
        private const val STRONG_SWITCH_CONF = 0.78f
        private const val MOVING_SHIFT_THRESHOLD = 0.08f
        private const val SWITCH_AVG_THRESHOLD = 0.14f
        private const val SWITCH_MAX_THRESHOLD = 0.24f
        private const val PENDING_MATCH_TOL = 0.09f
        private const val DEADBAND_TOL = 0.008f
        private const val MAX_CORNER_STEP = 0.065f
        private const val STEADY_CORNER_TOL = 0.025f
    }
}
