package com.aistudio.gestocam.vnxrkq.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.NormalizedRect
import com.aistudio.gestocam.vnxrkq.model.PipelineStage
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot
import kotlin.math.max

data class RawGestureDetection(
  val gesture: GestureType,
  val source: DetectionSource,
  val confidence: Float,
)

/**
 * Minimalist MediaPipe-only gesture analyzer.
 * Ignores background body/face/head landmarks and focuses solely on the user's raised hand.
 */
class HybridGestureAnalyzer(
  context: Context,
  private val sensorFusion: SensorFusionMonitor,
  private val lowLightController: LowLightController,
  private val settingsProvider: () -> CalibrationSettings,
  private val actionForGestureProvider: (GestureType) -> DeviceAction = { DeviceAction.NONE },
  private val onTelemetry: (DetectorTelemetry) -> Unit,
  private val onGestureDetected: (RawGestureDetection) -> Unit,
  private val onLuminanceSampled: (Float) -> Unit,
  initialSoftPaused: Boolean = false,
  private val onSoftPauseChanged: (Boolean) -> Unit = {},
  private val onWandClick: (NormalizedPoint) -> Unit = {},
  private val onWandDrag: (WandDragEvent) -> Unit = {},
  private val onWandCursorUpdate: (WandCursorUpdate) -> Unit = {},
) : ImageAnalysis.Analyzer {

  companion object {
    private const val PIPELINE_STALL_TIMEOUT_MS = 450L
    private const val HARD_PIPELINE_ABANDON_MS = 4500L
    private const val MAX_IN_FLIGHT_FRAMES = 2

    private val teardownExecutor: ScheduledExecutorService =
      Executors.newScheduledThreadPool(2) { r ->
        Thread(r, "GestoCam-Teardown").apply { isDaemon = true }
      }
  }

  private val appContext = context.applicationContext

  private val mediaPipeEngine = MediaPipeHandEngine()
  private val kalmanTracker = KalmanRoiTracker()
  private val uprightExtractor = PooledUprightExtractor()

  private val processor =
    HandInteractionProcessor(
      actionForGestureProvider = actionForGestureProvider,
      onGestureDetected = onGestureDetected,
      initialSoftPaused = initialSoftPaused,
      onSoftPauseChanged = onSoftPauseChanged,
      onWandClick = onWandClick,
      onWandDrag = onWandDrag,
      onWandCursorUpdate = onWandCursorUpdate,
    )

  internal class ActiveFrameLease(
    val startedAtMs: Long,
    val abandonOnce: () -> Unit,
  ) {
    val invalidated = AtomicBoolean(false)
  }

  private val lifecycleLock = Any()
  private val kalmanLock = Any()
  private val telemetryLock = Any()
  private val activeFrameToken = AtomicLong(0L)
  private val frameSequence = AtomicLong(0L)
  @Volatile private var activeFrameStartedAtMs = 0L
  private val inFlightFramesCount = AtomicInteger(0)
  private val droppedFramesCount = AtomicInteger(0)
  private val activeFrameLeases = ConcurrentHashMap<Long, ActiveFrameLease>()
  @Volatile private var isClosed = false
  @Volatile private var wasMpLoaded = false
  private val mediaPipeDisposed = AtomicBoolean(false)
  private val detectorsDisposed = AtomicBoolean(false)
  private val detectorsClosed = AtomicBoolean(false)
  @Volatile private var lastRoiMissed = false
  private var kalmanTrackingActive = false
  private var prevPalmX = 0f
  private var prevPalmY = 0f
  private var prevPalmMs = 0L
  private var lastFiniteDiffSpeed = 0f
  @Volatile private var lastRotW = 0
  @Volatile private var lastRotH = 0
  @Volatile private var isFrontCamera = true
  private var lastTelemetryEmitMs = 0L
  private var lastEmittedTelemetry: DetectorTelemetry? = null
  private val lastRecordedInferenceSeq = AtomicLong(0L)

  private fun isBimanualActive(settings: CalibrationSettings): Boolean =
    settings.enableBimanualGestures ||
      actionForGestureProvider(GestureType.BIMANUAL_SPREAD) != DeviceAction.NONE ||
      actionForGestureProvider(GestureType.BIMANUAL_PINCH) != DeviceAction.NONE

  fun updateCameraFacing(frontCamera: Boolean) {
    isFrontCamera = frontCamera
  }

  fun updateViewportMetrics(width: Int, height: Int) {
    processor.updateViewportMetrics(width, height)
  }

  fun setUserSoftPaused(paused: Boolean) {
    val settings = settingsProvider()
    val nowMs = SystemClock.elapsedRealtime()
    processor.setUserSoftPaused(paused)
    if (!isClosed) {
      emitTelemetry(settings, nowMs)
    }
  }

  fun toggleUserSoftPause(): Boolean {
    val settings = settingsProvider()
    val nowMs = SystemClock.elapsedRealtime()
    val next = processor.toggleUserSoftPause()
    if (!isClosed) {
      emitTelemetry(settings, nowMs)
    }
    return next
  }

  fun isSoftPaused(): Boolean = processor.isUserSoftPaused

  fun updateWandMode(mode: WandPointerMode) {
    val settings = settingsProvider().copy(wandPointerMode = mode)
    val nowMs = SystemClock.elapsedRealtime()
    processor.updateWandMode(mode)
    if (!isClosed) {
      emitTelemetry(settings, nowMs)
    }
  }

  fun cancelActiveDrag() {
    if (!isClosed) {
      processor.cancelActiveDrag()
    }
  }

  fun trimMemory(releaseAllIdle: Boolean = false) {
    if (!isClosed) {
      uprightExtractor.trimMemory(releaseAllIdle)
    }
  }

  fun resetTransientStateOnStop() {
    val currentActive = activeFrameToken.getAndSet(0L)
    if (currentActive != 0L) {
      activeFrameLeases[currentActive]?.invalidated?.set(true)
    }
    activeFrameLeases.values.forEach { it.invalidated.set(true) }
    synchronized(kalmanLock) {
      lastRoiMissed = true
      kalmanTrackingActive = false
      prevPalmMs = 0L
      lastFiniteDiffSpeed = 0f
      kalmanTracker.onHandMissed()
    }
    processor.resetTransientTrackingOnStop(SystemClock.elapsedRealtime())
  }

  @OptIn(ExperimentalGetImage::class)
  override fun analyze(imageProxy: ImageProxy) {
    try {
      analyzeInternal(imageProxy)
    } finally {
      runCatching { imageProxy.close() }
    }
  }

  private fun analyzeInternal(imageProxy: ImageProxy) {
    if (isClosed) return

    val nowMs = SystemClock.elapsedRealtime()
    val settings = settingsProvider()

    if (!sensorFusion.isScreenInteractive()) {
      val shouldUpdate =
        processor.enterScreenSleepIfNeeded(
          nowMs = nowMs,
          watchdogIntervalMs = HandInteractionProcessor.WATCHDOG_INTERVAL_MS,
        )
      if (shouldUpdate) {
        emitTelemetry(settings, nowMs)
      }
      return
    }

    reclaimExpiredLeases(nowMs)

    val existingToken = activeFrameToken.get()
    if (existingToken != 0L && nowMs - activeFrameStartedAtMs > PIPELINE_STALL_TIMEOUT_MS) {
      activeFrameLeases[existingToken]?.invalidated?.set(true)
      activeFrameToken.compareAndSet(existingToken, 0L)
    }

    val isWandFocused =
      processor.isWandCursorActive() ||
        processor.isWandTrackingSoon() ||
        (mediaPipeEngine.isReady() &&
          settings.wandPointerMode != WandPointerMode.OFF &&
          processor.hasRecentHandPresence(nowMs, 500L))
    val effectiveThermalLevel =
      if (
        sensorFusion.thermalThrottleLevel == SensorFusionMonitor.ThermalThrottleLevel.NONE &&
          sensorFusion.isThermalThrottled
      ) {
        SensorFusionMonitor.ThermalThrottleLevel.SEVERE
      } else {
        sensorFusion.thermalThrottleLevel
      }
    val thermalFloor =
      when (effectiveThermalLevel) {
        SensorFusionMonitor.ThermalThrottleLevel.NONE -> 0L
        SensorFusionMonitor.ThermalThrottleLevel.MODERATE -> if (isWandFocused) 36L else 70L
        SensorFusionMonitor.ThermalThrottleLevel.SEVERE -> if (isWandFocused) 58L else 105L
        SensorFusionMonitor.ThermalThrottleLevel.CRITICAL -> 105L
      }
    val targetIntervalMs =
      if (processor.isUserSoftPaused) {
        max(HandInteractionProcessor.WATCHDOG_INTERVAL_MS, thermalFloor)
      } else if (isWandFocused) {
        max(8L, thermalFloor)
      } else {
        max(settings.fpsMode.intervalMs, thermalFloor)
      }

    if (nowMs - processor.lastAnalyzedTimeMs() < targetIntervalMs) {
      return
    }

    if (
      inFlightFramesCount.get() >= MAX_IN_FLIGHT_FRAMES ||
        activeFrameToken.get() != 0L
    ) {
      droppedFramesCount.incrementAndGet()
      return
    }

    val egoSuppressed =
      settings.imuCompensationEnabled && sensorFusion.gyroAngularSpeedRadSec > 0.85f
    val rotation = imageProxy.imageInfo.rotationDegrees
    val rotW = if (rotation == 90 || rotation == 270) imageProxy.height else imageProxy.width
    val rotH = if (rotation == 90 || rotation == 270) imageProxy.width else imageProxy.height
    if (lastRotW != 0 && (lastRotW != rotW || lastRotH != rotH)) {
      synchronized(kalmanLock) {
        lastRoiMissed = true
        kalmanTrackingActive = false
        prevPalmMs = 0L
        lastFiniteDiffSpeed = 0f
        kalmanTracker.reset()
      }
    }
    lastRotW = rotW
    lastRotH = rotH
    processor.updateFrameMetrics(rotW, rotH, egoSuppressed)
    processor.updateCameraOrientation(isFrontCamera, settings.mirrorHorizontal)

    // Luma-only sampling when adaptive low-light boost is active (zero U/V or background passes)
    val meanLuma =
      if (settings.adaptiveLowLightEnabled) {
        YuvLuminanceSampler.sampleMeanLuma(imageProxy)
      } else {
        processor.latestMeanLuma
      }
    processor.updateMeanLuma(meanLuma)
    onLuminanceSampled(meanLuma)

    val bimanualEnabled = isBimanualActive(settings)
    val desiredNumHands = if (bimanualEnabled) 2 else 1
    val mpLoaded =
      if (mediaPipeEngine.isReady()) {
        true
      } else {
        mediaPipeEngine.triggerAsyncPreload(appContext, desiredNumHands)
        false
      }
    processor.setMediaPipeActive(mpLoaded)

    val acquiredInFlight =
      synchronized(lifecycleLock) {
        if (isClosed) {
          false
        } else {
          inFlightFramesCount.incrementAndGet()
          true
        }
      }
    if (!acquiredInFlight) return

    val inFlightReleased = AtomicBoolean(false)
    val mainUprightRefReleased = AtomicBoolean(false)
    fun releaseInFlightFrame() {
      if (!inFlightReleased.compareAndSet(false, true)) return
      val shouldDispose =
        synchronized(lifecycleLock) {
          inFlightFramesCount.decrementAndGet() == 0 && isClosed
        }
      if (shouldDispose) {
        disposeDetectorsIfClosed()
      }
    }

    var uprightBitmap: Bitmap? = null
    val uprightRefs = AtomicInteger(1)
    var frameToken = 0L
    var asyncPipelineArmed = false

    fun releaseUprightRef() {
      if (uprightRefs.decrementAndGet() == 0) {
        uprightExtractor.releaseUprightBitmap(uprightBitmap)
      }
    }

    fun releaseMainUprightRef() {
      if (mainUprightRefReleased.compareAndSet(false, true)) {
        releaseUprightRef()
      }
    }

    try {
      frameToken = frameSequence.incrementAndGet()
      if (processor.isUserSoftPaused || !mpLoaded) {
        if (!mpLoaded) {
          processor.clearMediaPipeMissTelemetry()
          if (wasMpLoaded) {
            wasMpLoaded = false
            mediaPipeEngine.resetTransientStates()
          }
        }
        processor.recordCommittedFrame(nowMs)
        if (!isClosed) {
          emitTelemetry(settings, nowMs)
        }
        return
      }
      wasMpLoaded = true

      if (isClosed || !activeFrameToken.compareAndSet(0L, frameToken)) {
        droppedFramesCount.incrementAndGet()
        return
      }
      activeFrameStartedAtMs = nowMs
      val frameLease =
        ActiveFrameLease(startedAtMs = nowMs) {
          releaseMainUprightRef()
          releaseInFlightFrame()
        }
      activeFrameLeases[frameToken] = frameLease

      val mirrorAtExtract = settings.mirrorHorizontal
      uprightBitmap =
        uprightExtractor.acquireUprightBitmap(
          imageProxy = imageProxy,
          rotationDegrees = rotation,
          mirrorHorizontal = mirrorAtExtract,
        )
      runCatching { imageProxy.close() }

      val localUpright = uprightBitmap
      if (localUpright == null || isClosed) {
        activeFrameLeases.remove(frameToken, frameLease)
        activeFrameToken.compareAndSet(frameToken, 0L)
        if (!isClosed) {
          emitTelemetry(settings, nowMs)
        }
        return
      }
      processor.updateFrameMetrics(localUpright.width, localUpright.height, egoSuppressed)

      fun finishStep() {
        try {
          activeFrameLeases.remove(frameToken, frameLease)
          val isOwnerFrame =
            !frameLease.invalidated.get() && activeFrameToken.compareAndSet(frameToken, 0L)
          if (isOwnerFrame && !isClosed) {
            emitTelemetryIfDue(settingsProvider(), SystemClock.elapsedRealtime())
          }
        } finally {
          activeFrameLeases.remove(frameToken, frameLease)
          activeFrameToken.compareAndSet(frameToken, 0L)
          releaseMainUprightRef()
          releaseInFlightFrame()
        }
      }

      asyncPipelineArmed = true
      uprightRefs.incrementAndGet()
      val mpImageRelease: () -> Unit = { releaseUprightRef() }

      val accepted =
        mediaPipeEngine.detectAsync(
          uprightBitmap = localUpright,
          nowMs = nowMs,
          enableBimanual = bimanualEnabled,
          mirrorHorizontal = mirrorAtExtract,
          contextForReinit = appContext,
          enableAirPush = actionForGestureProvider(GestureType.AIR_PUSH) != DeviceAction.NONE,
          onImageReleased = mpImageRelease,
        ) { mpOutput ->
          try {
            if (!isFrameCallbackValid(frameToken, frameLease)) {
              return@detectAsync
            }
            val curSettings = settingsProvider()
            val frameTsMs = nowMs
            if (mpOutput != null) {
              handleMediaPipeHandOutput(mpOutput, curSettings, frameTsMs)
            } else {
              synchronized(kalmanLock) {
                lastRoiMissed = true
                prevPalmMs = 0L
                lastFiniteDiffSpeed = 0f
                if (curSettings.enableKalmanRoi && kalmanTrackingActive) {
                  kalmanTracker.onHandMissed()
                } else {
                  kalmanTracker.reset()
                  kalmanTrackingActive = false
                }
              }
              processor.onMediaPipeTransientMiss()
              processor.resetHandTrackingOutputs(frameTsMs, curSettings.wandPointerMode)
            }
          } finally {
            finishStep()
          }
        }
      if (accepted) {
        processor.recordCommittedFrame(nowMs)
      } else {
        frameLease.invalidated.set(true)
        mpImageRelease()
        processor.resetHandTrackingOutputs(nowMs, settings.wandPointerMode)
        finishStep()
      }
    } finally {
      if (!asyncPipelineArmed) {
        if (frameToken != 0L) {
          activeFrameLeases.remove(frameToken)?.invalidated?.set(true)
          activeFrameToken.compareAndSet(frameToken, 0L)
        }
        if (uprightBitmap != null) {
          releaseMainUprightRef()
        }
        releaseInFlightFrame()
      }
    }
  }

  private fun isFrameCallbackValid(
    frameToken: Long,
    frameLease: ActiveFrameLease,
  ): Boolean =
    !isClosed &&
      !frameLease.invalidated.get() &&
      activeFrameToken.get() == frameToken &&
      activeFrameLeases[frameToken] === frameLease

  private fun reclaimExpiredLeases(nowMs: Long) {
    val leaseIter = activeFrameLeases.entries.iterator()
    while (leaseIter.hasNext()) {
      val entry = leaseIter.next()
      if (nowMs - entry.value.startedAtMs > HARD_PIPELINE_ABANDON_MS) {
        if (activeFrameLeases.remove(entry.key, entry.value)) {
          entry.value.invalidated.set(true)
          activeFrameToken.compareAndSet(entry.key, 0L)
          entry.value.abandonOnce()
        }
      }
    }
  }

  private fun forceAbandonAllLeasesOnTeardown() {
    val leaseIter = activeFrameLeases.entries.iterator()
    while (leaseIter.hasNext()) {
      val entry = leaseIter.next()
      if (activeFrameLeases.remove(entry.key, entry.value)) {
        entry.value.invalidated.set(true)
        activeFrameToken.compareAndSet(entry.key, 0L)
        entry.value.abandonOnce()
      }
    }
  }

  @VisibleForTesting
  internal fun handleMediaPipeOutputForTest(
    output: MediaPipeFrameOutput,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    processor.setMediaPipeActive(true)
    handleMediaPipeHandOutput(output, settings, nowMs)
  }

  private fun handleMediaPipeHandOutput(
    output: MediaPipeFrameOutput,
    settings: CalibrationSettings,
    nowMs: Long,
  ) {
    val analysis = output.analysis
    val smoothX = analysis.palmCenter.x
    val smoothY = analysis.palmCenter.y
    val speed: Float
    if (settings.enableKalmanRoi) {
      val (vx, vy, predictedBounds) =
        synchronized(kalmanLock) {
          lastRoiMissed = false
          kalmanTrackingActive = true
          kalmanTracker.observeHandBounds(analysis.bounds, nowMs, isHighConfidence = true)
          prevPalmX = smoothX
          prevPalmY = smoothY
          prevPalmMs = nowMs
          lastFiniteDiffSpeed = 0f
          val vel = kalmanTracker.currentVelocity()
          val predicted = kalmanTracker.predictNextRoi(nowMs) ?: analysis.bounds
          Triple(vel.first, vel.second, predicted)
        }
      processor.updatePredictedRoi(predictedBounds)
      speed = hypot(vx, vy)
    } else {
      speed =
        synchronized(kalmanLock) {
          if (kalmanTrackingActive) {
            kalmanTracker.reset()
            kalmanTrackingActive = false
          }
          lastRoiMissed = false
          val dtMs = if (prevPalmMs > 0L) nowMs - prevPalmMs else 0L
          val computedSpeed =
            if (dtMs > 0L) {
              val dtSec = (dtMs / 1000f).coerceAtLeast(0.012f)
              hypot(smoothX - prevPalmX, smoothY - prevPalmY) / dtSec
            } else {
              0f
            }
          prevPalmX = smoothX
          prevPalmY = smoothY
          prevPalmMs = nowMs
          lastFiniteDiffSpeed = computedSpeed
          computedSpeed
        }
      processor.updatePredictedRoi(null)
    }

    processor.updateMediaPipeTelemetry(
      points21 = analysis.points21,
      handSide = output.primaryHandSide,
      connections = MediaPipeHandEngine.HAND_CONNECTIONS,
      staticPoseLabel = analysis.staticPoseLabel,
      fingerCount = analysis.fingerCount,
      wristAngleDeg = analysis.wristAngleDeg,
      avgZ = analysis.avgZ,
      pinchRatio = analysis.pinchRatio,
      pinchDistanceCm = analysis.pinchDistanceCm,
      speed = speed,
      secondaryHandPoints = output.secondaryHandPoints,
      handsDetectedCount = output.handsDetectedCount,
    )

    val normalizedFrame =
      NormalizedHandFrame(
        source = DetectionSource.MEDIAPIPE_21,
        smoothX = smoothX,
        smoothY = smoothY,
        avgZ = analysis.avgZ,
        palmSpan = analysis.palmSpan,
        wristAngleDeg = analysis.wristAngleDeg,
        wristAngleRad = analysis.wristAngleRad,
        fingerCount = analysis.fingerCount,
        pinchRatio = analysis.pinchRatio,
        isPinched = analysis.isPinched || analysis.pinchRatio < 0.34f,
        isOpenPinch = !analysis.isPinched && analysis.pinchRatio > 0.46f,
        pinchDistanceCm = analysis.pinchDistanceCm,
        hasPinchDistance = true,
        enforcePalmHoldFingerGate = true,
        staticPose = analysis.staticPose,
        airPushDetected = output.airPushDetected,
        pinchConfidence = if (analysis.pinchDistanceCm != null) 0.96f else 0.94f,
        speed = speed,
        indexTipX = analysis.primaryIndexTip.x,
        indexTipY = analysis.primaryIndexTip.y,
        indexMcpX = analysis.indexMcp.x,
        indexMcpY = analysis.indexMcp.y,
        middleMcpX = analysis.middleMcp.x,
        middleMcpY = analysis.middleMcp.y,
        rawIndexTipX = analysis.rawIndexTip.x,
        rawIndexTipY = analysis.rawIndexTip.y,
        rawIndexMcpX = analysis.rawIndexMcp.x,
        rawIndexMcpY = analysis.rawIndexMcp.y,
        rawMiddleMcpX = analysis.rawMiddleMcp.x,
        rawMiddleMcpY = analysis.rawMiddleMcp.y,
        indexStraightnessCos = analysis.indexStraightnessCos,
        indexReachRatio = analysis.indexReachRatio,
        isOnlyIndexExtended = analysis.isOnlyIndexExtended,
        isThumbExtended = analysis.isThumbExtended,
        isTwoFingerWand = analysis.isTwoFingerWand,
        isTwoFingerSympathetic = analysis.isTwoFingerSympathetic,
        twoFingerSpreadCos = analysis.twoFingerSpreadCos,
        twoFingerSpreadRatio = analysis.twoFingerSpreadRatio,
        isTwoFingersTogether = analysis.isTwoFingersTogether,
        twoFingerCenterX = analysis.twoFingerCenter.x,
        twoFingerCenterY = analysis.twoFingerCenter.y,
        isFourFingersNoThumb = analysis.isFourFingersNoThumb,
        fourFingerCenterX = analysis.fourFingerCenter.x,
        fourFingerCenterY = analysis.fourFingerCenter.y,
        inferenceAgeMs = output.inferenceAgeMs,
        isOpenPalmNeutral = analysis.isOpenPalmNeutral,
      )
    processor.processHandFrame(normalizedFrame, settings, nowMs)
    if (isBimanualActive(settings) && output.bimanualGesture != null) {
      processor.processBimanualGesture(output.bimanualGesture, settings, nowMs)
    }
  }

  private fun syncPipelineDiagnostics(nowMs: Long = SystemClock.elapsedRealtime()) {
    val completedSeq = mediaPipeEngine.completedInferenceCount()
    val prevSeq = lastRecordedInferenceSeq.get()
    val shouldRecordSample =
      completedSeq > prevSeq && lastRecordedInferenceSeq.compareAndSet(prevSeq, completedSeq)
    processor.updatePipelineDiagnostics(
      inferenceLatencyMs = mediaPipeEngine.lastInferenceLatencyMs(),
      activeDelegate = mediaPipeEngine.activeDelegateName(),
      droppedFramesCount = droppedFramesCount.get(),
      recordLatencySample = shouldRecordSample,
      nowMs = nowMs,
    )
  }

  private fun emitTelemetryIfDue(
    @Suppress("UNUSED_PARAMETER") settings: CalibrationSettings,
    nowMs: Long,
  ) {
    syncPipelineDiagnostics(nowMs)
    val snapshot =
      processor.buildTelemetrySnapshot(
        exposureEv = lowLightController.currentEvIndex,
        isLowLightBoostActive = lowLightController.isLowLightBoostActive,
        thermalThrottled = sensorFusion.isThermalThrottled,
      )
    val shouldEmit =
      synchronized(telemetryLock) {
        val prev = lastEmittedTelemetry
        val discreteChanged =
          prev == null ||
            prev.isWandActive != snapshot.isWandActive ||
            prev.isWandClickLocked != snapshot.isWandClickLocked ||
            prev.isPointerDragging != snapshot.isPointerDragging ||
            prev.isUserSoftPaused != snapshot.isUserSoftPaused ||
            prev.lastWandClickTimestamp != snapshot.lastWandClickTimestamp ||
            prev.lastDetectionTimestamp != snapshot.lastDetectionTimestamp ||
            prev.handsDetectedCount != snapshot.handsDetectedCount ||
            prev.activeStaticHandPose != snapshot.activeStaticHandPose ||
            prev.pipelineStage != snapshot.pipelineStage ||
            prev.frameWidth != snapshot.frameWidth ||
            prev.frameHeight != snapshot.frameHeight ||
            prev.isMediaPipeActive != snapshot.isMediaPipeActive ||
            prev.activeDelegate != snapshot.activeDelegate ||
            prev.wandMode != snapshot.wandMode
        val minUiInterval = if (snapshot.isWandActive) 140L else 0L
        if (discreteChanged || nowMs - lastTelemetryEmitMs >= minUiInterval) {
          lastTelemetryEmitMs = nowMs
          lastEmittedTelemetry = snapshot
          true
        } else {
          false
        }
      }
    if (shouldEmit) {
      onTelemetry(snapshot)
    }
  }

  private fun emitTelemetry(
    @Suppress("UNUSED_PARAMETER") settings: CalibrationSettings,
    nowMs: Long,
  ) {
    syncPipelineDiagnostics(nowMs)
    val snapshot =
      processor.buildTelemetrySnapshot(
        exposureEv = lowLightController.currentEvIndex,
        isLowLightBoostActive = lowLightController.isLowLightBoostActive,
        thermalThrottled = sensorFusion.isThermalThrottled,
      )
    synchronized(telemetryLock) {
      lastTelemetryEmitMs = nowMs
      lastEmittedTelemetry = snapshot
    }
    onTelemetry(snapshot)
  }

  private fun disposeMediaPipeIfClosed() {
    if (isClosed && mediaPipeDisposed.compareAndSet(false, true)) {
      teardownExecutor.execute { runCatching { mediaPipeEngine.close() } }
    }
  }

  private fun closeExtractorIfIdle(force: Boolean = false) {
    if (
      detectorsDisposed.get() &&
        (force || inFlightFramesCount.get() == 0) &&
        detectorsClosed.compareAndSet(false, true)
    ) {
      teardownExecutor.execute { runCatching { uprightExtractor.recycle() } }
    }
  }

  private fun disposeDetectorsIfClosed(force: Boolean = false) {
    disposeMediaPipeIfClosed()
    if (isClosed) {
      detectorsDisposed.compareAndSet(false, true)
      closeExtractorIfIdle(force = force)
    }
  }

  fun close() {
    val shouldDisposeNow =
      synchronized(lifecycleLock) {
        isClosed = true
        mediaPipeEngine.beginClose()
        inFlightFramesCount.get() == 0
      }
    disposeMediaPipeIfClosed()
    if (shouldDisposeNow || inFlightFramesCount.get() == 0) {
      disposeDetectorsIfClosed()
    } else {
      teardownExecutor.schedule(
        {
          if (isClosed && !detectorsClosed.get()) {
            reclaimExpiredLeases(SystemClock.elapsedRealtime())
            forceAbandonAllLeasesOnTeardown()
            disposeDetectorsIfClosed(force = true)
          }
        },
        HARD_PIPELINE_ABANDON_MS + 150L,
        TimeUnit.MILLISECONDS,
      )
    }
  }

  @VisibleForTesting
  internal fun injectStalledInFlightFrameForTest(startedAtMs: Long): Long {
    val token = frameSequence.incrementAndGet()
    inFlightFramesCount.incrementAndGet()
    val released = AtomicBoolean(false)
    val lease =
      ActiveFrameLease(startedAtMs) {
        if (released.compareAndSet(false, true)) {
          inFlightFramesCount.decrementAndGet()
        }
      }
    activeFrameStartedAtMs = startedAtMs
    activeFrameToken.set(token)
    activeFrameLeases[token] = lease
    return token
  }

  @VisibleForTesting
  internal fun isFrameCallbackValidForTest(token: Long): Boolean {
    val lease = activeFrameLeases[token] ?: return false
    return isFrameCallbackValid(token, lease)
  }

  @VisibleForTesting
  internal fun simulateStallTimeoutCheckForTest(nowMs: Long) {
    reclaimExpiredLeases(nowMs)
    val existingToken = activeFrameToken.get()
    if (existingToken != 0L && nowMs - activeFrameStartedAtMs > PIPELINE_STALL_TIMEOUT_MS) {
      activeFrameLeases[existingToken]?.invalidated?.set(true)
      activeFrameToken.compareAndSet(existingToken, 0L)
    }
  }

  @VisibleForTesting
  internal fun inFlightFrameCountForTest(): Int = inFlightFramesCount.get()

  @VisibleForTesting
  internal fun isDetectorsDisposedForTest(): Boolean = detectorsDisposed.get()

  @VisibleForTesting
  internal fun isDetectorsClosedForTest(): Boolean = detectorsClosed.get()

  @VisibleForTesting
  internal fun handleMediaPipeMissForTest(
    nowMs: Long,
    wandMode: WandPointerMode = WandPointerMode.AUTO_WAND,
  ) {
    processor.onMediaPipeTransientMiss()
    processor.resetHandTrackingOutputs(nowMs, wandMode)
  }

  @VisibleForTesting
  internal fun latestPredictedRoiForTest(): NormalizedRect? = processor.latestPredictedRoi

  @VisibleForTesting
  internal fun isKalmanTrackingActiveForTest(): Boolean = synchronized(kalmanLock) { kalmanTrackingActive }

  @VisibleForTesting
  internal fun telemetrySnapshotForTest(): DetectorTelemetry =
    processor.buildTelemetrySnapshot(
      exposureEv = lowLightController.currentEvIndex,
      isLowLightBoostActive = lowLightController.isLowLightBoostActive,
      thermalThrottled = sensorFusion.isThermalThrottled,
    )
}
