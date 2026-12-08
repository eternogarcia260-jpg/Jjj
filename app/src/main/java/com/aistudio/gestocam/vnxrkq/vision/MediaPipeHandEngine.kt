package com.aistudio.gestocam.vnxrkq.vision

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.util.ArrayDeque
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.hypot

/**
 * MediaPipe HandLandmarker powered by async RunningMode.LIVE_STREAM + full-frame temporal tracking +
 * metric 3D worldLandmarks + Left/Right handedness + handedness-aware 21-joint One-Euro smoothing.
 */
class MediaPipeHandEngine {
  private data class PendingAsyncRequest(
    val timestampMs: Long,
    val nowMs: Long,
    val submittedNanoTime: Long,
    val enableBimanual: Boolean,
    val enableAirPush: Boolean,
    val mirrorHorizontal: Boolean,
    val onComplete: (MediaPipeFrameOutput?) -> Unit,
    val onImageReleased: () -> Unit,
    val callbackInvoked: AtomicBoolean = AtomicBoolean(false),
    val imageReleased: AtomicBoolean = AtomicBoolean(false),
  ) {
    fun notifyCompleteOnce(output: MediaPipeFrameOutput?) {
      if (callbackInvoked.compareAndSet(false, true)) {
        onComplete(output)
      }
    }

    fun notifyImageReleasedOnce() {
      if (imageReleased.compareAndSet(false, true)) {
        onImageReleased()
      }
    }
  }

  private val detectorLock = Any()
  private val requestsLock = Any()
  @Volatile private var handLandmarker: HandLandmarker? = null
  @Volatile private var loadedGeneration = -1
  @Volatile private var missingModelGeneration = -1
  @Volatile private var failedInit = false
  @Volatile private var lastFailedInitMs = 0L
  @Volatile private var forceCpuDelegate = false
  @Volatile private var activeDelegate = Delegate.CPU
  @Volatile private var runtimeGpuFailurePending = false
  @Volatile private var runtimeCpuRecoveryPending = false
  @Volatile private var cpuRecoveryAttempts = 0
  @Volatile private var consecutiveCpuRuntimeErrors = 0
  @Volatile private var consecutiveSlowGpuFrames = 0
  @Volatile private var lastInferenceLatencyMs = 0f
  @Volatile private var ewmaInferenceMs = 0f
  @Volatile private var framesSinceInit = 0
  private val completedInferenceSeq = AtomicLong(0L)
  @Volatile private var loadedNumHands = 1
  @Volatile private var targetNumHands = 1
  @Volatile private var closed = false
  private val closing = AtomicBoolean(false)
  private var lastVideoTimestampMs = 0L
  private var lastInputW = 0
  private var lastInputH = 0

  private val inFlightRequests = LinkedHashMap<Long, PendingAsyncRequest>()
  private val pendingNativeReleaseRequests = mutableListOf<PendingAsyncRequest>()
  private var latestSubmittedTimestampMs = 0L
  private val pendingStateReset = AtomicBoolean(false)
  private val leftHandSmoother = HandSkeletonSmoother()
  private val rightHandSmoother = HandSkeletonSmoother()
  private val primaryFallbackSmoother = HandSkeletonSmoother()
  private val secondaryFallbackSmoother = HandSkeletonSmoother()
  private var secondHandMissingSinceMs = 0L
  private var mpMissSinceMs = 0L
  private var lastProcessedResultNowMs = Long.MIN_VALUE

  // Sliding history for Z-axis air push detection (includes centroid bounds against sideways swipes)
  private data class DepthSample(
    val timeMs: Long,
    val palmSpan: Float,
    val avgZ: Float,
    val cx: Float,
    val cy: Float,
  )
  private val depthHistory = ArrayDeque<DepthSample>()
  private var lastAirPushMs = Long.MIN_VALUE / 4

  // Sliding history for bimanual 2-hand spread/pinch distance
  private data class BimanualSample(val timeMs: Long, val centerDist: Float)
  private val bimanualHistory = ArrayDeque<BimanualSample>()
  private var lastBimanualMs = Long.MIN_VALUE / 4

  private val preloadInFlight = AtomicBoolean(false)

  fun isReady(): Boolean =
    !closed && !closing.get() && handLandmarker != null && loadedGeneration == HandModelManager.modelGeneration

  fun activeDelegateName(): String? =
    if (handLandmarker != null) {
      if (activeDelegate == Delegate.GPU) "GPU" else "CPU"
    } else {
      null
    }

  fun lastInferenceLatencyMs(): Float = lastInferenceLatencyMs

  fun completedInferenceCount(): Long = completedInferenceSeq.get()

  @VisibleForTesting
  internal fun effectiveSoftTimeoutMs(
    framesCount: Int = framesSinceInit,
    delegate: Delegate = activeDelegate,
    ewmaMs: Float = ewmaInferenceMs,
  ): Long {
    val floor = if (delegate == Delegate.CPU) 3000L else SOFT_CALLBACK_TIMEOUT_MS
    val warmupBonus = if (framesCount < 3) 1400L else 0L
    val headroom =
      if (ewmaMs > 0f && ewmaMs.isFinite()) (ewmaMs * 4f + 1200f).toLong() else floor
    return (maxOf(floor, headroom) + warmupBonus).coerceIn(floor, 5500L)
  }

