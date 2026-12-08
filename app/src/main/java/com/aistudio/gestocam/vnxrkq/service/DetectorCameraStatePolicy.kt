package com.aistudio.gestocam.vnxrkq.service

import androidx.camera.core.CameraState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.lifecycle.LifecycleOwner

internal sealed interface CameraStateDecision {
  data object NoOp : CameraStateDecision

  data object Opened : CameraStateDecision

  data object Opening : CameraStateDecision

  data class YieldedRecoverable(val reason: String) : CameraStateDecision

  data class RetryImmediateRebind(
    val reason: String,
    val attempt: Int,
    val delayMs: Long,
  ) : CameraStateDecision

  data class FatalError(val message: String) : CameraStateDecision

  data class ScheduleDeferredClosedCheck(val delayMs: Long) : CameraStateDecision
}

internal object DetectorCameraStatePolicy {
  fun buildCameraResolutionSelector(targetSize: android.util.Size? = null): ResolutionSelector =
    ResolutionSelector.Builder()
      .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
      .apply {
        if (targetSize != null) {
          setResolutionStrategy(
            ResolutionStrategy(
              targetSize,
              ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
            )
          )
        }
      }
      .build()

  fun evaluateCameraState(
    camState: CameraState,
    hasCameraPermission: Boolean,
    bindInProgress: Boolean,
    userStoppedDetector: Boolean,
    isBackgroundServiceRunning: Boolean,
    ownerIsStarted: Boolean,
    cameraRecoveryAttempts: Int,
    remainingPreviewDetachGraceMs: Long,
  ): CameraStateDecision {
    val err = camState.error
    return when {
      camState.type == CameraState.Type.OPEN -> CameraStateDecision.Opened
      camState.type == CameraState.Type.OPENING -> CameraStateDecision.Opening
      err != null &&
        (err.code == CameraState.ERROR_CAMERA_IN_USE ||
          err.code == CameraState.ERROR_MAX_CAMERAS_IN_USE) ->
        CameraStateDecision.YieldedRecoverable("Cámara cedida temporalmente a otra app")
      err != null && err.code == CameraState.ERROR_CAMERA_DISABLED ->
        if (!hasCameraPermission) {
          CameraStateDecision.FatalError("Permiso de cámara requerido o revocado")
        } else {
          CameraStateDecision.YieldedRecoverable("Cámara desactivada por el sistema o privacidad")
        }
      err != null &&
        (err.code == CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED ||
          err.code == CameraState.ERROR_OTHER_RECOVERABLE_ERROR) ->
        CameraStateDecision.YieldedRecoverable("Cámara pausada temporalmente; esperando recuperación")
      err != null &&
        (err.code == CameraState.ERROR_STREAM_CONFIG ||
          err.code == CameraState.ERROR_CAMERA_FATAL_ERROR) ->
        if (!userStoppedDetector && cameraRecoveryAttempts < 2 && ownerIsStarted) {
          val nextAttempt = cameraRecoveryAttempts + 1
          CameraStateDecision.RetryImmediateRebind(
            reason = "Reiniciando cámara tras error temporal...",
            attempt = nextAttempt,
            delayMs = 700L * nextAttempt,
          )
        } else {
          CameraStateDecision.FatalError("Error de configuración o hardware de cámara")
        }
      err == null &&
        (camState.type == CameraState.Type.CLOSED || camState.type == CameraState.Type.CLOSING) &&
        !bindInProgress &&
        !userStoppedDetector &&
        isBackgroundServiceRunning &&
        ownerIsStarted ->
        if (remainingPreviewDetachGraceMs > 0L) {
          if (camState.type == CameraState.Type.CLOSED) {
            CameraStateDecision.ScheduleDeferredClosedCheck(
              delayMs = remainingPreviewDetachGraceMs.coerceAtLeast(180L)
            )
          } else {
            CameraStateDecision.NoOp
          }
        } else {
          CameraStateDecision.YieldedRecoverable("Cámara pausada por el sistema; reintentando...")
        }
      else -> CameraStateDecision.NoOp
    }
  }

  fun effectiveIncludePreview(
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
    hasSurfaceProvider: Boolean,
  ): Boolean = includePreview && (!(lifecycleOwner is GestureDetectorService) || hasSurfaceProvider)
}
