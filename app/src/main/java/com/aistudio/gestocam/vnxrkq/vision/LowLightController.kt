package com.aistudio.gestocam.vnxrkq.vision

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.LowLightBoostState
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer

/**
 * Adaptive low-light exposure controller using Camera2Interop + CameraX LowLightBoost (API 35+).
 * Dynamically adjusts exposure compensation EV when scene luminance drops and enables hardware
 * Low Light Boost when supported, while avoiding frame-rate stalls in bright scenes and cleanly
 * tearing down hardware state whenever disabled at runtime.
 */
class LowLightController {
  private val stateLock = Any()
  private val mainHandler = Handler(Looper.getMainLooper())
  private var lastAdjustMs = 0L
  private var observedBoostState: LiveData<Int>? = null
  private var boostObserver: Observer<Int>? = null
  private var isLowLightBoostRequested: Boolean = false

  @Volatile var currentEvIndex: Int = 0
    private set
  @Volatile var isLowLightBoostActive: Boolean = false
    private set

  @OptIn(ExperimentalCamera2Interop::class)
  fun configureImageAnalysisExtender(
    builder: ImageAnalysis.Builder,
    enabled: Boolean,
    context: Context? = null,
    preferFrontCamera: Boolean = true,
    preferredCameraId: String? = null,
  ) {
    if (!enabled) return
    val extender = Camera2Interop.Extender(builder)
    extender.setCaptureRequestOption(
      CaptureRequest.CONTROL_AE_MODE,
      CaptureRequest.CONTROL_AE_MODE_ON,
    )
    val supportedRange =
      selectCompatibleAeFpsRange(context, preferFrontCamera, preferredCameraId)
    if (supportedRange != null) {
      extender.setCaptureRequestOption(
        CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
        supportedRange,
      )
    }
  }

  private fun selectCompatibleAeFpsRange(
    context: Context?,
    preferFrontCamera: Boolean,
    preferredCameraId: String? = null,
  ): Range<Int>? {
    if (context == null) return null
    return runCatching {
        val cm =
          context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val targetLens =
          if (preferFrontCamera) {
            CameraCharacteristics.LENS_FACING_FRONT
          } else {
            CameraCharacteristics.LENS_FACING_BACK
          }
        val camId =
          preferredCameraId?.takeIf { it in cm.cameraIdList }
            ?: cm.cameraIdList.firstOrNull { id ->
              cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == targetLens
            }
            ?: cm.cameraIdList.firstOrNull()
            ?: return null
        val ranges =
          cm.getCameraCharacteristics(camId)
            .get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?: return null
        ranges
          .filter { it.upper >= 30 && it.lower in 20..26 && it.lower < it.upper }
          .maxByOrNull { it.lower }
          ?: ranges
            .filter { it.upper >= 24 && it.lower in 15..24 && it.lower < it.upper }
            .maxByOrNull { it.lower }
          ?: ranges
            .filter { it.upper >= 24 && it.lower in 8..24 }
            .maxByOrNull { it.lower }
      }
      .getOrNull()
  }

  fun attachCamera(
    camera: Camera,
    lifecycleOwner: LifecycleOwner,
    enabled: Boolean,
  ) {
    detachObserver()
    val hadBoost =
      synchronized(stateLock) {
        val prev = isLowLightBoostActive || isLowLightBoostRequested
        lastAdjustMs = 0L
        currentEvIndex = 0
        isLowLightBoostActive = false
        isLowLightBoostRequested = false
        prev
      }
    if (
      camera.cameraInfo.exposureState.isExposureCompensationSupported &&
        camera.cameraInfo.exposureState.exposureCompensationIndex != 0
    ) {
      runCatching { camera.cameraControl.setExposureCompensationIndex(0) }
    }
    if (!enabled) {
      if (
        (hadBoost || camera.cameraInfo.lowLightBoostState.value == LowLightBoostState.ACTIVE) &&
          camera.cameraInfo.isLowLightBoostSupported
      ) {
        runCatching { camera.cameraControl.enableLowLightBoostAsync(false) }
      }
      return
    }

    if (camera.cameraInfo.isLowLightBoostSupported) {
      runCatching {
        camera.cameraControl.enableLowLightBoostAsync(true)
        val liveData = camera.cameraInfo.lowLightBoostState
        val observer = Observer<Int> { state ->
          isLowLightBoostActive = (state == LowLightBoostState.ACTIVE)
        }
        synchronized(stateLock) {
          isLowLightBoostRequested = true
          observedBoostState = liveData
          boostObserver = observer
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
          liveData.observe(lifecycleOwner, observer)
        } else {
          mainHandler.post {
            val stillCurrent =
              synchronized(stateLock) {
                observedBoostState === liveData && boostObserver === observer
              }
            if (stillCurrent) {
              runCatching { liveData.observe(lifecycleOwner, observer) }
            }
          }
        }
      }
    }
  }