  @VisibleForTesting
  internal fun effectiveHardStallMs(
    framesCount: Int = framesSinceInit,
    delegate: Delegate = activeDelegate,
    ewmaMs: Float = ewmaInferenceMs,
  ): Long {
    val floor = if (delegate == Delegate.CPU) 6500L else HARD_NATIVE_STALL_MS
    val warmupBonus = if (framesCount < 3) 2000L else 0L
    val headroom =
      if (ewmaMs > 0f && ewmaMs.isFinite()) (ewmaMs * 6f + 2800f).toLong() else floor
    return (maxOf(floor, headroom) + warmupBonus).coerceIn(floor, 9000L)
  }

  /** Signals immediate teardown without waiting on [detectorLock] so ongoing inits abort fast. */
  fun beginClose() {
    closing.set(true)
  }

  fun triggerAsyncPreload(
    context: Context,
    desiredNumHands: Int = targetNumHands,
  ) {
    val clampedHands = desiredNumHands.coerceIn(1, 2)
    targetNumHands = clampedHands
    if (closed || closing.get() || (isReady() && loadedNumHands == clampedHands)) return
    val gen = HandModelManager.modelGeneration
    if (handLandmarker == null && missingModelGeneration == gen) return
    val nowMs = SystemClock.elapsedRealtime()
    if (failedInit && loadedGeneration == gen && nowMs - lastFailedInitMs < FAILED_INIT_RETRY_MS) {
      return
    }
    if (!preloadInFlight.compareAndSet(false, true)) return
    val appCtx = context.applicationContext
    preloadExecutor.execute {
      try {
        ensureLoaded(appCtx, targetNumHands)
      } finally {
        preloadInFlight.set(false)
      }
    }
  }

  fun ensureLoaded(
    context: Context,
    numHands: Int = targetNumHands,
  ): Boolean {
    if (closed || closing.get()) return false
    val clampedHands = numHands.coerceIn(1, 2)
    targetNumHands = clampedHands
    val drained = mutableListOf<PendingAsyncRequest>()
    var toCloseBeforeCreate: HandLandmarker? = null
    val ready =
      synchronized(detectorLock) {
        if (closed || closing.get()) return@synchronized false
        val requestedHands = clampedHands.coerceIn(1, 2)
        val gen = HandModelManager.modelGeneration
        if (handLandmarker != null && loadedGeneration == gen && loadedNumHands == requestedHands) {
          return@synchronized true
        }
        toCloseBeforeCreate = closeDetectorOnlyLocked(drained)
        ensureLoadedAfterDetachLocked(context, requestedHands, gen, toCloseBeforeCreate, drained)
      }
    drained.forEach { req ->
      req.notifyImageReleasedOnce()
      req.notifyCompleteOnce(null)
    }
    if (toCloseBeforeCreate != null) {
      drainAndReleasePendingNativeRequests()
    }
    return ready
  }

  private fun closePreviousNativeSafely(
    previousToClose: HandLandmarker?,
    drained: List<PendingAsyncRequest>,
  ) {
    if (previousToClose != null) {
      synchronized(gpuLifecycleLock) { runCatching { previousToClose.close() } }
    }
    drained.forEach { it.notifyImageReleasedOnce() }
    drainAndReleasePendingNativeRequests()
  }

  private fun ensureLoadedAfterDetachLocked(
    context: Context,
    requestedHands: Int,
    gen: Int,
    previousToClose: HandLandmarker?,
    drained: List<PendingAsyncRequest>,
  ): Boolean {
    if (closed || closing.get()) {
      closePreviousNativeSafely(previousToClose, drained)
      return false
    }
    if (handLandmarker == null && missingModelGeneration == gen) {
      closePreviousNativeSafely(previousToClose, drained)
      return false
    }
    val nowMs = SystemClock.elapsedRealtime()
    if (failedInit && loadedGeneration == gen && nowMs - lastFailedInitMs < FAILED_INIT_RETRY_MS) {
      closePreviousNativeSafely(previousToClose, drained)
      return false
    }

    val buffer = HandModelManager.loadModelBuffer(context)
    if (buffer == null) {
      closePreviousNativeSafely(previousToClose, drained)
      loadedGeneration = gen
      missingModelGeneration = gen
      failedInit = false
      lastVideoTimestampMs = 0L
      return false
    }
    missingModelGeneration = -1
    if (closed || closing.get()) {
      closePreviousNativeSafely(previousToClose, drained)
      return false
    }
    loadedGeneration = gen
    lastVideoTimestampMs = 0L

    val (created, chosenDelegate) =
      synchronized(gpuLifecycleLock) {
        if (previousToClose != null) {
          runCatching { previousToClose.close() }
        }
        drained.forEach { it.notifyImageReleasedOnce() }
        drainAndReleasePendingNativeRequests()
        if (closed || closing.get()) {
          null to Delegate.CPU
        } else {
          val gpuInstance =
            if (!forceCpuDelegate) {
              runCatching { buildLandmarker(context, buffer, Delegate.GPU, requestedHands) }.getOrNull()
            } else {
              null
            }
          val instance: HandLandmarker?
          val delegateUsed: Delegate
          if (gpuInstance != null) {
            instance = gpuInstance
            delegateUsed = Delegate.GPU
          } else {
            delegateUsed = Delegate.CPU
            instance =
              runCatching {
                  buffer.rewind()
                  buildLandmarker(context, buffer, Delegate.CPU, requestedHands)
                }
                .getOrNull()
          }
          if (instance != null && (closed || closing.get())) {
            runCatching { instance.close() }
            null to delegateUsed
          } else {
            instance to delegateUsed
          }
        }
      }

    return if (created != null) {
      activeDelegate = chosenDelegate
      runtimeGpuFailurePending = false
      runtimeCpuRecoveryPending = false
      consecutiveCpuRuntimeErrors = 0
      consecutiveSlowGpuFrames = 0
      framesSinceInit = 0
      ewmaInferenceMs = 0f
      loadedNumHands = requestedHands
      handLandmarker = created
      failedInit = false
      true
    } else {
      if (!closed && !closing.get()) {
        failedInit = true
        lastFailedInitMs = nowMs
      }
      false
    }
  }

