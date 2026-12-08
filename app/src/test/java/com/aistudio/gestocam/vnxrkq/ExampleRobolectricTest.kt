package com.aistudio.gestocam.vnxrkq

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedRect
import com.aistudio.gestocam.vnxrkq.service.CameraAvailabilityMonitor
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.service.DetectorSessionState
import com.aistudio.gestocam.vnxrkq.ui.MainViewModel
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.vision.LowLightController
import com.aistudio.gestocam.vnxrkq.vision.PooledUprightExtractor
import com.aistudio.gestocam.vnxrkq.vision.YuvLuminanceSampler
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  private fun writeMockTfliteTaskZip(dest: File, payloadByte: Byte, includeTfl3Header: Boolean = true) {
    ZipOutputStream(FileOutputStream(dest)).use { zos ->
      zos.setLevel(Deflater.NO_COMPRESSION)
      zos.putNextEntry(ZipEntry("hand_landmarks_detector.tflite"))
      val payload = ByteArray(120_000) { payloadByte }
      if (includeTfl3Header) {
        payload[0] = 0x18
        payload[1] = 0x00
        payload[2] = 0x00
        payload[3] = 0x00
        payload[4] = 'T'.code.toByte()
        payload[5] = 'F'.code.toByte()
        payload[6] = 'L'.code.toByte()
        payload[7] = '3'.code.toByte()
      }
      zos.write(payload)
      zos.closeEntry()
    }
  }

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("GestoCam", appName)
  }

  @Test
  fun `minimalist gesture mappings resolve strictly to the 5 requested actions`() {
    assertEquals(DeviceAction.TOUCH_SWIPE_LEFT, DetectorCoordinator.resolveActionForGesture(GestureType.SWIPE_RIGHT))
    assertEquals(DeviceAction.GLOBAL_BACK, DetectorCoordinator.resolveActionForGesture(GestureType.SWIPE_LEFT))
    assertEquals(DeviceAction.GLOBAL_HOME, DetectorCoordinator.resolveActionForGesture(GestureType.PEACE_V))
    assertEquals(DeviceAction.GLOBAL_RECENTS, DetectorCoordinator.resolveActionForGesture(GestureType.THREE_FINGERS))
    assertEquals(DeviceAction.MEDIA_PLAY_PAUSE, DetectorCoordinator.resolveActionForGesture(GestureType.FIST_GRAB))

    val activeSet = GestureType.MINIMALIST_ACTIVE.toSet()
    GestureType.entries
      .filter { it !in activeSet }
      .forEach { unusedGesture ->
        assertEquals(
          "Unused gesture $unusedGesture must map to NONE",
          DeviceAction.NONE,
          DetectorCoordinator.resolveActionForGesture(unusedGesture),
        )
      }
  }

  @Test
  fun `hand model manager rejects invalid task payload accepts valid zip loads buffer and cleans tmp`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      HandModelManager.deleteLocalModel(context)

      val badFile = File(context.cacheDir, "corrupt_model.task").apply {
        writeBytes(ByteArray(120_000) { 0x42 })
      }
      HandModelManager.importFromUri(context, Uri.fromFile(badFile))
      assertTrue(HandModelManager.state.value is HandModelState.Error)

      val noMagicFile = File(context.cacheDir, "fake_no_tfl3.task")
      writeMockTfliteTaskZip(noMagicFile, payloadByte = 0x11, includeTfl3Header = false)
      HandModelManager.importFromUri(context, Uri.fromFile(noMagicFile))
      assertTrue(HandModelManager.state.value is HandModelState.Error)
      assertTrue(HandModelManager.refreshState(context) is HandModelState.Error)

      val validTaskFile = File(context.cacheDir, "valid_hand_landmarker.task")
      writeMockTfliteTaskZip(validTaskFile, payloadByte = 0x11, includeTfl3Header = true)
      val prevGen = HandModelManager.modelGeneration
      HandModelManager.importFromUri(context, Uri.fromFile(validTaskFile))
      assertTrue(HandModelManager.state.value is HandModelState.Ready)
      assertTrue(HandModelManager.modelGeneration > prevGen)

      val buffer = HandModelManager.loadModelBuffer(context)
      assertTrue(buffer != null && buffer.isDirect && buffer.remaining() > 100_000)

      val staleTemp = File(File(context.filesDir, "models"), "hand_landmarker.task.tmp").apply {
        writeBytes(ByteArray(32))
      }
      assertTrue(staleTemp.exists())

      val genBeforeDelete = HandModelManager.modelGeneration
      HandModelManager.deleteLocalModel(context)
      assertFalse(staleTemp.exists())
      assertTrue(HandModelManager.modelGeneration > genBeforeDelete)
      assertEquals(null, HandModelManager.loadModelBuffer(context))
    }

  @Test
  fun `pooled upright extractor keeps leased bitmaps safe until release and recycles cleanly`() {
    val extractor2 = PooledUprightExtractor()
    val allocatedBitmaps = mutableListOf<Bitmap>()
    val fallbackProxy =
      object : ImageProxy {
        override fun close() = Unit
        override fun getCropRect() = Rect()
        override fun setCropRect(rect: Rect?) = Unit
        override fun getFormat(): Int = ImageFormat.YUV_420_888
        override fun getHeight(): Int = 120
        override fun getWidth(): Int = 160
        override fun getPlanes(): Array<ImageProxy.PlaneProxy> = emptyArray()
        override fun getImageInfo(): ImageInfo =
          object : ImageInfo {
            override fun getTagBundle() = androidx.camera.core.impl.TagBundle.emptyBundle()
            override fun getTimestamp(): Long = 200L
            override fun getRotationDegrees(): Int = 0
            override fun populateExifData(exifBuilder: androidx.camera.core.impl.utils.ExifData.Builder) = Unit
          }

        @androidx.camera.core.ExperimentalGetImage
        override fun getImage(): android.media.Image? = null
        override fun toBitmap(): Bitmap =
          Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).also { allocatedBitmaps.add(it) }
      }

    val bmp1 = extractor2.acquireUprightBitmap(fallbackProxy, rotationDegrees = 0, mirrorHorizontal = false)!!
    extractor2.releaseUprightBitmap(bmp1)
    val bmp2 = extractor2.acquireUprightBitmap(fallbackProxy, rotationDegrees = 0, mirrorHorizontal = false)!!
    assertTrue(allocatedBitmaps[0].isRecycled)
    assertFalse(bmp2.isRecycled)
    // Keep bmp2 leased while recycling extractor2, then release it safely.
    extractor2.recycle()
    assertFalse(bmp2.isRecycled)
    extractor2.releaseUprightBitmap(bmp2)
    assertTrue(allocatedBitmaps[1].isRecycled)
    assertTrue(bmp1.isRecycled)
    assertTrue(bmp2.isRecycled)

    assertEquals(0.5f, YuvLuminanceSampler.sampleMeanLuma(fallbackProxy), 0.001f)
  }

  @Test
  fun `low light controller and camera availability monitor handle defaults and state transitions`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller = LowLightController()
    controller.updateLuminance(camera = null, meanLuma = 0.1f, enabled = true)
    controller.updateLuminance(camera = null, meanLuma = 0.1f, enabled = false)
    controller.reset()
    assertEquals(0, controller.currentEvIndex)
    assertFalse(controller.isLowLightBoostActive)

    val builder = ImageAnalysis.Builder()
    controller.configureImageAnalysisExtender(builder, enabled = true, context = context, preferFrontCamera = true)
    assertNotNull(builder.build())

    val pendingDelay = CameraAvailabilityMonitor.recoveryDelayForState(CameraState.Type.PENDING_OPEN)
    val closingDelay = CameraAvailabilityMonitor.recoveryDelayForState(CameraState.Type.CLOSING)
    assertTrue(pendingDelay >= 2200L && pendingDelay > closingDelay)
  }

  @Test
  fun `detector coordinator centralizes user stopped soft pause and preview attach safety`() {
    val genBefore = DetectorCoordinator.currentBindGeneration()
    DetectorCoordinator.attachPreviewSurface(null)
    assertEquals(genBefore, DetectorCoordinator.currentBindGeneration())

    DetectorCoordinator.setUserStoppedDetector(true)
    assertTrue(DetectorCoordinator.userStoppedDetector.value)
    DetectorCoordinator.setBackgroundServiceRunning(true)
    assertFalse(DetectorCoordinator.userStoppedDetector.value)
    DetectorCoordinator.setBackgroundServiceRunning(false)
    DetectorCoordinator.setUserStoppedDetector(false)

    DetectorCoordinator.setUserSoftPaused(true)
    assertTrue(DetectorCoordinator.telemetry.value.isUserSoftPaused)
    DetectorCoordinator.toggleUserSoftPause()
    assertFalse(DetectorCoordinator.telemetry.value.isUserSoftPaused)

    DetectorCoordinator.reportCameraError("Test error")
    assertTrue(DetectorCoordinator.sessionState.value is DetectorSessionState.Error)
    DetectorCoordinator.reportCameraError(null)
    assertTrue(DetectorCoordinator.sessionState.value is DetectorSessionState.Idle)
  }

  @Test
  fun `device action executor reports executedGlobally false when accessibility disconnected`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val globalEvent =
      DeviceActionExecutor.execute(
        context = context,
        gesture = GestureType.SWIPE_LEFT,
        action = DeviceAction.GLOBAL_BACK,
        source = DetectionSource.MEDIAPIPE_21,
        confidence = 0.9f,
        hapticEnabled = false,
      )
    assertFalse(globalEvent.executedGlobally)
    assertTrue(globalEvent.statusMessage.isNotBlank())
  }

  @Test
  fun `main viewmodel hydrates minimalist ui state and toggles soft pause`() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    HandModelManager.modelUrlsOverride = emptyList()
    val vmStore = ViewModelStore()
    val viewModel =
      ViewModelProvider(vmStore, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[
        MainViewModel::class.java
      ]
    val owner =
      object : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.STARTED }
        override val lifecycle: Lifecycle
          get() = registry
      }
    try {
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(viewModel.uiState.value.isStateHydrated)
      viewModel.toggleSoftPause()
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(viewModel.uiState.value.telemetry.isUserSoftPaused)

      viewModel.stopForegroundDetector(owner)
      shadowOf(Looper.getMainLooper()).idle()
      assertTrue(viewModel.uiState.value.userStoppedDetector)
    } finally {
      vmStore.clear()
      DetectorCoordinator.shutdown(app)
      HandModelManager.modelUrlsOverride = null
      HandModelManager.deleteLocalModel(app)
    }
  }
}
