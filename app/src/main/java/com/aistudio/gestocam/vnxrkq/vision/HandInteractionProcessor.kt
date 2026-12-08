package com.aistudio.gestocam.vnxrkq.vision

import android.os.SystemClock
import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.NormalizedRect
import com.aistudio.gestocam.vnxrkq.model.PipelineStage
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import kotlin.math.hypot
import kotlin.math.max

internal data class NormalizedHandFrame(
  val source: DetectionSource,
  val smoothX: Float,
  val smoothY: Float,
  val avgZ: Float = 0f,
  val palmSpan: Float = 0.2f,
  val wristAngleDeg: Float = 0f,
  val wristAngleRad: Float = 0f,
  val fingerCount: Int = 5,
  val pinchRatio: Float = 1f,
  val isPinched: Boolean = false,
  val isOpenPinch: Boolean = true,
  val pinchDistanceCm: Float? = null,
  val hasPinchDistance: Boolean = true,
  val enforcePalmHoldFingerGate: Boolean = true,
  val staticPose: GestureType? = null,
  val airPushDetected: Boolean = false,
  val pinchConfidence: Float = 0.94f,
  val speed: Float = 0f,
  val indexTipX: Float = smoothX,
  val indexTipY: Float = smoothY,
  val indexMcpX: Float = smoothX,
  val indexMcpY: Float = smoothY,
  val middleMcpX: Float = indexMcpX,
  val middleMcpY: Float = indexMcpY,
  val rawIndexTipX: Float = indexTipX,
  val rawIndexTipY: Float = indexTipY,
  val rawIndexMcpX: Float = indexMcpX,
  val rawIndexMcpY: Float = indexMcpY,
  val rawMiddleMcpX: Float = middleMcpX,
  val rawMiddleMcpY: Float = middleMcpY,
  val indexStraightnessCos: Float = 1f,
  val indexReachRatio: Float = 1.2f,
  val isOnlyIndexExtended: Boolean = false,
  val isThumbExtended: Boolean = false,
  val isTwoFingerWand: Boolean = false,
  val isTwoFingerSympathetic: Boolean = false,
  val isTwoFingersTogether: Boolean = false,
  val twoFingerCenterX: Float = smoothX,
  val twoFingerCenterY: Float = smoothY,
  val isFourFingersNoThumb: Boolean = false,
  val fourFingerCenterX: Float = smoothX,
  val fourFingerCenterY: Float = smoothY,
  val inferenceAgeMs: Long = 0L,
  val twoFingerSpreadCos: Float = 1f,
  val twoFingerSpreadRatio: Float = 1f,
  val isOpenPalmNeutral: Boolean = fingerCount >= 4 && !isPinched,
)

/**
 * Orthogonal 5-gesture MediaPipe hand interaction processor + hybrid index-finger wand pointer:
 * - SWIPE_RIGHT (4 fingers except thumb sweep right) -> Turn page (TOUCH_SWIPE_LEFT)
 * - SWIPE_LEFT (4 fingers except thumb sweep left) -> Back (GLOBAL_BACK)
 * - PEACE_V (index + middle spread in V held ~340ms) -> Home (GLOBAL_HOME)
 * - THREE_FINGERS (index + middle + ring held ~340ms) -> Overview / Recents (GLOBAL_RECENTS)
 * - FIST_GRAB (closed fist held ~340ms) -> Play / Pause media (MEDIA_PLAY_PAUSE)
 * - Hybrid Wand (only index extended ~280ms in AUTO_WAND or ALWAYS_ON) -> floating cursor + 2-finger click / open-palm cursor anchor, scroll & left/right screen nav
 *   with strict suppression of swipes/fist while aiming or clicking.
 *
 * Open palm acts as safe neutral standby outside wand mode, and anchors the cursor for scroll/screen-switch when wand is active.
 */
