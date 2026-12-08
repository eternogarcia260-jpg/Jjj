package com.aistudio.gestocam.vnxrkq.vision

import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

enum class WandDragPhase {
  START,
  MOVE,
  END,
  CANCEL,
}

data class WandDragEvent(
  val phase: WandDragPhase,
  val position: NormalizedPoint,
  val deltaX: Float = 0f,
  val deltaY: Float = 0f,
)

data class AdaptiveRoiBounds(
  val minX: Float,
  val maxX: Float,
  val minY: Float,
  val maxY: Float,
)

data class WandPointerInput(
  val indexTipX: Float,
  val indexTipY: Float,
  val indexMcpX: Float,
  val indexMcpY: Float,
  val middleMcpX: Float = indexMcpX,
  val middleMcpY: Float = indexMcpY,
  val indexStraightnessCos: Float = 1f,
  val indexReachRatio: Float = 1.2f,
  val isOnlyIndexExtended: Boolean,
  val isThumbExtended: Boolean = false,
  val isTwoFingerWand: Boolean = false,
  val isTwoFingerSympathetic: Boolean = false,
  val twoFingerSpreadCos: Float = 1f,
  val twoFingerSpreadRatio: Float = 1f,
  val isOpenPalmNeutral: Boolean,
  val palmVelocity: Float,
  val frameAspectRatio: Float = 4f / 3f,
  val viewportAspectRatio: Float = frameAspectRatio,
  val indexTipVelocity: Float = 0f,
  val inferenceAgeMs: Long = 0L,
)

data class WandPointerOutput(
  val isActive: Boolean = false,
  val isCursorVisible: Boolean = false,
  val cursorPosition: NormalizedPoint? = null,
  val isClickLocked: Boolean = false,
  val isDragging: Boolean = false,
  val clickTriggeredAt: NormalizedPoint? = null,
  val dragEvent: WandDragEvent? = null,
  val entryProgress: Float = 0f,
  val exitProgress: Float = 0f,
  val actionProgress: Float = 0f,
  val justExited: Boolean = false,
  val state: WandPointerFsm.State = WandPointerFsm.State.INACTIVE,
)

data class WandCursorUpdate(
  val visible: Boolean,
  val normX: Float,
  val normY: Float,
  val isClickLocked: Boolean,
  val isDragging: Boolean,
  val actionProgress: Float,
  val sourceTimestampMs: Long = 0L,
)

typealias WandPointerState = WandPointerFsm.State

/**
 * Hybrid index-finger "magic wand" pointer FSM with:
 * - Auto-entry (only index extended ~280ms) & Auto-exit (1s without wand/palm posture or hand absent ~600ms)
 * - Orientation-aware adaptive virtual trackpad ROI mapping
 * - Single-stage One-Euro smoothing + ultra-low micro-deadzone stability
 * - Form V shape with 2 fingers (index + middle spread, thumb folded) = fast single Click at locked pre-lift anchor
 * - Open palm (4 extended fingers, not pinched) = Touch hold + scroll + left/right screen navigation along (indexMcp + middleMcp)/2
 */
class WandPointerFsm {
  enum class State {
    INACTIVE,
    AIMING_ARMED,
    TWO_FINGER_PENDING,
    DRAGGING,
  }