  private fun buildLandmarker(
    context: Context,
    modelBuffer: java.nio.ByteBuffer,
    delegate: Delegate,
    numHands: Int = targetNumHands,
  ): HandLandmarker {
    val baseOptions =
      BaseOptions.builder()
        .setModelAssetBuffer(modelBuffer)
        .setDelegate(delegate)
        .build()

    val options =
      HandLandmarker.HandLandmarkerOptions.builder()
        .setBaseOptions(baseOptions)
        .setRunningMode(RunningMode.LIVE_STREAM)
        .setNumHands(numHands.coerceIn(1, 2))
        .setMinHandDetectionConfidence(0.42f)
        .setMinHandPresenceConfidence(0.40f)
        .setMinTrackingConfidence(0.30f)
        .setResultListener { result, inputImage ->
          onLiveStreamResult(result, inputImage)
        }
        .setErrorListener { error ->
          handleLiveStreamError(error)
        }
        .build()

    return HandLandmarker.createFromOptions(context, options)
  }

  private fun drainAndReleasePendingNativeRequests() {
    val toRelease =
      synchronized(requestsLock) {
        if (pendingNativeReleaseRequests.isEmpty()) {
          emptyList()
        } else {
          pendingNativeReleaseRequests.toList().also { pendingNativeReleaseRequests.clear() }
        }
      }
    toRelease.forEach { it.notifyImageReleasedOnce() }
  }

  private fun handleLiveStreamError(error: RuntimeException?) {
    Log.w(TAG, "MediaPipe LIVE_STREAM runtime error (delegate=$activeDelegate)", error)
    if (!closed && !closing.get()) {
      if (activeDelegate == Delegate.GPU) {
        forceCpuDelegate = true
        runtimeGpuFailurePending = true
      } else {
        consecutiveCpuRuntimeErrors += 1
        if (
          consecutiveCpuRuntimeErrors >= CPU_RUNTIME_ERROR_THRESHOLD &&
            cpuRecoveryAttempts < MAX_CPU_RECOVERY_ATTEMPTS
        ) {
          runtimeCpuRecoveryPending = true
          cpuRecoveryAttempts += 1
        }
      }
    }
    var target: PendingAsyncRequest? = null
    var releaseImageImmediately = false
    synchronized(requestsLock) {
      // Prefer oldest live un-invoked un-released frame before falling back to any un-released frame.
      val entry =
        inFlightRequests.entries.firstOrNull {
          !it.value.imageReleased.get() && !it.value.callbackInvoked.get()
        }
          ?: inFlightRequests.entries.firstOrNull { !it.value.imageReleased.get() }
          ?: inFlightRequests.entries.firstOrNull()
      target = entry?.also { inFlightRequests.remove(it.key) }?.value
      if (target != null) {
        if (runtimeGpuFailurePending || runtimeCpuRecoveryPending || inFlightRequests.isNotEmpty()) {
          // Retain the Bitmap/MPImage lease until remaining frames drain or native detector closes.
          pendingNativeReleaseRequests.add(target!!)
        } else {
          releaseImageImmediately = true
        }
      }
    }
    target?.notifyCompleteOnce(null)
    if (releaseImageImmediately) {
      target?.notifyImageReleasedOnce()
    }
  }

