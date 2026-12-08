package com.aistudio.gestocam.vnxrkq

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.NormalizedRect
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.vision.HandPoseAnalysis
import com.aistudio.gestocam.vnxrkq.vision.HybridGestureAnalyzer
import com.aistudio.gestocam.vnxrkq.vision.Landmark3D
import com.aistudio.gestocam.vnxrkq.vision.LowLightController
import com.aistudio.gestocam.vnxrkq.vision.MediaPipeFrameOutput
import com.aistudio.gestocam.vnxrkq.vision.RawGestureDetection
import com.aistudio.gestocam.vnxrkq.vision.SensorFusionMonitor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GestoCamAuditFixesTest {

  private fun mpFrame(
    palm: NormalizedPoint,
    pinchRatio: Float = 0.85f,
    isPinched: Boolean = pinchRatio < 0.34f,
    fingerCount: Int = 5,
    staticPose: GestureType? = null,
    staticPoseLabel: String? = "Palma neutra (lista)",
    airPushDetected: Boolean = false,
    indexTip: NormalizedPoint = palm,
    middleMcp: NormalizedPoint = palm,
    indexStraightnessCos: Float = 1f,
    indexReachRatio: Float = 1.25f,
    isOnlyIndexExtended: Boolean = false,
    isThumbExtended: Boolean = false,
    isTwoFingerWand: Boolean = false,
    isTwoFingerSympathetic: Boolean = false,
    isTwoFingersTogether: Boolean = false,
    twoFingerCenter: NormalizedPoint = palm,
    isFourFingersNoThumb: Boolean = false,
    fourFingerCenter: NormalizedPoint = palm,
    twoFingerSpreadCos: Float = 1f,
    twoFingerSpreadRatio: Float = 1f,
    isOpenPalmNeutral: Boolean = fingerCount >= 4 && !isPinched && isThumbExtended,
    inferenceAgeMs: Long = 0L,
  ): MediaPipeFrameOutput =
    MediaPipeFrameOutput(
      analysis =
        HandPoseAnalysis(
          points21 = List(21) { palm },
          landmarks3d = List(21) { Landmark3D(palm.x, palm.y, 0f) },
          worldLandmarks3d = List(21) { Landmark3D(palm.x, palm.y, 0f) },
          bounds = NormalizedRect(0.25f, 0.25f, 0.75f, 0.75f),
          primaryIndexTip = indexTip,
          indexMcp = palm,
          middleMcp = middleMcp,
          palmCenter = palm,
          twoFingerCenter = twoFingerCenter,
          fourFingerCenter = fourFingerCenter,
          pinchRatio = pinchRatio,
          isPinched = isPinched,
          fingerCount = fingerCount,
          staticPose = staticPose,
          staticPoseLabel = staticPoseLabel,
          wristAngleRad = 0f,
          wristAngleDeg = 0f,
          avgZ = 0f,
          palmSpan = 0.18f,
          indexStraightnessCos = indexStraightnessCos,
          indexReachRatio = indexReachRatio,
          isOnlyIndexExtended = isOnlyIndexExtended,
          isThumbExtended = isThumbExtended,
          isTwoFingerWand = isTwoFingerWand,
          isTwoFingerSympathetic = isTwoFingerSympathetic,
          isTwoFingersTogether = isTwoFingersTogether,
          isFourFingersNoThumb = isFourFingersNoThumb,
          twoFingerSpreadCos = twoFingerSpreadCos,
          twoFingerSpreadRatio = twoFingerSpreadRatio,
          isOpenPalmNeutral = isOpenPalmNeutral,
        ),
      secondaryHandPoints = emptyList(),
      handsDetectedCount = 1,
      primaryHandSide = "Der.",
      airPushDetected = airPushDetected,
      bimanualGesture = null,
      inferenceAgeMs = inferenceAgeMs,
    )

  private fun createAnalyzer(
    context: Context,
    settingsProvider: () -> CalibrationSettings = { CalibrationSettings.minimalistDefaults() },
    actionForGestureProvider: (GestureType) -> DeviceAction = {
      GesturePreferencesRepository.defaultActionFor(it)
    },
    onGestureDetected: (RawGestureDetection) -> Unit = {},
    onWandClick: (NormalizedPoint) -> Unit = {},
    onWandCursorUpdate: (com.aistudio.gestocam.vnxrkq.vision.WandCursorUpdate) -> Unit = {},
  ): HybridGestureAnalyzer =
    HybridGestureAnalyzer(
      context = context,
      sensorFusion = SensorFusionMonitor(context),
      lowLightController = LowLightController(),
      settingsProvider = settingsProvider,
      actionForGestureProvider = actionForGestureProvider,
      onTelemetry = {},
      onGestureDetected = onGestureDetected,
      onLuminanceSampled = {},
      onWandClick = onWandClick,
      onWandCursorUpdate = onWandCursorUpdate,
    )

  @Test
  fun `detector coordinator shutdown preserves auto start flag while explicit user stop persists`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    try {
      DetectorCoordinator.setUserStoppedDetector(false)
      DetectorCoordinator.shutdown(context)
      assertFalse(
        "Closing MainActivity without explicit user stop must NOT disable auto-start on reopen",
        DetectorCoordinator.userStoppedDetector.value,
      )

      DetectorCoordinator.setUserStoppedDetector(true)
      assertTrue(DetectorCoordinator.userStoppedDetector.value)
    } finally {
      DetectorCoordinator.setSuppressForegroundRebind(false)
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.shutdown(context)
    }
  }

  @Test
  fun `transient miss under 160ms preserves 21-point skeleton and hold progress while prolonged miss clears`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val settings = CalibrationSettings.minimalistDefaults().copy(holdDurationMs = 500)
    val analyzer = createAnalyzer(context = context, settingsProvider = { settings })

    try {
      // Pass 220ms entry gate with neutral palm, then hold FIST_GRAB stationary to accumulate progress
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.45f)), settings, nowMs = 1000L)
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.50f, 0.45f), fingerCount = 0, staticPose = GestureType.FIST_GRAB, staticPoseLabel = "Puño cerrado"),
        settings,
        nowMs = 1240L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.502f, 0.451f), fingerCount = 0, staticPose = GestureType.FIST_GRAB, staticPoseLabel = "Puño cerrado"),
        settings,
        nowMs = 1520L,
      )
      val beforeMiss = analyzer.telemetrySnapshotForTest()
      assertEquals(21, beforeMiss.handPoints.size)
      assertTrue("Hold progress should build above 0.4 before miss", beforeMiss.holdProgress > 0.4f)

      // Brief 50ms miss (< 160ms grace window) preserves skeleton & hold progress
      analyzer.handleMediaPipeMissForTest(nowMs = 1570L)
      val duringBriefMiss = analyzer.telemetrySnapshotForTest()
      assertEquals(21, duringBriefMiss.handPoints.size)
      assertEquals(beforeMiss.holdProgress, duringBriefMiss.holdProgress, 0.001f)
      assertNull(duringBriefMiss.activeStaticHandPose)

      // Prolonged 230ms miss (>= 160ms grace window) clears skeleton and hold progress
      analyzer.handleMediaPipeMissForTest(nowMs = 1800L)
      val afterProlongedMiss = analyzer.telemetrySnapshotForTest()
      assertTrue("Prolonged miss >= 160ms must clear handPoints", afterProlongedMiss.handPoints.isEmpty())
      assertEquals(0f, afterProlongedMiss.holdProgress, 0.001f)
      assertNull(afterProlongedMiss.fingerCount)
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `entry gate and shape transition guard block phantom swipes and pose dwell fires once per hold`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val detected = mutableListOf<GestureType>()
    val settings = CalibrationSettings.minimalistDefaults().copy(cooldownMs = 150, holdDurationMs = 340)
    val analyzer =
      createAnalyzer(
        context = context,
        settingsProvider = { settings },
        onGestureDetected = { detected.add(it.gesture) },
      )

    try {
      // 1. Hand enters moving right within 220ms entry gate -> zero phantom swipe
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.20f, 0.45f)), settings, nowMs = 1000L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.45f, 0.45f)), settings, nowMs = 1070L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.72f, 0.45f)), settings, nowMs = 1140L)
      assertTrue("Swipes inside 220ms entry gate must be blocked: $detected", detected.isEmpty())

      // 2. Shape transition (open palm -> fist) blocks swipes for 380ms
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.30f, 0.45f), fingerCount = 5), settings, nowMs = 1500L)
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.30f, 0.45f), fingerCount = 0, staticPose = GestureType.FIST_GRAB),
        settings,
        nowMs = 1600L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.55f, 0.45f), fingerCount = 0, staticPose = GestureType.FIST_GRAB),
        settings,
        nowMs = 1680L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.80f, 0.45f), fingerCount = 0, staticPose = GestureType.FIST_GRAB),
        settings,
        nowMs = 1760L,
      )
      assertTrue("Swipe right after finger shape change must be blocked: $detected", detected.isEmpty())

      // 3. Holding FIST_GRAB steady for >= 340ms fires ONCE per hold
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.50f, 0.45f), fingerCount = 0, staticPose = GestureType.FIST_GRAB),
        settings,
        nowMs = 2200L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.502f, 0.451f), fingerCount = 0, staticPose = GestureType.FIST_GRAB),
        settings,
        nowMs = 2560L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.503f, 0.451f), fingerCount = 0, staticPose = GestureType.FIST_GRAB),
        settings,
        nowMs = 3100L,
      )
      assertEquals(listOf(GestureType.FIST_GRAB), detected)
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `minimalist analyzer ignores vertical lifts and open palm rest while firing all 5 orthogonal gestures cleanly`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val detected = mutableListOf<GestureType>()
    val settings = CalibrationSettings.minimalistDefaults().copy(cooldownMs = 200, holdDurationMs = 340)
    val analyzer =
      createAnalyzer(
        context = context,
        settingsProvider = { settings },
        onGestureDetected = { detected.add(it.gesture) },
      )

    try {
      // Entry settle past 220ms
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.82f)), settings, nowMs = 800L)

      // 1. Raising hand vertically from chest toward face -> zero phantom vertical swipes
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.78f)), settings, nowMs = 1050L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.54f)), settings, nowMs = 1130L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.28f)), settings, nowMs = 1210L)
      assertTrue("Vertical hand lift must not trigger SWIPE_UP/DOWN, got=$detected", detected.isEmpty())

      // Open palm (thumb extended) held steady OR sweeping horizontally -> safe neutral standby, NEVER fires actions
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.20f, 0.45f), fingerCount = 5, staticPose = null, isThumbExtended = true), settings, nowMs = 1500L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.45f), fingerCount = 5, staticPose = null, isThumbExtended = true), settings, nowMs = 1580L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.82f, 0.45f), fingerCount = 5, staticPose = null, isThumbExtended = true), settings, nowMs = 1660L)
      analyzer.handleMediaPipeOutputForTest(mpFrame(NormalizedPoint(0.50f, 0.45f), fingerCount = 5, staticPose = null, isThumbExtended = true), settings, nowMs = 2200L)
      assertTrue("Neutral open palm must never fire an action or swipe: $detected", detected.isEmpty())

      // 2. Two fingers together no longer triggers swipes; 4 fingers (no thumb) held still NEVER triggers, moving right -> SWIPE_RIGHT
      val fourFingersStill =
        mpFrame(
          palm = NormalizedPoint(0.42f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.20f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        )
      analyzer.handleMediaPipeOutputForTest(fourFingersStill, settings, nowMs = 2300L)
      analyzer.handleMediaPipeOutputForTest(fourFingersStill, settings, nowMs = 2660L)
      assertTrue("Four fingers held still must never fire a gesture: $detected", detected.isEmpty())

      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.42f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.20f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 2700L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.48f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.46f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 2780L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.54f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.74f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 2860L,
      )
      assertEquals(listOf(GestureType.SWIPE_RIGHT), detected)

      // 3. Move 4 fingers (no thumb) left after refractory -> SWIPE_LEFT
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.60f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.80f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 3900L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.50f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.54f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 3980L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.40f, 0.45f),
          fingerCount = 4,
          staticPose = null,
          staticPoseLabel = "Cuatro dedos (← →)",
          isFourFingersNoThumb = true,
          fourFingerCenter = NormalizedPoint(0.26f, 0.35f),
          isThumbExtended = false,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 4060L,
      )
      assertEquals(listOf(GestureType.SWIPE_RIGHT, GestureType.SWIPE_LEFT), detected)

      // 4. Peace V (spread fingers) dwell -> PEACE_V
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          NormalizedPoint(0.50f, 0.45f),
          fingerCount = 2,
          staticPose = GestureType.PEACE_V,
          staticPoseLabel = "Dos dedos (V)",
          twoFingerSpreadRatio = 2.4f,
          twoFingerSpreadCos = 0.86f,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 5000L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          NormalizedPoint(0.502f, 0.451f),
          fingerCount = 2,
          staticPose = GestureType.PEACE_V,
          staticPoseLabel = "Dos dedos (V)",
          twoFingerSpreadRatio = 2.4f,
          twoFingerSpreadCos = 0.86f,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 5380L,
      )
      assertEquals(
        listOf(GestureType.SWIPE_RIGHT, GestureType.SWIPE_LEFT, GestureType.PEACE_V),
        detected,
      )

      // 5. Three fingers dwell -> THREE_FINGERS
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.50f, 0.45f), fingerCount = 3, staticPose = GestureType.THREE_FINGERS, staticPoseLabel = "Tres dedos"),
        settings,
        nowMs = 5800L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.502f, 0.451f), fingerCount = 3, staticPose = GestureType.THREE_FINGERS, staticPoseLabel = "Tres dedos"),
        settings,
        nowMs = 6180L,
      )

      // 6. Fist dwell -> FIST_GRAB
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.50f, 0.45f), fingerCount = 0, staticPose = GestureType.FIST_GRAB, staticPoseLabel = "Puño cerrado"),
        settings,
        nowMs = 6600L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.502f, 0.451f), fingerCount = 0, staticPose = GestureType.FIST_GRAB, staticPoseLabel = "Puño cerrado"),
        settings,
        nowMs = 6980L,
      )
      assertEquals(
        listOf(
          GestureType.SWIPE_RIGHT,
          GestureType.SWIPE_LEFT,
          GestureType.PEACE_V,
          GestureType.THREE_FINGERS,
          GestureType.FIST_GRAB,
        ),
        detected,
      )
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `preferences repository locks mappings to the 5 minimalist gestures and mediapipe defaults`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      repo.resetDefaults()

      val cal = repo.calibrationFlow.first()
      assertEquals(CalibrationSettings.minimalistDefaults(), cal)
      assertTrue(cal.enableMediaPipeEngine)
      assertFalse(cal.enablePoseEngine)
      assertFalse(cal.enableFaceEngine)
      assertFalse(cal.enableOpticalEngine)
      assertFalse(cal.enableYuvSegmentation)
      assertFalse(cal.enableTemporalClassifier)
      assertFalse(cal.enableBimanualGestures)

      repo.updateCalibration {
        it.copy(
          sensitivity = 0.82f,
          cooldownMs = 700,
          wandPointerMode = WandPointerMode.ALWAYS_ON,
          enablePoseEngine = true,
          enableFaceEngine = true,
        )
      }
      val updated = repo.calibrationFlow.first()
      assertEquals(0.82f, updated.sensitivity, 0.001f)
      assertEquals(700, updated.cooldownMs)
      assertEquals(WandPointerMode.ALWAYS_ON, updated.wandPointerMode)
      assertFalse(updated.enablePoseEngine)
      assertFalse(updated.enableFaceEngine)

      repo.setWandPointerMode(WandPointerMode.OFF)
      assertEquals(WandPointerMode.OFF, repo.calibrationFlow.first().wandPointerMode)
      repo.resetDefaults()

      val mappings = repo.mappingsFlow.first()
      assertEquals(5, mappings.size)
      val byGesture = mappings.associateBy { it.gesture }
      assertEquals(DeviceAction.TOUCH_SWIPE_LEFT, byGesture[GestureType.SWIPE_RIGHT]?.action)
      assertEquals(DeviceAction.GLOBAL_BACK, byGesture[GestureType.SWIPE_LEFT]?.action)
      assertEquals(DeviceAction.GLOBAL_HOME, byGesture[GestureType.PEACE_V]?.action)
      assertEquals(DeviceAction.GLOBAL_RECENTS, byGesture[GestureType.THREE_FINGERS]?.action)
      assertEquals(DeviceAction.MEDIA_PLAY_PAUSE, byGesture[GestureType.FIST_GRAB]?.action)
    }

  @Test
  fun `main viewmodel treats accessibility as disabled when settings flag is true but service is disconnected`() {
    val app = ApplicationProvider.getApplicationContext<Context>().applicationContext as android.app.Application
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride = emptyList()
    val component =
      android.content.ComponentName(
          context,
          com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService::class.java,
        )
        .flattenToString()
    android.provider.Settings.Secure.putString(
      context.contentResolver,
      android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
      component,
    )
    val vmStore = androidx.lifecycle.ViewModelStore()
    val viewModel =
      androidx.lifecycle.ViewModelProvider(
        vmStore,
        androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(app),
      )[com.aistudio.gestocam.vnxrkq.ui.MainViewModel::class.java]
    try {
      viewModel.refreshAccessibilityStatus()
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      assertTrue(viewModel.uiState.value.isAccessibilitySettingEnabled)
      assertFalse(viewModel.uiState.value.isAccessibilityConnected)
      assertFalse(
        "Accessibility must NOT show ready while service instance is disconnected",
        viewModel.uiState.value.isAccessibilityEnabled,
      )
    } finally {
      android.provider.Settings.Secure.putString(
        context.contentResolver,
        android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        "",
      )
      vmStore.clear()
      DetectorCoordinator.shutdown(context)
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride = null
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
    }
  }

  @Test
  fun `hybrid wand mode suppresses FIST_GRAB and swipes while aiming and clicking with two fingers`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val detected = mutableListOf<GestureType>()
    val wandClicks = mutableListOf<NormalizedPoint>()
    val settings =
      CalibrationSettings.minimalistDefaults().copy(
        wandPointerMode = WandPointerMode.AUTO_WAND,
        cooldownMs = 150,
        holdDurationMs = 340,
      )
    val analyzer =
      createAnalyzer(
        context = context,
        settingsProvider = { settings },
        onGestureDetected = { detected.add(it.gesture) },
        onWandClick = { wandClicks.add(it) },
      )

    try {
      // Hold only index steady past 360ms to arm wand mode
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.50f, 0.55f),
          fingerCount = 1,
          indexTip = NormalizedPoint(0.50f, 0.42f),
          isOnlyIndexExtended = true,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 1000L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.50f, 0.55f),
          fingerCount = 1,
          indexTip = NormalizedPoint(0.50f, 0.42f),
          isOnlyIndexExtended = true,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 1400L,
      )
      assertTrue(analyzer.telemetrySnapshotForTest().isWandActive)

      // Lift middle finger stuck next to index (resembles PEACE_V) followed by drop back to 1 finger -> ONLY Wand click, ZERO PEACE_V!
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.55f, 0.55f),
          fingerCount = 2,
          staticPose = GestureType.PEACE_V,
          staticPoseLabel = "Dos dedos (V)",
          indexTip = NormalizedPoint(0.55f, 0.43f),
          isOnlyIndexExtended = false,
          isTwoFingerWand = true,
          twoFingerSpreadCos = 0.985f,
          twoFingerSpreadRatio = 1.18f,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 1480L,
      )
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(
          palm = NormalizedPoint(0.55f, 0.55f),
          fingerCount = 1,
          staticPose = null,
          staticPoseLabel = "Índice (varita)",
          indexTip = NormalizedPoint(0.55f, 0.42f),
          indexStraightnessCos = 0.94f,
          indexReachRatio = 1.28f,
          isOnlyIndexExtended = true,
          isOpenPalmNeutral = false,
        ),
        settings,
        nowMs = 1540L,
      )
      assertEquals(1, wandClicks.size)
      assertTrue("Two-finger wand click must NEVER emit PEACE_V or FIST_GRAB: $detected", detected.isEmpty())

      // Stop showing wand finger (closed fist held >= 1000ms) -> auto-exits AUTO_WAND & re-enables Plan A FIST_GRAB
      val fistFrame =
        mpFrame(
          palm = NormalizedPoint(0.55f, 0.55f),
          fingerCount = 0,
          staticPose = GestureType.FIST_GRAB,
          staticPoseLabel = "Puño cerrado",
          isOnlyIndexExtended = false,
          isTwoFingerWand = false,
          isOpenPalmNeutral = false,
        )
      analyzer.handleMediaPipeOutputForTest(fistFrame, settings, nowMs = 1800L)
      analyzer.handleMediaPipeOutputForTest(fistFrame, settings, nowMs = 2850L)
      assertFalse("1s without wand posture must automatically exit AUTO_WAND", analyzer.telemetrySnapshotForTest().isWandActive)
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `wand pointer fsm holds pending state cleanly and recovers from brief lost-pose glitches`() {
    val fsm = com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm()
    fun input(
      tipX: Float = 0.50f,
      onlyIndex: Boolean = true,
      twoFinger: Boolean = false,
      spreadCos: Float = 1f,
      spreadRatio: Float = 1f,
    ) =
      com.aistudio.gestocam.vnxrkq.vision.WandPointerInput(
        indexTipX = tipX,
        indexTipY = 0.48f,
        indexMcpX = 0.50f,
        indexMcpY = 0.58f,
        middleMcpX = 0.54f,
        middleMcpY = 0.58f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.2f,
        isOnlyIndexExtended = onlyIndex,
        isTwoFingerWand = twoFinger,
        twoFingerSpreadCos = spreadCos,
        twoFingerSpreadRatio = spreadRatio,
        isOpenPalmNeutral = false,
        palmVelocity = 0.1f,
      )

    fsm.update(input(), WandPointerMode.ALWAYS_ON, 850L)
    fsm.update(input(), WandPointerMode.ALWAYS_ON, 1000L)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm.State.AIMING_ARMED, fsm.currentState())

    val locked =
      fsm.update(
        input(tipX = 0.62f, onlyIndex = false, twoFinger = true, spreadCos = 0.99f, spreadRatio = 1.15f),
        WandPointerMode.ALWAYS_ON,
        1050L,
      )
    assertTrue(locked.isClickLocked)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm.State.TWO_FINGER_PENDING, fsm.currentState())

    // Losing pose for > 90ms aborts pending cleanly back to AIMING_ARMED without stray click
    fsm.update(input(onlyIndex = false, twoFinger = false), WandPointerMode.ALWAYS_ON, 1080L)
    val aborted = fsm.update(input(onlyIndex = false, twoFinger = false), WandPointerMode.ALWAYS_ON, 1180L)
    assertFalse(aborted.isClickLocked)
    assertNull(aborted.clickTriggeredAt)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm.State.AIMING_ARMED, fsm.currentState())
  }

  @Test
  fun `hybrid analyzer updateWandMode OFF synchronously resets active wand cursor telemetry`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val settings = CalibrationSettings.minimalistDefaults().copy(wandPointerMode = WandPointerMode.ALWAYS_ON)
    val analyzer = createAnalyzer(context = context, settingsProvider = { settings })

    try {
      val primeFrame =
        mpFrame(
          palm = NormalizedPoint(0.50f, 0.55f),
          fingerCount = 1,
          indexTip = NormalizedPoint(0.50f, 0.42f),
          isOnlyIndexExtended = true,
          isOpenPalmNeutral = false,
        )
      analyzer.handleMediaPipeOutputForTest(primeFrame, settings, nowMs = 850L)
      analyzer.handleMediaPipeOutputForTest(primeFrame, settings, nowMs = 1000L)
      assertTrue(analyzer.telemetrySnapshotForTest().isWandActive)
      assertTrue(analyzer.telemetrySnapshotForTest().pointerPosition != null)

      analyzer.updateWandMode(WandPointerMode.OFF)
      val afterOff = analyzer.telemetrySnapshotForTest()
      assertEquals(WandPointerMode.OFF, afterOff.wandMode)
      assertFalse(afterOff.isWandActive)
      assertNull(afterOff.pointerPosition)
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `wand pointer fsm ignores 1-frame thumb glitch and does not pollute click cooldown on aborted open-palm transition`() {
    val fsm = com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm()
    fun input(
      onlyIndex: Boolean = true,
      twoFinger: Boolean = false,
      thumbExtended: Boolean = false,
      openPalmNeutral: Boolean = false,
    ) =
      com.aistudio.gestocam.vnxrkq.vision.WandPointerInput(
        indexTipX = 0.50f,
        indexTipY = 0.48f,
        indexMcpX = 0.50f,
        indexMcpY = 0.58f,
        middleMcpX = 0.54f,
        middleMcpY = 0.58f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.2f,
        isOnlyIndexExtended = onlyIndex,
        isThumbExtended = thumbExtended,
        isTwoFingerWand = twoFinger,
        isOpenPalmNeutral = openPalmNeutral,
        palmVelocity = 0.05f,
      )

    // Arm wand
    fsm.update(input(), WandPointerMode.ALWAYS_ON, 1000L)
    fsm.update(input(), WandPointerMode.ALWAYS_ON, 1120L)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm.State.AIMING_ARMED, fsm.currentState())

    // 1-frame thumb glitch on lift -> settles to 2 fingers (thumb folded) -> drops back to 1 finger -> click STILL fires
    fsm.update(input(onlyIndex = false, twoFinger = true, thumbExtended = true), WandPointerMode.ALWAYS_ON, 1200L)
    fsm.update(input(onlyIndex = false, twoFinger = true, thumbExtended = false), WandPointerMode.ALWAYS_ON, 1216L)
    val clickAfterGlitch = fsm.update(input(onlyIndex = true, twoFinger = false), WandPointerMode.ALWAYS_ON, 1236L)
    assertTrue("Single-frame thumb glitch must not cancel click", clickAfterGlitch.clickTriggeredAt != null)

    // After 150ms cooldown, multi-frame open-palm transition aborted back to 1 finger must NOT click AND must NOT set fake click cooldown
    fsm.update(input(onlyIndex = false, twoFinger = true), WandPointerMode.ALWAYS_ON, 1440L)
    fsm.update(input(onlyIndex = false, openPalmNeutral = true), WandPointerMode.ALWAYS_ON, 1455L)
    fsm.update(input(onlyIndex = false, openPalmNeutral = true), WandPointerMode.ALWAYS_ON, 1470L)
    val abortedDrag = fsm.update(input(onlyIndex = true, twoFinger = false), WandPointerMode.ALWAYS_ON, 1475L)
    assertNull("Aborted open-palm drag should not fire click", abortedDrag.clickTriggeredAt)

    // Next immediate two-finger click 15ms later succeeds without spurious cooldown block
    fsm.update(input(onlyIndex = false, twoFinger = true, thumbExtended = false), WandPointerMode.ALWAYS_ON, 1490L)
    val immediateClick = fsm.update(input(onlyIndex = true, twoFinger = false), WandPointerMode.ALWAYS_ON, 1510L)
    assertTrue("Aborted open-palm pose must not pollute click cooldown", immediateClick.clickTriggeredAt != null)
  }

  @Test
  fun `hybrid analyzer emits direct wand cursor updates on frame completion and hides on OFF`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val cursorUpdates = mutableListOf<com.aistudio.gestocam.vnxrkq.vision.WandCursorUpdate>()
    val settings = CalibrationSettings.minimalistDefaults().copy(wandPointerMode = WandPointerMode.ALWAYS_ON)
    val analyzer =
      createAnalyzer(
        context = context,
        settingsProvider = { settings },
        onWandCursorUpdate = { cursorUpdates.add(it) },
      )

    try {
      val aimFrame =
        mpFrame(
          palm = NormalizedPoint(0.50f, 0.55f),
          fingerCount = 1,
          indexTip = NormalizedPoint(0.52f, 0.42f),
          isOnlyIndexExtended = true,
          isOpenPalmNeutral = false,
        )
      analyzer.handleMediaPipeOutputForTest(aimFrame, settings, nowMs = 850L)
      analyzer.handleMediaPipeOutputForTest(aimFrame, settings, nowMs = 1000L)
      assertTrue("Direct wand cursor update should emit visible=true once armed", cursorUpdates.any { it.visible })

      analyzer.updateWandMode(WandPointerMode.OFF)
      assertFalse("Turning Wand OFF must emit visible=false directly", cursorUpdates.last().visible)
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `accessibility dispatch never blocks off-main thread, gates ripple on acceptance, and reports cancellation`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val controller =
      org.robolectric.Robolectric.buildService(
        com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService::class.java
      ).create()
    val service = controller.get()
    com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()

    try {
      service.onServiceConnectedForTest()

      // 1. Rejection on dispatchGesture prevents premature ripple and emits REJECTED without false positive
      val rippleCount = java.util.concurrent.atomic.AtomicInteger(0)
      var capturedCallback: android.accessibilityservice.AccessibilityService.GestureResultCallback? = null
      service.testDispatchOverride = { _, cb, _ ->
        capturedCallback = cb
        false
      }
      val rejectOutcomes = mutableListOf<com.aistudio.gestocam.vnxrkq.model.ActionDispatchOutcome>()
      val rejectEvent =
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandTap(
          context = context,
          normX = 0.5f,
          normY = 0.5f,
          hapticEnabled = false,
        )
      assertFalse(rejectEvent.executedGlobally)
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.REJECTED,
        rejectEvent.lifecycleState,
      )
      assertTrue(
        com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService.lastDispatchError.value != null
      )

      // Direct dispatcher ripple check when rejected vs accepted
      val dispatcher =
        com.aistudio.gestocam.vnxrkq.service.AccessibilityGestureDispatcher(
          mainHandler = android.os.Handler(android.os.Looper.getMainLooper()),
          isConnectedHost = { true },
          isInteractiveHost = { true },
          screenBoundsProvider = { android.graphics.Rect(0, 0, 1080, 2400) },
          safeInteractiveBoundsProvider = { android.graphics.Rect(60, 40, 1020, 2240) },
          performGlobalActionDelegate = { false },
          dispatchGestureDelegate = { _, _, _ -> false },
          onTriggerClickRipple = { _, _ -> rippleCount.incrementAndGet() },
          onDispatchErrorChanged = {},
        )
      assertFalse(dispatcher.dispatchWandTap(0.5f, 0.5f) { rejectOutcomes.add(it) })
      assertEquals(0, rippleCount.get())
      assertEquals(
        listOf(com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.REJECTED),
        rejectOutcomes.map { it.state },
      )

      // 2. Off-main dispatch returns immediately (non-blocking QUEUED) and resolves ACCEPTED -> CANCELLED on Main
      com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()
      service.testDispatchOverride = { _, cb, _ ->
        capturedCallback = cb
        true
      }
      val workerElapsedMs = java.util.concurrent.atomic.AtomicLong(-1L)
      val workerEvent =
        java.util.concurrent.atomic.AtomicReference<com.aistudio.gestocam.vnxrkq.model.GestureEvent?>(
          null
        )
      val workerLatch = java.util.concurrent.CountDownLatch(1)
      val bgThread =
        Thread {
          val t0 = System.nanoTime()
          workerEvent.set(
            com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.execute(
              context = context,
              gesture = GestureType.SWIPE_RIGHT,
              action = DeviceAction.TOUCH_SWIPE_LEFT,
              source = com.aistudio.gestocam.vnxrkq.model.DetectionSource.MEDIAPIPE_21,
              confidence = 0.95f,
              hapticEnabled = false,
            )
          )
          workerElapsedMs.set((System.nanoTime() - t0) / 1_000_000L)
          workerLatch.countDown()
        }
      bgThread.start()
      assertTrue(workerLatch.await(1500L, java.util.concurrent.TimeUnit.MILLISECONDS))
      assertTrue(
        "Off-main action dispatch must never block analyzer thread (elapsed=${workerElapsedMs.get()}ms)",
        workerElapsedMs.get() < 150L,
      )
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.QUEUED,
        workerEvent.get()?.lifecycleState,
      )
      assertFalse(workerEvent.get()!!.executedGlobally)
      val queuedCorrId = workerEvent.get()!!.correlationId
      assertTrue("QUEUED event must carry positive correlationId", queuedCorrId > 0L)

      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
      val acceptedEvents = com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()
      assertEquals(1, acceptedEvents.size)
      assertFalse("ACCEPTED is non-terminal and must have executedGlobally=false", acceptedEvents[0].executedGlobally)
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.ACCEPTED,
        acceptedEvents[0].lifecycleState,
      )
      assertEquals(queuedCorrId, acceptedEvents[0].correlationId)

      // Simulate OS gesture cancellation -> must update lastDispatchError and emit CANCELLED event
      capturedCallback?.onCancelled(null)
      val cancelEvents = com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()
      assertEquals(1, cancelEvents.size)
      assertFalse(cancelEvents[0].executedGlobally)
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.CANCELLED,
        cancelEvents[0].lifecycleState,
      )
      assertEquals(queuedCorrId, cancelEvents[0].correlationId)
      assertTrue(
        com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService.lastDispatchError.value != null
      )
    } finally {
      service.testDispatchOverride = null
      com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()
      service.onUnbind(null)
      controller.destroy()
    }
  }

  @Test
  fun `kalman gating disables roi prediction and computes finite difference velocity when enableKalmanRoi is false`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    var activeSettings = CalibrationSettings.minimalistDefaults().copy(enableKalmanRoi = true)
    val analyzer = createAnalyzer(context = context, settingsProvider = { activeSettings })

    try {
      val f1 = mpFrame(NormalizedPoint(0.30f, 0.50f))
      val f2 = mpFrame(NormalizedPoint(0.45f, 0.50f))

      analyzer.handleMediaPipeOutputForTest(f1, activeSettings, nowMs = 1000L)
      analyzer.handleMediaPipeOutputForTest(f2, activeSettings, nowMs = 1100L)
      assertTrue(analyzer.isKalmanTrackingActiveForTest())
      assertTrue(analyzer.latestPredictedRoiForTest() != null)
      assertTrue(analyzer.telemetrySnapshotForTest().peakVelocity > 0f)

      // Toggle enableKalmanRoi = false -> resets Kalman state, sets predictedRoi = null, uses finite diff velocity
      activeSettings = activeSettings.copy(enableKalmanRoi = false)
      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.50f, 0.50f)),
        activeSettings,
        nowMs = 1200L,
      )
      assertFalse(analyzer.isKalmanTrackingActiveForTest())
      assertNull(analyzer.latestPredictedRoiForTest())

      analyzer.handleMediaPipeOutputForTest(
        mpFrame(NormalizedPoint(0.60f, 0.50f)),
        activeSettings,
        nowMs = 1300L,
      )
      assertFalse(analyzer.isKalmanTrackingActiveForTest())
      assertNull(analyzer.latestPredictedRoiForTest())
      assertEquals(1.0f, analyzer.telemetrySnapshotForTest().peakVelocity, 0.15f)
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `bimanual gestures flag propagates secondary hand telemetry and emits mapped bimanual events`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val detected = mutableListOf<RawGestureDetection>()
    val bimanualSettings =
      CalibrationSettings.minimalistDefaults().copy(
        enableBimanualGestures = true,
        cooldownMs = 150,
      )
    val customActionMap: (GestureType) -> DeviceAction = { gesture ->
      when (gesture) {
        GestureType.BIMANUAL_SPREAD -> DeviceAction.VOLUME_UP
        else -> GesturePreferencesRepository.defaultActionFor(gesture)
      }
    }
    val analyzer =
      createAnalyzer(
        context = context,
        settingsProvider = { bimanualSettings },
        actionForGestureProvider = customActionMap,
        onGestureDetected = { detected.add(it) },
      )

    try {
      val secondaryPts = List(21) { NormalizedPoint(0.75f, 0.45f) }
      val base = mpFrame(NormalizedPoint(0.25f, 0.45f))
      val frameWithTwoHands =
        base.copy(
          secondaryHandPoints = secondaryPts,
          handsDetectedCount = 2,
          bimanualGesture = GestureType.BIMANUAL_SPREAD,
        )

      analyzer.handleMediaPipeOutputForTest(frameWithTwoHands, bimanualSettings, nowMs = 2000L)
      val snap = analyzer.telemetrySnapshotForTest()
      assertEquals(2, snap.handsDetectedCount)
      assertEquals(21, snap.secondaryHandPoints.size)
      assertEquals(1, detected.size)
      assertEquals(GestureType.BIMANUAL_SPREAD, detected[0].gesture)
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.DetectionSource.BIMANUAL_21,
        detected[0].source,
      )
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `wifi only model download waits in WaitingWifi on metered data, persists preference, and downloads on cellular bypass`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.setWifiOnlyPolicy(context, true)

      val payload = ByteArray(120_000).apply {
        this[0] = 0x18
        this[4] = 'T'.code.toByte()
        this[5] = 'F'.code.toByte()
        this[6] = 'L'.code.toByte()
        this[7] = '3'.code.toByte()
      }
      val crc = java.util.zip.CRC32().apply { update(payload) }.value
      val zipBaos = java.io.ByteArrayOutputStream()
      java.util.zip.ZipOutputStream(zipBaos).use { zos ->
        val entry =
          java.util.zip.ZipEntry("hand_detector.tflite").apply {
            method = java.util.zip.ZipEntry.STORED
            size = payload.size.toLong()
            compressedSize = payload.size.toLong()
            this.crc = crc
          }
        zos.putNextEntry(entry)
        zos.write(payload)
        zos.closeEntry()
      }
      val zipBytes = zipBaos.toByteArray()
      val server = java.net.ServerSocket(0)
      val serverThread =
        kotlin.concurrent.thread(start = true) {
          runCatching {
            server.accept().use { socket ->
              val reader = socket.getInputStream().bufferedReader()
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
              }
              val headers =
                "HTTP/1.1 200 OK\r\n" +
                  "Content-Type: application/octet-stream\r\n" +
                  "Content-Length: ${zipBytes.size}\r\n" +
                  "Connection: close\r\n\r\n"
              socket.getOutputStream().apply {
                write(headers.toByteArray(Charsets.US_ASCII))
                write(zipBytes)
                flush()
              }
            }
          }
        }

      try {
        repo.setWifiOnlyModelDownload(true)
        assertTrue(repo.calibrationFlow.first().wifiOnlyModelDownload)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        cm.activeNetwork?.let { net ->
          val cellularCaps =
            org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().apply {
              org.robolectric.Shadows.shadowOf(this)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
              org.robolectric.Shadows.shadowOf(this)
                .removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
          org.robolectric.Shadows.shadowOf(cm).setNetworkCapabilities(net, cellularCaps)
        }

        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride =
          listOf("http://127.0.0.1:${server.localPort}/hand_landmarker.task")

        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.downloadOfficialModel(
          context = context,
          forceRestart = true,
          bypassWifiOnly = false,
        )
        assertEquals(
          com.aistudio.gestocam.vnxrkq.vision.HandModelState.WaitingWifi,
          com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value,
        )

        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.downloadOfficialModel(
          context = context,
          forceRestart = true,
          bypassWifiOnly = true,
        )
        assertTrue(
          com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value is
            com.aistudio.gestocam.vnxrkq.vision.HandModelState.Ready,
        )
      } finally {
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.setWifiOnlyPolicy(context, false)
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride = null
        runCatching { server.close() }
        serverThread.join(1000L)
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
        repo.resetDefaults()
      }
    }

  private fun buildValidTaskZipBytes(fillByte: Byte = 0x18): ByteArray {
    val payload =
      ByteArray(120_000).apply {
        this[0] = fillByte
        this[4] = 'T'.code.toByte()
        this[5] = 'F'.code.toByte()
        this[6] = 'L'.code.toByte()
        this[7] = '3'.code.toByte()
      }
    val crc = java.util.zip.CRC32().apply { update(payload) }.value
    val zipBaos = java.io.ByteArrayOutputStream()
    java.util.zip.ZipOutputStream(zipBaos).use { zos ->
      val entry =
        java.util.zip.ZipEntry("hand_detector.tflite").apply {
          method = java.util.zip.ZipEntry.STORED
          size = payload.size.toLong()
          compressedSize = payload.size.toLong()
          this.crc = crc
        }
      zos.putNextEntry(entry)
      zos.write(payload)
      zos.closeEntry()
    }
    return zipBaos.toByteArray()
  }

  @Test
  fun `mediapipe engine holds image leases across live stream error until native close barrier completes`() {
    val engine = com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine()
    val events = java.util.Collections.synchronizedList(mutableListOf<String>())
    try {
      engine.injectInFlightAndCloseBarrierForTest(
        timestamps = listOf(100L, 200L),
        onImageReleased = { ts -> events.add("released:$ts") },
        onComplete = { ts -> events.add("complete:$ts") },
        nativeCloseHook = { events.add("native_close") },
      )
      val nativeIdx = events.indexOf("native_close")
      assertTrue("native_close hook must run: $events", nativeIdx >= 0)
      assertTrue("Image 100L must only release after native_close: $events", events.indexOf("released:100") > nativeIdx)
      assertTrue("Image 200L must only release after native_close: $events", events.indexOf("released:200") > nativeIdx)
      assertEquals(0, engine.pendingNativeReleaseCountForTest())
    } finally {
      engine.close()
    }
  }

  @Test
  fun `hand model manager recovers bak backup across commit failure, cancelDownload, and refreshState`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
    val modelsDir = java.io.File(context.filesDir, "models").apply { mkdirs() }
    val targetFile = java.io.File(modelsDir, "hand_landmarker.task")
    val backupFile = java.io.File(modelsDir, "hand_landmarker.task.bak")
    val stagingTemp = java.io.File(modelsDir, "hand_landmarker.task.test.tmp")
    val validBytes = buildValidTaskZipBytes(0x22)
    val replacementBytes = buildValidTaskZipBytes(0x33)

    try {
      // 1. Existing valid target + forced copy failure restores intact target from .bak
      targetFile.writeBytes(validBytes)
      stagingTemp.writeBytes(replacementBytes)
      assertFalse(
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.commitTempFileForTest(
          tempFile = stagingTemp,
          context = context,
          forceCopyFailure = true,
        )
      )
      assertTrue("Target file must be restored from backup on commit failure", targetFile.exists())
      assertTrue(java.util.Arrays.equals(validBytes, targetFile.readBytes()))

      // 2. Simulating crash left corrupt target + valid .bak -> refreshState & cancelDownload must NOT delete .bak
      targetFile.writeBytes(byteArrayOf(0x01, 0x02, 0x03))
      backupFile.writeBytes(validBytes)
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.cancelDownload(context)
      assertTrue(
        "refreshState / cancelDownload must restore valid .bak when target was corrupted",
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value is
          com.aistudio.gestocam.vnxrkq.vision.HandModelState.Ready,
      )
      assertTrue(java.util.Arrays.equals(validBytes, targetFile.readBytes()))
      assertFalse("Recovered .bak should be cleaned once target is healthy", backupFile.exists())
    } finally {
      stagingTemp.delete()
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
    }
  }

  @Test
  fun `hand model manager requires validator before resuming Range and cleans invalid partial files`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
      com.aistudio.gestocam.vnxrkq.vision.HandModelManager.setWifiOnlyPolicy(context, false)
      val zipBytes = buildValidTaskZipBytes(0x44)

      val modelsDir = java.io.File(context.filesDir, "models").apply { mkdirs() }
      val orphanPart = java.io.File(modelsDir, "hand_landmarker.task.dl.part").apply {
        writeBytes(ByteArray(2048))
      }
      val staleState = com.aistudio.gestocam.vnxrkq.vision.HandModelManager.refreshState(context)
      assertFalse(orphanPart.exists())
      assertEquals(com.aistudio.gestocam.vnxrkq.vision.HandModelState.NotInstalled, staleState)

      // Server WITHOUT ETag/Last-Modified sends partial stream then disconnects; retry must NOT send Range
      val capturedRequestsNoTag = java.util.Collections.synchronizedList(mutableListOf<String>())
      val serverNoTag = java.net.ServerSocket(0)
      val serverNoTagThread =
        kotlin.concurrent.thread(start = true) {
          repeat(2) { attempt ->
            runCatching {
              serverNoTag.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                val reqHeaders = StringBuilder()
                while (true) {
                  val line = reader.readLine() ?: break
                  if (line.isEmpty()) break
                  reqHeaders.append(line).append('\n')
                }
                capturedRequestsNoTag.add(reqHeaders.toString())
                val headers =
                  "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: application/octet-stream\r\n" +
                    "Content-Length: ${zipBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                socket.getOutputStream().apply {
                  write(headers.toByteArray(Charsets.US_ASCII))
                  if (attempt == 0) {
                    write(zipBytes, 0, 16_384)
                    flush()
                  } else {
                    write(zipBytes)
                    flush()
                  }
                }
              }
            }
          }
        }

      try {
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride =
          listOf("http://127.0.0.1:${serverNoTag.localPort}/hand_landmarker.task")
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.downloadOfficialModel(
          context = context,
          forceRestart = true,
          bypassWifiOnly = true,
        )
        assertTrue(
          com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value is
            com.aistudio.gestocam.vnxrkq.vision.HandModelState.Error
        )
        assertFalse(
          "Partial file without ETag/Last-Modified must not keep .dl.part.meta",
          java.io.File(modelsDir, "hand_landmarker.task.dl.part.meta").exists(),
        )
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.downloadOfficialModel(
          context = context,
          forceRestart = false,
          bypassWifiOnly = true,
        )
        assertTrue(
          com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value is
            com.aistudio.gestocam.vnxrkq.vision.HandModelState.Ready
        )
        assertEquals(2, capturedRequestsNoTag.size)
        assertFalse(
          "Second request without validator must NOT send Range header: ${capturedRequestsNoTag[1]}",
          capturedRequestsNoTag[1].contains("Range:", ignoreCase = true),
        )
      } finally {
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride = null
        runCatching { serverNoTag.close() }
        serverNoTagThread.join(1000L)
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
      }

      // Server WITH ETag resumes with Range + If-Range via 206 Partial Content
      val capturedRequestsWithTag = java.util.Collections.synchronizedList(mutableListOf<String>())
      val serverWithTag = java.net.ServerSocket(0)
      val serverWithTagThread =
        kotlin.concurrent.thread(start = true) {
          repeat(2) { attempt ->
            runCatching {
              serverWithTag.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                val reqHeaders = StringBuilder()
                while (true) {
                  val line = reader.readLine() ?: break
                  if (line.isEmpty()) break
                  reqHeaders.append(line).append('\n')
                }
                val reqText = reqHeaders.toString()
                capturedRequestsWithTag.add(reqText)
                if (attempt == 0) {
                  val headers =
                    "HTTP/1.1 200 OK\r\n" +
                      "ETag: \"v1-model\"\r\n" +
                      "Content-Length: ${zipBytes.size}\r\n" +
                      "Connection: close\r\n\r\n"
                  socket.getOutputStream().apply {
                    write(headers.toByteArray(Charsets.US_ASCII))
                    write(zipBytes, 0, 32_768)
                    flush()
                  }
                } else {
                  val remaining = zipBytes.size - 32_768
                  val headers =
                    "HTTP/1.1 206 Partial Content\r\n" +
                      "ETag: \"v1-model\"\r\n" +
                      "Content-Range: bytes 32768-${zipBytes.size - 1}/${zipBytes.size}\r\n" +
                      "Content-Length: $remaining\r\n" +
                      "Connection: close\r\n\r\n"
                  socket.getOutputStream().apply {
                    write(headers.toByteArray(Charsets.US_ASCII))
                    write(zipBytes, 32_768, remaining)
                    flush()
                  }
                }
              }
            }
          }
        }

      try {
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride =
          listOf("http://127.0.0.1:${serverWithTag.localPort}/hand_landmarker.task")
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.downloadOfficialModel(
          context = context,
          forceRestart = true,
          bypassWifiOnly = true,
        )
        assertTrue(
          com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value is
            com.aistudio.gestocam.vnxrkq.vision.HandModelState.Error
        )
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.downloadOfficialModel(
          context = context,
          forceRestart = false,
          bypassWifiOnly = true,
        )
        assertTrue(
          com.aistudio.gestocam.vnxrkq.vision.HandModelManager.state.value is
            com.aistudio.gestocam.vnxrkq.vision.HandModelState.Ready
        )
        assertEquals(2, capturedRequestsWithTag.size)
        assertTrue(capturedRequestsWithTag[1].contains("Range: bytes=32768-"))
        assertTrue(capturedRequestsWithTag[1].contains("If-Range: \"v1-model\""))
      } finally {
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.modelUrlsOverride = null
        runCatching { serverWithTag.close() }
        serverWithTagThread.join(1000L)
        com.aistudio.gestocam.vnxrkq.vision.HandModelManager.deleteLocalModel(context)
      }
    }

  @Test
  fun `preferences repository mirrors all calibration fields and stays seeded across resetDefaults`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      try {
        repo.resetDefaults()
        val afterReset = repo.readSyncStartupSnapshotOrNull()
        assertTrue("Fast mirror must remain seeded after resetDefaults()", afterReset != null)

        repo.updateCalibration {
          it.copy(
            sensitivity = 0.77f,
            cooldownMs = 450,
            holdDurationMs = 410,
            mirrorHorizontal = false,
            hapticFeedback = false,
            fpsMode = com.aistudio.gestocam.vnxrkq.model.AnalysisFpsMode.POWER_SAVER,
            enableKalmanRoi = false,
            imuCompensation = false,
            wandPointerMode = WandPointerMode.ALWAYS_ON,
            adaptiveLowLight = false,
            enableBimanualGestures = true,
            wifiOnlyModelDownload = true,
          )
        }
        repo.setUserStoppedDetector(true)
        repo.setBackgroundServiceDesired(true)

        val snapshot = repo.readSyncStartupSnapshotOrNull()!!
        assertEquals(0.77f, snapshot.calibration.sensitivity, 0.001f)
        assertEquals(450, snapshot.calibration.cooldownMs)
        assertEquals(410, snapshot.calibration.holdDurationMs)
        assertFalse(snapshot.calibration.mirrorHorizontal)
        assertFalse(snapshot.calibration.hapticFeedback)
        assertEquals(
          com.aistudio.gestocam.vnxrkq.model.AnalysisFpsMode.POWER_SAVER,
          snapshot.calibration.fpsMode,
        )
        assertFalse(snapshot.calibration.enableKalmanRoi)
        assertFalse(snapshot.calibration.imuCompensation)
        assertEquals(WandPointerMode.ALWAYS_ON, snapshot.calibration.wandPointerMode)
        assertFalse(snapshot.calibration.adaptiveLowLight)
        assertTrue(snapshot.calibration.enableBimanualGestures)
        assertTrue(snapshot.calibration.wifiOnlyModelDownload)
        assertTrue(snapshot.userStoppedDetector)
        assertTrue(snapshot.backgroundServiceDesired)
      } finally {
        repo.resetDefaults()
      }
    }

  @Test
  fun `foreground service lifecycle preserves desired flag across unexpected destroy, blocks stale redelivery, and emits ACCEPTED to COMPLETED`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()

    // 1. onBackgroundServiceDestroyed keeps backgroundServiceDesired true while clearing running flag
    DetectorCoordinator.ensureInitialized(context)
    DetectorCoordinator.setBackgroundServiceDesired(true)
    DetectorCoordinator.setBackgroundServiceRunning(true)
    DetectorCoordinator.onBackgroundServiceDestroyed()
    assertFalse(DetectorCoordinator.isBackgroundServiceRunning.value)
    assertTrue(DetectorCoordinator.backgroundServiceDesired.value)

    // 2. Stale system redelivery when userStoppedDetector=true aborts cleanly
    DetectorCoordinator.setUserStoppedDetector(true)
    DetectorCoordinator.setBackgroundServiceDesired(false)
    val redeliveryController =
      org.robolectric.Robolectric.buildService(
        com.aistudio.gestocam.vnxrkq.service.GestureDetectorService::class.java
      )
        .create()
        .startCommand(android.app.Service.START_FLAG_REDELIVERY, 1)
    try {
      assertFalse(DetectorCoordinator.isBackgroundServiceRunning.value)
    } finally {
      redeliveryController.destroy()
    }

    // 3. Global action emits ACCEPTED -> COMPLETED; touch gesture COMPLETED emits COMPLETED after ACCEPTED; WandDrag emits ACCEPTED(START) / COMPLETED(END)
    val a11yController =
      org.robolectric.Robolectric.buildService(
        com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService::class.java
      ).create()
    val a11yService = a11yController.get()
    try {
      a11yService.onServiceConnectedForTest()
      var capturedSwipeCb: android.accessibilityservice.AccessibilityService.GestureResultCallback? = null
      a11yService.testDispatchOverride = { _, cb, _ ->
        capturedSwipeCb = cb
        true
      }

      val globalResult =
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.execute(
          context = context,
          gesture = GestureType.SWIPE_LEFT,
          action = DeviceAction.GLOBAL_BACK,
          source = com.aistudio.gestocam.vnxrkq.model.DetectionSource.MEDIAPIPE_21,
          confidence = 0.95f,
          hapticEnabled = false,
        )
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.COMPLETED,
        globalResult.lifecycleState,
      )
      val globalEvents = com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()
      assertEquals(
        listOf(
          com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.ACCEPTED,
          com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.COMPLETED,
        ),
        globalEvents.map { it.lifecycleState },
      )
      assertFalse(globalEvents[0].executedGlobally)
      assertTrue(globalEvents[1].executedGlobally)
      assertTrue(globalEvents[0].correlationId > 0L)
      assertEquals(globalEvents[0].correlationId, globalEvents[1].correlationId)

      com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandTap(
        context = context,
        normX = 0.4f,
        normY = 0.6f,
        hapticEnabled = false,
      )
      capturedSwipeCb?.onCompleted(null)
      val tapEvents = com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()
      assertEquals(
        listOf(
          com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.ACCEPTED,
          com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.COMPLETED,
        ),
        tapEvents.map { it.lifecycleState },
      )
      assertFalse(tapEvents[0].executedGlobally)
      assertTrue(tapEvents[1].executedGlobally)
      assertTrue(tapEvents[0].correlationId > 0L)
      assertEquals(tapEvents[0].correlationId, tapEvents[1].correlationId)

      assertTrue(
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.START,
          normX = 0.3f,
          normY = 0.4f,
          hapticEnabled = false,
        )
      )
      assertTrue(
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.MOVE,
          normX = 0.3f,
          normY = 0.4f,
          hapticEnabled = false,
          deltaX = 0f,
          deltaY = -0.10f,
        )
      )
      capturedSwipeCb?.onCompleted(null)
      assertTrue(
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.END,
          normX = 0.3f,
          normY = 0.4f,
          hapticEnabled = false,
        )
      )
      val dragEvents = com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()
      assertEquals(
        listOf(
          com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.ACCEPTED,
          com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.COMPLETED,
        ),
        dragEvents.map { it.lifecycleState },
      )
      assertFalse(dragEvents[0].executedGlobally)
      assertTrue(dragEvents[1].executedGlobally)
      assertTrue(dragEvents[0].correlationId > 0L)
      assertEquals(dragEvents[0].correlationId, dragEvents[1].correlationId)
    } finally {
      a11yService.testDispatchOverride = null
      com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()
      a11yService.onUnbind(null)
      a11yController.destroy()
      DetectorCoordinator.setBackgroundServiceDesired(false)
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.shutdown(context)
    }
  }

  @Test
  fun `mediapipe close serializes pending lease release after prior native close even when toClose is null and tracks cpu runtime recovery`() {
    val engine = com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine()
    val ordering = java.util.Collections.synchronizedList(mutableListOf<String>())
    try {
      engine.injectPriorNativeCloseAndCallCloseForTest(
        ts = 420L,
        nativeCloseHook = {
          Thread.sleep(25L)
          ordering.add("prior_native_close")
        },
        onImageReleased = {
          ordering.add("bitmap_released")
        },
      )
      assertEquals(listOf("prior_native_close", "bitmap_released"), ordering)
      assertEquals(0, engine.pendingNativeReleaseCountForTest())
    } finally {
      engine.close()
    }

    val recoveryEngine = com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine()
    try {
      repeat(4) {
        recoveryEngine.simulateCpuRuntimeErrorForTest()
        assertFalse(recoveryEngine.hasRuntimeCpuRecoveryPendingForTest())
      }
      recoveryEngine.simulateCpuRuntimeErrorForTest()
      assertTrue(
        "5th consecutive CPU runtime error must schedule single CPU recovery",
        recoveryEngine.hasRuntimeCpuRecoveryPendingForTest(),
      )
      assertEquals(1, recoveryEngine.cpuRecoveryAttemptsForTest())
    } finally {
      recoveryEngine.close()
    }
  }

  @Test
  fun `preferences repository validates fast mirror schema version and avoids false seeding on pre-seed fast writes`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      try {
        repo.resetDefaults()
        assertTrue(repo.readSyncStartupSnapshotOrNull() != null)

        // Simulate stale schema version on fast mirror while DataStore exists on disk -> must reject stale fast mirror
        repo.setMirrorSchemaVersionForTest(0)
        assertNull(
          "Mismatched fast mirror schema version must return null when DataStore file exists",
          repo.readSyncStartupSnapshotOrNull(),
        )

        // readInitialSnapshot() migrates & re-syncs fast mirror cleanly back to CURRENT_SCHEMA_VERSION
        repo.readInitialSnapshot()
        assertTrue(repo.readSyncStartupSnapshotOrNull() != null)
      } finally {
        repo.resetDefaults()
      }

      // Fresh DataStore state: fast flags before first seed must still honor fast cache without marking SEEDED
      val dsFile = java.io.File(context.applicationContext.filesDir, "datastore/gestocam_preferences.preferences_pb")
      val fastPrefs = context.applicationContext.getSharedPreferences("gestocam_prefs_fast_cache", Context.MODE_PRIVATE)
      try {
        dsFile.delete()
        fastPrefs.edit().clear().commit()
        repo.cacheUserStoppedDetectorFast(true)
        val preSeed = repo.readSyncStartupSnapshotOrNull()
        assertTrue(preSeed != null)
        assertTrue(preSeed!!.userStoppedDetector)
        assertFalse(fastPrefs.getBoolean("mirror_seeded", false))
      } finally {
        fastPrefs.edit().clear().commit()
        repo.resetDefaults()
      }
    }

  @Test
  fun `detector coordinator ignores stale camera recovery runnables from outdated bind generations`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val owner =
      object : androidx.lifecycle.LifecycleOwner {
        private val registry = androidx.lifecycle.LifecycleRegistry(this).apply {
          currentState = androidx.lifecycle.Lifecycle.State.RESUMED
        }
        override val lifecycle: androidx.lifecycle.Lifecycle
          get() = registry
      }
    try {
      DetectorCoordinator.ensureInitialized(context)
      DetectorCoordinator.simulateYieldedStateForTest(owner, "Camera yielded in test")
      val genBefore = DetectorCoordinator.currentBindGeneration()
      val staleGeneration = genBefore - 1L

      DetectorCoordinator.scheduleCameraRecoveryForTest(
        context = context,
        lifecycleOwner = owner,
        delayMs = 0L,
        expectedGeneration = staleGeneration,
      )
      org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

      assertEquals(
        "Stale recovery runnable from outdated bindGeneration must not rebind or advance generation",
        genBefore,
        DetectorCoordinator.currentBindGeneration(),
      )
      assertFalse(DetectorCoordinator.hasPendingCameraRecoveryForTest())
    } finally {
      DetectorCoordinator.unbindCamera(context, owner)
      DetectorCoordinator.shutdown(context)
    }
  }

  @Test
  fun `latency metrics tracker computes nearest-rank percentiles and ignores invalid samples`() {
    val tracker = com.aistudio.gestocam.vnxrkq.vision.LatencyMetricsTracker(capacity = 100)
    val empty = tracker.snapshot()
    assertEquals(0, empty.sampleCount)
    assertEquals(0f, empty.p50Ms, 0.01f)

    tracker.record(Float.NaN)
    tracker.record(-5f)
    assertEquals(0, tracker.snapshot().sampleCount)

    for (i in 1..100) {
      tracker.record(i.toFloat())
    }
    val full = tracker.snapshot()
    assertEquals(100, full.sampleCount)
    assertEquals(50f, full.p50Ms, 0.01f)
    assertEquals(95f, full.p95Ms, 0.01f)
    assertEquals(99f, full.p99Ms, 0.01f)

    tracker.reset()
    assertEquals(0, tracker.snapshot().sampleCount)
  }

  @Test
  fun `hand interaction processor tracks recent hand presence window and resets cleanly on soft pause`() {
    val processor =
      com.aistudio.gestocam.vnxrkq.vision.HandInteractionProcessor(
        actionForGestureProvider = { DeviceAction.NONE },
        onGestureDetected = {},
      )
    val settings = CalibrationSettings.minimalistDefaults()
    assertFalse(processor.hasRecentHandPresence(1000L, 500L))

    processor.processHandFrame(
      com.aistudio.gestocam.vnxrkq.vision.NormalizedHandFrame(
        source = com.aistudio.gestocam.vnxrkq.model.DetectionSource.MEDIAPIPE_21,
        smoothX = 0.5f,
        smoothY = 0.5f,
      ),
      settings = settings,
      nowMs = 1000L,
    )
    assertTrue(processor.hasRecentHandPresence(1250L, 500L))
    assertFalse(processor.hasRecentHandPresence(1600L, 500L))

    processor.setUserSoftPaused(true)
    assertFalse(processor.hasRecentHandPresence(1250L, 500L))
  }

  @Test
  fun `mediapipe engine computes adaptive soft and hard stall timeouts by delegate warmup and ewma`() {
    val engine = com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine()
    try {
      val gpuWarmupSoft =
        engine.effectiveSoftTimeoutMs(
          framesCount = 0,
          delegate = com.google.mediapipe.tasks.core.Delegate.GPU,
          ewmaMs = 0f,
        )
      val gpuSteadySoft =
        engine.effectiveSoftTimeoutMs(
          framesCount = 10,
          delegate = com.google.mediapipe.tasks.core.Delegate.GPU,
          ewmaMs = 25f,
        )
      val cpuWarmupHard =
        engine.effectiveHardStallMs(
          framesCount = 1,
          delegate = com.google.mediapipe.tasks.core.Delegate.CPU,
          ewmaMs = 90f,
        )
      assertTrue(gpuWarmupSoft > gpuSteadySoft)
      assertTrue(gpuWarmupSoft <= 5500L)
      assertEquals(1800L, gpuSteadySoft)
      assertTrue(cpuWarmupHard in 6500L..9000L)
    } finally {
      engine.close()
    }
  }

  @Test
  fun `preferences repository prevents stale snapshot mirror sync from overwriting newer fast flags`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      try {
        repo.resetDefaults()
        val staleGen = repo.currentMirrorGenerationForTest()
        repo.cacheUserStoppedDetectorFast(true)
        repo.cacheBackgroundServiceDesiredFast(true)

        repo.syncFastMirrorIfUnchangedForTest(
          snapshot =
            com.aistudio.gestocam.vnxrkq.data.PersistedAppStateSnapshot(
              calibration = CalibrationSettings.minimalistDefaults(),
              userStoppedDetector = false,
              backgroundServiceDesired = false,
            ),
          expectedGen = staleGen,
        )

        val snap = repo.readSyncStartupSnapshotOrNull()!!
        assertTrue(
          "Stale mirror sync must preserve newer fast userStoppedDetector=true",
          snap.userStoppedDetector,
        )
        assertTrue(
          "Stale mirror sync must preserve newer fast backgroundServiceDesired=true",
          snap.backgroundServiceDesired,
        )
      } finally {
        repo.resetDefaults()
      }
    }

  @Test
  fun `task archive validator verifySha256Hex fails closed on mismatch or missing file`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val tmp = java.io.File(context.cacheDir, "sha_verify_test.task")
    try {
      tmp.writeBytes("gestocam-sha-payload".toByteArray(Charsets.UTF_8))
      val expected = com.aistudio.gestocam.vnxrkq.vision.TaskArchiveValidator.computeSha256Hex(tmp)!!
      assertTrue(
        com.aistudio.gestocam.vnxrkq.vision.TaskArchiveValidator.verifySha256Hex(tmp, expected.uppercase())
      )
      assertFalse(
        com.aistudio.gestocam.vnxrkq.vision.TaskArchiveValidator.verifySha256Hex(tmp, "0".repeat(64))
      )
      tmp.delete()
      assertFalse(
        com.aistudio.gestocam.vnxrkq.vision.TaskArchiveValidator.verifySha256Hex(tmp, expected)
      )
    } finally {
      tmp.delete()
    }
  }

  @Test
  fun `foreground service cycle wand mode intent stops cleanly with zero orphan notification when background inactive`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val notificationManager =
      context.getSystemService(android.app.NotificationManager::class.java)
    org.robolectric.Shadows.shadowOf(notificationManager).cancelAll()

    DetectorCoordinator.ensureInitialized(context)
    DetectorCoordinator.setWandPointerMode(context, WandPointerMode.AUTO_WAND)
    DetectorCoordinator.setBackgroundServiceRunning(false)

    val cycleIntent =
      android.content.Intent(
        context,
        com.aistudio.gestocam.vnxrkq.service.GestureDetectorService::class.java,
      ).apply {
        action = com.aistudio.gestocam.vnxrkq.service.GestureDetectorService.ACTION_CYCLE_WAND_MODE
      }

    val controller =
      org.robolectric.Robolectric.buildService(
        com.aistudio.gestocam.vnxrkq.service.GestureDetectorService::class.java,
        cycleIntent,
      )
        .create()
        .startCommand(0, 1)
    try {
      assertFalse(DetectorCoordinator.isBackgroundServiceRunning.value)
      assertEquals(WandPointerMode.AUTO_WAND, DetectorCoordinator.wandPointerMode.value)
      assertEquals(
        "Orphan FGS notification must not remain posted when background service is inactive",
        0,
        org.robolectric.Shadows.shadowOf(notificationManager).allNotifications.size,
      )
    } finally {
      controller.destroy()
      DetectorCoordinator.shutdown(context)
    }
  }

  @Test
  fun `hybrid gesture analyzer invalidates abandoned frame callbacks on stall timeout and stop reset`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val analyzer =
      HybridGestureAnalyzer(
        context = context,
        settingsProvider = { CalibrationSettings.minimalistDefaults() },
        actionForGestureProvider = { DeviceAction.NONE },
        onGestureDetected = {},
        onTelemetry = {},
      )
    try {
      val token1 = analyzer.injectStalledInFlightFrameForTest(startedAtMs = 1000L)
      assertTrue(analyzer.isFrameCallbackValidForTest(token1))

      // Stall timeout > 1200ms invalidates the lease so late MediaPipe callbacks must be ignored
      analyzer.simulateStallTimeoutCheckForTest(nowMs = 2500L)
      assertFalse(
        "Abandoned stalled frame token must remain invalid for late callbacks",
        analyzer.isFrameCallbackValidForTest(token1),
      )

      // resetTransientStateOnStop() invalidates any newly in-flight frame token immediately
      val token2 = analyzer.injectStalledInFlightFrameForTest(startedAtMs = 3000L)
      assertTrue(analyzer.isFrameCallbackValidForTest(token2))
      analyzer.resetTransientStateOnStop(nowMs = 3050L)
      assertFalse(
        "Stopped analyzer must invalidate all prior in-flight frame tokens",
        analyzer.isFrameCallbackValidForTest(token2),
      )
    } finally {
      analyzer.close()
    }
  }

  @Test
  fun `preferences repository rejects older out-of-order write tickets across DataStore updates`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      try {
        repo.resetDefaults()

        val staleTicket = repo.nextWriteTicket()
        val newerTicket = repo.nextWriteTicket()
        assertTrue(newerTicket > staleTicket)

        assertTrue(repo.setWandPointerMode(WandPointerMode.OFF, ticket = newerTicket))
        assertFalse(
          "Stale wand-mode write ticket must be rejected after newer ticket committed",
          repo.setWandPointerMode(WandPointerMode.ALWAYS_ON, ticket = staleTicket),
        )
        assertEquals(
          WandPointerMode.OFF,
          repo.appStateFlow.first().calibration.wandPointerMode,
        )

        val wifiStale = repo.nextWriteTicket()
        val wifiNewer = repo.nextWriteTicket()
        assertTrue(repo.setWifiOnlyModelDownload(false, ticket = wifiNewer))
        assertFalse(repo.setWifiOnlyModelDownload(true, ticket = wifiStale))
        assertFalse(repo.appStateFlow.first().calibration.wifiOnlyModelDownload)

        val calStale = repo.nextWriteTicket()
        val calNewer = repo.nextWriteTicket()
        assertTrue(repo.updateCalibration(ticket = calNewer) { it.copy(sensitivity = 0.88f) })
        assertFalse(repo.updateCalibration(ticket = calStale) { it.copy(sensitivity = 0.25f) })
        assertEquals(0.88f, repo.appStateFlow.first().calibration.sensitivity, 0.001f)
      } finally {
        repo.resetDefaults()
      }
    }

  @Test
  fun `accessibility drag uses zero touch-hold strokes, cancels anchor cleanly, throttles tap bursts, and propagates lastHandSeenElapsedMs`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()
    val a11yController =
      org.robolectric.Robolectric.buildService(
        com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService::class.java
      ).create()
    val a11yService = a11yController.get()
    val dispatchedDescriptions = mutableListOf<android.accessibilityservice.GestureDescription>()
    try {
      a11yService.onServiceConnectedForTest()
      a11yService.testDispatchOverride = { desc, cb, _ ->
        dispatchedDescriptions.add(desc)
        cb.onCompleted(null)
        true
      }

      // 1. START must NOT dispatch any long-press / willContinue=true touch stroke
      assertTrue(
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.START,
          normX = 0.8f,
          normY = 0.5f,
          hapticEnabled = false,
        )
      )
      assertEquals("Anchor START must emit zero touch-hold gestures", 0, dispatchedDescriptions.size)

      // 2. Dominant horizontal MOVE emits a single discrete willContinue=false swipe gesture
      assertTrue(
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.MOVE,
          normX = 0.8f,
          normY = 0.5f,
          hapticEnabled = false,
          deltaX = -0.24f,
          deltaY = 0.01f,
        )
      )
      assertEquals("Horizontal palm displacement must dispatch 1 discrete switch swipe", 1, dispatchedDescriptions.size)
      assertFalse(
        "Discrete anchor navigation swipe must never set willContinue=true",
        dispatchedDescriptions.last().getStroke(0).willContinue(),
      )

      // 3. CANCEL aborts anchor session cleanly with CANCELLED outcome and zero extra strokes
      val dispatchesBeforeCancel = dispatchedDescriptions.size
      assertTrue(
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.CANCEL,
          normX = 0.8f,
          normY = 0.5f,
          hapticEnabled = false,
        )
      )
      assertEquals(dispatchesBeforeCancel, dispatchedDescriptions.size)
      val cancelEvents = com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()
      assertEquals(
        com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.CANCELLED,
        cancelEvents.last().lifecycleState,
      )
      assertFalse(
        "MOVE after CANCEL must be rejected",
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandDrag(
          context = context,
          phase = com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.MOVE,
          normX = 0.8f,
          normY = 0.5f,
          hapticEnabled = false,
          deltaY = -0.10f,
        )
      )

      // 4. Rapid consecutive wand taps within < 140ms must be anti-burst suppressed
      var heldTapCallback: android.accessibilityservice.AccessibilityService.GestureResultCallback? = null
      a11yService.testDispatchOverride = { desc, cb, _ ->
        dispatchedDescriptions.add(desc)
        heldTapCallback = cb
        true
      }
      val firstTap =
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandTap(
          context = context,
          normX = 0.45f,
          normY = 0.55f,
          hapticEnabled = false,
        )
      assertEquals(com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.ACCEPTED, firstTap.lifecycleState)
      val burstTap =
        com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.executeWandTap(
          context = context,
          normX = 0.45f,
          normY = 0.55f,
          hapticEnabled = false,
        )
      assertEquals(com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState.REJECTED, burstTap.lifecycleState)
      heldTapCallback?.onCompleted(null)
      com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.drainBufferedEvents()

      // Overlay bridge must propagate lastHandSeenElapsedMs directly into inAppCursorState
      val telemetry =
        com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry(
          pointerPosition = NormalizedPoint(0.45f, 0.55f),
          isWandActive = true,
          lastHandSeenElapsedMs = 987654L,
        )
      com.aistudio.gestocam.vnxrkq.service.DetectorOverlayBridge.syncWandOverlayWithTelemetry(
        telemetry = telemetry,
        isDetectorActive = true,
        sessionState = com.aistudio.gestocam.vnxrkq.service.DetectorSessionState.Active,
      )
      assertEquals(
        987654L,
        com.aistudio.gestocam.vnxrkq.service.DetectorOverlayBridge.inAppCursorState.value.sourceTimestampMs,
      )
    } finally {
      a11yService.testDispatchOverride = null
      com.aistudio.gestocam.vnxrkq.service.DetectorOverlayBridge.hideWandOverlay()
      com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor.clearBufferedEventsForTest()
      a11yService.onUnbind(null)
      a11yController.destroy()
    }
  }

  @Test
  fun `preferences fast cache setters return own write tickets preventing stale overwrite races`() =
    runBlocking {
      val context = ApplicationProvider.getApplicationContext<Context>()
      val repo = GesturePreferencesRepository(context)
      try {
        repo.resetDefaults()
        val stopTicket1 = repo.cacheUserStoppedDetectorFast(true)
        val stopTicket2 = repo.cacheUserStoppedDetectorFast(false)
        assertTrue(stopTicket2 > stopTicket1)

        // Older ticket write must NOT clobber newer fast cache state
        repo.setUserStoppedDetector(true, expectedGen = stopTicket1)
        assertFalse(repo.readSyncStartupSnapshotOrNull()!!.userStoppedDetector)

        repo.setUserStoppedDetector(false, expectedGen = stopTicket2)
        assertFalse(repo.readSyncStartupSnapshotOrNull()!!.userStoppedDetector)

        val bgTicket1 = repo.cacheBackgroundServiceDesiredFast(true)
        val bgTicket2 = repo.cacheBackgroundServiceDesiredFast(false)
        assertTrue(bgTicket2 > bgTicket1)

        repo.setBackgroundServiceDesired(true, expectedGen = bgTicket1)
        assertFalse(repo.readSyncStartupSnapshotOrNull()!!.backgroundServiceDesired)
      } finally {
        repo.resetDefaults()
      }
    }
}