  companion object {
    const val ENTRY_HOLD_MS = 280L
    private const val ENTRY_ALWAYS_ON_SETTLE_MS = 90L
    private const val ENTRY_MAX_PALM_VEL = 0.90f
    private const val ENTRY_DRIFT_RADIUS = 0.13f

    const val WAND_INACTIVITY_EXIT_MS = 1000L
    private const val HAND_MISSING_EXIT_MS = 600L

    private const val ROI_CENTER_X = 0.50f
    private const val ROI_CENTER_Y = 0.48f
    private const val BASE_ROI_SPAN = 0.58f
    private const val CURSOR_DEADZONE_NORM = 0.00008f

    const val TWO_FINGER_CLICK_DWELL_MS = 115L
    const val OPEN_PALM_DRAG_CONFIRM_MS = 45L
    const val V_SPREAD_CONFIRM_MS = OPEN_PALM_DRAG_CONFIRM_MS
    private const val PENDING_LOST_POSE_ABORT_MS = 90L
    private const val PENDING_STALL_TIMEOUT_MS = 260L
    private const val MIN_CLICK_COOLDOWN_MS = 220L
    private const val POST_CLICK_FREEZE_MS = 220L
    private const val STALE_FRAME_TRIGGER_BLOCK_MS = 200L

    private const val DRAG_SINGLE_INDEX_RELEASE_MS = 50L
    private const val DRAG_TWO_FINGER_RELEASE_MS = 110L
    private const val DRAG_LOST_POSE_GRACE_MS = 220L

    private const val AIM_LOST_POSE_GRACE_MS = 190L
    private const val AIM_RETAIN_COS_FLOOR = 0.20f
    private const val AIM_RETAIN_REACH_FLOOR = 0.68f
    private const val DELAYED_ANCHOR_REFRESH_MS = 26L
    private const val DELAYED_ANCHOR_MAX_AGE_MS = 65L
    private const val DELAYED_ANCHOR_MAX_DIST_NORM = 0.045f
    private const val FAST_SWEEP_VEL_THRESHOLD = 1.35f
    private const val FAST_SWEEP_TWO_FINGER_DEBOUNCE_MS = 28L

    fun computeProgressiveDragDelta(rawDeltaNorm: Float): Float {
      val absDelta = kotlin.math.abs(rawDeltaNorm)
      if (absDelta <= 1e-6f) return 0f
      val accelFactor = 1f + ((absDelta - 0.03f) * 1.85f).coerceIn(0f, 1.05f)
      return rawDeltaNorm * accelFactor
    }

    fun computeAdaptiveRoi(
      frameAspectRatio: Float = 4f / 3f,
      viewportAspectRatio: Float = frameAspectRatio,
    ): AdaptiveRoiBounds {
      val safeFrameA =
        (if (frameAspectRatio.isFinite() && frameAspectRatio > 0f) frameAspectRatio else 4f / 3f)
          .coerceIn(0.55f, 1.85f)
      val safeViewA =
        (if (viewportAspectRatio.isFinite() && viewportAspectRatio > 0f) viewportAspectRatio
        else safeFrameA)
          .coerceIn(0.45f, 2.25f)

      val viewBoost = (safeViewA / safeFrameA).coerceIn(0.72f, 1.38f).pow(0.14f)
      val sqrtFrame = sqrt(safeFrameA)

      val spanX = ((BASE_ROI_SPAN / sqrtFrame) / viewBoost).coerceIn(0.42f, 0.68f)
      val spanY = (BASE_ROI_SPAN * sqrtFrame).coerceIn(0.44f, 0.68f)

      val minX = (ROI_CENTER_X - spanX * 0.5f).coerceIn(0.08f, 0.45f)
      val maxX = (ROI_CENTER_X + spanX * 0.5f).coerceIn(0.55f, 0.92f)
      val minY = (ROI_CENTER_Y - spanY * 0.5f).coerceIn(0.08f, 0.45f)
      val maxY = (ROI_CENTER_Y + spanY * 0.5f).coerceIn(0.55f, 0.92f)

      return AdaptiveRoiBounds(minX = minX, maxX = maxX, minY = minY, maxY = maxY)
    }

    fun mapCameraPointToScreen(
      rawX: Float,
      rawY: Float,
      frameAspectRatio: Float = 4f / 3f,
      viewportAspectRatio: Float = frameAspectRatio,
    ): NormalizedPoint {
      val roi = computeAdaptiveRoi(frameAspectRatio, viewportAspectRatio)
      val nx = ((rawX - roi.minX) / max(0.1f, roi.maxX - roi.minX)).coerceIn(0f, 1f)
      val ny = ((rawY - roi.minY) / max(0.1f, roi.maxY - roi.minY)).coerceIn(0f, 1f)
      return NormalizedPoint(
        x = (0.015f + nx * 0.97f).coerceIn(0.01f, 0.99f),
        y = (0.015f + ny * 0.97f).coerceIn(0.01f, 0.99f),
      )
    }
  }

  private val cursorXFilter = OneEuroFilter(minCutoff = 1.65f, beta = 9.5f, dCutoff = 3.8f)
  private val cursorYFilter = OneEuroFilter(minCutoff = 1.65f, beta = 9.5f, dCutoff = 3.8f)
  private val dragMcpXFilter = OneEuroFilter(minCutoff = 1.7f, beta = 5.2f, dCutoff = 1.8f)
  private val dragMcpYFilter = OneEuroFilter(minCutoff = 1.7f, beta = 5.2f, dCutoff = 1.8f)

  var state: State = State.INACTIVE
    private set

  fun currentState(): State = state

  private var handSeenSinceMs = 0L
  private var handMissingSinceMs = 0L
  private var nonWandSinceMs = 0L

  private var entryHoldStartMs = 0L
  private var entryAnchorX = 0f
  private var entryAnchorY = 0f

  private var aimLostPoseSinceMs = 0L
  private var fastTwoFingerBlurSinceMs = 0L
  private var twoFingerDownAtMs = 0L
  private var dragPoseSinceMs = 0L
  private var dragPoseFrames = 0
  private var seenDragPoseInPending = false
  private var pendingLostPoseSinceMs = 0L

  private var dragSingleIndexReleaseSinceMs = 0L
  private var dragTwoFingerReleaseSinceMs = 0L
  private var dragLostPoseSinceMs = 0L
  private var lastClickAtMs = Long.MIN_VALUE / 4