  /**
   * Submits an upright frame asynchronously to MediaPipe LIVE_STREAM.
   * Returns true if submitted (callback [onComplete] and lease release [onImageReleased] are
   * guaranteed to fire once); returns false immediately without invoking [onComplete] or
   * [onImageReleased] if the engine is not loaded or already closed.
   */
  fun detectAsync(
    uprightBitmap: Bitmap,
    nowMs: Long,
    enableBimanual: Boolean,
    mirrorHorizontal: Boolean,
    contextForReinit: Context? = null,
    enableAirPush: Boolean = false,
    onImageReleased: () -> Unit = {},
    onComplete: (MediaPipeFrameOutput?) -> Unit,
  ): Boolean {
    if (closed || closing.get()) return false
    val drainedOnReinit = mutableListOf<PendingAsyncRequest>()
    val superseded = mutableListOf<PendingAsyncRequest>()
    val timedOut = mutableListOf<PendingAsyncRequest>()
    var detachedForReinit: HandLandmarker? = null
    var reinitCtx: Context? = null
    var reinitHands = 1
    var failedReq: PendingAsyncRequest? = null
    var submitted = false

    synchronized(detectorLock) {
      if (!closed && !closing.get() && !uprightBitmap.isRecycled) {
        val desiredNumHands = if (enableBimanual) 2 else 1
        targetNumHands = desiredNumHands
        val numHandsMismatch = handLandmarker != null && loadedNumHands != desiredNumHands
        val hardStallMs = effectiveHardStallMs()
        val hasHardNativeStall =
          synchronized(requestsLock) {
            inFlightRequests.values.any { nowMs - it.nowMs > hardStallMs }
          }
        if (
          contextForReinit != null &&
            handLandmarker != null &&
            (hasHardNativeStall ||
              runtimeGpuFailurePending ||
              runtimeCpuRecoveryPending ||
              numHandsMismatch)
        ) {
          runtimeGpuFailurePending = false
          runtimeCpuRecoveryPending = false
          consecutiveCpuRuntimeErrors = 0
          detachedForReinit = closeDetectorOnlyLocked(drainedOnReinit)
          reinitCtx = contextForReinit.applicationContext
          reinitHands = desiredNumHands
        }

        val detector = handLandmarker
        if (detector != null && !closed && !closing.get()) {
          if (
            lastInputW != 0 &&
              (lastInputW != uprightBitmap.width || lastInputH != uprightBitmap.height)
          ) {
            pendingStateReset.set(true)
          }
          lastInputW = uprightBitmap.width
          lastInputH = uprightBitmap.height

          val monotonicTs =
            if (nowMs <= lastVideoTimestampMs) lastVideoTimestampMs + 1L else nowMs
          lastVideoTimestampMs = monotonicTs

          val req =
            PendingAsyncRequest(
              timestampMs = monotonicTs,
              nowMs = nowMs,
              submittedNanoTime = System.nanoTime(),
              enableBimanual = enableBimanual,
              enableAirPush = enableAirPush,
              mirrorHorizontal = mirrorHorizontal,
              onComplete = onComplete,
              onImageReleased = onImageReleased,
            )

          val softTimeoutMs = effectiveSoftTimeoutMs()
          synchronized(requestsLock) {
            for ((_, existing) in inFlightRequests) {
              if (!existing.callbackInvoked.get()) {
                if (nowMs - existing.nowMs > softTimeoutMs) {
                  timedOut.add(existing)
                } else {
                  superseded.add(existing)
                }
              }
            }
            // Keep timed-out entries in [inFlightRequests] until MediaPipe's native callback,
            // error listener, or [closeDetectorOnlyLocked] releases the underlying MPImage/Bitmap.
            // This preserves strict FIFO alignment for ErrorListener and avoids Bitmap corruption.
            latestSubmittedTimestampMs = monotonicTs
            inFlightRequests[monotonicTs] = req
          }

          var mpImage: MPImage? = null
          try {
            mpImage = BitmapImageBuilder(uprightBitmap).build()
            detector.detectAsync(mpImage, monotonicTs)
            submitted = true
          } catch (_: Throwable) {
            runCatching { mpImage?.close() }
            synchronized(requestsLock) {
              inFlightRequests.remove(monotonicTs)
            }
            failedReq = req
            submitted = true
          }
        }
      }
    }

    if (detachedForReinit != null || reinitCtx != null) {
      val toCloseAsync = detachedForReinit
      val drainedForNativeRelease = drainedOnReinit.toList()
      val targetCtx = reinitCtx
      preloadExecutor.execute {
        if (toCloseAsync != null) {
          synchronized(gpuLifecycleLock) { runCatching { toCloseAsync.close() } }
        }
        drainedForNativeRelease.forEach { it.notifyImageReleasedOnce() }
        drainAndReleasePendingNativeRequests()
        if (targetCtx != null && !closed && !closing.get()) {
          ensureLoaded(targetCtx, reinitHands)
        }
      }
    } else if (drainedOnReinit.isNotEmpty()) {
      drainedOnReinit.forEach { it.notifyImageReleasedOnce() }
      drainAndReleasePendingNativeRequests()
    }

    drainedOnReinit.forEach { it.notifyCompleteOnce(null) }
    superseded.forEach { it.notifyCompleteOnce(null) }
    timedOut.forEach { it.notifyCompleteOnce(null) }
    failedReq?.let {
      it.notifyImageReleasedOnce()
      it.notifyCompleteOnce(null)
    }
    return submitted
  }

