package com.aistudio.gestocam.vnxrkq

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Rect
import android.hardware.camera2.CameraManager
import android.view.Surface
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.service.CameraBindingHelper
import com.aistudio.gestocam.vnxrkq.service.DisplayBoundsCalculator
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.screens.DetectorScreen
import com.aistudio.gestocam.vnxrkq.ui.theme.GestoCamTheme
import com.aistudio.gestocam.vnxrkq.vision.LowLightController
import com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GestoCamInstrumentedSuiteTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun controlsSheetDisplaysLatencyPercentilesAndChangesWandMode() {
    var currentState by
      mutableStateOf(
        MainUiState(
          telemetry =
            DetectorTelemetry(
              fps = 24,
              isMediaPipeActive = true,
              activeDelegate = "CPU",
              inferenceLatencyMs = 15.0f,
              inferenceLatencyP50Ms = 14.2f,
              inferenceLatencyP95Ms = 19.8f,
              inferenceLatencyP99Ms = 24.1f,
              sessionTotalFrames = 2700L,
              sessionDurationMs = 90_000L,
              maxInferenceLatencyMs = 31.4f,
              latencyDriftRatio = 2.4f,
              isPerformanceDegraded = true,
              droppedFramesCount = 1,
            ),
          wandPointerMode = WandPointerMode.AUTO_WAND,
        )
      )

    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState = currentState,
          isWideLayout = false,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = {},
          onToggleBackground = {},
          onDownloadHandModel = {},
          onChangeWandMode = { mode ->
            currentState = currentState.copy(wandPointerMode = mode)
          },
        )
      }
    }

    composeTestRule.onNodeWithTag("nav_tab_controls").performClick()
    composeTestRule.onNodeWithTag("wand_mode_always_on").performScrollTo().performClick()
    assertEquals(WandPointerMode.ALWAYS_ON, currentState.wandPointerMode)

    composeTestRule.onNodeWithTag("engine_diagnostics_card").performScrollTo().assertIsDisplayed()
    composeTestRule.onNodeWithText("Motor de inferencia").assertIsDisplayed()
    composeTestRule.onNodeWithText("MediaPipe · CPU").assertIsDisplayed()
    composeTestRule.onNodeWithText("14.2 ms").assertIsDisplayed()
    composeTestRule.onNodeWithText("19.8 ms").assertIsDisplayed()
    composeTestRule.onNodeWithText("24.1 ms").assertIsDisplayed()
    composeTestRule.onNodeWithTag("session_health_summary").assertIsDisplayed()
    composeTestRule.onNodeWithTag("session_degradation_badge").assertIsDisplayed()
  }

  @Test
  fun preferencesRepositoryPersistsAndResetsAcrossRealDataStore() = runBlocking {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val repo = GesturePreferencesRepository(context)
    try {
      repo.resetDefaults()
      repo.setWandPointerMode(WandPointerMode.OFF)
      repo.setWifiOnlyModelDownload(true)
      val snap = repo.readSyncStartupSnapshotOrNull()
      assertNotNull(snap)
      assertEquals(WandPointerMode.OFF, snap!!.calibration.wandPointerMode)
      assertTrue(snap.calibration.wifiOnlyModelDownload)
    } finally {
      repo.resetDefaults()
    }
  }

  @Test
  fun displayBoundsCalculatorClampsInsideSafeInteractiveMargins() {
    val raw = Rect(0, 0, 1080, 2400)
    val safe =
      DisplayBoundsCalculator.computeSafeInteractiveBounds(
        rawBounds = raw,
        navInsets = Rect(0, 0, 0, 120),
        gestureInsets = Rect(48, 0, 48, 80),
        cutoutInsets = Rect(0, 96, 0, 0),
        density = 3.0f,
      )
    val (leftX, topY) = DisplayBoundsCalculator.resolveClampedScreenPoint(0f, 0f, raw, safe)
    val (rightX, bottomY) = DisplayBoundsCalculator.resolveClampedScreenPoint(1f, 1f, raw, safe)
    assertTrue(leftX >= safe.left.toFloat())
    assertTrue(rightX <= safe.right.toFloat())
    assertTrue(topY >= safe.top.toFloat())
    assertTrue(bottomY <= safe.bottom.toFloat())
  }

  @Test
  fun mediaPipeEngineReturnsFalseSafelyWhenModelAbsent() {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val engine = MediaPipeHandEngine()
    try {
      val loaded = engine.ensureLoaded(context, numHands = 1)
      assertFalse(loaded)
      assertFalse(engine.isReady())
    } finally {
      engine.close()
    }
  }

  @Test
  fun cameraProviderAndRealHardwareBindImageAnalysisSafely() {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val cameraIds = cameraManager.cameraIdList
    val cameraProvider = ProcessCameraProvider.getInstance(context).get(5, TimeUnit.SECONDS)
    val (hasFront, selector) = CameraBindingHelper.resolveCameraSelector(cameraProvider)
    assertNotNull(selector)

    // When the test host grants CAMERA permission and exposes a hardware/virtual camera,
    // bind real ImageAnalysis RGBA_8888 frames and verify real camera frame delivery & clean unbind.
    val hasPermission =
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    if (cameraIds.isEmpty() || !hasPermission || !cameraProvider.hasCamera(selector)) {
      return
    }

    val executor = Executors.newSingleThreadExecutor()
    val lowLight = LowLightController()
    val framesLatch = CountDownLatch(2)
    val receivedCount = AtomicInteger(0)
    val lastImageFormat = AtomicInteger(-1)
    lateinit var owner: LifecycleOwner
    lateinit var registry: LifecycleRegistry

    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      owner =
        object : LifecycleOwner {
          override val lifecycle: Lifecycle
            get() = registry
        }
      registry = LifecycleRegistry(owner)
      registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
      registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
      registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

      val analysis =
        CameraBindingHelper.buildImageAnalysisUseCase(
          context = context,
          targetRotation = Surface.ROTATION_0,
          hasFrontCamera = hasFront,
          adaptiveLowLightEnabled = false,
          lowLightController = lowLight,
          executor = executor,
          analyzer =
            ImageAnalysis.Analyzer { image ->
              lastImageFormat.set(image.format)
              receivedCount.incrementAndGet()
              framesLatch.countDown()
              image.close()
            },
        )
      cameraProvider.unbindAll()
      cameraProvider.bindToLifecycle(owner, selector, analysis)
    }

    try {
      assertTrue(
        "Expected real CameraX ImageAnalysis frames when CAMERA permission & camera exist",
        framesLatch.await(8, TimeUnit.SECONDS),
      )
      assertTrue(receivedCount.get() >= 2)
      assertEquals(android.graphics.PixelFormat.RGBA_8888, lastImageFormat.get())
    } finally {
      InstrumentationRegistry.getInstrumentation().runOnMainSync {
        cameraProvider.unbindAll()
        registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
      }
      executor.shutdownNow()
    }
  }
}