  private var hasCursor = false
  private var currentCursorX = 0.5f
  private var currentCursorY = 0.5f
  private var lockedCursorX = 0.5f
  private var lockedCursorY = 0.5f
  private var delayedAnchorX = 0.5f
  private var delayedAnchorY = 0.5f
  private var delayedAnchorAtMs = 0L
  private var dragMcpOriginX = 0.5f
  private var dragMcpOriginY = 0.5f
  private var lastAnchorDeltaX = 0f
  private var lastAnchorDeltaY = 0f
  private var armedForNextClick = false
  private var lastProcessedNowMs = Long.MIN_VALUE

  fun reset() {
    state = State.INACTIVE
    handSeenSinceMs = 0L
    handMissingSinceMs = 0L
    nonWandSinceMs = 0L
    entryHoldStartMs = 0L
    aimLostPoseSinceMs = 0L
    fastTwoFingerBlurSinceMs = 0L
    twoFingerDownAtMs = 0L
    dragPoseSinceMs = 0L
    dragPoseFrames = 0
    seenDragPoseInPending = false
    pendingLostPoseSinceMs = 0L
    dragSingleIndexReleaseSinceMs = 0L
    dragTwoFingerReleaseSinceMs = 0L
    dragLostPoseSinceMs = 0L
    delayedAnchorAtMs = 0L
    lastAnchorDeltaX = 0f
    lastAnchorDeltaY = 0f
    hasCursor = false
    armedForNextClick = false
    lastProcessedNowMs = Long.MIN_VALUE
    cursorXFilter.reset()
    cursorYFilter.reset()
    dragMcpXFilter.reset()
    dragMcpYFilter.reset()
  }

  private fun currentSteadyOutputLocked(mode: WandPointerMode, refNowMs: Long): WandPointerOutput {
    if (state == State.INACTIVE || !hasCursor) {
      return WandPointerOutput(state = state)
    }
    val exitProgress =
      if (mode == WandPointerMode.AUTO_WAND && nonWandSinceMs > 0L) {
        ((refNowMs - nonWandSinceMs).toFloat() / WAND_INACTIVITY_EXIT_MS).coerceIn(0f, 1f)
      } else {
        0f
      }
    return WandPointerOutput(
      isActive = true,
      isCursorVisible = true,
      cursorPosition = NormalizedPoint(currentCursorX, currentCursorY),
      isClickLocked = state == State.TWO_FINGER_PENDING,
      isDragging = state == State.DRAGGING,
      entryProgress = 1f,
      exitProgress = exitProgress,
      actionProgress = if (state == State.DRAGGING) 1f else 0f,
      state = state,
    )
  }

  fun resetWithDragEndIfNeeded(): WandDragEvent? {
    val pendingDragEnd =
      if (state == State.DRAGGING) {
        WandDragEvent(
          phase = WandDragPhase.END,
          position = NormalizedPoint(lockedCursorX, lockedCursorY),
          deltaX = lastAnchorDeltaX,
          deltaY = lastAnchorDeltaY,
        )
      } else {
        null
      }
    reset()
    return pendingDragEnd
  }

  fun cancelActiveDragIfNeeded(): WandDragEvent? {
    val pendingDragCancel =
      if (state == State.DRAGGING) {
        WandDragEvent(
          phase = WandDragPhase.CANCEL,
          position = NormalizedPoint(lockedCursorX, lockedCursorY),
          deltaX = lastAnchorDeltaX,
          deltaY = lastAnchorDeltaY,
        )
      } else {
        null
      }
    reset()
    return pendingDragCancel
  }

  fun onHandMissed(mode: WandPointerMode, nowMs: Long): WandPointerOutput {
    if (mode == WandPointerMode.OFF) {
      val wasActive = state != State.INACTIVE
      val pendingDragCancel = cancelActiveDragIfNeeded()
      return WandPointerOutput(justExited = wasActive, dragEvent = pendingDragCancel)
    }
    if (lastProcessedNowMs > Long.MIN_VALUE && nowMs < lastProcessedNowMs - 50L) {
      return currentSteadyOutputLocked(mode, lastProcessedNowMs)
    }
    lastProcessedNowMs = if (lastProcessedNowMs > Long.MIN_VALUE) maxOf(lastProcessedNowMs, nowMs) else nowMs

    if (handMissingSinceMs == 0L) {
      handMissingSinceMs = nowMs
    }
    val missingMs = (nowMs - handMissingSinceMs).coerceAtLeast(0L)
    val inactivityExpired =
      mode == WandPointerMode.AUTO_WAND &&
        state != State.INACTIVE &&
        nonWandSinceMs > 0L &&
        nowMs - nonWandSinceMs >= WAND_INACTIVITY_EXIT_MS

    entryHoldStartMs = 0L

    if (missingMs >= HAND_MISSING_EXIT_MS || inactivityExpired) {
      val wasActive = state != State.INACTIVE
      val pendingDragEnd = resetWithDragEndIfNeeded()
      return WandPointerOutput(justExited = wasActive, dragEvent = pendingDragEnd)
    }

    return if (state != State.INACTIVE && hasCursor) {
      val exitProgress =
        if (mode == WandPointerMode.AUTO_WAND && nonWandSinceMs > 0L) {
          ((nowMs - nonWandSinceMs).toFloat() / WAND_INACTIVITY_EXIT_MS).coerceIn(0f, 1f)
        } else {
          0f
        }
      WandPointerOutput(
        isActive = true,
        isCursorVisible = true,
        cursorPosition = NormalizedPoint(currentCursorX, currentCursorY),
        isClickLocked = state == State.TWO_FINGER_PENDING,
        isDragging = state == State.DRAGGING,
        exitProgress = exitProgress,
        actionProgress = if (state == State.DRAGGING) 1f else 0f,
        state = state,
      )
    } else {
      WandPointerOutput(state = state)
    }
  }