internal class HandInteractionProcessor(
  private val actionForGestureProvider: (GestureType) -> DeviceAction,
  private val onGestureDetected: (RawGestureDetection) -> Unit,
  initialSoftPaused: Boolean = false,
  private val onSoftPauseChanged: (Boolean) -> Unit = {},
  private val onWandClick: (NormalizedPoint) -> Unit = {},
  private val onWandDrag: (WandDragEvent) -> Unit = {},
  private val onWandCursorUpdate: (WandCursorUpdate) -> Unit = {},
) {
  companion object {
    const val WATCHDOG_INTERVAL_MS = 260L
    private const val HAND_MISSING_FILTER_GRACE_MS = 160L
    private const val ENTRY_SETTLE_MS = 220L
    private const val POSE_TRANSITION_SWIPE_GUARD_MS = 180L
    private const val FOUR_FINGERS_SWIPE_ENTRY_SETTLE_MS = 0L
    private const val FOUR_FINGERS_BLUR_GRACE_MS = 190L
    private const val STALE_FRAME_TRIGGER_BLOCK_MS = 200L
    private const val SHAPE_FOUR_FINGERS = "FOUR_FINGERS"
    private const val POSE_MAX_PALM_VELOCITY = PoseDwellTracker.DEFAULT_MAX_PALM_VELOCITY
    private const val POSE_ANCHOR_RADIUS = PoseDwellTracker.DEFAULT_ANCHOR_RADIUS
    private const val PINCH_TAP_MIN_DWELL_MS = 120L
    private const val PINCH_TAP_MAX_DWELL_MS = 600L

    internal fun computeEffectiveBodyScale(
      palmSpan: Float,
      frameWidth: Int,
      frameHeight: Int,
    ): Float {
      val frameAspect =
        if (frameWidth > 0 && frameHeight > 0) {
          (frameWidth.toFloat() / frameHeight.toFloat()).coerceIn(0.6f, 1.8f)
        } else {
          1f
        }
      val aspectSwipeComp =
        if (frameAspect > 1.05f) (1f / kotlin.math.sqrt(frameAspect)).coerceIn(0.75f, 1.0f) else 1f
      return ((palmSpan / 0.18f) * 0.35f * aspectSwipeComp).coerceIn(0.20f, 0.43f)
    }
  }

  private val stateLock = Any()

  private val handXFilter = OneEuroFilter(minCutoff = 1.4f, beta = 3.5f)
  private val handYFilter = OneEuroFilter(minCutoff = 1.4f, beta = 3.5f)
  private val swipeXFilter = OneEuroFilter(minCutoff = 1.8f, beta = 7.5f, dCutoff = 2.5f)
  private val swipeYFilter = OneEuroFilter(minCutoff = 1.8f, beta = 7.5f, dCutoff = 2.5f)
  private val kinematicsFsm = GestureKinematicsFsm()
  private val wandFsm = WandPointerFsm()
  private val latencyMetrics = LatencyMetricsTracker()

  @Volatile private var lastAnalyzedAtMs = 0L
  private var latestAcceptedFrameMs = Long.MIN_VALUE
  private var fpsWindowStartMs = SystemClock.elapsedRealtime()
  private var fpsFrameCount = 0
  @Volatile private var currentFps = 0

  @Volatile
  var currentStage: PipelineStage =
    if (initialSoftPaused) PipelineStage.SLEEP_USER_PAUSED else PipelineStage.ACTIVE_TRACKING
    private set

  private var lastTriggerAtMs = Long.MIN_VALUE / 4
  private val perGestureLastTriggerMs = mutableMapOf<GestureType, Long>()

  @Volatile
  var isUserSoftPaused: Boolean = initialSoftPaused
    private set

  // Entry gate & pose-transition anti-crosstalk state
  private var handPresentSinceMs = 0L
  private var handMissingSinceMs = 0L
  private var lastHandSeenAtMs = 0L
  private var lastShapeKey: String? = null
  private var swipeBlockedUntilMs = 0L
  private var wandExitSwipeBlockedUntilMs = 0L

  private var prevFilteredX = 0f
  private var prevFilteredY = 0f
  private var prevFilteredAtMs = 0L
  private var prevTipX = 0f
  private var prevTipY = 0f
  private var prevTipAtMs = 0L
  private var lastFourFingersMs = Long.MIN_VALUE / 4
  private var lastFourFingersPalmX = 0.5f
  private var lastFourFingersPalmY = 0.5f
  private var lastFourFingersSwipeX = 0.5f
  private var lastFourFingersSwipeY = 0.5f

  // Velocity-gated pose dwell state (PEACE_V, THREE_FINGERS, FIST_GRAB)
  private val poseDwellTracker =
    PoseDwellTracker(
      maxPalmVelocity = POSE_MAX_PALM_VELOCITY,
      anchorRadius = POSE_ANCHOR_RADIUS,
    )

  // Legacy optional pinch release tracking (only active if user maps PINCH_TAP)
  private var pinchWasOpen = false
  private var pinchClosedStartMs = 0L
  private var pinchFired = false

  // Shared telemetry snapshot state
  @Volatile var latestHandPoints: List<NormalizedPoint> = emptyList()
  @Volatile var latestSecondaryHandPoints: List<NormalizedPoint> = emptyList()
  @Volatile var latestHandsDetectedCount: Int = 0
  @Volatile var latestPrimaryHandSide: String? = null
  @Volatile var latestHandConnections: List<Pair<Int, Int>> = emptyList()
  @Volatile var latestIsMediaPipeActive: Boolean = false
  @Volatile var latestPredictedRoi: NormalizedRect? = null
  @Volatile var latestStaticPoseLabel: String? = null
  @Volatile var latestFingerCount: Int? = null
  @Volatile var latestWristAngleDeg: Float = 0f
  @Volatile var latestHandDepthZ: Float = 0f
  @Volatile var latestHoldProgress: Float = 0f
  @Volatile var latestPinchRatio: Float = 1f
  @Volatile var latestPinchDistanceCm: Float? = null
  @Volatile var latestPeakVelocity: Float = 0f
  @Volatile var latestMeanLuma: Float = 0.5f
  @Volatile var latestEgoSuppressed: Boolean = false
  @Volatile var lastDetectedGesture: GestureType? = null
  @Volatile var lastDetectedTimestamp: Long = 0L
  @Volatile var lastDetectedElapsedMs: Long = 0L
  @Volatile var latestFrameWidth: Int = 0
  @Volatile var latestFrameHeight: Int = 0
  @Volatile var latestViewportAspectRatio: Float = 0f
  @Volatile var latestIsFrontCamera: Boolean = true
  @Volatile var latestMirrorHorizontal: Boolean = true
  @Volatile var latestWandMode: WandPointerMode = WandPointerMode.AUTO_WAND
  @Volatile var latestWandOutput: WandPointerOutput = WandPointerOutput()
  @Volatile var latestOnlyIndexPose: Boolean = false
  @Volatile var lastWandClickTimestamp: Long = 0L
  @Volatile private var latestInferenceLatencyMs: Float = 0f
  @Volatile private var latestActiveDelegate: String? = null
  @Volatile private var latestDroppedFramesCount: Int = 0

  fun isWandCursorActive(): Boolean = !isUserSoftPaused && latestWandOutput.isActive

  fun isWandTrackingSoon(): Boolean =
    !isUserSoftPaused &&
      (latestWandOutput.isActive || latestOnlyIndexPose || latestWandOutput.entryProgress > 0f)

  fun hasRecentHandPresence(nowMs: Long, windowMs: Long = 500L): Boolean =
    synchronized(stateLock) {
      lastHandSeenAtMs > 0L && nowMs >= lastHandSeenAtMs && (nowMs - lastHandSeenAtMs) <= windowMs
    }

  fun lastAnalyzedTimeMs(): Long = lastAnalyzedAtMs

  private fun buildCursorUpdateLocked(sourceTimestampMs: Long = 0L): WandCursorUpdate {
    val pos = latestWandOutput.cursorPosition
    val visible =
      !isUserSoftPaused &&
        currentStage != PipelineStage.SLEEP_SCREEN_OFF &&
        latestWandOutput.isCursorVisible &&
        pos != null
    return WandCursorUpdate(
      visible = visible,
      normX = pos?.x ?: 0.5f,
      normY = pos?.y ?: 0.5f,
      isClickLocked = latestWandOutput.isClickLocked,
      isDragging = latestWandOutput.isDragging,
      actionProgress = latestWandOutput.actionProgress,
      sourceTimestampMs = sourceTimestampMs,
    )
  }

  fun updateViewportMetrics(width: Int, height: Int) {
    if (width <= 0 || height <= 0) return
    synchronized(stateLock) {
      latestViewportAspectRatio = width.toFloat() / height.toFloat()
    }
  }

  fun updateCameraOrientation(isFrontCamera: Boolean, mirrorHorizontal: Boolean) {
    synchronized(stateLock) {
      latestIsFrontCamera = isFrontCamera
      latestMirrorHorizontal = mirrorHorizontal
    }
  }

  fun updateFrameMetrics(width: Int, height: Int, egoSuppressed: Boolean) {
    synchronized(stateLock) {
      latestFrameWidth = width
      latestFrameHeight = height
      latestEgoSuppressed = egoSuppressed
    }
  }

  fun updateMeanLuma(meanLuma: Float) {
    synchronized(stateLock) {
      latestMeanLuma = meanLuma
    }
  }

  fun setMediaPipeActive(active: Boolean) {
    synchronized(stateLock) {
      latestIsMediaPipeActive = active
    }
  }

  fun updatePredictedRoi(roi: NormalizedRect?) {
    synchronized(stateLock) {
      latestPredictedRoi = roi
    }
  }

  fun onMediaPipeTransientMiss() {
    synchronized(stateLock) {
      latestPredictedRoi = null
      latestStaticPoseLabel = null
    }
  }

  fun clearMediaPipeMissTelemetry() {
    synchronized(stateLock) {
      latestPredictedRoi = null
      latestPrimaryHandSide = null
      latestSecondaryHandPoints = emptyList()
      latestHandsDetectedCount = 0
      latestPinchDistanceCm = null
      latestStaticPoseLabel = null
      latestFingerCount = null
    }
  }

  fun updateMediaPipeTelemetry(
    points21: List<NormalizedPoint>,
    handSide: String?,
    connections: List<Pair<Int, Int>>,
    staticPoseLabel: String?,
    fingerCount: Int,
    wristAngleDeg: Float,
    avgZ: Float,
    pinchRatio: Float,
    pinchDistanceCm: Float?,
    speed: Float,
    secondaryHandPoints: List<NormalizedPoint> = emptyList(),
    handsDetectedCount: Int? = null,
  ) {
    synchronized(stateLock) {
      latestHandPoints = points21
      latestSecondaryHandPoints = secondaryHandPoints
      latestHandsDetectedCount =
        handsDetectedCount ?: if (points21.isNotEmpty()) {
          1 + if (secondaryHandPoints.isNotEmpty()) 1 else 0
        } else {
          0
        }
      latestPrimaryHandSide = handSide
      latestHandConnections = connections
      latestStaticPoseLabel = staticPoseLabel
      latestFingerCount = fingerCount
      latestWristAngleDeg = wristAngleDeg
      latestHandDepthZ = avgZ
      latestPinchRatio = pinchRatio
      latestPinchDistanceCm = pinchDistanceCm
      latestPeakVelocity = max(latestPeakVelocity * 0.6f, speed)
    }
  }

  private fun clearPoseDwellLocked() {
    poseDwellTracker.reset()
    latestHoldProgress = 0f
  }

  private fun clearTransientPoseAndEntryLocked() {
    handPresentSinceMs = 0L
    lastShapeKey = null
    swipeBlockedUntilMs = 0L
    wandExitSwipeBlockedUntilMs = 0L
    prevFilteredAtMs = 0L
    prevTipAtMs = 0L
    lastFourFingersMs = Long.MIN_VALUE / 4
    swipeXFilter.reset()
    swipeYFilter.reset()
    clearPoseDwellLocked()
    pinchClosedStartMs = 0L
    pinchFired = false
    pinchWasOpen = false
  }

  fun cancelActiveDrag(): Boolean {
    var pendingDragCancel: WandDragEvent? = null
    val cursorUpdate: WandCursorUpdate?
    synchronized(stateLock) {
      val wasDragging =
        wandFsm.currentState() == WandPointerFsm.State.DRAGGING || latestWandOutput.isDragging
      if (!wasDragging) {
        return false
      }
      pendingDragCancel = wandFsm.cancelActiveDragIfNeeded()
      latestWandOutput = WandPointerOutput()
      latestOnlyIndexPose = false
      cursorUpdate = buildCursorUpdateLocked()
    }
    pendingDragCancel?.let(onWandDrag)
    cursorUpdate?.let(onWandCursorUpdate)
    return pendingDragCancel != null
  }

  fun setUserSoftPaused(paused: Boolean): Boolean {
    var pendingDragCancel: WandDragEvent? = null
    val cursorUpdate: WandCursorUpdate?
    synchronized(stateLock) {
      isUserSoftPaused = paused
      if (paused) {
        clearPoseDwellLocked()
        lastHandSeenAtMs = 0L
        pinchClosedStartMs = 0L
        pinchFired = false
        kinematicsFsm.clearHoldOnly()
        pendingDragCancel = wandFsm.cancelActiveDragIfNeeded()
        latestWandOutput = WandPointerOutput()
        latestOnlyIndexPose = false
        currentStage = PipelineStage.SLEEP_USER_PAUSED
        cursorUpdate = buildCursorUpdateLocked()
      } else {
        currentStage = PipelineStage.ACTIVE_TRACKING
        cursorUpdate = null
      }
    }
    pendingDragCancel?.let(onWandDrag)
    cursorUpdate?.let(onWandCursorUpdate)
    onSoftPauseChanged(paused)
    return paused
  }

  fun toggleUserSoftPause(): Boolean = setUserSoftPaused(!isUserSoftPaused)

  fun updateWandMode(mode: WandPointerMode) {
    var pendingDragCancel: WandDragEvent? = null
    val cursorUpdate: WandCursorUpdate?
    synchronized(stateLock) {
      latestWandMode = mode
      if (mode == WandPointerMode.OFF) {
        pendingDragCancel = wandFsm.cancelActiveDragIfNeeded()
        latestOnlyIndexPose = false
        latestWandOutput = WandPointerOutput()
        cursorUpdate = buildCursorUpdateLocked()
      } else {
        cursorUpdate = null
      }
    }
    pendingDragCancel?.let(onWandDrag)
    cursorUpdate?.let(onWandCursorUpdate)
  }

  fun enterScreenSleepIfNeeded(
    nowMs: Long,
    watchdogIntervalMs: Long,
  ): Boolean {
    val shouldUpdate: Boolean
    var pendingDragCancel: WandDragEvent? = null
    val cursorUpdate: WandCursorUpdate?
    synchronized(stateLock) {
      val enteringSleep = currentStage != PipelineStage.SLEEP_SCREEN_OFF
      currentStage = PipelineStage.SLEEP_SCREEN_OFF
      pinchClosedStartMs = 0L
      pinchFired = false
      if (enteringSleep) {
        kinematicsFsm.reset()
        pendingDragCancel = wandFsm.cancelActiveDragIfNeeded()
        handXFilter.reset()
        handYFilter.reset()
        handMissingSinceMs = 0L
        lastHandSeenAtMs = 0L
        clearTransientPoseAndEntryLocked()
        latestHandPoints = emptyList()
        latestSecondaryHandPoints = emptyList()
        latestHandsDetectedCount = 0
        latestPrimaryHandSide = null
        latestHandConnections = emptyList()
        latestPredictedRoi = null
        latestStaticPoseLabel = null
        latestFingerCount = null
        latestPeakVelocity = 0f
        latestPinchRatio = 1f
        latestPinchDistanceCm = null
        latestWandOutput = WandPointerOutput()
        latestOnlyIndexPose = false
        cursorUpdate = buildCursorUpdateLocked()
      } else {
        cursorUpdate = null
      }
      shouldUpdate = enteringSleep || (nowMs - lastAnalyzedAtMs >= watchdogIntervalMs)
      if (shouldUpdate) {
        lastAnalyzedAtMs = nowMs
      }
    }
    pendingDragCancel?.let(onWandDrag)
    cursorUpdate?.let(onWandCursorUpdate)
    return shouldUpdate
  }

  fun resetTransientTrackingOnStop(nowMs: Long) {
    var pendingDragCancel: WandDragEvent? = null
    val cursorUpdate: WandCursorUpdate
    synchronized(stateLock) {
      clearTransientPoseAndEntryLocked()
      kinematicsFsm.reset()
      latencyMetrics.reset()
      pendingDragCancel = wandFsm.cancelActiveDragIfNeeded()
      handXFilter.reset()
      handYFilter.reset()
      handMissingSinceMs = 0L
      lastHandSeenAtMs = 0L
      latestHandPoints = emptyList()
      latestSecondaryHandPoints = emptyList()
      latestHandsDetectedCount = 0
      latestPrimaryHandSide = null
      latestHandConnections = emptyList()
      latestPredictedRoi = null
      latestStaticPoseLabel = null
      latestFingerCount = null
      latestPeakVelocity = 0f
      latestPinchRatio = 1f
      latestPinchDistanceCm = null
      latestWandOutput = WandPointerOutput()
      latestOnlyIndexPose = false
      if (!isUserSoftPaused) {
        currentStage = PipelineStage.ACTIVE_TRACKING
      }
      lastAnalyzedAtMs = nowMs
      latestAcceptedFrameMs = Long.MIN_VALUE
      cursorUpdate = buildCursorUpdateLocked()
    }
    pendingDragCancel?.let(onWandDrag)
    onWandCursorUpdate(cursorUpdate)
  }

  fun resetHandTrackingOutputs(
    nowMs: Long,
    wandMode: WandPointerMode = latestWandMode,
  ) {
    var pendingDragEnd: WandDragEvent? = null
    val cursorUpdate: WandCursorUpdate
    synchronized(stateLock) {
      if (latestAcceptedFrameMs > Long.MIN_VALUE && nowMs < latestAcceptedFrameMs - 50L) {
        return
      }
      latestAcceptedFrameMs =
        if (latestAcceptedFrameMs > Long.MIN_VALUE) maxOf(latestAcceptedFrameMs, nowMs) else nowMs
      if (handMissingSinceMs == 0L) {
        handMissingSinceMs = nowMs
      }
      val missingDurationMs = (nowMs - handMissingSinceMs).coerceAtLeast(0L)
      latestPredictedRoi = null
      latestStaticPoseLabel = null
      latestOnlyIndexPose = false
      val wandOut = wandFsm.onHandMissed(wandMode, nowMs)
      latestWandOutput = wandOut
      pendingDragEnd = wandOut.dragEvent
      if (wandOut.justExited) {
        wandExitSwipeBlockedUntilMs = nowMs + POSE_TRANSITION_SWIPE_GUARD_MS
        swipeBlockedUntilMs = wandExitSwipeBlockedUntilMs
        swipeXFilter.reset()
        swipeYFilter.reset()
        lastFourFingersMs = Long.MIN_VALUE / 4
        prevFilteredAtMs = 0L
      }
      if (missingDurationMs >= HAND_MISSING_FILTER_GRACE_MS) {
        handXFilter.reset()
        handYFilter.reset()
        latestHandPoints = emptyList()
        latestSecondaryHandPoints = emptyList()
        latestHandsDetectedCount = 0
        latestPrimaryHandSide = null
        latestHandConnections = emptyList()
        latestPinchDistanceCm = null
        latestFingerCount = null
        kinematicsFsm.reset()
        clearTransientPoseAndEntryLocked()
        latestPeakVelocity = 0f
        latestPinchRatio = 1f
        if (!isUserSoftPaused && currentStage == PipelineStage.REFRACTORY) {
          currentStage = PipelineStage.ACTIVE_TRACKING
        }
      }
      cursorUpdate = buildCursorUpdateLocked(lastHandSeenAtMs.takeIf { it > 0L } ?: nowMs)
    }
    pendingDragEnd?.let(onWandDrag)
    onWandCursorUpdate(cursorUpdate)
  }

  private fun resolveShapeKey(frame: NormalizedHandFrame): String =
    if (frame.isFourFingersNoThumb) {
      SHAPE_FOUR_FINGERS
    } else {
      when (val pose = frame.staticPose) {
        GestureType.FIST_GRAB,
        GestureType.PEACE_V,
        GestureType.THREE_FINGERS,
        -> pose.name
        else ->
          when {
            frame.isOpenPalmNeutral || frame.fingerCount >= 5 -> "OPEN_PALM"
            frame.fingerCount <= 1 -> "CURLED"
            else -> "TRANSITION_${frame.fingerCount}"
          }
      }
    }

  fun processHandFrame(
    frame: NormalizedHandFrame,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    if (isUserSoftPaused) {
      synchronized(stateLock) {
        handMissingSinceMs = 0L
        clearPoseDwellLocked()
        pinchClosedStartMs = 0L
        pinchFired = false
        kinematicsFsm.clearHoldOnly()
      }
      return
    }

    val filteredX: Float
    val filteredY: Float
    var swipeSampleX: Float
    var swipeSampleY: Float
    var palmSpeed = 0f
    var inFourFingerBlurGrace = false
    val settlingEntry: Boolean
    val isStaleFrame = frame.inferenceAgeMs > STALE_FRAME_TRIGGER_BLOCK_MS
    val allowSwipesNow: Boolean
    val wandOut: WandPointerOutput
    val cursorUpdate: WandCursorUpdate
    synchronized(stateLock) {
      if (latestAcceptedFrameMs > Long.MIN_VALUE && nowMs < latestAcceptedFrameMs - 50L) {
        return
      }
      latestAcceptedFrameMs =
        if (latestAcceptedFrameMs > Long.MIN_VALUE) maxOf(latestAcceptedFrameMs, nowMs) else nowMs
      handMissingSinceMs = 0L
      lastHandSeenAtMs = nowMs
      if (handPresentSinceMs == 0L) {
        handPresentSinceMs = nowMs
      }

      // Smooth palm center for static dwell velocity & blur extrapolation
      filteredX = handXFilter.filter(frame.smoothX, nowMs).coerceIn(0f, 1f)
      filteredY = handYFilter.filter(frame.smoothY, nowMs).coerceIn(0f, 1f)
      swipeSampleX = filteredX
      swipeSampleY = filteredY

      if (prevFilteredAtMs > 0L && nowMs > prevFilteredAtMs) {
        val dtSec = ((nowMs - prevFilteredAtMs) / 1000f).coerceAtLeast(0.016f)
        palmSpeed = hypot(filteredX - prevFilteredX, filteredY - prevFilteredY) / dtSec
      }
      prevFilteredX = filteredX
      prevFilteredY = filteredY
      prevFilteredAtMs = nowMs

      val frameAspectRatio =
        if (latestFrameWidth > 0 && latestFrameHeight > 0) {
          latestFrameWidth.toFloat() / latestFrameHeight.toFloat()
        } else {
          4f / 3f
        }
      val viewportAspectRatio =
        if (latestViewportAspectRatio > 0f) latestViewportAspectRatio else frameAspectRatio

      var tipSpeed = 0f
      if (prevTipAtMs > 0L && nowMs > prevTipAtMs) {
        val tipDtSec = ((nowMs - prevTipAtMs) / 1000f).coerceAtLeast(0.012f)
        tipSpeed = hypot(frame.rawIndexTipX - prevTipX, frame.rawIndexTipY - prevTipY) / tipDtSec
      }
      prevTipX = frame.rawIndexTipX
      prevTipY = frame.rawIndexTipY
      prevTipAtMs = nowMs

      latestWandMode = settings.wandPointerMode
      latestOnlyIndexPose = frame.isOnlyIndexExtended
      wandOut =
        wandFsm.update(
          input =
            WandPointerInput(
              indexTipX = frame.rawIndexTipX,
              indexTipY = frame.rawIndexTipY,
              indexMcpX = frame.rawIndexMcpX,
              indexMcpY = frame.rawIndexMcpY,
              middleMcpX = frame.rawMiddleMcpX,
              middleMcpY = frame.rawMiddleMcpY,
              indexStraightnessCos = frame.indexStraightnessCos,
              indexReachRatio = frame.indexReachRatio,
              isOnlyIndexExtended = frame.isOnlyIndexExtended,
              isThumbExtended = frame.isThumbExtended,
              isTwoFingerWand = frame.isTwoFingerWand,
              isTwoFingerSympathetic = frame.isTwoFingerSympathetic,
              twoFingerSpreadCos = frame.twoFingerSpreadCos,
              twoFingerSpreadRatio = frame.twoFingerSpreadRatio,
              isOpenPalmNeutral = frame.isOpenPalmNeutral,
              palmVelocity = frame.speed,
              frameAspectRatio = frameAspectRatio,
              viewportAspectRatio = viewportAspectRatio,
              indexTipVelocity = tipSpeed,
              inferenceAgeMs = frame.inferenceAgeMs,
            ),
          mode = settings.wandPointerMode,
          nowMs = nowMs,
        )
      latestWandOutput = wandOut

      if (wandOut.clickTriggeredAt != null) {
        lastWandClickTimestamp = System.currentTimeMillis()
      }

      var currentShape = ""
      if (wandOut.isActive) {
        clearPoseDwellLocked()
        pinchClosedStartMs = 0L
        pinchFired = false
        kinematicsFsm.clearSwipeHistory()
        swipeXFilter.reset()
        swipeYFilter.reset()
        lastFourFingersMs = Long.MIN_VALUE / 4
        latestHoldProgress = wandOut.actionProgress
        currentStage = PipelineStage.ACTIVE_TRACKING
      } else {
        if (wandOut.justExited) {
          kinematicsFsm.reset()
          wandExitSwipeBlockedUntilMs = nowMs + 450L
          swipeBlockedUntilMs = wandExitSwipeBlockedUntilMs
          swipeXFilter.reset()
          swipeYFilter.reset()
          lastFourFingersMs = Long.MIN_VALUE / 4
          prevFilteredAtMs = 0L
        }

        val rawShape = resolveShapeKey(frame)
        val isDisqualifyingForSwipeBridge =
          frame.isOpenPalmNeutral ||
            frame.staticPose == GestureType.FIST_GRAB ||
            frame.staticPose == GestureType.PEACE_V

        inFourFingerBlurGrace =
          rawShape != SHAPE_FOUR_FINGERS &&
          lastShapeKey == SHAPE_FOUR_FINGERS &&
          !isDisqualifyingForSwipeBridge &&
          (nowMs - lastFourFingersMs) <= FOUR_FINGERS_BLUR_GRACE_MS

        currentShape = if (inFourFingerBlurGrace) SHAPE_FOUR_FINGERS else rawShape

        if (lastShapeKey != null && lastShapeKey != currentShape) {
          if (currentShape == SHAPE_FOUR_FINGERS) {
            swipeBlockedUntilMs =
              maxOf(wandExitSwipeBlockedUntilMs, nowMs + FOUR_FINGERS_SWIPE_ENTRY_SETTLE_MS)
          } else {
            swipeBlockedUntilMs =
              maxOf(wandExitSwipeBlockedUntilMs, nowMs + POSE_TRANSITION_SWIPE_GUARD_MS)
            lastFourFingersMs = Long.MIN_VALUE / 4
          }
          swipeXFilter.reset()
          swipeYFilter.reset()
          kinematicsFsm.clearSwipeHistory()
        }
        lastShapeKey = currentShape

        if (currentShape == SHAPE_FOUR_FINGERS) {
          if (!inFourFingerBlurGrace) {
            val anchorX = frame.fourFingerCenterX.coerceIn(0f, 1f)
            val anchorY = frame.fourFingerCenterY.coerceIn(0f, 1f)
            swipeSampleX = swipeXFilter.filter(anchorX, nowMs).coerceIn(0f, 1f)
            swipeSampleY = swipeYFilter.filter(anchorY, nowMs).coerceIn(0f, 1f)
            lastFourFingersMs = nowMs
            lastFourFingersPalmX = filteredX
            lastFourFingersPalmY = filteredY
            lastFourFingersSwipeX = swipeSampleX
            lastFourFingersSwipeY = swipeSampleY
          } else {
            val estX = (lastFourFingersSwipeX + (filteredX - lastFourFingersPalmX)).coerceIn(0f, 1f)
            val estY = (lastFourFingersSwipeY + (filteredY - lastFourFingersPalmY)).coerceIn(0f, 1f)
            swipeSampleX = swipeXFilter.filter(estX, nowMs).coerceIn(0f, 1f)
            swipeSampleY = swipeYFilter.filter(estY, nowMs).coerceIn(0f, 1f)
          }
        }
      }

      settlingEntry = (nowMs - handPresentSinceMs) < ENTRY_SETTLE_MS
      if (settlingEntry || isStaleFrame) {
        kinematicsFsm.clearSwipeHistory()
      }
      allowSwipesNow =
        !isStaleFrame &&
        !wandOut.isActive &&
        currentShape == SHAPE_FOUR_FINGERS &&
        !settlingEntry &&
        nowMs >= swipeBlockedUntilMs
      cursorUpdate = buildCursorUpdateLocked(nowMs)
    }

    onWandCursorUpdate(cursorUpdate)

    if (wandOut.dragEvent != null) {
      onWandDrag(wandOut.dragEvent)
    }

    if (wandOut.clickTriggeredAt != null) {
      onWandClick(wandOut.clickTriggeredAt)
    }

    // Strict mode isolation: when Wand pointer is active, NEVER fire swipes, FIST_GRAB, PEACE_V, or THREE_FINGERS
    if (wandOut.isActive) {
      return
    }

    // Distance-adaptive & orientation-aware palm scale
    val effectiveScale = computeEffectiveBodyScale(frame.palmSpan, latestFrameWidth, latestFrameHeight)

    if (!isStaleFrame && !settlingEntry && frame.airPushDetected && actionForGestureProvider(GestureType.AIR_PUSH) != DeviceAction.NONE) {
      val emitted =
        tryEmitGesture(
          RawGestureDetection(
            gesture = GestureType.AIR_PUSH,
            source = frame.source,
            confidence = 0.93f,
          ),
          settings,
          nowMs,
        )
      if (emitted) {
        synchronized(stateLock) {
          kinematicsFsm.reset()
          clearPoseDwellLocked()
          pinchClosedStartMs = 0L
          pinchFired = false
        }
        return
      }
    }

    val fsmOutput =
      synchronized(stateLock) {
        kinematicsFsm.update(
          x = swipeSampleX,
          y = swipeSampleY,
          shoulderY = 0.86f,
          bodyScale = effectiveScale,
          sensitivity = settings.sensitivity,
          holdDurationMs = settings.holdDurationMs,
          nowMs = nowMs,
          allowSwipes = allowSwipesNow,
          allowVerticalSwipes = false,
          allowHold = false, // Open palm is strictly a safe neutral rest state
        )
      }

    val effectiveVelocity = max(fsmOutput.peakVelocity, palmSpeed)
    synchronized(stateLock) {
      latestPeakVelocity = effectiveVelocity
      currentStage =
        when (fsmOutput.state) {
          GestureKinematicsFsm.State.REFRACTORY_RETURN -> PipelineStage.REFRACTORY
          else -> PipelineStage.ACTIVE_TRACKING
        }
    }

    if (fsmOutput.detectedGesture != null) {
      val emitted =
        tryEmitGesture(
          RawGestureDetection(
            gesture = fsmOutput.detectedGesture,
            source = frame.source,
            confidence = fsmOutput.confidence,
          ),
          settings,
          nowMs,
        )
      if (emitted) {
        synchronized(stateLock) {
          clearPoseDwellLocked()
          pinchClosedStartMs = 0L
          pinchFired = false
        }
        return
      }
    }

    // Velocity-gated pose dwell for orthogonal static poses (PEACE_V, THREE_FINGERS, FIST_GRAB)
    val poseCandidate = if (inFourFingerBlurGrace || isStaleFrame) null else frame.staticPose
    val poseAction =
      if (poseCandidate != null) actionForGestureProvider(poseCandidate) else DeviceAction.NONE
    val poseToEmit: GestureType?

    synchronized(stateLock) {
      val isNeutralOrBlocked =
        poseCandidate == null ||
          poseAction == DeviceAction.NONE ||
          settlingEntry ||
          fsmOutput.state == GestureKinematicsFsm.State.REFRACTORY_RETURN
      poseToEmit =
        poseDwellTracker.update(
          candidate = poseCandidate,
          isBlocked = isNeutralOrBlocked,
          filteredX = filteredX,
          filteredY = filteredY,
          effectiveVelocity = effectiveVelocity,
          holdDurationMs = settings.holdDurationMs,
          nowMs = nowMs,
        )
      latestHoldProgress = poseDwellTracker.holdProgress
    }

    poseToEmit?.let { pendingPose ->
      val emitted =
        tryEmitGesture(
          RawGestureDetection(
            gesture = pendingPose,
            source = frame.source,
            confidence = 0.95f,
          ),
          settings,
          nowMs,
        )
      if (emitted) {
        synchronized(stateLock) {
          poseDwellTracker.markEmitted()
          latestHoldProgress = poseDwellTracker.holdProgress
          kinematicsFsm.clearSwipeHistory()
        }
        return
      }
    }

    // Legacy optional Pinch Tap (only evaluates if user explicitly maps PINCH_TAP != NONE)
    if (
      !isStaleFrame &&
        !settlingEntry &&
        frame.hasPinchDistance &&
        effectiveVelocity < POSE_MAX_PALM_VELOCITY &&
        actionForGestureProvider(GestureType.PINCH_TAP) != DeviceAction.NONE
    ) {
      val shouldEmitPinch =
        synchronized(stateLock) {
          if (frame.isOpenPinch) {
            val releasedQuickPinch =
              pinchWasOpen &&
                pinchClosedStartMs > 0L &&
                !pinchFired &&
                (nowMs - pinchClosedStartMs) in PINCH_TAP_MIN_DWELL_MS..PINCH_TAP_MAX_DWELL_MS
            pinchWasOpen = true
            pinchClosedStartMs = 0L
            pinchFired = false
            releasedQuickPinch
          } else if (pinchWasOpen && frame.isPinched) {
            if (pinchClosedStartMs == 0L) {
              pinchClosedStartMs = nowMs
            } else if (nowMs - pinchClosedStartMs > PINCH_TAP_MAX_DWELL_MS) {
              pinchFired = true
            }
            false
          } else {
            false
          }
        }
      if (shouldEmitPinch) {
        val emitted =
          tryEmitGesture(
            RawGestureDetection(
              gesture = GestureType.PINCH_TAP,
              source = frame.source,
              confidence = frame.pinchConfidence,
            ),
            settings,
            nowMs,
          )
        if (emitted) {
          synchronized(stateLock) {
            kinematicsFsm.reset()
            clearPoseDwellLocked()
          }
        }
      }
    }
  }

  fun processBimanualGesture(
    gesture: GestureType?,
    settings: CalibrationSettings,
    nowMs: Long,
  ): Boolean {
    if (gesture == null || isUserSoftPaused || currentStage == PipelineStage.SLEEP_SCREEN_OFF) {
      return false
    }
    val wandActive = synchronized(stateLock) { latestWandOutput.isActive }
    if (wandActive) return false
    return tryEmitGesture(
      RawGestureDetection(
        gesture = gesture,
        source = DetectionSource.BIMANUAL_21,
        confidence = 0.94f,
      ),
      settings,
      nowMs,
    )
  }

  private fun tryEmitGesture(
    detection: RawGestureDetection,
    settings: CalibrationSettings,
    nowMs: Long,
  ): Boolean {
    val resolvedAction = actionForGestureProvider(detection.gesture)
    if (resolvedAction == DeviceAction.NONE || isUserSoftPaused) {
      return false
    }

    var shouldInvokeGesture = false
    synchronized(stateLock) {
      val cooldownFloor = settings.cooldownMs
      if (nowMs - lastTriggerAtMs < cooldownFloor) {
        return false
      }
      val lastForGesture = perGestureLastTriggerMs[detection.gesture] ?: (Long.MIN_VALUE / 4)
      if (nowMs - lastForGesture < cooldownFloor) {
        return false
      }

      lastTriggerAtMs = nowMs
      perGestureLastTriggerMs[detection.gesture] = nowMs
      lastDetectedGesture = detection.gesture
      lastDetectedTimestamp = System.currentTimeMillis()
      lastDetectedElapsedMs = nowMs
      shouldInvokeGesture = true
    }

    if (shouldInvokeGesture) {
      onGestureDetected(detection)
    }
    return shouldInvokeGesture
  }

  fun updatePipelineDiagnostics(
    inferenceLatencyMs: Float,
    activeDelegate: String?,
    droppedFramesCount: Int,
    recordLatencySample: Boolean = false,
    nowMs: Long = System.nanoTime() / 1_000_000L,
  ) {
    val clampedLatency = inferenceLatencyMs.coerceAtLeast(0f)
    if (recordLatencySample && inferenceLatencyMs.isFinite() && inferenceLatencyMs >= 0f) {
      latencyMetrics.record(clampedLatency, nowMs)
    }
    synchronized(stateLock) {
      latestInferenceLatencyMs = clampedLatency
      latestActiveDelegate = activeDelegate
      latestDroppedFramesCount = droppedFramesCount.coerceAtLeast(0)
    }
  }

  fun recordCommittedFrame(nowMs: Long) {
    synchronized(stateLock) {
      if (lastAnalyzedAtMs > 0L && nowMs < lastAnalyzedAtMs - 50L) {
        return
      }
      lastAnalyzedAtMs = maxOf(lastAnalyzedAtMs, nowMs)
      fpsFrameCount++
      if (nowMs - fpsWindowStartMs >= 1000L) {
        currentFps = fpsFrameCount
        fpsFrameCount = 0
        fpsWindowStartMs = nowMs
      }
    }
  }

  fun buildTelemetrySnapshot(
    exposureEv: Int,
    isLowLightBoostActive: Boolean,
    thermalThrottled: Boolean,
  ): DetectorTelemetry {
    val percentiles = latencyMetrics.snapshot()
    val health = latencyMetrics.sessionHealth()
    synchronized(stateLock) {
      val snapshotStage = if (isUserSoftPaused) PipelineStage.SLEEP_USER_PAUSED else currentStage
      return DetectorTelemetry(
        fps = currentFps,
        handPoints = latestHandPoints,
        secondaryHandPoints = latestSecondaryHandPoints,
        handConnections = latestHandConnections,
        handPoints3dCount = if (latestIsMediaPipeActive && latestHandPoints.size == 21) 21 else 0,
        handsDetectedCount = latestHandsDetectedCount,
        primaryHandSide = latestPrimaryHandSide,
        isMediaPipeActive = latestIsMediaPipeActive,
        predictedRoi = latestPredictedRoi,
        activeStaticHandPose = latestStaticPoseLabel,
        fingerCount = latestFingerCount,
        wristAngleDeg = latestWristAngleDeg,
        handDepthZ = latestHandDepthZ,
        holdProgress = latestHoldProgress,
        pinchRatio = latestPinchRatio,
        pinchDistanceCm = latestPinchDistanceCm,
        peakVelocity = latestPeakVelocity,
        meanLuma = latestMeanLuma,
        exposureEv = exposureEv,
        isLowLightBoostActive = isLowLightBoostActive,
        pipelineStage = snapshotStage,
        egoMotionSuppressed = latestEgoSuppressed,
        thermalThrottled = thermalThrottled,
        isUserSoftPaused = isUserSoftPaused,
        pointerPosition = if (latestWandOutput.isCursorVisible) latestWandOutput.cursorPosition else null,
        isPointerDragging = latestWandOutput.isDragging,
        wandMode = latestWandMode,
        isWandActive = latestWandOutput.isActive,
        isWandClickLocked = latestWandOutput.isClickLocked,
        isOnlyIndexPose = latestOnlyIndexPose,
        wandEntryProgress = latestWandOutput.entryProgress,
        wandActionProgress = latestWandOutput.actionProgress,
        lastWandClickTimestamp = lastWandClickTimestamp,
        lastDetectedGesture = lastDetectedGesture,
        lastDetectionTimestamp = lastDetectedTimestamp,
        lastDetectionElapsedMs = lastDetectedElapsedMs,
        lastHandSeenElapsedMs = lastHandSeenAtMs,
        frameWidth = latestFrameWidth,
        frameHeight = latestFrameHeight,
        isFrontCamera = latestIsFrontCamera,
        mirrorHorizontal = latestMirrorHorizontal,
        inferenceLatencyMs = latestInferenceLatencyMs,
        inferenceLatencyP50Ms = percentiles.p50Ms,
        inferenceLatencyP95Ms = percentiles.p95Ms,
        inferenceLatencyP99Ms = percentiles.p99Ms,
        sessionTotalFrames = health.totalSampleCount,
        sessionDurationMs = health.sessionDurationMs,
        maxInferenceLatencyMs = health.maxLatencyMs,
        latencyDriftRatio = health.latencyDriftRatio,
        isPerformanceDegraded = health.isPerformanceDegraded,
        activeDelegate = latestActiveDelegate,
        droppedFramesCount = latestDroppedFramesCount,
      )
    }
  }
}
