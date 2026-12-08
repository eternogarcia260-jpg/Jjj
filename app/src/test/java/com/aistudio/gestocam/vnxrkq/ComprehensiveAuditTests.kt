package com.aistudio.gestocam.vnxrkq

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.camera.core.CameraState
import androidx.camera.core.ImageInfo
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.model.AnalysisFpsMode
import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.PipelineStage
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.service.DetectorSessionState
import com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService
import com.aistudio.gestocam.vnxrkq.service.GestureDetectorService
import com.aistudio.gestocam.vnxrkq.service.GestureTileService
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.components.CameraHudView
import com.aistudio.gestocam.vnxrkq.ui.screens.DetectorScreen
import com.aistudio.gestocam.vnxrkq.ui.theme.GestoCamTheme
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.vision.HybridGestureAnalyzer
import com.aistudio.gestocam.vnxrkq.vision.LowLightController
import com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine
import com.aistudio.gestocam.vnxrkq.vision.SensorFusionMonitor
import java.net.HttpURLConnection
import java.net.URL
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ComprehensiveAuditTests {

  @get:Rule val composeTestRule = createComposeRule()

  private fun createOwner(initialState: Lifecycle.State = Lifecycle.State.STARTED): LifecycleOwner =
    object : LifecycleOwner {
      val registry = LifecycleRegistry(this).apply { currentState = initialState }
      override val lifecycle: Lifecycle
        get() = registry
    }

  private fun createAnalyzer(
    context: Context,
    settingsProvider: () -> CalibrationSettings = { CalibrationSettings.minimalistDefaults() },
    onTelemetry: (DetectorTelemetry) -> Unit = {},
    initialSoftPaused: Boolean = false,
    onSoftPauseChanged: (Boolean) -> Unit = {},
  ): HybridGestureAnalyzer =
    HybridGestureAnalyzer(
      context = context,
      sensorFusion = SensorFusionMonitor(context),
      lowLightController = LowLightController(),
      settingsProvider = settingsProvider,
      actionForGestureProvider = { DeviceAction.NONE },
      onTelemetry = onTelemetry,
      onGestureDetected = {},
      onLuminanceSampled = {},
      initialSoftPaused = initialSoftPaused,
      onSoftPauseChanged = onSoftPauseChanged,
    )

  private fun buildDummyProxy(rotation: Int = 0, onClose: () -> Unit = {}): ImageProxy =
    object : ImageProxy {
      override fun close() = onClose()
      override fun getCropRect() = Rect()
      override fun setCropRect(rect: Rect?) = Unit
      override fun getFormat(): Int = 1
      override fun getHeight(): Int = 480
      override fun getWidth(): Int = 640
      override fun getPlanes(): Array<ImageProxy.PlaneProxy> = emptyArray()
      override fun getImageInfo(): ImageInfo =
        object : ImageInfo {
          override fun getTagBundle() = androidx.camera.core.impl.TagBundle.emptyBundle()
          override fun getTimestamp(): Long = 100L
          override fun getRotationDegrees(): Int = rotation
          override fun populateExifData(exifBuilder: androidx.camera.core.impl.utils.ExifData.Builder) = Unit
        }

      @androidx.camera.core.ExperimentalGetImage
      override fun getImage(): android.media.Image? = null
      override fun toBitmap(): android.graphics.Bitmap =
        android.graphics.Bitmap.createBitmap(640, 480, android.graphics.Bitmap.Config.ARGB_8888)
    }

  @Test
  fun `stalled in-flight frame abandons and disposes cleanly after close`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val analyzer = createAnalyzer(context)

    analyzer.injectStalledInFlightFrameForTest(startedAtMs = 1L)
    assertEquals(1, analyzer.inFlightFrameCountForTest())
    analyzer.close()

    val deadline = System.currentTimeMillis() + 6000L
    while (!analyzer.isDetectorsClosedForTest() && System.currentTimeMillis() < deadline) {
      Thread.sleep(60L)
    }

    assertTrue("Stalled detectors must be force-closed after abandon timeout", analyzer.isDetectorsClosedForTest())
    assertTrue("Detectors disposed flag must be set", analyzer.isDetectorsDisposedForTest())
  }

  @Test
  fun `hybrid analyzer closes imageProxy on exception and accounts FPS throttles and rotated dimensions`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val throwingAnalyzer =
      createAnalyzer(
        context = context,
        settingsProvider = { throw IllegalStateException("Synthetic settings boom") },
      )
    val closed = AtomicBoolean(false)
    try {
      throwingAnalyzer.analyze(buildDummyProxy(onClose = { closed.set(true) }))
    } catch (_: Throwable) {
    } finally {
      throwingAnalyzer.close()
    }
    assertTrue("ImageProxy must always be closed even on analyzer error", closed.get())

    val pauseCallbacks = mutableListOf<Boolean>()
    val telemetryList = mutableListOf<DetectorTelemetry>()
    val fpsAnalyzer =
      createAnalyzer(
        context = context,
        settingsProvider = {
          CalibrationSettings.minimalistDefaults().copy(fpsMode = AnalysisFpsMode.BALANCED)
        },
        onTelemetry = { telemetryList.add(it) },
        initialSoftPaused = true,
        onSoftPauseChanged = { pauseCallbacks.add(it) },
      )
    try {
      assertTrue(fpsAnalyzer.isSoftPaused())
      assertFalse(fpsAnalyzer.toggleUserSoftPause())
      assertEquals(listOf(false), pauseCallbacks)

      ShadowSystemClock.advanceBy(Duration.ofMillis(1050))
      val beforeCount = telemetryList.size
      fpsAnalyzer.analyze(buildDummyProxy(rotation = 90))
      ShadowSystemClock.advanceBy(Duration.ofMillis(15))
      fpsAnalyzer.analyze(buildDummyProxy(rotation = 90))
      ShadowSystemClock.advanceBy(Duration.ofMillis(15))
      fpsAnalyzer.analyze(buildDummyProxy(rotation = 90))

      assertEquals(beforeCount + 1, telemetryList.size)
      assertEquals(1, telemetryList.last().fps)
      assertEquals(480, telemetryList.last().frameWidth)
      assertEquals(640, telemetryList.last().frameHeight)
    } finally {
      fpsAnalyzer.close()
    }
  }

  @Test
  fun `sensor fusion monitor decays gyro speed over elapsed time and handles idempotent start stop`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val monitor = SensorFusionMonitor(context)
    monitor.start()
    monitor.start()

    val t0 = SystemClock.elapsedRealtime()
    monitor.recordGyroMagnitudeForTest(2.6f, t0)
    assertTrue(monitor.gyroAngularSpeedRadSec > 0.85f)

    ShadowSystemClock.advanceBy(Duration.ofMillis(320))
    val decayedSpeed = monitor.gyroAngularSpeedRadSec
    assertTrue("Gyro speed must decay over time ($decayedSpeed)", decayedSpeed in 0.05f..0.85f)

    ShadowSystemClock.advanceBy(Duration.ofMillis(700))
    assertEquals(0f, monitor.gyroAngularSpeedRadSec, 0.0001f)

    monitor.stop()
    monitor.stop()
    assertEquals(0f, monitor.gyroAngularSpeedRadSec, 0.0001f)
  }

  @Test
  fun `mediapipe engine handles gpu runtime error fallback cleanly`() {
    val engine = MediaPipeHandEngine()
    assertFalse(engine.isCpuDelegateForcedForTest())
    engine.simulateGpuRuntimeErrorForTest()
    assertTrue("Runtime GPU error must force CPU delegate fallback", engine.isCpuDelegateForcedForTest())
    assertTrue("Runtime GPU fallback flag must be marked pending", engine.hasRuntimeGpuFallbackPendingForTest())
    engine.close()
  }

  @Test
  fun `detector coordinator handles camera yield recovery retries permission revocation and preview queuing`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
    val owner = createOwner()

    try {
      // 1. Recoverable interruption sets Yielded and recovers on OPEN
      DetectorCoordinator.handleCameraStateForTest(
        context,
        owner,
        CameraState.create(
          CameraState.Type.PENDING_OPEN,
          CameraState.StateError.create(CameraState.ERROR_OTHER_RECOVERABLE_ERROR),
        ),
      )
      assertTrue(DetectorCoordinator.isCameraYielded.value)
      assertNotNull(DetectorCoordinator.cameraError.value)

      DetectorCoordinator.handleCameraStateForTest(
        context,
        owner,
        CameraState.create(CameraState.Type.OPEN),
      )
      assertFalse(DetectorCoordinator.isCameraYielded.value)
      assertNull(DetectorCoordinator.cameraError.value)

      // 2. Yielded + attachPreviewSurface defers preview attach
      DetectorCoordinator.simulateYieldedStateForTest(owner, "Cámara ocupada temporalmente")
      DetectorCoordinator.attachPreviewSurface(PreviewView(context).surfaceProvider)
      assertTrue(DetectorCoordinator.pendingPreviewAttachAfterBindForTest())

      // 3. Soft pause survives hardware screen sleep
      DetectorCoordinator.setUserSoftPaused(true)
      DetectorCoordinator.onScreenOffHardwareSleep(context, owner)
      assertTrue(DetectorCoordinator.telemetry.value.isUserSoftPaused)
      assertEquals(PipelineStage.SLEEP_SCREEN_OFF, DetectorCoordinator.telemetry.value.pipelineStage)

      // 4. Camera permission revocation stops retry scheduling immediately
      shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
      DetectorCoordinator.setUserStoppedDetector(false)
      DetectorCoordinator.handleBindFailureForTest(
        context = context,
        lifecycleOwner = owner,
        error = SecurityException("Camera permission revoked"),
        isRecovery = true,
        wasYielded = true,
      )
      assertFalse(DetectorCoordinator.hasPendingCameraRecoveryForTest())
      assertFalse(DetectorCoordinator.isCameraYielded.value)
      assertNotNull(DetectorCoordinator.cameraError.value)
    } finally {
      DetectorCoordinator.attachPreviewSurface(null)
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.unbindCamera(context, owner)
      DetectorCoordinator.reportCameraError(null)
      DetectorCoordinator.shutdown(context)
    }
  }

  @Test
  fun `hand model manager parses md5 header and reports error when device has no active internet`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    HandModelManager.deleteLocalModel(context)

    val fakeConn =
      object : HttpURLConnection(URL("https://example.com/hand_landmarker.task")) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun getHeaderFields(): Map<String, List<String>> =
          mapOf("x-goog-hash" to listOf("crc32c=AAAAAQ==, md5=1B2M2Y8AsgTpgAmY7PhCfg=="))
      }
    assertEquals("1B2M2Y8AsgTpgAmY7PhCfg==", HandModelManager.extractExpectedMd5Header(fakeConn))

    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val activeNetwork = cm.activeNetwork
    if (activeNetwork != null) {
      val offlineCaps =
        ShadowNetworkCapabilities.newInstance().apply {
          shadowOf(this).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
      shadowOf(cm).setNetworkCapabilities(activeNetwork, offlineCaps)
    }

    HandModelManager.modelUrlsOverride = null
    HandModelManager.ensureAutoDownloadStarted(context)
    val deadline = System.currentTimeMillis() + 2000L
    while (HandModelManager.state.value !is HandModelState.Error && System.currentTimeMillis() < deadline) {
      Thread.sleep(25L)
    }
    assertTrue("Expected offline Error state, got ${HandModelManager.state.value}", HandModelManager.state.value is HandModelState.Error)
  }

  @Test
  fun `device action executor buffers events when UI has no collectors and accessibility dispatches minimalist actions`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    DeviceActionExecutor.clearBufferedEventsForTest()
    try {
      DeviceActionExecutor.execute(
        context = context,
        gesture = GestureType.PINCH_TAP,
        gestureLabel = "Menú principal",
        action = DeviceAction.NONE,
        source = DetectionSource.MEDIAPIPE_21,
        confidence = 0.95f,
        hapticEnabled = false,
      )
      val firstDrain = DeviceActionExecutor.drainBufferedEvents()
      assertEquals(1, firstDrain.size)
      assertEquals("Menú principal", firstDrain[0].gestureLabel)
      assertTrue("Second drain must be empty", DeviceActionExecutor.drainBufferedEvents().isEmpty())
    } finally {
      DeviceActionExecutor.clearBufferedEventsForTest()
    }

    val controller = Robolectric.buildService(GestureControlAccessibilityService::class.java).create()
    val service = controller.get()
    try {
      service.onServiceConnectedForTest()
      assertTrue(service.executeAction(DeviceAction.GLOBAL_BACK))
      assertTrue(service.executeAction(DeviceAction.GLOBAL_HOME))
      assertTrue(service.executeAction(DeviceAction.GLOBAL_RECENTS))
      assertTrue(service.executeAction(DeviceAction.TOUCH_SWIPE_LEFT))

      val boundsField =
        GestureControlAccessibilityService::class.java.getDeclaredField("cachedScreenBoundsPx").apply {
          isAccessible = true
        }
      val listenerField =
        GestureControlAccessibilityService::class.java.getDeclaredField("displayListener").apply {
          isAccessible = true
        }
      boundsField.set(service, Rect(0, 0, 1080, 2400))
      val listener = listenerField.get(service) as DisplayManager.DisplayListener
      listener.onDisplayChanged(0)
      assertEquals(null, boundsField.get(service))

      service.onConfigurationChanged(Configuration())
      ShadowSystemClock.advanceBy(Duration.ofMillis(20))
      shadowOf(Looper.getMainLooper()).idle()

      val landscapeSafe =
        service.computeSafeInteractiveBounds(
          rawBounds = Rect(0, 0, 2400, 1080),
          navInsets = Rect(0, 0, 0, 144),
          gestureInsets = Rect(72, 0, 72, 96),
          cutoutInsets = Rect(96, 0, 0, 0),
          density = 3f,
        )
      assertEquals(96, landscapeSafe.left)
      assertEquals(2400 - 72, landscapeSafe.right)
      assertEquals(1080 - 144, landscapeSafe.bottom)
      assertTrue(landscapeSafe.top >= 18)
    } finally {
      service.onUnbind(null)
      controller.destroy()
    }
  }

  @Test
  fun `compose UI verifies CameraHudView minimalist pills and animated action banner`() {
    var currentTelemetry by mutableStateOf(
      DetectorTelemetry(
        activeStaticHandPose = "Palma abierta",
        fingerCount = 5,
      )
    )

    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        CameraHudView(
          isDetectorActive = true,
          hasCameraPermission = true,
          isBackgroundRunning = false,
          telemetry = currentTelemetry,
          cameraError = null,
          allowPreviewAttach = false,
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("hud_status_pill").assertIsDisplayed()
    composeTestRule.onNodeWithText("LISTO").assertIsDisplayed()
    composeTestRule.onNodeWithTag("hud_hand_pill").assertIsDisplayed()
    composeTestRule.onNodeWithText("Palma abierta").assertIsDisplayed()

    // Triggering SWIPE_RIGHT should display action banner "Pasar página"
    currentTelemetry =
      currentTelemetry.copy(
        lastDetectedGesture = GestureType.SWIPE_RIGHT,
        lastDetectionElapsedMs = SystemClock.elapsedRealtime(),
        lastDetectionTimestamp = System.currentTimeMillis(),
      )
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("gesture_trigger_banner").assertIsDisplayed()
    composeTestRule.onNodeWithText("Pasar página").assertIsDisplayed()
  }

  @Test
  fun `compose UI verifies DetectorScreen phone and tablet wide layouts and controls`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

    var retryClicked = false
    var softPauseClicked = false

    composeTestRule.setContent {
      GestoCamTheme(darkTheme = true) {
        DetectorScreen(
          uiState =
            MainUiState(
              isStateHydrated = true,
              isDetectorActive = true,
              handModelState = HandModelState.Error("Sin conexión a Internet"),
            ),
          isWideLayout = true,
          suppressAutoStart = true,
          onStartDetector = {},
          onStopDetector = {},
          onToggleSoftPause = { softPauseClicked = true },
          onToggleBackground = {},
          onDownloadHandModel = { retryClicked = true },
        )
      }
    }
    composeTestRule.waitForIdle()
    composeTestRule.onNodeWithTag("stop_detector_button").assertIsDisplayed()
    composeTestRule.onNodeWithTag("soft_pause_button").assertIsDisplayed().performClick()
    assertTrue(softPauseClicked)

    composeTestRule.onNodeWithTag("nav_tab_auth").performClick()
    composeTestRule.waitForIdle()
    composeTestRule
      .onNodeWithTag("quick_install_21p_button")
      .performScrollTo()
      .assertIsDisplayed()
      .performClick()
    assertTrue(retryClicked)
  }

  @Test
  fun `foreground service handles start screen off and stop and tile service starts listening cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val app = context.applicationContext as Application
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    shadowOf(pm).setIsInteractive(true)
    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    shadowOf(km).setKeyguardLocked(false)

    val serviceController =
      Robolectric.buildService(GestureDetectorService::class.java)
        .create()
        .startCommand(0, 0)
    try {
      assertTrue(DetectorCoordinator.isBackgroundServiceRunning.value)

      context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF).setPackage(context.packageName))
      shadowOf(Looper.getMainLooper()).idle()
      context.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT).setPackage(context.packageName))
      shadowOf(Looper.getMainLooper()).idle()

      val stopIntent =
        Intent(context, GestureDetectorService::class.java).apply {
          action = GestureDetectorService.ACTION_STOP
        }
      val stopController =
        Robolectric.buildService(GestureDetectorService::class.java, stopIntent)
          .create()
          .startCommand(0, 0)
      try {
        assertFalse(DetectorCoordinator.isBackgroundServiceRunning.value)
      } finally {
        stopController.destroy()
      }
    } finally {
      serviceController.destroy()
      shadowOf(Looper.getMainLooper()).idle()
      DetectorCoordinator.setBackgroundServiceRunning(false)
      DetectorCoordinator.shutdown(context)
    }

    val tileController = Robolectric.buildService(GestureTileService::class.java).create()
    tileController.get().onStartListening()
  }
}