  private fun onLiveStreamResult(result: HandLandmarkerResult, inputImage: MPImage) {
    runCatching { inputImage.close() }
    val resultTs = result.timestampMs()
    var req: PendingAsyncRequest? = null
    var isSuperseded = false
    var pendingToFlush: List<PendingAsyncRequest> = emptyList()
    synchronized(requestsLock) {
      req = inFlightRequests.remove(resultTs)
      val matched = req
      isSuperseded =
        matched == null ||
          matched.timestampMs != latestSubmittedTimestampMs ||
          matched.callbackInvoked.get()
      if (
        inFlightRequests.isEmpty() &&
          !runtimeGpuFailurePending &&
          !runtimeCpuRecoveryPending &&
          pendingNativeReleaseRequests.isNotEmpty()
      ) {
        pendingToFlush = pendingNativeReleaseRequests.toList()
        pendingNativeReleaseRequests.clear()
      }
    }
    val matchedReq = req
    if (matchedReq != null) {
      val latencyMs = ((System.nanoTime() - matchedReq.submittedNanoTime) / 1_000_000f).coerceAtLeast(0f)
      lastInferenceLatencyMs = latencyMs
      ewmaInferenceMs = if (ewmaInferenceMs <= 0f) latencyMs else ewmaInferenceMs * 0.8f + latencyMs * 0.2f
      framesSinceInit++
      completedInferenceSeq.incrementAndGet()
      consecutiveCpuRuntimeErrors = 0
      cpuRecoveryAttempts = 0
      if (activeDelegate == Delegate.GPU && !forceCpuDelegate && !closed && !closing.get()) {
        if (latencyMs > SLOW_GPU_THRESHOLD_MS) {
          val slowCount = consecutiveSlowGpuFrames + 1
          consecutiveSlowGpuFrames = slowCount
          if (slowCount >= SLOW_GPU_CONSECUTIVE_LIMIT) {
            Log.w(
              TAG,
              "Sustained slow GPU inference ($slowCount frames > ${SLOW_GPU_THRESHOLD_MS}ms); falling back to CPU delegate",
            )
            forceCpuDelegate = true
            runtimeGpuFailurePending = true
            consecutiveSlowGpuFrames = 0
          }
        } else {
          consecutiveSlowGpuFrames = 0
        }
      } else {
        consecutiveSlowGpuFrames = 0
      }
      matchedReq.notifyImageReleasedOnce()
      pendingToFlush.forEach { it.notifyImageReleasedOnce() }
    } else {
      pendingToFlush.forEach { it.notifyImageReleasedOnce() }
      return
    }
    if (isSuperseded) {
      matchedReq.notifyCompleteOnce(null)
      return
    }
    val inferenceAgeMs = (SystemClock.elapsedRealtime() - matchedReq.nowMs).coerceAtLeast(0L)
    val output =
      runCatching {
          processLandmarkerResult(
            result = result,
            nowMs = matchedReq.nowMs,
            enableBimanual = matchedReq.enableBimanual,
            enableAirPush = matchedReq.enableAirPush,
            mirrorHorizontal = matchedReq.mirrorHorizontal,
            inferenceAgeMs = inferenceAgeMs,
          )
        }
        .getOrNull()
    matchedReq.notifyCompleteOnce(output)
  }

  private fun smootherForHandSide(side: String?, isPrimary: Boolean): HandSkeletonSmoother =
    when (side) {
      "Izq." -> leftHandSmoother
      "Der." -> rightHandSmoother
      else -> if (isPrimary) primaryFallbackSmoother else secondaryFallbackSmoother
    }

