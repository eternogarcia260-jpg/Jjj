package com.aistudio.gestocam.vnxrkq.vision

import com.aistudio.gestocam.vnxrkq.model.GestureType
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Kinematic 4-state finite state machine for hand/wrist gesture detection.
 * Features:
 * - Scale-normalized displacement & velocity (adapts to user distance from camera)
 * - Return-stroke suppression (blocks opposite rebound gesture right after a swipe)
 * - Raised palm hold progress tracking
 */
class GestureKinematicsFsm {
  enum class State {
    IDLE,
    TRACKING,
    REFRACTORY_RETURN,
  }

  data class Sample(
    val timeMs: Long,
    val x: Float,
    val y: Float,
  )

  data class KinematicsOutput(
    val detectedGesture: GestureType? = null,
    val confidence: Float = 0f,
    val holdProgress: Float = 0f,
    val peakVelocity: Float = 0f,
    val state: State = State.IDLE,
  )

  private val history = ArrayDeque<Sample>()
  private var state = State.IDLE
  private var lastTriggeredSwipe: GestureType? = null
  private var refractoryUntilMs = 0L

  private var holdAnchorX = 0f
  private var holdAnchorY = 0f
  private var holdStartMs = 0L
  private var holdFired = false
  private var hasHoldAnchor = false
  private var lastObservedNowMs = Long.MIN_VALUE

