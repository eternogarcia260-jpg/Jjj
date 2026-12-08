package com.aistudio.gestocam.vnxrkq.service

import kotlin.math.abs
import kotlin.math.max

/**
 * Pure, testable kinematic physics for Android AccessibilityService Wand drags:
 * - High-cadence stroke duration (24ms vs legacy 45ms)
 * - Velocity-preserving keepalive interval (240ms) to avoid killing VelocityTracker inertia
 * - Ballistic end-of-drag fling tail when user sweeps horizontally to switch launcher/app screens
 */
object WandDragPhysics {
  const val START_STROKE_DURATION_MS = 28L
  const val SEGMENT_DURATION_MS = 34L
  const val NORMAL_END_DURATION_MS = 28L
  const val KEEPALIVE_INTERVAL_MS = 240L
  const val FLING_TAIL_DURATION_MS = 44L
  const val COMPLETION_SWIPE_DURATION_MS = 175L

  const val MIN_SCREEN_SWITCH_DX_RATIO = 0.18f
  const val FAST_FLING_DX_RATIO = 0.12f
  const val MIN_FLING_VELOCITY_RATIO_PER_SEC = 0.40f

  const val ANCHOR_HORIZONTAL_SWITCH_MIN_DX = 0.16f
  const val ANCHOR_HORIZONTAL_DOMINANCE_RATIO = 1.2f
  const val ANCHOR_VERTICAL_SCROLL_STEP = 0.045f
  const val ANCHOR_SCROLL_STROKE_DURATION_MS = 110L
  const val ANCHOR_SWITCH_SWIPE_DURATION_MS = 190L

  enum class AnchorNavigationKind {
    NONE,
    SWITCH_NEXT_RIGHT_TO_LEFT,
    SWITCH_PREV_LEFT_TO_RIGHT,
    SCROLL_STEP,
  }

  data class AnchorNavigationStep(
    val kind: AnchorNavigationKind,
    val consumedDeltaY: Float = 0f,
    val strokeShiftNormY: Float = 0f,
  )

  fun planAnchorNavigation(
    deltaX: Float,
    deltaY: Float,
    dispatchedScrollY: Float,
    horizontalSwitchFired: Boolean,
  ): AnchorNavigationStep {
    if (!horizontalSwitchFired &&
      abs(deltaX) >= ANCHOR_HORIZONTAL_SWITCH_MIN_DX &&
      abs(deltaX) > abs(deltaY) * ANCHOR_HORIZONTAL_DOMINANCE_RATIO
    ) {
      return if (deltaX > 0f) {
        AnchorNavigationStep(kind = AnchorNavigationKind.SWITCH_NEXT_RIGHT_TO_LEFT)
      } else {
        AnchorNavigationStep(kind = AnchorNavigationKind.SWITCH_PREV_LEFT_TO_RIGHT)
      }
    }
    if (horizontalSwitchFired) {
      return AnchorNavigationStep(kind = AnchorNavigationKind.NONE)
    }
    val pendingDy = deltaY - dispatchedScrollY
    if (abs(pendingDy) < ANCHOR_VERTICAL_SCROLL_STEP) {
      return AnchorNavigationStep(kind = AnchorNavigationKind.NONE)
    }
    val boundedDy = pendingDy.coerceIn(-0.24f, 0.24f)
    return AnchorNavigationStep(
      kind = AnchorNavigationKind.SCROLL_STEP,
      consumedDeltaY = boundedDy,
      strokeShiftNormY = boundedDy * 1.45f,
    )
  }

  data class DragEndStrokePlan(
    val targetPx: Float,
    val targetPy: Float,
    val durationMs: Long,
    val hasFlingTail: Boolean,
    val needsSwipeCompletion: Boolean = false,
  )

  fun updateDragVelocity(
    prevVx: Float,
    prevVy: Float,
    dx: Float,
    dy: Float,
    dtMs: Long,
  ): Pair<Float, Float> {
    if (dtMs <= 0L) return prevVx to prevVy
    val dtSec = (dtMs / 1000f).coerceIn(0.012f, 0.25f)
    val instVx = dx / dtSec
    val instVy = dy / dtSec
    return (prevVx * 0.45f + instVx * 0.55f) to (prevVy * 0.45f + instVy * 0.55f)
  }

  fun decayVelocity(
    vx: Float,
    vy: Float,
    idleMs: Long,
  ): Pair<Float, Float> {
    if (idleMs <= 20L) return vx to vy
    if (idleMs >= 260L) return 0f to 0f
    val decay = (1f - (idleMs - 20L) / 240f).coerceIn(0f, 1f)
    return (vx * decay) to (vy * decay)
  }