  @Synchronized
  private fun processLandmarkerResult(
    result: HandLandmarkerResult,
    nowMs: Long,
    enableBimanual: Boolean,
    enableAirPush: Boolean,
    mirrorHorizontal: Boolean,
    inferenceAgeMs: Long = 0L,
  ): MediaPipeFrameOutput? {
    if (pendingStateReset.compareAndSet(true, false)) {
      resetTransientStates()
    }
    if (lastProcessedResultNowMs > Long.MIN_VALUE && nowMs < lastProcessedResultNowMs - 50L) {
      return null
    }
    lastProcessedResultNowMs =
      if (lastProcessedResultNowMs > Long.MIN_VALUE) maxOf(lastProcessedResultNowMs, nowMs) else nowMs
    val allHands = result.landmarks()
    val firstHand = allHands.firstOrNull()
    if (firstHand == null || firstHand.size < 21) {
      if (mpMissSinceMs == 0L) {
        mpMissSinceMs = nowMs
      }
      if (nowMs - mpMissSinceMs >= MP_MISS_GRACE_MS) {
        resetTransientStates()
      }
      return null
    }
    mpMissSinceMs = 0L

    val rawHandedness =
      result.handedness().firstOrNull()?.firstOrNull()?.categoryName()
    val resolvedHandSide = mapHandednessLabel(rawHandedness, mirrorHorizontal)

    // Always analyze full upright frames so MediaPipe LIVE_STREAM keeps its internal temporal tracker.
    fun mapX(x: Float): Float = x.coerceIn(0f, 1f)
    fun mapY(y: Float): Float = y.coerceIn(0f, 1f)

    val mapped3d =
      firstHand.map { lm ->
        Landmark3D(
          x = mapX(lm.x()),
          y = mapY(lm.y()),
          z = lm.z(),
        )
      }

    val worldFirst =
      result.worldLandmarks().firstOrNull()?.takeIf { it.size >= 21 }?.map { lm ->
        Landmark3D(lm.x(), lm.y(), lm.z())
      }

    val rawAnalysis =
      classify21Landmarks(
        landmarks3d = mapped3d,
        worldLandmarks3d = worldFirst,
        primaryHandSide = resolvedHandSide,
      )
    val primarySmoother = smootherForHandSide(resolvedHandSide, isPrimary = true)
    val smoothedPts = primarySmoother.smooth(rawAnalysis.points21, nowMs)
    val smoothedWrist = smoothedPts.getOrElse(0) { rawAnalysis.palmCenter }
    val smoothedIndexMcp = smoothedPts.getOrElse(5) { rawAnalysis.indexMcp }
    val smoothedIndexTip = smoothedPts.getOrElse(8) { rawAnalysis.primaryIndexTip }
    val smoothedMiddleMcp = smoothedPts.getOrElse(9) { rawAnalysis.palmCenter }
    val smoothedMiddleTip = smoothedPts.getOrElse(12) { rawAnalysis.twoFingerCenter }
    val smoothedPalmCenter =
      NormalizedPoint(
        x = (smoothedWrist.x + smoothedMiddleMcp.x) * 0.5f,
        y = (smoothedWrist.y + smoothedMiddleMcp.y) * 0.5f,
      )
    val smoothedTwoFingerCenter =
      NormalizedPoint(
        x = ((((smoothedIndexTip.x + smoothedMiddleTip.x) * 0.5f) * 0.75f) + (((smoothedIndexMcp.x + smoothedMiddleMcp.x) * 0.5f) * 0.25f)).coerceIn(0f, 1f),
        y = ((((smoothedIndexTip.y + smoothedMiddleTip.y) * 0.5f) * 0.75f) + (((smoothedIndexMcp.y + smoothedMiddleMcp.y) * 0.5f) * 0.25f)).coerceIn(0f, 1f),
      )
    val smoothedIndexPip = smoothedPts.getOrElse(6) { rawAnalysis.fourFingerCenter }
    val smoothedMiddlePip = smoothedPts.getOrElse(10) { rawAnalysis.fourFingerCenter }
    val smoothedRingPip = smoothedPts.getOrElse(14) { rawAnalysis.fourFingerCenter }
    val smoothedRingMcp = smoothedPts.getOrElse(13) { rawAnalysis.fourFingerCenter }
    val smoothedPinkyPip = smoothedPts.getOrElse(18) { rawAnalysis.fourFingerCenter }
    val smoothedPinkyMcp = smoothedPts.getOrElse(17) { rawAnalysis.fourFingerCenter }
    val smoothedFourFingerCenter =
      NormalizedPoint(
        x =
          (
            ((smoothedIndexPip.x + smoothedMiddlePip.x + smoothedRingPip.x + smoothedPinkyPip.x) * 0.25f) * 0.60f +
              ((smoothedIndexMcp.x + smoothedMiddleMcp.x + smoothedRingMcp.x + smoothedPinkyMcp.x) * 0.25f) * 0.40f
            ).coerceIn(0f, 1f),
        y =
          (
            ((smoothedIndexPip.y + smoothedMiddlePip.y + smoothedRingPip.y + smoothedPinkyPip.y) * 0.25f) * 0.60f +
              ((smoothedIndexMcp.y + smoothedMiddleMcp.y + smoothedRingMcp.y + smoothedPinkyMcp.y) * 0.25f) * 0.40f
            ).coerceIn(0f, 1f),
      )
    val analysis =
      rawAnalysis.copy(
        points21 = smoothedPts,
        primaryIndexTip = smoothedIndexTip,
        indexMcp = smoothedIndexMcp,
        middleMcp = smoothedMiddleMcp,
        rawIndexTip = rawAnalysis.primaryIndexTip,
        rawIndexMcp = rawAnalysis.indexMcp,
        rawMiddleMcp = rawAnalysis.middleMcp,
        palmCenter = smoothedPalmCenter,
        twoFingerCenter = smoothedTwoFingerCenter,
        fourFingerCenter = smoothedFourFingerCenter,
      )

    // Secondary hand (if present) for HUD & bimanual gestures with handedness-consistent smoothing
    val secondHand = allHands.getOrNull(1)?.takeIf { it.size >= 21 }
    val secondaryPoints =
      if (secondHand != null) {
        secondHandMissingSinceMs = 0L
        val rawSecondHandedness =
          result.handedness().getOrNull(1)?.firstOrNull()?.categoryName()
        val resolvedSecondSide = mapHandednessLabel(rawSecondHandedness, mirrorHorizontal)
        val rawSecondPts = secondHand.map { lm -> NormalizedPoint(mapX(lm.x()), mapY(lm.y())) }
        val secondSmoother =
          if (resolvedSecondSide != null && resolvedSecondSide != resolvedHandSide) {
            smootherForHandSide(resolvedSecondSide, isPrimary = false)
          } else {
            secondaryFallbackSmoother
          }
        secondSmoother.smooth(rawSecondPts, nowMs)
      } else {
        if (secondHandMissingSinceMs == 0L) {
          secondHandMissingSinceMs = nowMs
        }
        if (nowMs - secondHandMissingSinceMs >= MP_MISS_GRACE_MS) {
          secondaryFallbackSmoother.reset()
        }
        emptyList()
      }

    var detectedBimanual: GestureType? = null
    if (enableBimanual && secondHand != null) {
      val h0CenterX = (mapped3d[0].x + mapped3d[9].x) * 0.5f
      val h0CenterY = (mapped3d[0].y + mapped3d[9].y) * 0.5f
      val h1CenterX = (mapX(secondHand[0].x()) + mapX(secondHand[9].x())) * 0.5f
      val h1CenterY = (mapY(secondHand[0].y()) + mapY(secondHand[9].y())) * 0.5f
      val centerDist = hypot(h0CenterX - h1CenterX, h0CenterY - h1CenterY)

      bimanualHistory.addLast(BimanualSample(nowMs, centerDist))
      while (bimanualHistory.isNotEmpty() && nowMs - bimanualHistory.first().timeMs > 420L) {
        bimanualHistory.removeFirst()
      }
      if (bimanualHistory.size >= 4 && nowMs - lastBimanualMs > 1100L) {
        val oldest = bimanualHistory.first()
        val delta = centerDist - oldest.centerDist
        val ratio = centerDist / oldest.centerDist.coerceAtLeast(0.08f)
        detectedBimanual =
          when {
            delta > 0.16f && ratio > 1.40f -> GestureType.BIMANUAL_SPREAD
            delta < -0.16f && ratio < 0.65f -> GestureType.BIMANUAL_PINCH
            else -> null
          }
        if (detectedBimanual != null) {
          lastBimanualMs = nowMs
          bimanualHistory.clear()
        }
      }
    } else {
      bimanualHistory.clear()
    }

    // Z-axis air push detection (skipped completely unless AIR_PUSH is explicitly mapped)
    var airPush = false
    if (enableAirPush) {
      val palmCx = (mapped3d[0].x + mapped3d[9].x) * 0.5f
      val palmCy = (mapped3d[0].y + mapped3d[9].y) * 0.5f
      depthHistory.addLast(DepthSample(nowMs, analysis.palmSpan, analysis.avgZ, palmCx, palmCy))
      while (depthHistory.isNotEmpty() && nowMs - depthHistory.first().timeMs > 320L) {
        depthHistory.removeFirst()
      }
      if (
        depthHistory.size >= 4 &&
          analysis.fingerCount >= 4 &&
          !analysis.isPinched &&
          nowMs - lastAirPushMs > 950L
      ) {
        val oldest = depthHistory.first()
        val lateralShift = hypot(palmCx - oldest.cx, palmCy - oldest.cy)
        if (oldest.palmSpan >= 0.055f && lateralShift < 0.14f) {
          val spanGrowth = analysis.palmSpan / oldest.palmSpan.coerceAtLeast(0.03f)
          val zDelta = analysis.avgZ - oldest.avgZ
          if ((spanGrowth > 1.42f && zDelta < -0.02f) || spanGrowth > 1.56f) {
            airPush = true
            lastAirPushMs = nowMs
            depthHistory.clear()
          }
        }
      }
    } else if (depthHistory.isNotEmpty()) {
      depthHistory.clear()
    }

    return MediaPipeFrameOutput(
      analysis = analysis,
      secondaryHandPoints = secondaryPoints,
      handsDetectedCount = allHands.size,
      primaryHandSide = resolvedHandSide,
      airPushDetected = airPush,
      bimanualGesture = detectedBimanual,
      inferenceAgeMs = inferenceAgeMs,
    )
  }

