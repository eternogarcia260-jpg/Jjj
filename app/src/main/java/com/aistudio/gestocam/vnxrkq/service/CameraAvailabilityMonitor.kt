package com.aistudio.gestocam.vnxrkq.service

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import androidx.camera.core.CameraState

/**
 * Watches system camera hardware availability to assist recovery after external camera preemption
 * without colliding with CameraX's own internal PENDING_OPEN reopen loop.
 */
internal class CameraAvailabilityMonitor(
  private val handler: Handler,
  private val onCameraBecameAvailable: (cameraId: String) -> Unit,
) {
  companion object {
    const val RECOVERY_DELAY_AVAILABLE_MS = 180L
    const val RECOVERY_DELAY_PENDING_OPEN_FALLBACK_MS = 2200L

    fun recoveryDelayForState(camStateType: CameraState.Type?): Long =
      if (camStateType == CameraState.Type.PENDING_OPEN) {
        RECOVERY_DELAY_PENDING_OPEN_FALLBACK_MS
      } else {
        RECOVERY_DELAY_AVAILABLE_MS
      }
  }

  private var availabilityCallback: CameraManager.AvailabilityCallback? = null
  @Volatile var watchedCameraId: String? = null
    private set

  fun isRegistered(): Boolean = availabilityCallback != null

  fun register(appContext: Context) {
    if (availabilityCallback != null) return
    val cameraManager =
      appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
    val resolvedId =
      runCatching {
          cameraManager.cameraIdList.firstOrNull { id ->
            cameraManager
              .getCameraCharacteristics(id)
              .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
          } ?: cameraManager.cameraIdList.firstOrNull()
        }
        .getOrNull() ?: return

    watchedCameraId = resolvedId
    val callback =
      object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
          onCameraBecameAvailable(cameraId)
        }
      }
    availabilityCallback = callback
    runCatching { cameraManager.registerAvailabilityCallback(callback, handler) }
      .onFailure {
        availabilityCallback = null
        watchedCameraId = null
      }
  }

  fun unregister(appContext: Context) {
    val cb = availabilityCallback ?: return
    availabilityCallback = null
    watchedCameraId = null
    val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    runCatching { cm?.unregisterAvailabilityCallback(cb) }
  }
}