  fun update(
    x: Float,
    y: Float,
    shoulderY: Float,
    bodyScale: Float,
    sensitivity: Float,
    holdDurationMs: Int,
    nowMs: Long,
    allowSwipes: Boolean = true,
    allowVerticalSwipes: Boolean = true,
    allowHold: Boolean = true,
  ): KinematicsOutput {
    if (lastObservedNowMs > Long.MIN_VALUE && nowMs < lastObservedNowMs - 50L) {
      return KinematicsOutput(peakVelocity = 0f, state = state)
    }
    val monotonicNowMs =
      if (lastObservedNowMs > Long.MIN_VALUE && nowMs < lastObservedNowMs) lastObservedNowMs else nowMs
    lastObservedNowMs = monotonicNowMs

    // Check refractory exit
    if (state == State.REFRACTORY_RETURN && monotonicNowMs >= refractoryUntilMs) {
      state = State.TRACKING
      lastTriggeredSwipe = null
    }

    if (!allowSwipes) {
      history.clear()
    } else {
      history.addLast(Sample(monotonicNowMs, x, y))
      while (history.isNotEmpty() && monotonicNowMs - history.first().timeMs > 520L) {
        history.removeFirst()
      }
    }

    if (state == State.IDLE) {
      state = State.TRACKING
    }

    // Scale factor: typical normalized reference scale is ~0.35.
    // Clamp so extreme close-ups or distant hands stay well-behaved.
    val safeScale = bodyScale.coerceIn(0.20f, 0.62f)
    val scaleFactor = safeScale / 0.35f

    // Normalized displacement threshold & minimum peak velocity
    val baseDisp = (0.23f - sensitivity * 0.085f) * scaleFactor
    val minPeakVelocity = (0.50f - sensitivity * 0.16f) * scaleFactor // normalized units / sec

    var peakVel = 0f
    if (history.size >= 2) {
      val prev = history.elementAt(history.size - 2)
      val curr = history.last()
      val dtSec = ((curr.timeMs - prev.timeMs) / 1000f).coerceAtLeast(0.016f)
      peakVel = hypot(curr.x - prev.x, curr.y - prev.y) / dtSec
    }

    if (allowSwipes && history.size >= 3) {
      val samples = history.toList()
      val end = samples.last()
      var candidateSwipe: GestureType? = null
      var bestAvgVel = -1f

      for (startIdx in 0..(samples.size - 3)) {
        val start = samples[startIdx]
        val dtMs = end.timeMs - start.timeMs
        if (dtMs !in 120L..480L) continue

        val dx = end.x - start.x
        val dy = end.y - start.y
        val absDx = abs(dx)
        val absDy = abs(dy)
        val netDist = hypot(dx, dy)
        if (netDist <= 0.01f) continue
        val avgVel = netDist / (dtMs / 1000f)

        var pathLen = 0f
        for (i in (startIdx + 1) until samples.size) {
          pathLen += hypot(samples[i].x - samples[i - 1].x, samples[i].y - samples[i - 1].y)
        }
        if (pathLen > netDist * 1.42f) continue

        val match: GestureType? =
          when {
            absDx > baseDisp && absDx > absDy * 1.32f && avgVel > minPeakVelocity ->
              if (dx > 0f) GestureType.SWIPE_RIGHT else GestureType.SWIPE_LEFT
            allowVerticalSwipes &&
              absDy > baseDisp &&
              absDy > absDx * 1.32f &&
              avgVel > minPeakVelocity ->
              if (dy < 0f) GestureType.SWIPE_UP else GestureType.SWIPE_DOWN
            else -> null
          }

        if (match != null && avgVel > bestAvgVel) {
          bestAvgVel = avgVel
          candidateSwipe = match
        }
      }

      if (candidateSwipe != null) {
        val isOppositeReturn =
          state == State.REFRACTORY_RETURN && isOpposite(candidateSwipe, lastTriggeredSwipe)
        if (!isOppositeReturn) {
          history.clear()
          resetHold()
          state = State.REFRACTORY_RETURN
          lastTriggeredSwipe = candidateSwipe
          // Block opposite return stroke for 780ms (or until hand settles)
          refractoryUntilMs = monotonicNowMs + 780L
          val conf = min(0.99f, 0.72f + (bestAvgVel / (minPeakVelocity * 2.5f)) * 0.25f)
          return KinematicsOutput(
            detectedGesture = candidateSwipe,
            confidence = conf,
            holdProgress = 0f,
            peakVelocity = bestAvgVel,
            state = state,
          )
        } else {
          // Suppress return-stroke rebound and keep refractory clean
          history.clear()
        }
      }
    }

    // If hand has settled nearly still during refractory, allow early exit
    if (state == State.REFRACTORY_RETURN && peakVel < 0.12f && monotonicNowMs >= refractoryUntilMs - 240L) {
      state = State.TRACKING
      lastTriggeredSwipe = null
    }

    if (!allowHold) {
      resetHold()
      return KinematicsOutput(peakVelocity = peakVel, state = state)
    }

    // Raised palm hold tracking (suppressed during active return refractory; comfortable chest/shoulder margin)
    val isRaised = y < min(0.84f, shoulderY + 0.12f)
    if (!isRaised || state == State.REFRACTORY_RETURN) {
      resetHold()
      return KinematicsOutput(peakVelocity = peakVel, state = state)
    }

    val holdRadius = 0.06f * scaleFactor
    if (!hasHoldAnchor || hypot(x - holdAnchorX, y - holdAnchorY) > holdRadius) {
      holdAnchorX = x
      holdAnchorY = y
      holdStartMs = monotonicNowMs
      holdFired = false
      hasHoldAnchor = true
      return KinematicsOutput(holdProgress = 0f, peakVelocity = peakVel, state = state)
    }

    val heldMs = monotonicNowMs - holdStartMs
    val targetMs = holdDurationMs.toFloat().coerceAtLeast(300f)
    val progress = (heldMs / targetMs).coerceIn(0f, 1f)

    if (!holdFired && heldMs >= holdDurationMs) {
      holdFired = true
      return KinematicsOutput(
        detectedGesture = GestureType.PALM_HOLD,
        confidence = 0.95f,
        holdProgress = 1f,
        peakVelocity = peakVel,
        state = state,
      )
    }

    return KinematicsOutput(holdProgress = progress, peakVelocity = peakVel, state = state)
  }

  fun clearSwipeHistory() {
    history.clear()
  }

  fun reset() {
    history.clear()
    state = State.IDLE
    lastTriggeredSwipe = null
    refractoryUntilMs = 0L
    lastObservedNowMs = Long.MIN_VALUE
    resetHold()
  }

  fun clearHoldOnly() {
    resetHold()
  }

  private fun resetHold() {
    hasHoldAnchor = false
    holdStartMs = 0L
    holdFired = false
  }

  private fun isOpposite(a: GestureType, b: GestureType?): Boolean =
    when (a) {
      GestureType.SWIPE_LEFT -> b == GestureType.SWIPE_RIGHT
      GestureType.SWIPE_RIGHT -> b == GestureType.SWIPE_LEFT
      GestureType.SWIPE_UP -> b == GestureType.SWIPE_DOWN
      GestureType.SWIPE_DOWN -> b == GestureType.SWIPE_UP
      else -> false
    }
}