  fun update(input: WandPointerInput, mode: WandPointerMode, nowMs: Long): WandPointerOutput {
    if (mode == WandPointerMode.OFF) {
      val wasActive = state != State.INACTIVE
      val pendingDragCancel = cancelActiveDragIfNeeded()
      return WandPointerOutput(justExited = wasActive, dragEvent = pendingDragCancel)
    }
    if (lastProcessedNowMs > Long.MIN_VALUE && nowMs < lastProcessedNowMs - 50L) {
      return currentSteadyOutputLocked(mode, lastProcessedNowMs)
    }
    lastProcessedNowMs = if (lastProcessedNowMs > Long.MIN_VALUE) maxOf(lastProcessedNowMs, nowMs) else nowMs

    val frameAspect = input.frameAspectRatio
    val viewAspect = input.viewportAspectRatio

    handMissingSinceMs = 0L
    if (handSeenSinceMs == 0L) {
      handSeenSinceMs = nowMs
    }

    if (state == State.INACTIVE) {
      nonWandSinceMs = 0L
      if (mode == WandPointerMode.ALWAYS_ON) {
        if (nowMs - handSeenSinceMs >= ENTRY_ALWAYS_ON_SETTLE_MS) {
          enterActiveMode(
            input = input,
            nowMs = nowMs,
            preArmed = input.isOnlyIndexExtended,
            frameAspect = frameAspect,
            viewAspect = viewAspect,
          )
        } else {
          return WandPointerOutput()
        }
      } else {
        if (input.isOnlyIndexExtended && input.palmVelocity < ENTRY_MAX_PALM_VEL) {
          if (entryHoldStartMs == 0L) {
            entryHoldStartMs = nowMs
            entryAnchorX = input.indexMcpX
            entryAnchorY = input.indexMcpY
            return WandPointerOutput(entryProgress = 0.02f)
          }
          val drift = hypot(input.indexMcpX - entryAnchorX, input.indexMcpY - entryAnchorY)
          if (drift > ENTRY_DRIFT_RADIUS) {
            entryHoldStartMs = nowMs
            entryAnchorX = input.indexMcpX
            entryAnchorY = input.indexMcpY
            return WandPointerOutput(entryProgress = 0.02f)
          }
          val heldMs = nowMs - entryHoldStartMs
          val progress = (heldMs.toFloat() / ENTRY_HOLD_MS).coerceIn(0f, 1f)
          if (heldMs < ENTRY_HOLD_MS) {
            return WandPointerOutput(entryProgress = progress)
          }
          enterActiveMode(input, nowMs, preArmed = true, frameAspect = frameAspect, viewAspect = viewAspect)
        } else {
          entryHoldStartMs = 0L
          return WandPointerOutput(entryProgress = 0f)
        }
      }
    }

    val twoFinger = input.isTwoFingerWand
    val twoFingerSymp = input.isTwoFingerSympathetic
    val thumbExtended = input.isThumbExtended

    // Open palm = hold, scroll & left/right screen navigation.
    val isOpenPalmDragPose = input.isOpenPalmNeutral

    // 2 fingers raised (index + middle, thumb folded) = click.
    val isTwoFingerClickPose = !isOpenPalmDragPose && twoFinger && !thumbExtended
    // Folding back to 2 fingers (thumb folded) exits open-palm drag cleanly.
    val isTwoFingerReleasePose = isTwoFingerClickPose

    var exitProgress = 0f
    if (mode == WandPointerMode.AUTO_WAND) {
      val isWandPosturePresent =
        input.isOnlyIndexExtended ||
          twoFinger ||
          isOpenPalmDragPose ||
          (state == State.DRAGGING && twoFingerSymp)

      if (isWandPosturePresent) {
        nonWandSinceMs = 0L
      } else {
        if (nonWandSinceMs == 0L) {
          nonWandSinceMs = nowMs
        }
        val inactiveMs = (nowMs - nonWandSinceMs).coerceAtLeast(0L)
        exitProgress = (inactiveMs.toFloat() / WAND_INACTIVITY_EXIT_MS).coerceIn(0f, 1f)
        if (inactiveMs >= WAND_INACTIVITY_EXIT_MS) {
          val pendingDragEnd = resetWithDragEndIfNeeded()
          return WandPointerOutput(justExited = true, dragEvent = pendingDragEnd)
        }
      }
    } else {
      nonWandSinceMs = 0L
    }

    val mapped = mapCameraPointToScreen(input.indexTipX, input.indexTipY, frameAspect, viewAspect)
    val smoothX = cursorXFilter.filter(mapped.x, nowMs).coerceIn(0.01f, 0.99f)
    val smoothY = cursorYFilter.filter(mapped.y, nowMs).coerceIn(0.01f, 0.99f)

    val anchorX = (input.indexMcpX + input.middleMcpX) * 0.5f
    val anchorY = (input.indexMcpY + input.middleMcpY) * 0.5f

    var clickedPoint: NormalizedPoint? = null
    var dragEvent: WandDragEvent? = null
    var actionProgress = 0f

    val isStaleFrame = input.inferenceAgeMs > STALE_FRAME_TRIGGER_BLOCK_MS

    when (state) {
      State.AIMING_ARMED -> {
        if (
          !armedForNextClick &&
            input.isOnlyIndexExtended &&
            nowMs - lastClickAtMs >= MIN_CLICK_COOLDOWN_MS
        ) {
          armedForNextClick = true
        }

        if (!isStaleFrame && isOpenPalmDragPose) {
          aimLostPoseSinceMs = 0L
          fastTwoFingerBlurSinceMs = 0L
          if (dragPoseSinceMs == 0L) {
            val canUseDelayedAnchor =
              delayedAnchorAtMs > 0L &&
                nowMs - delayedAnchorAtMs <= DELAYED_ANCHOR_MAX_AGE_MS &&
                hypot(currentCursorX - delayedAnchorX, currentCursorY - delayedAnchorY) <=
                  DELAYED_ANCHOR_MAX_DIST_NORM
            if (canUseDelayedAnchor) {
              lockedCursorX = delayedAnchorX
              lockedCursorY = delayedAnchorY
            } else {
              lockedCursorX = currentCursorX
              lockedCursorY = currentCursorY
            }
            dragPoseSinceMs = nowMs
            dragPoseFrames = 1
          } else {
            dragPoseFrames += 1
          }
          currentCursorX = lockedCursorX
          currentCursorY = lockedCursorY

          if (nowMs - dragPoseSinceMs >= OPEN_PALM_DRAG_CONFIRM_MS) {
            startDragAtLockedCursor(anchorX, anchorY, nowMs)
            dragEvent =
              WandDragEvent(
                phase = WandDragPhase.START,
                position = NormalizedPoint(lockedCursorX, lockedCursorY),
                deltaX = 0f,
                deltaY = 0f,
              )
            actionProgress = 1f
          } else {
            actionProgress =
              ((nowMs - dragPoseSinceMs).toFloat() / OPEN_PALM_DRAG_CONFIRM_MS).coerceIn(0.25f, 0.98f)
          }
        } else {
          dragPoseSinceMs = 0L
          dragPoseFrames = 0

          val canEnterPendingClick =
            !isStaleFrame &&
              armedForNextClick &&
              twoFinger &&
              nowMs - lastClickAtMs >= MIN_CLICK_COOLDOWN_MS
          var lockPendingNow = false
          if (canEnterPendingClick) {
            val sweepSpeed = max(input.palmVelocity, input.indexTipVelocity)
            if (sweepSpeed >= FAST_SWEEP_VEL_THRESHOLD) {
              if (fastTwoFingerBlurSinceMs == 0L) {
                fastTwoFingerBlurSinceMs = nowMs
              } else if (nowMs - fastTwoFingerBlurSinceMs >= FAST_SWEEP_TWO_FINGER_DEBOUNCE_MS) {
                lockPendingNow = true
              }
            } else {
              lockPendingNow = true
            }
          } else {
            fastTwoFingerBlurSinceMs = 0L
          }

          if (lockPendingNow) {
            aimLostPoseSinceMs = 0L
            fastTwoFingerBlurSinceMs = 0L
            val canUseDelayedAnchor =
              delayedAnchorAtMs > 0L &&
                nowMs - delayedAnchorAtMs <= DELAYED_ANCHOR_MAX_AGE_MS &&
                hypot(currentCursorX - delayedAnchorX, currentCursorY - delayedAnchorY) <=
                  DELAYED_ANCHOR_MAX_DIST_NORM
            if (canUseDelayedAnchor) {
              lockedCursorX = delayedAnchorX
              lockedCursorY = delayedAnchorY
            } else {
              lockedCursorX = currentCursorX
              lockedCursorY = currentCursorY
            }
            currentCursorX = lockedCursorX
            currentCursorY = lockedCursorY
            twoFingerDownAtMs = nowMs
            seenDragPoseInPending = false
            pendingLostPoseSinceMs = 0L
            state = State.TWO_FINGER_PENDING
            actionProgress = 0.05f
          } else if (input.isOnlyIndexExtended) {
            aimLostPoseSinceMs = 0L
            updateCursorSmoothly(smoothX, smoothY)
            lockedCursorX = currentCursorX
            lockedCursorY = currentCursorY
            if (delayedAnchorAtMs == 0L || nowMs - delayedAnchorAtMs >= DELAYED_ANCHOR_REFRESH_MS) {
              delayedAnchorX = currentCursorX
              delayedAnchorY = currentCursorY
              delayedAnchorAtMs = nowMs
            }
          } else if (
            !armedForNextClick &&
              twoFinger &&
              nowMs - lastClickAtMs <= POST_CLICK_FREEZE_MS
          ) {
            aimLostPoseSinceMs = 0L
            currentCursorX = lockedCursorX
            currentCursorY = lockedCursorY
          } else {
            if (aimLostPoseSinceMs == 0L) {
              aimLostPoseSinceMs = nowMs
            }
            val withinAimGrace = nowMs - aimLostPoseSinceMs <= AIM_LOST_POSE_GRACE_MS
            val postClickSettling =
              !armedForNextClick && nowMs - lastClickAtMs <= POST_CLICK_FREEZE_MS
            val retainedIndexShape =
              input.indexStraightnessCos >= AIM_RETAIN_COS_FLOOR &&
                input.indexReachRatio >= AIM_RETAIN_REACH_FLOOR
            if (!postClickSettling && withinAimGrace && retainedIndexShape) {
              updateCursorSmoothly(smoothX, smoothY)
              lockedCursorX = currentCursorX
              lockedCursorY = currentCursorY
              if (delayedAnchorAtMs == 0L || nowMs - delayedAnchorAtMs >= DELAYED_ANCHOR_REFRESH_MS) {
                delayedAnchorX = currentCursorX
                delayedAnchorY = currentCursorY
                delayedAnchorAtMs = nowMs
              }
            }
          }
        }
      }

      State.TWO_FINGER_PENDING -> {
        currentCursorX = lockedCursorX
        currentCursorY = lockedCursorY
        val heldMs = (nowMs - twoFingerDownAtMs).coerceAtLeast(0L)

        if (isOpenPalmDragPose) {
          if (dragPoseSinceMs == 0L) {
            dragPoseSinceMs = nowMs
          }
          dragPoseFrames += 1
          seenDragPoseInPending = true
          pendingLostPoseSinceMs = 0L
        } else {
          dragPoseSinceMs = 0L
          dragPoseFrames = 0
          if (twoFingerSymp && !twoFinger && !input.isOnlyIndexExtended) {
            seenDragPoseInPending = true
          }
        }

        if (twoFinger || twoFingerSymp || input.isOnlyIndexExtended || isOpenPalmDragPose) {
          pendingLostPoseSinceMs = 0L
        }

        if (isStaleFrame) {
          dragPoseSinceMs = 0L
          dragPoseFrames = 0
          armedForNextClick = false
          state = State.AIMING_ARMED
          resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
        } else if (
          isOpenPalmDragPose &&
            dragPoseSinceMs > 0L &&
            nowMs - dragPoseSinceMs >= OPEN_PALM_DRAG_CONFIRM_MS
        ) {
          startDragAtLockedCursor(anchorX, anchorY, nowMs)
          dragEvent =
            WandDragEvent(
              phase = WandDragPhase.START,
              position = NormalizedPoint(lockedCursorX, lockedCursorY),
              deltaX = 0f,
              deltaY = 0f,
            )
          actionProgress = 1f
        } else if (!twoFinger && input.isOnlyIndexExtended && !seenDragPoseInPending) {
          clickedPoint = NormalizedPoint(lockedCursorX, lockedCursorY)
          lastClickAtMs = nowMs
          armedForNextClick = true
          state = State.AIMING_ARMED
          delayedAnchorX = lockedCursorX
          delayedAnchorY = lockedCursorY
          delayedAnchorAtMs = nowMs
          resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
        } else if (
          !isOpenPalmDragPose &&
            isTwoFingerClickPose &&
            !seenDragPoseInPending &&
            heldMs >= TWO_FINGER_CLICK_DWELL_MS
        ) {
          clickedPoint = NormalizedPoint(lockedCursorX, lockedCursorY)
          lastClickAtMs = nowMs
          armedForNextClick = false
          state = State.AIMING_ARMED
          delayedAnchorX = lockedCursorX
          delayedAnchorY = lockedCursorY
          delayedAnchorAtMs = nowMs
          resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
        } else if (input.isOnlyIndexExtended && seenDragPoseInPending) {
          armedForNextClick = true
          state = State.AIMING_ARMED
          resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
        } else if (!twoFinger && !twoFingerSymp && !input.isOnlyIndexExtended && !isOpenPalmDragPose) {
          if (pendingLostPoseSinceMs == 0L) {
            pendingLostPoseSinceMs = nowMs
          } else if (nowMs - pendingLostPoseSinceMs >= PENDING_LOST_POSE_ABORT_MS) {
            armedForNextClick = false
            state = State.AIMING_ARMED
            resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
          }
        } else if (!isOpenPalmDragPose && heldMs >= PENDING_STALL_TIMEOUT_MS) {
          armedForNextClick = false
          state = State.AIMING_ARMED
          resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
        } else {
          actionProgress =
            if (isOpenPalmDragPose && dragPoseSinceMs > 0L) {
              ((nowMs - dragPoseSinceMs).toFloat() / OPEN_PALM_DRAG_CONFIRM_MS).coerceIn(0.25f, 0.98f)
            } else {
              (heldMs.toFloat() / TWO_FINGER_CLICK_DWELL_MS).coerceIn(0.08f, 0.98f)
            }
        }
      }

      State.DRAGGING -> {
        actionProgress = 1f
        // Keep cursor visually anchored at lockedCursor while palm controls scroll/screen-switch
        currentCursorX = lockedCursorX
        currentCursorY = lockedCursorY
        var shouldEndDrag = false

        if (input.isOnlyIndexExtended) {
          if (dragSingleIndexReleaseSinceMs == 0L) {
            dragSingleIndexReleaseSinceMs = nowMs
          } else if (nowMs - dragSingleIndexReleaseSinceMs >= DRAG_SINGLE_INDEX_RELEASE_MS) {
            shouldEndDrag = true
          }
        } else {
          dragSingleIndexReleaseSinceMs = 0L
        }

        if (isTwoFingerReleasePose) {
          if (dragTwoFingerReleaseSinceMs == 0L) {
            dragTwoFingerReleaseSinceMs = nowMs
          } else if (nowMs - dragTwoFingerReleaseSinceMs >= DRAG_TWO_FINGER_RELEASE_MS) {
            shouldEndDrag = true
          }
        } else {
          dragTwoFingerReleaseSinceMs = 0L
        }

        if (!isOpenPalmDragPose && !input.isOnlyIndexExtended && !isTwoFingerReleasePose) {
          if (dragLostPoseSinceMs == 0L) {
            dragLostPoseSinceMs = nowMs
          } else if (nowMs - dragLostPoseSinceMs >= DRAG_LOST_POSE_GRACE_MS) {
            shouldEndDrag = true
          }
        } else {
          dragLostPoseSinceMs = 0L
        }

        if (shouldEndDrag) {
          dragEvent =
            WandDragEvent(
              phase = WandDragPhase.END,
              position = NormalizedPoint(lockedCursorX, lockedCursorY),
              deltaX = lastAnchorDeltaX,
              deltaY = lastAnchorDeltaY,
            )
          dragSingleIndexReleaseSinceMs = 0L
          dragTwoFingerReleaseSinceMs = 0L
          dragPoseSinceMs = 0L
          dragPoseFrames = 0
          dragLostPoseSinceMs = 0L
          lastAnchorDeltaX = 0f
          lastAnchorDeltaY = 0f
          lastClickAtMs = nowMs
          armedForNextClick = false
          delayedAnchorX = lockedCursorX
          delayedAnchorY = lockedCursorY
          delayedAnchorAtMs = nowMs
          state = State.AIMING_ARMED
          resetFiltersTo(lockedCursorX, lockedCursorY, nowMs)
        } else {
          val isReleaseConfirming =
            dragSingleIndexReleaseSinceMs > 0L ||
              dragTwoFingerReleaseSinceMs > 0L ||
              dragLostPoseSinceMs > 0L
          if (!isReleaseConfirming) {
            val smoothAnchorX = dragMcpXFilter.filter(anchorX, nowMs)
            val smoothAnchorY = dragMcpYFilter.filter(anchorY, nowMs)
            val delta = computeAnchoredPalmDelta(smoothAnchorX, smoothAnchorY, frameAspect, viewAspect)
            lastAnchorDeltaX = delta.x
            lastAnchorDeltaY = delta.y
          }
          dragEvent =
            WandDragEvent(
              phase = WandDragPhase.MOVE,
              position = NormalizedPoint(lockedCursorX, lockedCursorY),
              deltaX = lastAnchorDeltaX,
              deltaY = lastAnchorDeltaY,
            )
        }
      }

      State.INACTIVE -> Unit
    }

    return WandPointerOutput(
      isActive = true,
      isCursorVisible = hasCursor,
      cursorPosition = NormalizedPoint(currentCursorX, currentCursorY),
      isClickLocked = state == State.TWO_FINGER_PENDING,
      isDragging = state == State.DRAGGING,
      clickTriggeredAt = clickedPoint,
      dragEvent = dragEvent,
      entryProgress = 1f,
      exitProgress = exitProgress,
      actionProgress = actionProgress,
      justExited = false,
      state = state,
    )
  }