  @Synchronized
  fun resetTransientStates() {
    mpMissSinceMs = 0L
    secondHandMissingSinceMs = 0L
    lastProcessedResultNowMs = Long.MIN_VALUE
    depthHistory.clear()
    bimanualHistory.clear()
    leftHandSmoother.reset()
    rightHandSmoother.reset()
    primaryFallbackSmoother.reset()
    secondaryFallbackSmoother.reset()
  }

  @VisibleForTesting
  internal fun smoothBimanualForTest(
    primaryPoints: List<NormalizedPoint>,
    primarySide: String?,
    secondaryPoints: List<NormalizedPoint>,
    secondarySide: String?,
    nowMs: Long,
  ): Pair<List<NormalizedPoint>, List<NormalizedPoint>> {
    val firstSmoothed = smootherForHandSide(primarySide, isPrimary = true).smooth(primaryPoints, nowMs)
    val secondSmoother =
      if (secondarySide != null && secondarySide != primarySide) {
        smootherForHandSide(secondarySide, isPrimary = false)
      } else {
        secondaryFallbackSmoother
      }
    val secondSmoothed = secondSmoother.smooth(secondaryPoints, nowMs)
    return firstSmoothed to secondSmoothed
  }

  @VisibleForTesting
  internal fun simulateGpuRuntimeErrorForTest() {
    activeDelegate = Delegate.GPU
    handleLiveStreamError(RuntimeException("Simulated GPU delegate failure"))
  }

  @VisibleForTesting
  internal fun simulateCpuRuntimeErrorForTest() {
    activeDelegate = Delegate.CPU
    handleLiveStreamError(RuntimeException("Simulated CPU delegate failure"))
  }

  @VisibleForTesting
  internal fun hasRuntimeCpuRecoveryPendingForTest(): Boolean = runtimeCpuRecoveryPending

  @VisibleForTesting
  internal fun cpuRecoveryAttemptsForTest(): Int = cpuRecoveryAttempts

  @VisibleForTesting
  internal fun isCpuDelegateForcedForTest(): Boolean = forceCpuDelegate

  @VisibleForTesting
  internal fun hasRuntimeGpuFallbackPendingForTest(): Boolean = runtimeGpuFailurePending

  @VisibleForTesting
  internal fun loadedNumHandsForTest(): Int = loadedNumHands

  @VisibleForTesting
  internal fun targetNumHandsForTest(): Int = targetNumHands

  @VisibleForTesting
  internal fun processLandmarkerResultForTest(
    result: HandLandmarkerResult,
    nowMs: Long,
    enableBimanual: Boolean,
    enableAirPush: Boolean = false,
    mirrorHorizontal: Boolean = true,
  ): MediaPipeFrameOutput? =
    processLandmarkerResult(
      result = result,
      nowMs = nowMs,
      enableBimanual = enableBimanual,
      enableAirPush = enableAirPush,
      mirrorHorizontal = mirrorHorizontal,
    )

  private fun closeDetectorOnlyLocked(
    drainedOut: MutableList<PendingAsyncRequest>,
  ): HandLandmarker? {
    val toClose = handLandmarker
    handLandmarker = null
    framesSinceInit = 0
    ewmaInferenceMs = 0f
    pendingStateReset.set(true)
    synchronized(requestsLock) {
      drainedOut.addAll(inFlightRequests.values)
      inFlightRequests.clear()
      latestSubmittedTimestampMs = 0L
    }
    return toClose
  }

