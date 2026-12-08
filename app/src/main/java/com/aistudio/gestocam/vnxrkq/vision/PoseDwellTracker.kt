package com.aistudio.gestocam.vnxrkq.vision

import com.aistudio.gestocam.vnxrkq.model.GestureType
import kotlin.math.hypot

/**
 * Tracks velocity- and drift-gated static pose dwell (PEACE_V, THREE_FINGERS, FIST_GRAB)
 * so holding a steady hand pose fires once after [holdDurationMs] and stays locked
 * until the user leaves the pose.
 */
internal class PoseDwellTracker(
  private val maxPalmVelocity: Float = DEFAULT_MAX_PALM_VELOCITY,
  private val anchorRadius: Float = DEFAULT_ANCHOR_RADIUS,
) {
  companion object {
    const val DEFAULT_MAX_PALM_VELOCITY = 0.45f
    const val DEFAULT_ANCHOR_RADIUS = 0.085f
  }

  var activeCandidate: GestureType? = null
    private set

  private var holdAnchorX: Float = 0f
  private var holdAnchorY: Float = 0f
  private var holdStartMs: Long = 0L
  private var firedForCurrentHold: Boolean = false

  var holdProgress: Float = 0f
    private set

  private var lastObservedMs: Long = Long.MIN_VALUE

  fun reset() {
    activeCandidate = null
    holdStartMs = 0L
    firedForCurrentHold = false
    holdProgress = 0f
    lastObservedMs = Long.MIN_VALUE
  }

  fun update(
    candidate: GestureType?,
    isBlocked: Boolean,
    filteredX: Float,
    filteredY: Float,
    effectiveVelocity: Float,
    holdDurationMs: Long,
    nowMs: Long,
  ): GestureType? {
    if (lastObservedMs > Long.MIN_VALUE && nowMs < lastObservedMs - 50L) {
      return null
    }
    lastObservedMs = if (lastObservedMs > Long.MIN_VALUE) maxOf(lastObservedMs, nowMs) else nowMs
    if (isBlocked || candidate == null) {
      reset()
      return null
    }
    if (candidate != activeCandidate) {
      activeCandidate = candidate
      holdAnchorX = filteredX
      holdAnchorY = filteredY
      holdStartMs = nowMs
      firedForCurrentHold = false
      holdProgress = 0f
      return null
    }
    if (firedForCurrentHold) {
      holdProgress = 1f
      return null
    }

    val palmDrift = hypot(filteredX - holdAnchorX, filteredY - holdAnchorY)
    if (effectiveVelocity >= maxPalmVelocity || palmDrift > anchorRadius) {
      holdAnchorX = filteredX
      holdAnchorY = filteredY
      holdStartMs = nowMs
      holdProgress = 0f
      return null
    }

    val heldMs = nowMs - holdStartMs
    val targetMs = holdDurationMs.toFloat().coerceAtLeast(180f)
    holdProgress = (heldMs / targetMs).coerceIn(0f, 1f)
    return if (heldMs >= holdDurationMs) candidate else null
  }

  fun markEmitted() {
    firedForCurrentHold = true
    holdProgress = 1f
  }
}