  private fun startDragAtLockedCursor(anchorX: Float, anchorY: Float, nowMs: Long) {
    state = State.DRAGGING
    armedForNextClick = false
    dragPoseSinceMs = 0L
    dragPoseFrames = 0
    seenDragPoseInPending = false
    dragSingleIndexReleaseSinceMs = 0L
    dragTwoFingerReleaseSinceMs = 0L
    dragLostPoseSinceMs = 0L
    dragMcpOriginX = anchorX
    dragMcpOriginY = anchorY
    lastAnchorDeltaX = 0f
    lastAnchorDeltaY = 0f
    dragMcpXFilter.reset()
    dragMcpYFilter.reset()
    dragMcpXFilter.filter(anchorX, nowMs)
    dragMcpYFilter.filter(anchorY, nowMs)
    currentCursorX = lockedCursorX
    currentCursorY = lockedCursorY
  }

  private fun computeAnchoredPalmDelta(
    smoothAnchorX: Float,
    smoothAnchorY: Float,
    frameAspect: Float,
    viewAspect: Float,
  ): NormalizedPoint {
    val roi = computeAdaptiveRoi(frameAspect, viewAspect)
    val scaleX = 0.97f / max(0.1f, roi.maxX - roi.minX)
    val scaleY = 0.97f / max(0.1f, roi.maxY - roi.minY)
    val dx = computeProgressiveDragDelta((smoothAnchorX - dragMcpOriginX) * scaleX)
    val dy = computeProgressiveDragDelta((smoothAnchorY - dragMcpOriginY) * scaleY)
    return NormalizedPoint(
      x = dx.coerceIn(-0.98f, 0.98f),
      y = dy.coerceIn(-0.98f, 0.98f),
    )
  }