  fun updateLuminance(camera: Camera?, meanLuma: Float, enabled: Boolean) {
    if (camera == null) return
    if (!enabled) {
      val (resetEv, resetBoost, hasObserver) =
        synchronized(stateLock) {
          val evWasDirty = currentEvIndex != 0
          val boostWasDirty = isLowLightBoostActive || isLowLightBoostRequested
          val obsAttached = observedBoostState != null
          if (evWasDirty || boostWasDirty) {
            currentEvIndex = 0
            isLowLightBoostActive = false
            isLowLightBoostRequested = false
            lastAdjustMs = 0L
          }
          Triple(evWasDirty, boostWasDirty, obsAttached)
        }
      if (resetBoost || hasObserver) {
        detachObserver()
      }
      if (resetEv && camera.cameraInfo.exposureState.isExposureCompensationSupported) {
        runCatching { camera.cameraControl.setExposureCompensationIndex(0) }
      }
      if (resetBoost && camera.cameraInfo.isLowLightBoostSupported) {
        runCatching { camera.cameraControl.enableLowLightBoostAsync(false) }
      }
      return
    }

    val expState = camera.cameraInfo.exposureState
    if (!expState.isExposureCompensationSupported) return
    val range = expState.exposureCompensationRange
    val maxEv = range.upper.coerceAtMost(6)
    val now = SystemClock.elapsedRealtime()

    val evToApply: Int? =
      synchronized(stateLock) {
        if (now - lastAdjustMs < 900L) return@synchronized null
        val desiredEv =
          when {
            meanLuma < 0.17f -> maxEv
            meanLuma < 0.27f -> (maxEv / 2).coerceAtLeast(1)
            meanLuma > 0.44f -> 0
            else -> currentEvIndex
          }
        if (desiredEv != currentEvIndex && desiredEv in range) {
          lastAdjustMs = now
          currentEvIndex = desiredEv
          desiredEv
        } else {
          null
        }
      }

    if (evToApply != null) {
      runCatching { camera.cameraControl.setExposureCompensationIndex(evToApply) }
    }
  }

  fun reset(camera: Camera? = null) {
    val (evDirty, boostDirty) =
      synchronized(stateLock) {
        val ev = currentEvIndex != 0
        val boost = isLowLightBoostActive || isLowLightBoostRequested
        lastAdjustMs = 0L
        currentEvIndex = 0
        isLowLightBoostActive = false
        isLowLightBoostRequested = false
        ev to boost
      }
    detachObserver()
    if (camera != null) {
      val hwEvDirty =
        camera.cameraInfo.exposureState.isExposureCompensationSupported &&
          camera.cameraInfo.exposureState.exposureCompensationIndex != 0
      if ((evDirty || hwEvDirty) && camera.cameraInfo.exposureState.isExposureCompensationSupported) {
        runCatching { camera.cameraControl.setExposureCompensationIndex(0) }
      }
      if (
        (boostDirty || camera.cameraInfo.lowLightBoostState.value == LowLightBoostState.ACTIVE) &&
          camera.cameraInfo.isLowLightBoostSupported
      ) {
        runCatching { camera.cameraControl.enableLowLightBoostAsync(false) }
      }
    }
  }

  private fun detachObserver() {
    val (liveData, observer) =
      synchronized(stateLock) {
        val ld = observedBoostState
        val obs = boostObserver
        observedBoostState = null
        boostObserver = null
        ld to obs
      }
    if (liveData == null || observer == null) return
    if (Looper.myLooper() == Looper.getMainLooper()) {
      runCatching { liveData.removeObserver(observer) }
    } else {
      mainHandler.post { runCatching { liveData.removeObserver(observer) } }
    }
  }
}
