package com.aistudio.gestocam.vnxrkq.service

import android.content.Context
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.aistudio.gestocam.vnxrkq.vision.LowLightController
import java.util.concurrent.ExecutorService

internal object CameraBindingHelper {
  private val DEFAULT_TARGET_SIZE = Size(640, 480)

  fun resolveCameraSelector(cameraProvider: ProcessCameraProvider): Pair<Boolean, CameraSelector> {
    val hasFrontCamera = cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)
    val selector =
      if (hasFrontCamera) {
        CameraSelector.DEFAULT_FRONT_CAMERA
      } else {
        CameraSelector.DEFAULT_BACK_CAMERA
      }
    return hasFrontCamera to selector
  }

  @OptIn(ExperimentalCamera2Interop::class)
  fun extractCameraId(camera: Camera): String? =
    runCatching { Camera2CameraInfo.from(camera.cameraInfo).cameraId }.getOrNull()

  fun buildPreviewUseCase(
    targetRotation: Int,
    surfaceProvider: Preview.SurfaceProvider?,
    targetSize: Size = DEFAULT_TARGET_SIZE,
  ): Preview =
    Preview.Builder()
      .setTargetRotation(targetRotation)
      .setResolutionSelector(DetectorCameraStatePolicy.buildCameraResolutionSelector(targetSize))
      .build()
      .also { preview ->
        if (surfaceProvider != null) {
          preview.surfaceProvider = surfaceProvider
        }
      }

  fun buildImageAnalysisUseCase(
    context: Context,
    targetRotation: Int,
    hasFrontCamera: Boolean,
    adaptiveLowLightEnabled: Boolean,
    lowLightController: LowLightController,
    executor: ExecutorService,
    analyzer: ImageAnalysis.Analyzer,
    targetSize: Size = DEFAULT_TARGET_SIZE,
    preferredCameraId: String? = null,
  ): ImageAnalysis {
    val resolutionSelector = DetectorCameraStatePolicy.buildCameraResolutionSelector(targetSize)
    val analysisBuilder =
      ImageAnalysis.Builder()
        .setTargetRotation(targetRotation)
        .setResolutionSelector(resolutionSelector)
        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
    lowLightController.configureImageAnalysisExtender(
      builder = analysisBuilder,
      enabled = adaptiveLowLightEnabled,
      context = context,
      preferFrontCamera = hasFrontCamera,
      preferredCameraId = preferredCameraId,
    )
    return analysisBuilder.build().also { it.setAnalyzer(executor, analyzer) }
  }

  fun observeCameraState(
    lifecycleOwner: LifecycleOwner,
    camera: Camera,
    onStateChanged: (CameraState) -> Unit,
  ): Pair<LiveData<CameraState>, Observer<CameraState>> {
    val liveData = camera.cameraInfo.cameraState
    val observer = Observer<CameraState> { state -> onStateChanged(state) }
    liveData.observe(lifecycleOwner, observer)
    return liveData to observer
  }
}