  private fun resetFiltersTo(x: Float, y: Float, nowMs: Long) {
    cursorXFilter.reset()
    cursorYFilter.reset()
    cursorXFilter.filter(x, nowMs)
    cursorYFilter.filter(y, nowMs)
  }

  private fun enterActiveMode(
    input: WandPointerInput,
    nowMs: Long,
    preArmed: Boolean,
    frameAspect: Float,
    viewAspect: Float,
  ) {
    nonWandSinceMs = 0L
    entryHoldStartMs = 0L
    aimLostPoseSinceMs = 0L
    fastTwoFingerBlurSinceMs = 0L
    twoFingerDownAtMs = 0L
    dragPoseSinceMs = 0L
    dragPoseFrames = 0
    seenDragPoseInPending = false
    pendingLostPoseSinceMs = 0L
    dragSingleIndexReleaseSinceMs = 0L
    dragTwoFingerReleaseSinceMs = 0L
    dragLostPoseSinceMs = 0L
    cursorXFilter.reset()
    cursorYFilter.reset()
    dragMcpXFilter.reset()
    dragMcpYFilter.reset()
    val mapped = mapCameraPointToScreen(input.indexTipX, input.indexTipY, frameAspect, viewAspect)
    val fx = cursorXFilter.filter(mapped.x, nowMs).coerceIn(0.01f, 0.99f)
    val fy = cursorYFilter.filter(mapped.y, nowMs).coerceIn(0.01f, 0.99f)
    currentCursorX = fx
    currentCursorY = fy
    lockedCursorX = fx
    lockedCursorY = fy
    delayedAnchorX = fx
    delayedAnchorY = fy
    delayedAnchorAtMs = nowMs
    lastAnchorDeltaX = 0f
    lastAnchorDeltaY = 0f
    hasCursor = true
    armedForNextClick = preArmed
    state = State.AIMING_ARMED
  }

  private fun updateCursorSmoothly(smoothX: Float, smoothY: Float) {
    if (!hasCursor) {
      currentCursorX = smoothX
      currentCursorY = smoothY
      hasCursor = true
      return
    }
    if (hypot(smoothX - currentCursorX, smoothY - currentCursorY) >= CURSOR_DEADZONE_NORM) {
      currentCursorX = smoothX
      currentCursorY = smoothY
    }
  }
}