  @VisibleForTesting
  internal fun injectInFlightAndCloseBarrierForTest(
    timestamps: List<Long>,
    onImageReleased: (Long) -> Unit,
    onComplete: (Long) -> Unit,
    nativeCloseHook: () -> Unit,
  ) {
    synchronized(requestsLock) {
      timestamps.forEach { ts ->
        latestSubmittedTimestampMs = ts
        inFlightRequests[ts] =
          PendingAsyncRequest(
            timestampMs = ts,
            nowMs = ts,
            submittedNanoTime = System.nanoTime(),
            enableBimanual = false,
            enableAirPush = false,
            mirrorHorizontal = true,
            onComplete = { onComplete(ts) },
            onImageReleased = { onImageReleased(ts) },
          )
      }
    }
    // Simulate ambiguous error on multi-frame queue -> image must remain pinned until barrier release
    handleLiveStreamError(RuntimeException("Simulated ambiguous native stream error"))
    val drained = mutableListOf<PendingAsyncRequest>()
    synchronized(detectorLock) {
      closeDetectorOnlyLocked(drained)
    }
    drained.forEach { it.notifyCompleteOnce(null) }
    preloadExecutor.submit {
      synchronized(gpuLifecycleLock) { nativeCloseHook() }
      drained.forEach { it.notifyImageReleasedOnce() }
      drainAndReleasePendingNativeRequests()
    }.get()
  }

  @VisibleForTesting
  internal fun injectPriorNativeCloseAndCallCloseForTest(
    ts: Long,
    nativeCloseHook: () -> Unit,
    onImageReleased: () -> Unit,
  ) {
    synchronized(requestsLock) {
      pendingNativeReleaseRequests.add(
        PendingAsyncRequest(
          timestampMs = ts,
          nowMs = ts,
          submittedNanoTime = System.nanoTime(),
          enableBimanual = false,
          enableAirPush = false,
          mirrorHorizontal = true,
          onComplete = {},
          onImageReleased = onImageReleased,
        )
      )
    }
    preloadExecutor.execute {
      synchronized(gpuLifecycleLock) { nativeCloseHook() }
    }
    // Even with toClose == null, close() must serialize native lease release after prior preloadExecutor close
    close()
    preloadExecutor.submit {}.get()
  }

  @VisibleForTesting
  internal fun pendingNativeReleaseCountForTest(): Int =
    synchronized(requestsLock) { pendingNativeReleaseRequests.size }

  fun close() {
    closing.set(true)
    val drained = mutableListOf<PendingAsyncRequest>()
    val toClose: HandLandmarker?
    synchronized(detectorLock) {
      closed = true
      toClose = closeDetectorOnlyLocked(drained)
      lastVideoTimestampMs = 0L
      lastInputW = 0
      lastInputH = 0
    }
    drained.forEach { it.notifyCompleteOnce(null) }
    // Always enqueue cleanup onto preloadExecutor under gpuLifecycleLock so release strictly follows
    // any prior async native close even when handLandmarker had already been detached (toClose == null).
    preloadExecutor.execute {
      if (toClose != null) {
        synchronized(gpuLifecycleLock) { runCatching { toClose.close() } }
      }
      drained.forEach { it.notifyImageReleasedOnce() }
      drainAndReleasePendingNativeRequests()
    }
    resetTransientStates()
  }

  companion object {
    private const val TAG = "MediaPipeHandEngine"
    private val gpuLifecycleLock = Any()
    private val preloadExecutor =
      java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "GestoCam-MP-Preload").apply { isDaemon = true }
      }
    private const val FAILED_INIT_RETRY_MS = 4000L
    private const val SOFT_CALLBACK_TIMEOUT_MS = 1800L
    private const val HARD_NATIVE_STALL_MS = 4500L
    private const val SLOW_GPU_THRESHOLD_MS = 85f
    private const val SLOW_GPU_CONSECUTIVE_LIMIT = 8
    private const val CPU_RUNTIME_ERROR_THRESHOLD = 5
    private const val MAX_CPU_RECOVERY_ATTEMPTS = 1
    private const val MP_MISS_GRACE_MS = 160L
    const val METRIC_PINCH_THRESHOLD_CM = HandLandmarkerClassifier.METRIC_PINCH_THRESHOLD_CM

    /** Standard MediaPipe 21-point hand skeleton bone edges. */
    val HAND_CONNECTIONS: List<Pair<Int, Int>>
      get() = HandLandmarkerClassifier.HAND_CONNECTIONS

    fun mapHandednessLabel(rawCategory: String?, mirrorHorizontal: Boolean): String? =
      HandLandmarkerClassifier.mapHandednessLabel(rawCategory, mirrorHorizontal)

    fun phalanxStraightnessCos3D(a: Landmark3D, b: Landmark3D, c: Landmark3D): Float =
      HandLandmarkerClassifier.phalanxStraightnessCos3D(a, b, c)

    fun classify21Landmarks(
      landmarks3d: List<Landmark3D>,
      worldLandmarks3d: List<Landmark3D>? = null,
      primaryHandSide: String? = null,
    ): HandPoseAnalysis =
      HandLandmarkerClassifier.classify21Landmarks(landmarks3d, worldLandmarks3d, primaryHandSide)
  }
}