  fun resolveScreenSwitchTouchPoint(
    startPx: Float,
    handPx: Float,
    handPy: Float,
    handStartPx: Float,
    boundsLeft: Float,
    boundsTop: Float,
    boundsRight: Float,
    boundsBottom: Float,
  ): Pair<Float, Float> {
    val rawTouchX = startPx - (handPx - handStartPx)
    return rawTouchX.coerceIn(boundsLeft + 1f, boundsRight - 1f) to
      handPy.coerceIn(boundsTop + 1f, boundsBottom - 1f)
  }

  fun planDragEndStroke(
    startPx: Float,
    startPy: Float,
    endPx: Float,
    endPy: Float,
    vxPxPerSec: Float,
    vyPxPerSec: Float,
    boundsLeft: Float,
    boundsTop: Float,
    boundsRight: Float,
    boundsBottom: Float,
    peakAlignedVxPxPerSec: Float = 0f,
    intendedDxPx: Float? = null,
  ): DragEndStrokePlan {
    val width = (boundsRight - boundsLeft).coerceAtLeast(320f)
    val clampedEndX = endPx.coerceIn(boundsLeft + 1f, boundsRight - 1f)
    val clampedEndY = endPy.coerceIn(boundsTop + 1f, boundsBottom - 1f)

    val clampedDx = clampedEndX - startPx
    val totalDx =
      if (intendedDxPx != null && intendedDxPx.isFinite() && abs(intendedDxPx) > abs(clampedDx)) {
        intendedDxPx
      } else {
        clampedDx
      }
    val totalDy = clampedEndY - startPy
    val absDx = abs(totalDx)
    val absDy = abs(totalDy)
    val dxRatio = absDx / width

    val startRatio = ((startPx - boundsLeft) / width).coerceIn(0f, 1f)
    val endRatio = ((clampedEndX - boundsLeft) / width).coerceIn(0f, 1f)
    val crossedOppositeSide =
      (startRatio >= 0.54f && totalDx < 0f && endRatio <= 0.48f) ||
        (startRatio <= 0.46f && totalDx > 0f && endRatio >= 0.52f)

    val effectiveVx =
      if (
        abs(peakAlignedVxPxPerSec) > abs(vxPxPerSec) &&
          peakAlignedVxPxPerSec * totalDx > 0f
      ) {
        peakAlignedVxPxPerSec
      } else {
        vxPxPerSec
      }

    val isHorizontalDominant = absDx > absDy * 1.15f
    val hasAlignedFastVelocity =
      abs(effectiveVx) >= width * MIN_FLING_VELOCITY_RATIO_PER_SEC && (effectiveVx * totalDx > 0f)
    val crossedSwitchThreshold =
      crossedOppositeSide ||
        dxRatio >= MIN_SCREEN_SWITCH_DX_RATIO ||
        (dxRatio >= FAST_FLING_DX_RATIO && hasAlignedFastVelocity)
    val velocityOpposesIntent =
      !crossedOppositeSide &&
        dxRatio < 0.30f &&
        abs(vxPxPerSec) >= width * 0.85f &&
        (vxPxPerSec * totalDx < 0f) &&
        abs(vyPxPerSec) <= abs(vxPxPerSec)

    if (!isHorizontalDominant || !crossedSwitchThreshold || velocityOpposesIntent) {
      return DragEndStrokePlan(
        targetPx = clampedEndX,
        targetPy = clampedEndY,
        durationMs = NORMAL_END_DURATION_MS,
        hasFlingTail = false,
        needsSwipeCompletion = false,
      )
    }

    val dir = if (totalDx < 0f) -1f else 1f
    val hardMinX = boundsLeft + width * 0.052f
    val hardMaxX = boundsRight - width * 0.052f
    val tailSpan = max(width * 0.22f, absDx * 0.38f).coerceAtMost(width * 0.42f)
    val flingX = (clampedEndX + dir * tailSpan).coerceIn(hardMinX, hardMaxX)
    val actualTailPx = abs(flingX - clampedEndX)
    val hasFlingTail = actualTailPx >= 4f
    val needsSwipeCompletion = !hasFlingTail || actualTailPx < width * 0.08f

    return DragEndStrokePlan(
      targetPx = flingX,
      targetPy = clampedEndY,
      durationMs = if (hasFlingTail) FLING_TAIL_DURATION_MS else NORMAL_END_DURATION_MS,
      hasFlingTail = hasFlingTail,
      needsSwipeCompletion = needsSwipeCompletion,
    )
  }
}
