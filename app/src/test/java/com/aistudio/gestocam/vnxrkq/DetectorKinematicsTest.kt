package com.aistudio.gestocam.vnxrkq

import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.NormalizedRect
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.service.WandDragPhysics
import com.aistudio.gestocam.vnxrkq.vision.GestureKinematicsFsm
import com.aistudio.gestocam.vnxrkq.vision.HandInteractionProcessor
import com.aistudio.gestocam.vnxrkq.vision.HandSkeletonSmoother
import com.aistudio.gestocam.vnxrkq.vision.KalmanFilter2D
import com.aistudio.gestocam.vnxrkq.vision.KalmanRoiTracker
import com.aistudio.gestocam.vnxrkq.vision.Landmark3D
import com.aistudio.gestocam.vnxrkq.vision.MediaPipeHandEngine
import com.aistudio.gestocam.vnxrkq.vision.NormalizedHandFrame
import com.aistudio.gestocam.vnxrkq.vision.OneEuroFilter
import com.aistudio.gestocam.vnxrkq.vision.WandPointerFsm
import com.aistudio.gestocam.vnxrkq.vision.WandPointerInput
import com.aistudio.gestocam.vnxrkq.vision.WandPointerState
import com.aistudio.gestocam.vnxrkq.vision.YuvLuminanceSampler
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectorKinematicsTest {

  @Test
  fun `one euro filter smooths stationary jitter while tracking rapid motion`() {
    val filter = OneEuroFilter()
    val noisy = listOf(0.50f, 0.53f, 0.47f, 0.52f, 0.48f, 0.51f)
    var last = 0f
    noisy.forEachIndexed { idx, v -> last = filter.filter(v, idx * 40L) }
    assertTrue("Expected smoothed steady value near 0.50, got $last", abs(last - 0.50f) < 0.025f)

    val fast1 = filter.filter(0.72f, 280L)
    val fast2 = filter.filter(0.85f, 320L)
    assertTrue("Expected fast tracking above 0.72, got $fast2", fast2 > fast1 && fast2 > 0.75f)
  }

  @Test
  fun `one euro filter stays finite and monotonic when timestamps arrive out of order`() {
    val filter = OneEuroFilter()
    val first = filter.filter(0.50f, 1000L)
    val outOfOrder = filter.filter(0.60f, 950L)
    val next = filter.filter(0.62f, 1040L)
    assertFalse(outOfOrder.isNaN())
    assertFalse(next.isNaN())
    assertTrue(outOfOrder > first && next >= outOfOrder)
  }

  @Test
  fun `kinematics fsm triggers swipe right and swipe left and blocks immediate return rebound`() {
    val fsm = GestureKinematicsFsm()
    fsm.update(0.25f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 0L, allowVerticalSwipes = false)
    fsm.update(0.40f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 80L, allowVerticalSwipes = false)
    val trigger =
      fsm.update(0.58f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 160L, allowVerticalSwipes = false)

    assertEquals(GestureType.SWIPE_RIGHT, trigger.detectedGesture)
    assertEquals(GestureKinematicsFsm.State.REFRACTORY_RETURN, trigger.state)

    fsm.update(0.55f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 240L, allowVerticalSwipes = false)
    fsm.update(0.42f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 320L, allowVerticalSwipes = false)
    val rebound =
      fsm.update(0.26f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 400L, allowVerticalSwipes = false)

    assertNull("Return stroke should be suppressed during refractory", rebound.detectedGesture)

    // After refractory completes, moving left triggers SWIPE_LEFT on frame 3
    fsm.update(0.75f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 1000L, allowVerticalSwipes = false)
    fsm.update(0.62f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 1080L, allowVerticalSwipes = false)
    val leftTrigger =
      fsm.update(0.36f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 1160L, allowVerticalSwipes = false)
    assertEquals(GestureType.SWIPE_LEFT, leftTrigger.detectedGesture)
  }

  @Test
  fun `kinematics fsm suppresses vertical swipes when allowVerticalSwipes is false while preserving horizontal swipes and palm hold`() {
    val fsm = GestureKinematicsFsm()
    // Fast upward hand lift (would be SWIPE_UP if vertical swipes were enabled)
    fsm.update(0.50f, 0.80f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.65f, holdDurationMs = 500, nowMs = 0L, allowVerticalSwipes = false)
    fsm.update(0.50f, 0.58f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.65f, holdDurationMs = 500, nowMs = 70L, allowVerticalSwipes = false)
    val verticalOut =
      fsm.update(0.50f, 0.32f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.65f, holdDurationMs = 500, nowMs = 140L, allowVerticalSwipes = false)
    assertNull("Upward hand lift must NOT trigger SWIPE_UP when allowVerticalSwipes=false", verticalOut.detectedGesture)

    // Hold steady after lift triggers PALM_HOLD cleanly
    fsm.update(0.50f, 0.32f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.65f, holdDurationMs = 500, nowMs = 450L, allowVerticalSwipes = false)
    val holdOut =
      fsm.update(0.505f, 0.322f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.65f, holdDurationMs = 500, nowMs = 700L, allowVerticalSwipes = false)
    assertEquals(GestureType.PALM_HOLD, holdOut.detectedGesture)
  }

  @Test
  fun `kinematics fsm triggers palm hold after configured hold duration and clearHoldOnly resets anchor`() {
    val fsm = GestureKinematicsFsm()
    val first =
      fsm.update(0.50f, 0.42f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1000L, allowVerticalSwipes = false)
    assertNull(first.detectedGesture)

    val mid =
      fsm.update(0.51f, 0.42f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1300L, allowVerticalSwipes = false)
    assertNull(mid.detectedGesture)
    assertTrue(mid.holdProgress in 0.4f..0.8f)

    // Calling clearHoldOnly() drops progress without losing tracking state
    fsm.clearHoldOnly()
    val resetCheck =
      fsm.update(0.51f, 0.42f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1350L, allowVerticalSwipes = false)
    assertEquals(0f, resetCheck.holdProgress, 0.001f)

    val fired =
      fsm.update(0.505f, 0.425f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 1900L, allowVerticalSwipes = false)
    assertEquals(GestureType.PALM_HOLD, fired.detectedGesture)
  }

  @Test
  fun `kinematics fsm suppresses swipes when allowSwipes is false while keeping palm hold active`() {
    val fsm = GestureKinematicsFsm()
    fsm.update(0.25f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 0L, allowSwipes = false)
    fsm.update(0.45f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 70L, allowSwipes = false)
    val suppressedSwipe =
      fsm.update(0.68f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 140L, allowSwipes = false)
    assertNull("Swipes must be suppressed when allowSwipes is false", suppressedSwipe.detectedGesture)

    val holdStart =
      fsm.update(0.68f, 0.50f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 300L, allowSwipes = false)
    assertNull(holdStart.detectedGesture)
    val holdFire =
      fsm.update(0.682f, 0.502f, shoulderY = 0.70f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 500, nowMs = 850L, allowSwipes = false)
    assertEquals(GestureType.PALM_HOLD, holdFire.detectedGesture)
  }

  @Test
  fun `kinematics fsm requires at least 3 monotonic samples over 120ms and rejects 2-frame jumps or zigzags`() {
    val fsm2 = GestureKinematicsFsm()
    fsm2.update(0.20f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 0L)
    val twoFrameJump =
      fsm2.update(0.60f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 150L)
    assertNull("2-frame jump must not trigger swipe", twoFrameJump.detectedGesture)

    val fsmFast = GestureKinematicsFsm()
    fsmFast.update(0.20f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 0L)
    fsmFast.update(0.40f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 45L)
    val sub120Burst =
      fsmFast.update(0.62f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 95L)
    assertNull("Sub-120ms burst must not trigger swipe", sub120Burst.detectedGesture)

    val fsmZigzag = GestureKinematicsFsm()
    fsmZigzag.update(0.25f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 0L)
    fsmZigzag.update(0.65f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 80L)
    val zigzagOut =
      fsmZigzag.update(0.50f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 160L)
    assertNull("Non-monotonic back-and-forth path must be rejected", zigzagOut.detectedGesture)

    val validFsm = GestureKinematicsFsm()
    validFsm.update(0.20f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 0L)
    validFsm.update(0.40f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 80L)
    val validSwipe =
      validFsm.update(0.60f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.6f, holdDurationMs = 340, nowMs = 160L)
    assertEquals(GestureType.SWIPE_RIGHT, validSwipe.detectedGesture)
  }

  @Test
  fun `yuv luminance sampler computes BT601 normalized luminance accurately`() {
    assertEquals(0f, YuvLuminanceSampler.normalizedLumaFromRgb(0, 0, 0), 0.0001f)
    assertEquals(1f, YuvLuminanceSampler.normalizedLumaFromRgb(255, 255, 255), 0.0001f)
    assertEquals(0.299f, YuvLuminanceSampler.normalizedLumaFromRgb(255, 0, 0), 0.001f)
    assertEquals(0.587f, YuvLuminanceSampler.normalizedLumaFromRgb(0, 255, 0), 0.001f)
    assertEquals(0.114f, YuvLuminanceSampler.normalizedLumaFromRgb(0, 0, 255), 0.001f)
  }

  @Test
  fun `shared cross-platform vision golden vectors match Kotlin classifier and kinematics FSM`() {
    val jsonFile =
      listOf(
        File("../shared/vision-golden-vectors.json"),
        File("shared/vision-golden-vectors.json"),
      ).firstOrNull { it.exists() }
    assertNotNull("Expected shared/vision-golden-vectors.json to exist", jsonFile)

    @Suppress("UNCHECKED_CAST")
    val root = parseMinimalJson(jsonFile!!.readText()) as Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    val poseVectors = root["poseVectors"] as List<Map<String, Any?>>
    assertTrue(poseVectors.size >= 7)

    for (vec in poseVectors) {
      val name = vec["name"] as String
      val handSide = vec["primaryHandSide"] as? String
      @Suppress("UNCHECKED_CAST")
      val rawLandmarks = vec["landmarks"] as List<Map<String, Any?>>
      val landmarks =
        rawLandmarks.map { pt ->
          Landmark3D(
            x = (pt["x"] as Number).toFloat(),
            y = (pt["y"] as Number).toFloat(),
            z = (pt["z"] as Number).toFloat(),
          )
        }
      assertEquals("Vector $name must have 21 landmarks", 21, landmarks.size)
      @Suppress("UNCHECKED_CAST")
      val expected = vec["expected"] as Map<String, Any?>
      val res = MediaPipeHandEngine.classify21Landmarks(landmarks, primaryHandSide = handSide)

      val expPose = (expected["staticPose"] as? String)?.let { GestureType.valueOf(it) }
      assertEquals("Vector $name staticPose mismatch", expPose, res.staticPose)
      assertEquals("Vector $name staticPoseLabel mismatch", expected["staticPoseLabel"], res.staticPoseLabel)
      assertEquals("Vector $name isOpenPalmNeutral mismatch", expected["isOpenPalmNeutral"], res.isOpenPalmNeutral)
      assertEquals("Vector $name isTwoFingersTogether mismatch", expected["isTwoFingersTogether"], res.isTwoFingersTogether)
      assertEquals("Vector $name isFourFingersNoThumb mismatch", expected["isFourFingersNoThumb"], res.isFourFingersNoThumb)
      assertEquals("Vector $name isOnlyIndexExtended mismatch", expected["isOnlyIndexExtended"], res.isOnlyIndexExtended)
      assertEquals("Vector $name isTwoFingerWand mismatch", expected["isTwoFingerWand"], res.isTwoFingerWand)
      assertEquals("Vector $name isPinched mismatch", expected["isPinched"], res.isPinched)
      (expected["minFingerCount"] as? Number)?.let { minCount ->
        assertTrue("Vector $name fingerCount >= $minCount", res.fingerCount >= minCount.toInt())
      }
      (expected["exactFingerCount"] as? Number)?.let { exactCount ->
        assertEquals("Vector $name exactFingerCount mismatch", exactCount.toInt(), res.fingerCount)
      }
    }

    @Suppress("UNCHECKED_CAST")
    val kinVectors = root["kinematicsVectors"] as Map<String, Any?>
    @Suppress("UNCHECKED_CAST")
    val swipeRight = kinVectors["swipeRightSamples"] as List<Map<String, Any?>>
    @Suppress("UNCHECKED_CAST")
    val reboundLeft = kinVectors["reboundLeftSamples"] as List<Map<String, Any?>>

    val fsm = GestureKinematicsFsm()
    var lastOut =
      fsm.update(0.20f, 0.50f, shoulderY = 0.86f, bodyScale = 0.35f, sensitivity = 0.62f, holdDurationMs = 600, nowMs = 0L, allowVerticalSwipes = false)
    fsm.reset()
    for (sample in swipeRight) {
      lastOut =
        fsm.update(
          (sample["x"] as Number).toFloat(),
          (sample["y"] as Number).toFloat(),
          shoulderY = 0.86f,
          bodyScale = 0.35f,
          sensitivity = 0.62f,
          holdDurationMs = 600,
          nowMs = (sample["nowMs"] as Number).toLong(),
          allowVerticalSwipes = false,
        )
    }
    assertEquals(GestureType.SWIPE_RIGHT, lastOut.detectedGesture)

    for (sample in reboundLeft) {
      val reboundOut =
        fsm.update(
          (sample["x"] as Number).toFloat(),
          (sample["y"] as Number).toFloat(),
          shoulderY = 0.86f,
          bodyScale = 0.35f,
          sensitivity = 0.62f,
          holdDurationMs = 600,
          nowMs = (sample["nowMs"] as Number).toLong(),
          allowVerticalSwipes = false,
        )
      assertNull("Return rebound must stay suppressed", reboundOut.detectedGesture)
    }

    @Suppress("UNCHECKED_CAST")
    val scaleVectors = root["scaleVectors"] as List<Map<String, Any?>>
    for (sv in scaleVectors) {
      val name = sv["name"] as String
      val actualScale =
        HandInteractionProcessor.computeEffectiveBodyScale(
          palmSpan = (sv["palmSpan"] as Number).toFloat(),
          frameWidth = (sv["frameWidth"] as Number).toInt(),
          frameHeight = (sv["frameHeight"] as Number).toInt(),
        )
      assertEquals(
        "scaleVector $name mismatch",
        (sv["expectedScale"] as Number).toFloat(),
        actualScale,
        0.0002f,
      )
    }

    @Suppress("UNCHECKED_CAST")
    val wandRoiVectors = root["wandRoiVectors"] as List<Map<String, Any?>>
    for (rv in wandRoiVectors) {
      val name = rv["name"] as String
      val tol = (rv["tolerance"] as Number).toFloat()
      val mapped =
        WandPointerFsm.mapCameraPointToScreen(
          rawX = (rv["rawX"] as Number).toFloat(),
          rawY = (rv["rawY"] as Number).toFloat(),
          frameAspectRatio = (rv["frameAspectRatio"] as Number).toFloat(),
          viewportAspectRatio = (rv["viewportAspectRatio"] as Number).toFloat(),
        )
      assertEquals("wandRoiVector $name x", (rv["expectedScreenX"] as Number).toFloat(), mapped.x, tol)
      assertEquals("wandRoiVector $name y", (rv["expectedScreenY"] as Number).toFloat(), mapped.y, tol)
    }

    @Suppress("UNCHECKED_CAST")
    val sequenceVectors = root["sequenceVectors"] as List<Map<String, Any?>>
    assertTrue(sequenceVectors.size >= 8)
    for (seq in sequenceVectors) {
      val name = seq["name"] as String
      @Suppress("UNCHECKED_CAST")
      val config = seq["config"] as Map<String, Any?>
      @Suppress("UNCHECKED_CAST")
      val steps = seq["steps"] as List<Map<String, Any?>>
      @Suppress("UNCHECKED_CAST")
      val expected = seq["expected"] as Map<String, Any?>

      val gestures = mutableListOf<String>()
      val clicks = mutableListOf<NormalizedPoint>()
      val dragPhases = mutableListOf<String>()

      val processor =
        HandInteractionProcessor(
          actionForGestureProvider = { gesture ->
            when (gesture) {
              GestureType.SWIPE_RIGHT -> DeviceAction.TOUCH_SWIPE_LEFT
              GestureType.SWIPE_LEFT -> DeviceAction.GLOBAL_BACK
              GestureType.PEACE_V -> DeviceAction.GLOBAL_HOME
              GestureType.THREE_FINGERS -> DeviceAction.GLOBAL_RECENTS
              GestureType.FIST_GRAB -> DeviceAction.MEDIA_PLAY_PAUSE
              else -> DeviceAction.NONE
            }
          },
          onGestureDetected = { d -> gestures.add(d.gesture.name) },
          onWandClick = { pt -> clicks.add(pt) },
          onWandDrag = { ev -> dragPhases.add(ev.phase.name.lowercase()) },
        )

      processor.updateFrameMetrics(
        width = (config["frameWidth"] as Number).toInt(),
        height = (config["frameHeight"] as Number).toInt(),
        egoSuppressed = false,
      )
      processor.updateViewportMetrics(
        width = (config["viewportWidth"] as Number).toInt(),
        height = (config["viewportHeight"] as Number).toInt(),
      )

      val settings =
        CalibrationSettings.minimalistDefaults().copy(
          wandPointerMode = WandPointerMode.valueOf(config["wandPointerMode"] as String),
          sensitivity = (config["sensitivity"] as Number).toFloat(),
          cooldownMs = (config["cooldownMs"] as Number).toLong(),
          holdDurationMs = (config["holdDurationMs"] as Number).toLong(),
        )

      for (s in steps) {
        val smoothX = (s["smoothX"] as Number).toFloat()
        val smoothY = (s["smoothY"] as Number).toFloat()
        val indexMcpX = (s["indexMcpX"] as? Number)?.toFloat() ?: smoothX
        val indexMcpY = (s["indexMcpY"] as? Number)?.toFloat() ?: (smoothY + 0.1f)
        processor.processHandFrame(
          frame =
            NormalizedHandFrame(
              source = DetectionSource.MEDIAPIPE_21,
              smoothX = smoothX,
              smoothY = smoothY,
              palmSpan = (s["palmSpan"] as? Number)?.toFloat() ?: 0.18f,
              fingerCount = (s["fingerCount"] as Number).toInt(),
              pinchRatio = 0.85f,
              isPinched = false,
              isOpenPinch = true,
              pinchDistanceCm = 6.0f,
              staticPose = (s["staticPose"] as? String)?.let { GestureType.valueOf(it) },
              airPushDetected = (s["airPushDetected"] as? Boolean) ?: false,
              speed = (s["speed"] as? Number)?.toFloat() ?: 0.08f,
              indexTipX = (s["indexTipX"] as? Number)?.toFloat() ?: smoothX,
              indexTipY = (s["indexTipY"] as? Number)?.toFloat() ?: smoothY,
              indexMcpX = indexMcpX,
              indexMcpY = indexMcpY,
              middleMcpX = (s["middleMcpX"] as? Number)?.toFloat() ?: (indexMcpX + 0.04f),
              middleMcpY = (s["middleMcpY"] as? Number)?.toFloat() ?: indexMcpY,
              indexStraightnessCos = (s["indexStraightnessCos"] as? Number)?.toFloat() ?: 0.96f,
              indexReachRatio = (s["indexReachRatio"] as? Number)?.toFloat() ?: 1.25f,
              isOnlyIndexExtended = (s["isOnlyIndexExtended"] as? Boolean) ?: false,
              isThumbExtended = (s["isThumbExtended"] as? Boolean) ?: false,
              isTwoFingerWand = (s["isTwoFingerWand"] as? Boolean) ?: false,
              isTwoFingerSympathetic = (s["isTwoFingerSympathetic"] as? Boolean) ?: false,
              isTwoFingersTogether = (s["isTwoFingersTogether"] as? Boolean) ?: false,
              twoFingerCenterX = (s["twoFingerCenterX"] as? Number)?.toFloat() ?: smoothX,
              twoFingerCenterY = (s["twoFingerCenterY"] as? Number)?.toFloat() ?: smoothY,
              isFourFingersNoThumb = (s["isFourFingersNoThumb"] as? Boolean) ?: false,
              fourFingerCenterX = (s["fourFingerCenterX"] as? Number)?.toFloat() ?: smoothX,
              fourFingerCenterY = (s["fourFingerCenterY"] as? Number)?.toFloat() ?: smoothY,
              inferenceAgeMs = (s["inferenceAgeMs"] as? Number)?.toLong() ?: 0L,
              twoFingerSpreadCos = (s["twoFingerSpreadCos"] as? Number)?.toFloat() ?: 1.0f,
              twoFingerSpreadRatio = (s["twoFingerSpreadRatio"] as? Number)?.toFloat() ?: 1.0f,
              isOpenPalmNeutral = (s["isOpenPalmNeutral"] as? Boolean) ?: false,
            ),
          settings = settings,
          nowMs = (s["nowMs"] as Number).toLong(),
        )
      }

      val finalSnap = processor.buildTelemetrySnapshot(0, isLowLightBoostActive = false, thermalThrottled = false)
      @Suppress("UNCHECKED_CAST")
      assertEquals("sequence $name gestures", expected["gestures"] as List<String>, gestures)
      assertEquals("sequence $name clicksCount", (expected["clicksCount"] as Number).toInt(), clicks.size)
      @Suppress("UNCHECKED_CAST")
      assertEquals("sequence $name dragPhases", expected["dragPhases"] as List<String>, dragPhases)
      assertEquals("sequence $name finalIsWandActive", expected["finalIsWandActive"], finalSnap.isWandActive)
      assertEquals("sequence $name finalIsWandDragging", expected["finalIsWandDragging"], finalSnap.isPointerDragging)
    }

    @Suppress("UNCHECKED_CAST")
    val interruptionVectors = root["wandDragInterruptionVectors"] as List<Map<String, Any?>>
    assertTrue(interruptionVectors.size >= 2)
    for (seq in interruptionVectors) {
      val name = seq["name"] as String
      val interruption = seq["interruption"] as String
      @Suppress("UNCHECKED_CAST")
      val config = seq["config"] as Map<String, Any?>
      @Suppress("UNCHECKED_CAST")
      val steps = seq["steps"] as List<Map<String, Any?>>
      @Suppress("UNCHECKED_CAST")
      val expected = seq["expected"] as Map<String, Any?>

      val gestures = mutableListOf<String>()
      val clicks = mutableListOf<NormalizedPoint>()
      val dragPhases = mutableListOf<String>()

      val processor =
        HandInteractionProcessor(
          actionForGestureProvider = { DeviceAction.GLOBAL_HOME },
          onGestureDetected = { d -> gestures.add(d.gesture.name) },
          onWandClick = { pt -> clicks.add(pt) },
          onWandDrag = { ev -> dragPhases.add(ev.phase.name.lowercase()) },
        )
      processor.updateFrameMetrics(
        width = (config["frameWidth"] as Number).toInt(),
        height = (config["frameHeight"] as Number).toInt(),
        egoSuppressed = false,
      )
      processor.updateViewportMetrics(
        width = (config["viewportWidth"] as Number).toInt(),
        height = (config["viewportHeight"] as Number).toInt(),
      )
      val settings =
        CalibrationSettings.minimalistDefaults().copy(
          wandPointerMode = WandPointerMode.valueOf(config["wandPointerMode"] as String),
          sensitivity = (config["sensitivity"] as Number).toFloat(),
          cooldownMs = (config["cooldownMs"] as Number).toLong(),
          holdDurationMs = (config["holdDurationMs"] as Number).toLong(),
        )

      for (s in steps) {
        val smoothX = (s["smoothX"] as Number).toFloat()
        val smoothY = (s["smoothY"] as Number).toFloat()
        val indexMcpX = (s["indexMcpX"] as? Number)?.toFloat() ?: smoothX
        val indexMcpY = (s["indexMcpY"] as? Number)?.toFloat() ?: (smoothY + 0.1f)
        processor.processHandFrame(
          frame =
            NormalizedHandFrame(
              source = DetectionSource.MEDIAPIPE_21,
              smoothX = smoothX,
              smoothY = smoothY,
              palmSpan = (s["palmSpan"] as? Number)?.toFloat() ?: 0.18f,
              fingerCount = (s["fingerCount"] as Number).toInt(),
              pinchRatio = 0.85f,
              isPinched = false,
              isOpenPinch = true,
              pinchDistanceCm = 6.0f,
              staticPose = (s["staticPose"] as? String)?.let { GestureType.valueOf(it) },
              airPushDetected = (s["airPushDetected"] as? Boolean) ?: false,
              speed = (s["speed"] as? Number)?.toFloat() ?: 0.08f,
              indexTipX = (s["indexTipX"] as? Number)?.toFloat() ?: smoothX,
              indexTipY = (s["indexTipY"] as? Number)?.toFloat() ?: smoothY,
              indexMcpX = indexMcpX,
              indexMcpY = indexMcpY,
              middleMcpX = (s["middleMcpX"] as? Number)?.toFloat() ?: (indexMcpX + 0.04f),
              middleMcpY = (s["middleMcpY"] as? Number)?.toFloat() ?: indexMcpY,
              indexStraightnessCos = (s["indexStraightnessCos"] as? Number)?.toFloat() ?: 0.96f,
              indexReachRatio = (s["indexReachRatio"] as? Number)?.toFloat() ?: 1.25f,
              isOnlyIndexExtended = (s["isOnlyIndexExtended"] as? Boolean) ?: false,
              isThumbExtended = (s["isThumbExtended"] as? Boolean) ?: false,
              isTwoFingerWand = (s["isTwoFingerWand"] as? Boolean) ?: false,
              isTwoFingerSympathetic = (s["isTwoFingerSympathetic"] as? Boolean) ?: false,
              isTwoFingersTogether = (s["isTwoFingersTogether"] as? Boolean) ?: false,
              twoFingerCenterX = (s["twoFingerCenterX"] as? Number)?.toFloat() ?: smoothX,
              twoFingerCenterY = (s["twoFingerCenterY"] as? Number)?.toFloat() ?: smoothY,
              isFourFingersNoThumb = (s["isFourFingersNoThumb"] as? Boolean) ?: false,
              fourFingerCenterX = (s["fourFingerCenterX"] as? Number)?.toFloat() ?: smoothX,
              fourFingerCenterY = (s["fourFingerCenterY"] as? Number)?.toFloat() ?: smoothY,
              inferenceAgeMs = (s["inferenceAgeMs"] as? Number)?.toLong() ?: 0L,
              twoFingerSpreadCos = (s["twoFingerSpreadCos"] as? Number)?.toFloat() ?: 1.0f,
              twoFingerSpreadRatio = (s["twoFingerSpreadRatio"] as? Number)?.toFloat() ?: 1.0f,
              isOpenPalmNeutral = (s["isOpenPalmNeutral"] as? Boolean) ?: false,
            ),
          settings = settings,
          nowMs = (s["nowMs"] as Number).toLong(),
        )
      }

      if (interruption == "WAND_OFF") {
        processor.updateWandMode(WandPointerMode.OFF)
      } else {
        processor.setUserSoftPaused(true)
      }

      val finalSnap = processor.buildTelemetrySnapshot(0, isLowLightBoostActive = false, thermalThrottled = false)
      @Suppress("UNCHECKED_CAST")
      assertEquals("interruption $name gestures", expected["gestures"] as List<String>, gestures)
      assertEquals("interruption $name clicksCount", (expected["clicksCount"] as Number).toInt(), clicks.size)
      @Suppress("UNCHECKED_CAST")
      assertEquals("interruption $name dragPhases", expected["dragPhases"] as List<String>, dragPhases)
      assertEquals("interruption $name finalIsWandActive", expected["finalIsWandActive"], finalSnap.isWandActive)
      assertEquals("interruption $name finalIsWandDragging", expected["finalIsWandDragging"], finalSnap.isPointerDragging)
    }
  }

  private fun parseMinimalJson(input: String): Any? {
    var idx = 0
    fun skipWs() {
      while (idx < input.length && input[idx].isWhitespace()) idx++
    }
    fun parseString(): String {
      idx++ // skip '"'
      val sb = StringBuilder()
      while (idx < input.length) {
        val c = input[idx++]
        if (c == '"') return sb.toString()
        if (c == '\\' && idx < input.length) {
          when (val esc = input[idx++]) {
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            'u' -> {
              val hex = input.substring(idx, (idx + 4).coerceAtMost(input.length))
              sb.append(hex.toInt(16).toChar())
              idx += 4
            }
            else -> sb.append(esc)
          }
        } else {
          sb.append(c)
        }
      }
      return sb.toString()
    }
    fun parseValue(): Any? {
      skipWs()
      if (idx >= input.length) return null
      return when (input[idx]) {
        '{' -> {
          idx++
          val map = LinkedHashMap<String, Any?>()
          skipWs()
          if (idx < input.length && input[idx] == '}') {
            idx++
            return map
          }
          while (idx < input.length) {
            skipWs()
            val key = parseString()
            skipWs()
            if (idx < input.length && input[idx] == ':') idx++
            map[key] = parseValue()
            skipWs()
            if (idx < input.length && input[idx] == ',') idx++
            else {
              if (idx < input.length && input[idx] == '}') idx++
              break
            }
          }
          map
        }
        '[' -> {
          idx++
          val list = ArrayList<Any?>()
          skipWs()
          if (idx < input.length && input[idx] == ']') {
            idx++
            return list
          }
          while (idx < input.length) {
            list.add(parseValue())
            skipWs()
            if (idx < input.length && input[idx] == ',') idx++
            else {
              if (idx < input.length && input[idx] == ']') idx++
              break
            }
          }
          list
        }
        '"' -> parseString()
        't' -> {
          idx += 4
          true
        }
        'f' -> {
          idx += 5
          false
        }
        'n' -> {
          idx += 4
          null
        }
        else -> {
          val start = idx
          while (idx < input.length && (input[idx].isDigit() || input[idx] in listOf('-', '+', '.', 'e', 'E'))) {
            idx++
          }
          val raw = input.substring(start, idx)
          if ('.' in raw || 'e' in raw || 'E' in raw) raw.toDouble() else raw.toLong()
        }
      }
    }
    return parseValue()
  }

  @Test
  fun `kalman filter 2d predicts trajectory and roi tracker un-crops and clears cleanly`() {
    val kf = KalmanFilter2D()
    kf.update(0.20f, 0.50f)
    kf.predict(0.05f)
    kf.update(0.28f, 0.50f)
    kf.predict(0.05f)
    kf.update(0.36f, 0.50f)

    val predicted = kf.predict(0.05f)
    assertTrue("Predicted X should lead forward past 0.36, got ${predicted.x}", predicted.x > 0.38f)

    val tracker = KalmanRoiTracker()
    tracker.observeHandBounds(NormalizedRect(0.25f, 0.30f, 0.45f, 0.55f), nowMs = 100L, isHighConfidence = true)
    val firstPeek = tracker.predictNextRoi(nowMs = 160L)
    val secondPeek = tracker.predictNextRoi(nowMs = 160L)
    assertNotNull(firstPeek)
    assertEquals(firstPeek!!.left, secondPeek!!.left, 0.0001f)
    assertEquals(firstPeek.right, secondPeek.right, 0.0001f)

    val uncropped = tracker.mapRoiPointToFrame(0.5f, 0.5f, firstPeek)
    assertTrue(abs(uncropped.x - firstPeek.centerX) < 0.02f)
    assertTrue(abs(uncropped.y - firstPeek.centerY) < 0.02f)

    val mappedRect =
      tracker.mapRoiRectToFrame(
        NormalizedRect(0.25f, 0.50f, 0.75f, 1.0f),
        NormalizedRect(0.20f, 0.30f, 0.60f, 0.70f),
      )
    assertEquals(0.30f, mappedRect.left, 0.001f)
    assertEquals(0.50f, mappedRect.top, 0.001f)
    assertEquals(0.50f, mappedRect.right, 0.001f)
    assertEquals(0.70f, mappedRect.bottom, 0.001f)

    repeat(7) { tracker.onHandMissed() }
    assertNull("Kalman ROI must clear after exceeding MAX_MISSED_FRAMES", tracker.predictNextRoi(300L))
  }

  @Test
  fun `mediapipe 21 landmark classifier cleanly separates neutral open palm, fist grab, peace v, and three fingers`() {
    fun openPalmLandmarks(): MutableList<Landmark3D> =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0.50f, 0.80f, 0f)
          1 -> Landmark3D(0.45f, 0.74f, 0f)
          2 -> Landmark3D(0.40f, 0.68f, 0f)
          3 -> Landmark3D(0.34f, 0.62f, 0f)
          4 -> Landmark3D(0.28f, 0.56f, 0f)   // Thumb extended
          5 -> Landmark3D(0.44f, 0.60f, 0f)
          6 -> Landmark3D(0.44f, 0.50f, 0f)
          7 -> Landmark3D(0.44f, 0.42f, 0f)
          8 -> Landmark3D(0.44f, 0.34f, 0f)   // Index extended
          9 -> Landmark3D(0.50f, 0.59f, 0f)
          10 -> Landmark3D(0.50f, 0.48f, 0f)
          11 -> Landmark3D(0.50f, 0.39f, 0f)
          12 -> Landmark3D(0.50f, 0.31f, 0f)  // Middle extended
          13 -> Landmark3D(0.56f, 0.60f, 0f)
          14 -> Landmark3D(0.56f, 0.50f, 0f)
          15 -> Landmark3D(0.56f, 0.42f, 0f)
          16 -> Landmark3D(0.56f, 0.34f, 0f)  // Ring extended
          17 -> Landmark3D(0.61f, 0.62f, 0f)
          18 -> Landmark3D(0.61f, 0.53f, 0f)
          19 -> Landmark3D(0.61f, 0.46f, 0f)
          20 -> Landmark3D(0.61f, 0.39f, 0f)  // Pinky extended
          else -> Landmark3D(0.5f, 0.5f, 0f)
        }
      }

    // Open palm -> neutral standby (staticPose = null, never fires actions)
    val openPalm = MediaPipeHandEngine.classify21Landmarks(openPalmLandmarks())
    assertNull(openPalm.staticPose)
    assertEquals("Palma neutra (lista)", openPalm.staticPoseLabel)
    assertTrue(openPalm.fingerCount >= 4)
    assertFalse(openPalm.isPinched)

    // Folded fist -> FIST_GRAB
    val fistPts =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0.50f, 0.80f, 0f)
          1 -> Landmark3D(0.45f, 0.74f, 0f)
          2 -> Landmark3D(0.41f, 0.68f, 0f)
          3 -> Landmark3D(0.49f, 0.64f, 0f)
          4 -> Landmark3D(0.54f, 0.63f, 0f)
          5 -> Landmark3D(0.44f, 0.60f, 0f)
          6 -> Landmark3D(0.44f, 0.55f, 0f)
          8 -> Landmark3D(0.44f, 0.67f, 0f)
          9 -> Landmark3D(0.50f, 0.59f, 0f)
          10 -> Landmark3D(0.50f, 0.54f, 0f)
          12 -> Landmark3D(0.50f, 0.66f, 0f)
          13 -> Landmark3D(0.56f, 0.60f, 0f)
          14 -> Landmark3D(0.56f, 0.55f, 0f)
          16 -> Landmark3D(0.56f, 0.67f, 0f)
          17 -> Landmark3D(0.61f, 0.62f, 0f)
          18 -> Landmark3D(0.61f, 0.58f, 0f)
          20 -> Landmark3D(0.61f, 0.68f, 0f)
          else -> Landmark3D(0.5f, 0.62f, 0f)
        }
      }
    val fist = MediaPipeHandEngine.classify21Landmarks(fistPts)
    assertEquals(GestureType.FIST_GRAB, fist.staticPose)
    assertEquals("Puño cerrado", fist.staticPoseLabel)
    assertEquals(0, fist.fingerCount)

    // Two fingers together (index + middle held together side-by-side) -> swipe ready, NOT PEACE_V
    val twoFingersTogetherPts =
      fistPts.toMutableList().apply {
        this[6] = Landmark3D(0.44f, 0.50f, 0f)
        this[7] = Landmark3D(0.44f, 0.42f, 0f)
        this[8] = Landmark3D(0.44f, 0.34f, 0f)
        this[10] = Landmark3D(0.50f, 0.48f, 0f)
        this[11] = Landmark3D(0.50f, 0.39f, 0f)
        this[12] = Landmark3D(0.50f, 0.31f, 0f)
      }
    val twoTogether = MediaPipeHandEngine.classify21Landmarks(twoFingersTogetherPts)
    assertTrue(twoTogether.isTwoFingersTogether)
    assertNull(twoTogether.staticPose)
    assertEquals("Dos dedos juntos", twoTogether.staticPoseLabel)

    // Peace V (index + middle spread clearly into V; thumb/ring/pinky curled) -> PEACE_V
    val peaceVPts =
      twoFingersTogetherPts.toMutableList().apply {
        this[6] = Landmark3D(0.41f, 0.49f, 0f)
        this[7] = Landmark3D(0.38f, 0.42f, 0f)
        this[8] = Landmark3D(0.35f, 0.34f, 0f)
        this[10] = Landmark3D(0.53f, 0.48f, 0f)
        this[11] = Landmark3D(0.56f, 0.39f, 0f)
        this[12] = Landmark3D(0.59f, 0.31f, 0f)
      }
    val peaceV = MediaPipeHandEngine.classify21Landmarks(peaceVPts)
    assertFalse(peaceV.isTwoFingersTogether)
    assertEquals(GestureType.PEACE_V, peaceV.staticPose)
    assertEquals("Dos dedos (V)", peaceV.staticPoseLabel)

    // Three fingers (index + middle + ring extended; pinky curled) -> THREE_FINGERS
    val threeFingersPts =
      twoFingersTogetherPts.toMutableList().apply {
        this[14] = Landmark3D(0.56f, 0.50f, 0f)
        this[15] = Landmark3D(0.56f, 0.42f, 0f)
        this[16] = Landmark3D(0.56f, 0.34f, 0f)
      }
    val threeFingers = MediaPipeHandEngine.classify21Landmarks(threeFingersPts)
    assertEquals(GestureType.THREE_FINGERS, threeFingers.staticPose)
    assertEquals("Tres dedos", threeFingers.staticPoseLabel)

    // Four fingers extended without thumb -> swipe ready, NOT open palm neutral
    val fourFingersNoThumbPts =
      openPalmLandmarks().apply {
        this[2] = Landmark3D(0.45f, 0.70f, 0f)
        this[3] = Landmark3D(0.50f, 0.67f, 0f)
        this[4] = Landmark3D(0.55f, 0.65f, 0f)
      }
    val fourFingersNoThumb = MediaPipeHandEngine.classify21Landmarks(fourFingersNoThumbPts)
    assertTrue(fourFingersNoThumb.isFourFingersNoThumb)
    assertFalse(fourFingersNoThumb.isOpenPalmNeutral)
    assertNull(fourFingersNoThumb.staticPose)
    assertEquals("Cuatro dedos (← →)", fourFingersNoThumb.staticPoseLabel)
  }

  @Test
  fun `metric 3d world pinch and handedness mirror mapping work accurately`() {
    val normPts = List(21) { Landmark3D(0.5f, 0.5f, 0f) }
    val worldPts =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0f, 0.08f, 0f)
          4 -> Landmark3D(0.01f, 0.0f, 0f)
          8 -> Landmark3D(0.022f, 0.008f, 0.01f)
          9 -> Landmark3D(0f, 0f, 0f)
          12 -> Landmark3D(0f, -0.06f, 0f)
          else -> Landmark3D(0f, 0.02f, 0f)
        }
      }
    val pinchedAnalysis =
      MediaPipeHandEngine.classify21Landmarks(
        landmarks3d = normPts,
        worldLandmarks3d = worldPts,
        primaryHandSide = MediaPipeHandEngine.mapHandednessLabel("Right", mirrorHorizontal = true),
      )
    assertTrue("Expected metric 3D pinch", pinchedAnalysis.isPinched)
    assertNotNull(pinchedAnalysis.pinchDistanceCm)
    assertTrue((pinchedAnalysis.pinchDistanceCm ?: 99f) < 3.2f)
    assertEquals("Der.", pinchedAnalysis.primaryHandSide)
    assertEquals("Izq.", MediaPipeHandEngine.mapHandednessLabel("Right", mirrorHorizontal = false))

    val cosStraight =
      MediaPipeHandEngine.phalanxStraightnessCos3D(
        Landmark3D(0f, 0f, 0f),
        Landmark3D(0f, -0.04f, -0.02f),
        Landmark3D(0f, -0.08f, -0.04f),
      )
    assertTrue("Straight 3D phalanx cos must be near +1.0, got $cosStraight", cosStraight > 0.99f)
  }

  @Test
  fun `21-joint skeleton smoother dampens stationary tremor across all joints`() {
    val smoother = HandSkeletonSmoother()
    val base = List(21) { i -> NormalizedPoint(0.3f + i * 0.02f, 0.5f) }
    smoother.smooth(base, nowMs = 0L)
    val jittery = List(21) { i -> NormalizedPoint(0.3f + i * 0.02f + 0.04f, 0.54f) }
    val out = smoother.smooth(jittery, nowMs = 33L)
    assertEquals(21, out.size)
    assertTrue("Expected smoothed X < raw spike ${jittery[8].x}, got ${out[8].x}", out[8].x < jittery[8].x - 0.01f)
  }

  @Test
  fun `mediapipe classifier detects only index wand pose and distinguishes 2-finger click vs extended thumb`() {
    val indexOnlyPts =
      MutableList(21) { i ->
        when (i) {
          0 -> Landmark3D(0.50f, 0.80f, 0f)
          1 -> Landmark3D(0.45f, 0.74f, 0f)
          2 -> Landmark3D(0.40f, 0.68f, 0f)
          3 -> Landmark3D(0.35f, 0.64f, 0f)
          4 -> Landmark3D(0.31f, 0.60f, 0f) // Extended outward thumb (>= 0.48 * palmSpan)
          5 -> Landmark3D(0.44f, 0.60f, 0f)
          6 -> Landmark3D(0.44f, 0.50f, 0f)
          7 -> Landmark3D(0.44f, 0.41f, 0f)
          8 -> Landmark3D(0.44f, 0.32f, 0f) // Index straight up
          9 -> Landmark3D(0.50f, 0.59f, 0f)
          10 -> Landmark3D(0.50f, 0.56f, 0f)
          12 -> Landmark3D(0.50f, 0.66f, 0f)
          13 -> Landmark3D(0.56f, 0.60f, 0f)
          14 -> Landmark3D(0.56f, 0.57f, 0f)
          16 -> Landmark3D(0.56f, 0.67f, 0f)
          17 -> Landmark3D(0.61f, 0.62f, 0f)
          18 -> Landmark3D(0.61f, 0.59f, 0f)
          20 -> Landmark3D(0.61f, 0.68f, 0f)
          else -> Landmark3D(0.50f, 0.62f, 0f)
        }
      }
    val extended = MediaPipeHandEngine.classify21Landmarks(indexOnlyPts)
    assertTrue("Only-index pose must set isOnlyIndexExtended=true", extended.isOnlyIndexExtended)
    assertTrue(extended.isThumbExtended)
    assertNull("Only-index pose must not falsely fire staticPose", extended.staticPose)
    assertTrue("Straight index cosine must stay near 1.0", extended.indexStraightnessCos > 0.90f)

    // 2 fingers (index + middle, thumb folded across palm) -> 2-finger click pose
    val twoFingerClickPts =
      indexOnlyPts.toMutableList().apply {
        this[2] = Landmark3D(0.45f, 0.68f, 0f)
        this[3] = Landmark3D(0.50f, 0.65f, 0f)
        this[4] = Landmark3D(0.54f, 0.64f, 0f)
        this[9] = Landmark3D(0.495f, 0.59f, 0f)
        this[10] = Landmark3D(0.488f, 0.50f, 0f)
        this[11] = Landmark3D(0.482f, 0.41f, 0f)
        this[12] = Landmark3D(0.478f, 0.32f, 0f)
      }
    val clickRes = MediaPipeHandEngine.classify21Landmarks(twoFingerClickPts)
    assertFalse(clickRes.isOnlyIndexExtended)
    assertTrue(clickRes.isTwoFingerWand)
    assertFalse("Folded thumb must set isThumbExtended=false", clickRes.isThumbExtended)

    // Extended thumb + index + middle sets isThumbExtended=true without falsely opening palm
    val threeFingerPts =
      twoFingerClickPts.toMutableList().apply {
        this[2] = indexOnlyPts[2]
        this[3] = indexOnlyPts[3]
        this[4] = indexOnlyPts[4]
      }
    val dragRes = MediaPipeHandEngine.classify21Landmarks(threeFingerPts)
    assertTrue(dragRes.isTwoFingerWand)
    assertTrue("Extended thumb + index + middle must set isThumbExtended=true", dragRes.isThumbExtended)
    assertFalse("3 fingers without ring/pinky must keep isOpenPalmNeutral=false", dragRes.isOpenPalmNeutral)
  }

  @Test
  fun `wand pointer fsm clicks on 2 fingers, drags on open palm, and auto-exits after 1s inactivity`() {
    val fsm = WandPointerFsm()
    val armInput =
      WandPointerInput(
        indexTipX = 0.50f,
        indexTipY = 0.48f,
        indexMcpX = 0.50f,
        indexMcpY = 0.62f,
        middleMcpX = 0.54f,
        middleMcpY = 0.62f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.35f,
        isOnlyIndexExtended = true,
        isThumbExtended = false,
        isOpenPalmNeutral = false,
        palmVelocity = 0.05f,
      )
    val startOut = fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 100L)
    assertFalse(startOut.isActive)
    assertEquals(WandPointerState.INACTIVE, startOut.state)

    val armed = fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 100L + WandPointerFsm.ENTRY_HOLD_MS + 10L)
    assertTrue("Holding only-index steady must arm wand", armed.isActive)
    assertEquals(WandPointerState.AIMING_ARMED, armed.state)
    val lockedPos = armed.cursorPosition!!

    // Lift middle finger (even with slight spread, thumb folded!) -> locks cursor into TWO_FINGER_PENDING
    val twoFingerUp =
      fsm.update(
        armInput.copy(
          indexTipX = 0.58f,
          indexTipY = 0.55f,
          isOnlyIndexExtended = false,
          isThumbExtended = false,
          isTwoFingerWand = true,
          twoFingerSpreadCos = 0.89f,
          twoFingerSpreadRatio = 2.15f,
        ),
        WandPointerMode.AUTO_WAND,
        nowMs = 440L,
      )
    assertEquals(WandPointerState.TWO_FINGER_PENDING, twoFingerUp.state)
    assertTrue(twoFingerUp.isClickLocked)
    assertNull(twoFingerUp.clickTriggeredAt)
    assertEquals(lockedPos.x, twoFingerUp.cursorPosition!!.x, 0.0001f)
    assertEquals(lockedPos.y, twoFingerUp.cursorPosition!!.y, 0.0001f)

    // Quick drop back to 1 finger fires click cleanly at locked coordinate
    val quickClickOut = fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 500L)
    assertNotNull("Quick 2-finger lift + drop must trigger wand click", quickClickOut.clickTriggeredAt)
    assertEquals(lockedPos.x, quickClickOut.clickTriggeredAt!!.x, 0.0001f)
    assertEquals(lockedPos.y, quickClickOut.clickTriggeredAt!!.y, 0.0001f)
    assertEquals(WandPointerState.AIMING_ARMED, quickClickOut.state)

    // 3-finger (+thumb) pose with ring/pinky folded must NOT enter DRAGGING
    fsm.update(
      armInput.copy(
        isOnlyIndexExtended = false,
        isThumbExtended = true,
        isTwoFingerWand = true,
        isOpenPalmNeutral = false,
      ),
      WandPointerMode.AUTO_WAND,
      nowMs = 700L,
    )
    val threeFingerCheck =
      fsm.update(
        armInput.copy(
          isOnlyIndexExtended = false,
          isThumbExtended = true,
          isTwoFingerWand = true,
          isOpenPalmNeutral = false,
        ),
        WandPointerMode.AUTO_WAND,
        nowMs = 700L + WandPointerFsm.OPEN_PALM_DRAG_CONFIRM_MS + 10L,
      )
    assertNotEquals(WandPointerState.DRAGGING, fsm.state)
    assertNull(threeFingerCheck.dragEvent)
    fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 780L)

    // Open palm >= OPEN_PALM_DRAG_CONFIRM_MS -> enters DRAGGING with knuckle-bridge MOVE and END without stray click
    val dragPending =
      fsm.update(
        armInput.copy(
          isOnlyIndexExtended = false,
          isThumbExtended = true,
          isOpenPalmNeutral = true,
        ),
        WandPointerMode.AUTO_WAND,
        nowMs = 800L,
      )
    assertEquals(WandPointerState.AIMING_ARMED, dragPending.state)

    val dragStart =
      fsm.update(
        armInput.copy(
          isOnlyIndexExtended = false,
          isThumbExtended = true,
          isOpenPalmNeutral = true,
        ),
        WandPointerMode.AUTO_WAND,
        nowMs = 800L + WandPointerFsm.OPEN_PALM_DRAG_CONFIRM_MS + 6L,
      )
    assertTrue(dragStart.isDragging)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.START, dragStart.dragEvent?.phase)
    assertNull("Drag start must not fire a tap click", dragStart.clickTriggeredAt)

    val dragRight =
      fsm.update(
        armInput.copy(
          indexMcpX = 0.58f,
          middleMcpX = 0.62f,
          isOnlyIndexExtended = false,
          isThumbExtended = true,
          isOpenPalmNeutral = true,
        ),
        WandPointerMode.AUTO_WAND,
        nowMs = 900L,
      )
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.MOVE, dragRight.dragEvent?.phase)
    assertEquals("Cursor must remain anchored during DRAGGING", lockedPos.x, dragRight.cursorPosition!!.x, 0.0001f)
    assertEquals("Cursor Y must remain anchored during DRAGGING", lockedPos.y, dragRight.cursorPosition!!.y, 0.0001f)
    assertTrue("Anchored palm move right must emit positive deltaX", (dragRight.dragEvent?.deltaX ?: 0f) > 0f)

    val dragLeft =
      fsm.update(
        armInput.copy(
          indexMcpX = 0.42f,
          middleMcpX = 0.46f,
          isOnlyIndexExtended = false,
          isThumbExtended = true,
          isOpenPalmNeutral = true,
        ),
        WandPointerMode.AUTO_WAND,
        nowMs = 950L,
      )
    assertEquals(WandPointerState.DRAGGING, fsm.state)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.MOVE, dragLeft.dragEvent?.phase)
    assertEquals("Cursor must stay anchored on left palm sweep", lockedPos.x, dragLeft.cursorPosition!!.x, 0.0001f)
    assertTrue("Anchored palm move left must emit negative deltaX", (dragLeft.dragEvent?.deltaX ?: 0f) < 0f)

    // Fold back to 1 finger (>= 50ms) ends drag cleanly with NO stray click
    fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 1000L)
    val dragEnd = fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 1060L)
    assertFalse(dragEnd.isDragging)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.END, dragEnd.dragEvent?.phase)
    assertNull("Ending drag must never emit a stray tap click", dragEnd.clickTriggeredAt)

    // Folding back to 2 fingers (>= 110ms) also ends drag cleanly with NO stray click
    fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 1250L)
    fsm.update(armInput.copy(isOnlyIndexExtended = false, isOpenPalmNeutral = true), WandPointerMode.AUTO_WAND, nowMs = 1280L)
    fsm.update(armInput.copy(isOnlyIndexExtended = false, isOpenPalmNeutral = true), WandPointerMode.AUTO_WAND, nowMs = 1330L)
    assertEquals(WandPointerState.DRAGGING, fsm.state)
    fsm.update(armInput.copy(isOnlyIndexExtended = false, isTwoFingerWand = true, isThumbExtended = false, isOpenPalmNeutral = false), WandPointerMode.AUTO_WAND, nowMs = 1370L)
    val twoFingerReleaseEnd = fsm.update(armInput.copy(isOnlyIndexExtended = false, isTwoFingerWand = true, isThumbExtended = false, isOpenPalmNeutral = false), WandPointerMode.AUTO_WAND, nowMs = 1490L)
    assertFalse(twoFingerReleaseEnd.isDragging)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.END, twoFingerReleaseEnd.dragEvent?.phase)
    assertNull(twoFingerReleaseEnd.clickTriggeredAt)

    // Verify adaptive ROI centers neutral point in both portrait and landscape
    val portraitPt = WandPointerFsm.mapCameraPointToScreen(0.50f, 0.48f, frameAspectRatio = 0.75f, viewportAspectRatio = 0.56f)
    val landscapePt = WandPointerFsm.mapCameraPointToScreen(0.50f, 0.48f, frameAspectRatio = 1.77f, viewportAspectRatio = 1.77f)
    assertEquals(0.50f, portraitPt.x, 0.03f)
    assertEquals(0.50f, portraitPt.y, 0.03f)
    assertEquals(0.50f, landscapePt.x, 0.03f)
    assertEquals(0.50f, landscapePt.y, 0.03f)

    // Holding closed fist / non-wand posture for WAND_INACTIVITY_EXIT_MS (1000ms) automatically exits AUTO_WAND
    val nonWandInput = armInput.copy(isOnlyIndexExtended = false, isTwoFingerWand = false, isOpenPalmNeutral = false)
    val waitStart = fsm.update(nonWandInput, WandPointerMode.AUTO_WAND, nowMs = 1600L)
    assertTrue(waitStart.isActive)
    val autoExit = fsm.update(nonWandInput, WandPointerMode.AUTO_WAND, nowMs = 1600L + WandPointerFsm.WAND_INACTIVITY_EXIT_MS)
    assertFalse("1s without wand finger must exit AUTO_WAND automatically", autoExit.isActive)
    assertTrue(autoExit.justExited)
  }

  @Test
  fun `wand pointer fsm dwell click latches once without repeating and closes drag cleanly on open palm`() {
    val fsm = WandPointerFsm()
    val armInput =
      WandPointerInput(
        indexTipX = 0.50f,
        indexTipY = 0.48f,
        indexMcpX = 0.50f,
        indexMcpY = 0.62f,
        middleMcpX = 0.54f,
        middleMcpY = 0.62f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.35f,
        isOnlyIndexExtended = true,
        isOpenPalmNeutral = false,
        palmVelocity = 0.05f,
      )

    fsm.update(armInput, WandPointerMode.ALWAYS_ON, nowMs = 900L)
    fsm.update(armInput, WandPointerMode.ALWAYS_ON, nowMs = 1020L)
    assertEquals(WandPointerState.AIMING_ARMED, fsm.state)

    val togetherFrame =
      armInput.copy(
        isOnlyIndexExtended = false,
        isTwoFingerWand = true,
        twoFingerSpreadCos = 0.985f,
        twoFingerSpreadRatio = 1.20f,
      )
    fsm.update(togetherFrame, WandPointerMode.ALWAYS_ON, nowMs = 1080L)
    assertEquals(WandPointerState.TWO_FINGER_PENDING, fsm.state)

    val dwellClick =
      fsm.update(
        togetherFrame,
        WandPointerMode.ALWAYS_ON,
        nowMs = 1080L + WandPointerFsm.TWO_FINGER_CLICK_DWELL_MS + 10L,
      )
    assertNotNull(dwellClick.clickTriggeredAt)
    assertEquals(WandPointerState.AIMING_ARMED, fsm.state)

    // Staying together must NOT fire a repeat click
    val repeatFrame =
      fsm.update(
        togetherFrame,
        WandPointerMode.ALWAYS_ON,
        nowMs = 1080L + WandPointerFsm.TWO_FINGER_CLICK_DWELL_MS + 90L,
      )
    assertNull(repeatFrame.clickTriggeredAt)

    // Return to 1 finger then closed fist (>= 1000ms) exits AUTO_WAND cleanly
    fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 1400L)
    fsm.update(armInput, WandPointerMode.AUTO_WAND, nowMs = 1560L)
    val fistInput = armInput.copy(isOnlyIndexExtended = false, isTwoFingerWand = false, isOpenPalmNeutral = false)
    fsm.update(fistInput, WandPointerMode.AUTO_WAND, nowMs = 1600L)
    val fistExit = fsm.update(fistInput, WandPointerMode.AUTO_WAND, nowMs = 1600L + WandPointerFsm.WAND_INACTIVITY_EXIT_MS)
    assertFalse(fistExit.isActive)
    assertTrue(fistExit.justExited)
  }

  @Test
  fun `wand pointer fsm progressive drag, aiming blur bridge, and V perspective flicker work cleanly`() {
    assertEquals(0.02f, WandPointerFsm.computeProgressiveDragDelta(0.02f), 0.0001f)
    val wideDelta = WandPointerFsm.computeProgressiveDragDelta(0.50f)
    assertTrue("Wide sweep should accelerate beyond 0.50f, got $wideDelta", wideDelta > 0.80f)

    val fsm = WandPointerFsm()
    val base =
      WandPointerInput(
        indexTipX = 0.50f,
        indexTipY = 0.48f,
        indexMcpX = 0.50f,
        indexMcpY = 0.62f,
        middleMcpX = 0.54f,
        middleMcpY = 0.62f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.30f,
        isOnlyIndexExtended = true,
        isOpenPalmNeutral = false,
        palmVelocity = 0.05f,
      )
    fsm.update(base, WandPointerMode.ALWAYS_ON, nowMs = 1000L)
    val armed = fsm.update(base, WandPointerMode.ALWAYS_ON, nowMs = 1120L)
    val initialX = armed.cursorPosition!!.x

    // Brief blurred index pose (< 85ms) still updates cursor smoothly
    val blurred =
      fsm.update(
        base.copy(
          indexTipX = 0.64f,
          isOnlyIndexExtended = false,
          indexStraightnessCos = 0.60f,
          indexReachRatio = 0.95f,
        ),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1155L,
      )
    assertTrue("Blurred aiming pose should keep cursor advancing", blurred.cursorPosition!!.x > initialX + 0.05f)

    // Enter open-palm drag
    fsm.update(base.copy(indexTipX = 0.64f), WandPointerMode.ALWAYS_ON, nowMs = 1180L)
    fsm.update(
      base.copy(isOnlyIndexExtended = false, isOpenPalmNeutral = true),
      WandPointerMode.ALWAYS_ON,
      nowMs = 1220L,
    )
    val started =
      fsm.update(
        base.copy(isOnlyIndexExtended = false, isOpenPalmNeutral = true),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1270L,
      )
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.START, started.dragEvent?.phase)

    // 85ms brief 2-finger flicker (< 110ms) keeps DRAGGING alive
    val flicker =
      fsm.update(
        base.copy(
          indexMcpX = 0.42f,
          middleMcpX = 0.46f,
          isOnlyIndexExtended = false,
          isThumbExtended = false,
          isTwoFingerWand = true,
          isOpenPalmNeutral = false,
        ),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1355L,
      )
    assertEquals(WandPointerState.DRAGGING, fsm.state)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.MOVE, flicker.dragEvent?.phase)
  }

  @Test
  fun `wand drag physics plans ballistic fling tail on horizontal screen switches and skips tail on vertical scroll`() {
    val (vx, vy) = WandDragPhysics.updateDragVelocity(0f, 0f, dx = -300f, dy = 10f, dtMs = 100L)
    assertTrue("Velocity X should be negative for left drag, got $vx", vx < -1000f)
    assertTrue(abs(vy) < 200f)

    val (decayedX, _) = WandDragPhysics.decayVelocity(vx, vy, idleMs = 140L)
    assertTrue(abs(decayedX) < abs(vx) && decayedX < 0f)

    val rtlFling =
      WandDragPhysics.planDragEndStroke(
        startPx = 820f,
        startPy = 1000f,
        endPx = 540f,
        endPy = 1020f,
        vxPxPerSec = -900f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertTrue("Horizontal RTL sweep should produce ballistic fling tail", rtlFling.hasFlingTail)
    assertEquals(WandDragPhysics.FLING_TAIL_DURATION_MS, rtlFling.durationMs)
    assertTrue(rtlFling.targetPx < 540f && rtlFling.targetPx >= 1080f * 0.04f - 0.1f)

    val verticalScroll =
      WandDragPhysics.planDragEndStroke(
        startPx = 540f,
        startPy = 800f,
        endPx = 520f,
        endPy = 1400f,
        vxPxPerSec = -20f,
        vyPxPerSec = 950f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertFalse("Vertical scroll must not generate horizontal fling tail", verticalScroll.hasFlingTail)
    assertEquals(WandDragPhysics.NORMAL_END_DURATION_MS, verticalScroll.durationMs)

    val opposingVelocity =
      WandDragPhysics.planDragEndStroke(
        startPx = 200f,
        startPy = 1000f,
        endPx = 460f,
        endPy = 1000f,
        vxPxPerSec = -950f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertFalse("Opposing final velocity should cancel fling tail", opposingVelocity.hasFlingTail)

    // Starting on right side and dragging to near-left edge saturates fling room and requests completion swipe
    val edgeSaturatedRtl =
      WandDragPhysics.planDragEndStroke(
        startPx = 880f,
        startPy = 1200f,
        endPx = 80f,
        endPy = 1210f,
        vxPxPerSec = -40f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertTrue("Edge-saturated opposite-side sweep must trigger completion swipe", edgeSaturatedRtl.needsSwipeCompletion)

    // Opposite-side crossing (right >= 0.56 to left <= 0.48) completes even with modest distance and brief release pause
    val oppositeSideCross =
      WandDragPhysics.planDragEndStroke(
        startPx = 660f,
        startPy = 1200f,
        endPx = 490f,
        endPy = 1205f,
        vxPxPerSec = 0f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertTrue("Crossing from right side to left side must produce fling tail", oppositeSideCross.hasFlingTail)

    // Peak aligned velocity preserves fast fling despite small finger-curl recoil at release
    val peakRecoveredLtr =
      WandDragPhysics.planDragEndStroke(
        startPx = 300f,
        startPy = 1200f,
        endPx = 450f,
        endPy = 1200f,
        vxPxPerSec = -180f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
        peakAlignedVxPxPerSec = 1100f,
      )
    assertTrue("Peak aligned velocity should keep fast sweep alive across brief release recoil", peakRecoveredLtr.hasFlingTail)

    // Opposite-side full cross must keep fling tail even if wrist bounces at lift AND stay clear of 5% edge-back zone
    val crossBounceRtl =
      WandDragPhysics.planDragEndStroke(
        startPx = 820f,
        startPy = 1200f,
        endPx = 180f,
        endPy = 1210f,
        vxPxPerSec = 980f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertTrue("Wide opposite-side sweep must keep fling tail despite late lift bounce", crossBounceRtl.hasFlingTail)
    assertTrue("Fling endpoint must stay clear of 5% edge-back zone", crossBounceRtl.targetPx >= 1080f * 0.052f - 0.1f)
    val leftPalmTouch =
      WandDragPhysics.resolveScreenSwitchTouchPoint(
        startPx = 540f,
        handPx = 300f,
        handPy = 1100f,
        handStartPx = 540f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertTrue("Moving open palm left must sweep touch right for previous/back screen", leftPalmTouch.first > 540f)
    assertEquals(1100f, leftPalmTouch.second, 0.1f)

    val rightPalmTouch =
      WandDragPhysics.resolveScreenSwitchTouchPoint(
        startPx = 540f,
        handPx = 780f,
        handPy = 1250f,
        handStartPx = 540f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
      )
    assertTrue("Moving open palm right must sweep touch left for next/forward screen", rightPalmTouch.first < 540f)
    assertEquals(1250f, rightPalmTouch.second, 0.1f)

    val edgeSaturatedForward =
      WandDragPhysics.planDragEndStroke(
        startPx = 220f,
        startPy = 1200f,
        endPx = 60f,
        endPy = 1205f,
        vxPxPerSec = 0f,
        vyPxPerSec = 0f,
        boundsLeft = 0f,
        boundsTop = 0f,
        boundsRight = 1080f,
        boundsBottom = 2400f,
        intendedDxPx = -320f,
      )
    assertTrue("Edge-saturated forward sweep with intendedDxPx must request completion swipe", edgeSaturatedForward.needsSwipeCompletion)

    val anchorScroll =
      WandDragPhysics.planAnchorNavigation(
        deltaX = 0.01f,
        deltaY = -0.10f,
        dispatchedScrollY = 0f,
        horizontalSwitchFired = false,
      )
    assertEquals(WandDragPhysics.AnchorNavigationKind.SCROLL_STEP, anchorScroll.kind)
    assertTrue(anchorScroll.strokeShiftNormY < 0f)

    val anchorNext =
      WandDragPhysics.planAnchorNavigation(
        deltaX = 0.22f,
        deltaY = 0.03f,
        dispatchedScrollY = 0f,
        horizontalSwitchFired = false,
      )
    assertEquals(WandDragPhysics.AnchorNavigationKind.SWITCH_NEXT_RIGHT_TO_LEFT, anchorNext.kind)

    val anchorPrev =
      WandDragPhysics.planAnchorNavigation(
        deltaX = -0.22f,
        deltaY = 0.02f,
        dispatchedScrollY = 0f,
        horizontalSwitchFired = false,
      )
    assertEquals(WandDragPhysics.AnchorNavigationKind.SWITCH_PREV_LEFT_TO_RIGHT, anchorPrev.kind)

    val anchorLatched =
      WandDragPhysics.planAnchorNavigation(
        deltaX = 0.30f,
        deltaY = -0.20f,
        dispatchedScrollY = 0f,
        horizontalSwitchFired = true,
      )
    assertEquals(WandDragPhysics.AnchorNavigationKind.NONE, anchorLatched.kind)
  }

  @Test
  fun `wand pointer fsm freezes drag cursor during release confirmation when knuckles recoil`() {
    val fsm = WandPointerFsm()
    val base =
      WandPointerInput(
        indexTipX = 0.78f,
        indexTipY = 0.50f,
        indexMcpX = 0.74f,
        indexMcpY = 0.58f,
        middleMcpX = 0.78f,
        middleMcpY = 0.58f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.32f,
        isOnlyIndexExtended = true,
        isOpenPalmNeutral = false,
        palmVelocity = 0.04f,
      )
    fsm.update(base, WandPointerMode.ALWAYS_ON, nowMs = 1000L)
    fsm.update(base, WandPointerMode.ALWAYS_ON, nowMs = 1110L)

    val dragSweep =
      base.copy(
        isOnlyIndexExtended = false,
        isOpenPalmNeutral = true,
      )
    fsm.update(dragSweep, WandPointerMode.ALWAYS_ON, nowMs = 1130L)
    fsm.update(dragSweep, WandPointerMode.ALWAYS_ON, nowMs = 1180L)

    val swept =
      fsm.update(
        dragSweep.copy(indexMcpX = 0.32f, middleMcpX = 0.36f),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1215L,
      )
    val peakAnchoredX = swept.dragEvent!!.position.x
    val peakLeftDeltaX = swept.dragEvent!!.deltaX
    assertTrue("Anchored sweep left should yield negative deltaX, got $peakLeftDeltaX", peakLeftDeltaX < -0.1f)

    val releasePending =
      fsm.update(
        base.copy(indexMcpX = 0.58f, middleMcpX = 0.62f, isOnlyIndexExtended = true),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1245L,
      )
    assertEquals(WandPointerState.DRAGGING, fsm.state)
    assertEquals(peakAnchoredX, releasePending.dragEvent!!.position.x, 0.0001f)
    assertEquals(peakLeftDeltaX, releasePending.dragEvent!!.deltaX, 0.0001f)

    val endOut =
      fsm.update(
        base.copy(indexMcpX = 0.62f, middleMcpX = 0.66f, isOnlyIndexExtended = true),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1305L,
      )
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.END, endOut.dragEvent?.phase)
    assertEquals(peakAnchoredX, endOut.dragEvent!!.position.x, 0.0001f)
    assertEquals(peakLeftDeltaX, endOut.dragEvent!!.deltaX, 0.0001f)
  }

  @Test
  fun `kinematics fsm triggers swipe after stationary pre-hold and resists fast sweep two-finger blur`() {
    // 1. Pre-hold stationary samples inside history buffer followed by 150ms right stroke must still trigger SWIPE_RIGHT
    val fsm = GestureKinematicsFsm()
    fsm.update(0.28f, 0.36f, shoulderY = 0.86f, bodyScale = 0.42f, sensitivity = 0.58f, holdDurationMs = 340, nowMs = 1000L, allowVerticalSwipes = false, allowHold = false)
    fsm.update(0.285f, 0.36f, shoulderY = 0.86f, bodyScale = 0.42f, sensitivity = 0.58f, holdDurationMs = 340, nowMs = 1150L, allowVerticalSwipes = false, allowHold = false)
    fsm.update(0.29f, 0.36f, shoulderY = 0.86f, bodyScale = 0.42f, sensitivity = 0.58f, holdDurationMs = 340, nowMs = 1280L, allowVerticalSwipes = false, allowHold = false)
    fsm.update(0.43f, 0.39f, shoulderY = 0.86f, bodyScale = 0.42f, sensitivity = 0.58f, holdDurationMs = 340, nowMs = 1340L, allowVerticalSwipes = false, allowHold = false)
    val swipeAfterPreHold =
      fsm.update(0.60f, 0.42f, shoulderY = 0.86f, bodyScale = 0.42f, sensitivity = 0.58f, holdDurationMs = 340, nowMs = 1420L, allowVerticalSwipes = false, allowHold = false)
    assertEquals(GestureType.SWIPE_RIGHT, swipeAfterPreHold.detectedGesture)

    // 2. Rapid fingertip whip ignores 1-frame blurry two-finger detection without locking click
    val wand = WandPointerFsm()
    val base =
      WandPointerInput(
        indexTipX = 0.25f,
        indexTipY = 0.48f,
        indexMcpX = 0.30f,
        indexMcpY = 0.58f,
        middleMcpX = 0.34f,
        middleMcpY = 0.58f,
        indexStraightnessCos = 0.96f,
        indexReachRatio = 1.25f,
        isOnlyIndexExtended = true,
        isOpenPalmNeutral = false,
        palmVelocity = 0.1f,
        indexTipVelocity = 0.1f,
      )
    wand.update(base, WandPointerMode.ALWAYS_ON, nowMs = 1000L)
    val armed = wand.update(base, WandPointerMode.ALWAYS_ON, nowMs = 1100L)
    val startX = armed.cursorPosition!!.x

    wand.update(base.copy(indexTipX = 0.38f, indexTipVelocity = 2.2f), WandPointerMode.ALWAYS_ON, nowMs = 1116L)
    val blurMove =
      wand.update(
        base.copy(
          indexTipX = 0.55f,
          isOnlyIndexExtended = false,
          isTwoFingerWand = true,
          palmVelocity = 0.4f,
          indexTipVelocity = 2.4f,
        ),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1132L,
      )
    assertFalse("Single blurred middle-finger frame during fast fingertip whip must not lock cursor", blurMove.isClickLocked)
    assertTrue(blurMove.cursorPosition!!.x > startX + 0.08f)

    // Land & click cleanly without snapping backward to stale anchor
    val landed = wand.update(base.copy(indexTipX = 0.72f, indexTipVelocity = 0.04f), WandPointerMode.ALWAYS_ON, nowMs = 1168L)
    val locked =
      wand.update(
        base.copy(
          indexTipX = 0.72f,
          isOnlyIndexExtended = false,
          isTwoFingerWand = true,
          palmVelocity = 0.04f,
          indexTipVelocity = 0.04f,
        ),
        WandPointerMode.ALWAYS_ON,
        nowMs = 1188L,
      )
    assertTrue(locked.isClickLocked)
    assertTrue(abs(locked.cursorPosition!!.x - landed.cursorPosition!!.x) <= 0.045f)
  }

  @Test
  fun `shared golden oneEuroVectors match Kotlin OneEuroFilter and handle non-finite inputs`() {
    val jsonFile =
      listOf(
        File("../shared/vision-golden-vectors.json"),
        File("shared/vision-golden-vectors.json"),
      ).firstOrNull { it.exists() }
    assertNotNull("Expected shared/vision-golden-vectors.json to exist", jsonFile)

    @Suppress("UNCHECKED_CAST")
    val root = parseMinimalJson(jsonFile!!.readText()) as Map<String, Any?>
    assertEquals(4L, (root["version"] as Number).toLong())
    @Suppress("UNCHECKED_CAST")
    val oneEuroVectors = root["oneEuroVectors"] as List<Map<String, Any?>>
    assertTrue(oneEuroVectors.size >= 3)

    for (vec in oneEuroVectors) {
      val name = vec["name"] as String
      val tol = (vec["tolerance"] as Number).toFloat()
      val filter =
        OneEuroFilter(
          minCutoff = (vec["minCutoff"] as Number).toFloat(),
          beta = (vec["beta"] as Number).toFloat(),
          dCutoff = (vec["dCutoff"] as Number).toFloat(),
        )
      @Suppress("UNCHECKED_CAST")
      val samples = vec["samples"] as List<Map<String, Any?>>
      for (s in samples) {
        val actual = filter.filter((s["value"] as Number).toFloat(), (s["nowMs"] as Number).toLong())
        val expected = (s["expected"] as Number).toFloat()
        assertEquals("oneEuroVector $name @ ${s["nowMs"]}", expected, actual, tol)
      }
    }

    val safeFilter = OneEuroFilter(minCutoff = Float.NaN, beta = -4f, dCutoff = 0f)
    assertEquals(0.42f, safeFilter.filter(0.42f, 100L), 0.0001f)
    assertEquals(0.42f, safeFilter.filter(Float.NaN, 116L), 0.0001f)
    assertEquals(0.42f, safeFilter.filter(Float.POSITIVE_INFINITY, 132L), 0.0001f)
    assertEquals(0.42f, safeFilter.filter(Float.NEGATIVE_INFINITY, 148L), 0.0001f)
    assertFalse(safeFilter.filter(0.55f, 164L).isNaN())
  }

  @Test
  fun `processor populates lastHandSeenElapsedMs and cancels active drags cleanly with CANCEL phase`() {
    val dragEvents = CopyOnWriteArrayList<com.aistudio.gestocam.vnxrkq.vision.WandDragEvent>()
    val clicks = CopyOnWriteArrayList<NormalizedPoint>()
    val gestures = CopyOnWriteArrayList<String>()

    val processor =
      HandInteractionProcessor(
        actionForGestureProvider = { DeviceAction.GLOBAL_HOME },
        onGestureDetected = { gestures.add(it.gesture.name) },
        onWandClick = { clicks.add(it) },
        onWandDrag = { dragEvents.add(it) },
      )
    val settings = CalibrationSettings.minimalistDefaults().copy(wandPointerMode = WandPointerMode.ALWAYS_ON)
    val armFrame =
      NormalizedHandFrame(
        source = DetectionSource.MEDIAPIPE_21,
        smoothX = 0.55f,
        smoothY = 0.50f,
        fingerCount = 1,
        indexTipX = 0.55f,
        indexTipY = 0.50f,
        indexMcpX = 0.55f,
        indexMcpY = 0.58f,
        middleMcpX = 0.59f,
        middleMcpY = 0.58f,
        rawIndexTipX = 0.55f,
        rawIndexTipY = 0.50f,
        rawIndexMcpX = 0.55f,
        rawIndexMcpY = 0.58f,
        rawMiddleMcpX = 0.59f,
        rawMiddleMcpY = 0.58f,
        isOnlyIndexExtended = true,
      )

    processor.processHandFrame(armFrame, settings, nowMs = 1000L)
    processor.processHandFrame(armFrame, settings, nowMs = 1120L)
    val snapArmed = processor.buildTelemetrySnapshot(0, isLowLightBoostActive = false, thermalThrottled = false)
    assertEquals(1120L, snapArmed.lastHandSeenElapsedMs)

    val openPalmFrame =
      armFrame.copy(
        fingerCount = 5,
        isOnlyIndexExtended = false,
        isThumbExtended = true,
        isOpenPalmNeutral = true,
      )
    processor.processHandFrame(openPalmFrame, settings, nowMs = 1150L)
    processor.processHandFrame(openPalmFrame, settings, nowMs = 1205L)
    assertTrue(processor.buildTelemetrySnapshot(0, false, false).isPointerDragging)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.START, dragEvents.last().phase)

    // Disabling wand mode mid-drag must emit CANCEL (not END)
    processor.updateWandMode(WandPointerMode.OFF)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.CANCEL, dragEvents.last().phase)
    assertFalse(processor.buildTelemetrySnapshot(0, false, false).isPointerDragging)

    // Re-enter drag and call explicit cancelActiveDrag() -> also emits CANCEL with zero stray clicks/gestures
    processor.updateWandMode(WandPointerMode.ALWAYS_ON)
    processor.processHandFrame(armFrame, settings, nowMs = 1300L)
    processor.processHandFrame(armFrame, settings, nowMs = 1420L)
    processor.processHandFrame(openPalmFrame, settings, nowMs = 1450L)
    processor.processHandFrame(openPalmFrame, settings, nowMs = 1505L)
    val countBeforeCancel = dragEvents.size
    processor.cancelActiveDrag()
    assertEquals(countBeforeCancel + 1, dragEvents.size)
    assertEquals(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.CANCEL, dragEvents.last().phase)
    assertTrue(clicks.isEmpty())
    assertTrue(gestures.isEmpty())
  }

  @Test
  fun `truly old out-of-order timestamps are discarded without mutating FSMs or ROI state`() {
    // 1. PoseDwellTracker preserves ongoing PEACE_V hold despite stale frame >50ms behind
    val dwell = com.aistudio.gestocam.vnxrkq.vision.PoseDwellTracker()
    assertNull(dwell.update(GestureType.PEACE_V, false, 0.5f, 0.5f, 0.04f, 340L, 1000L))
    assertNull(dwell.update(GestureType.PEACE_V, false, 0.5f, 0.5f, 0.04f, 340L, 1200L))
    assertNull(dwell.update(GestureType.FIST_GRAB, false, 0.9f, 0.9f, 0.04f, 340L, 900L))
    assertEquals(GestureType.PEACE_V, dwell.update(GestureType.PEACE_V, false, 0.5f, 0.5f, 0.04f, 340L, 1360L))

    // 2. GestureKinematicsFsm discards stale frame without breaking SWIPE_RIGHT
    val fsm = GestureKinematicsFsm()
    fsm.update(0.25f, 0.5f, 0.65f, 0.35f, 0.55f, 340L, 1000L)
    fsm.update(0.45f, 0.5f, 0.65f, 0.35f, 0.55f, 340L, 1080L)
    val staleK = fsm.update(0.95f, 0.5f, 0.65f, 0.35f, 0.55f, 340L, 900L)
    assertNull(staleK.detectedGesture)
    val validK = fsm.update(0.68f, 0.5f, 0.65f, 0.35f, 0.55f, 340L, 1160L)
    assertEquals(GestureType.SWIPE_RIGHT, validK.detectedGesture)

    // 3. KalmanRoiTracker ignores stale bounding box update >50ms older
    val roiTracker = KalmanRoiTracker()
    roiTracker.observeHandBounds(NormalizedRect(0.4f, 0.4f, 0.6f, 0.6f), 1000L)
    val beforeStale = roiTracker.predictSearchRoi(1000L)
    roiTracker.observeHandBounds(NormalizedRect(0.05f, 0.05f, 0.2f, 0.2f), 900L)
    val afterStale = roiTracker.predictSearchRoi(1000L)
    assertEquals(beforeStale.left, afterStale.left, 0.0001f)
    assertEquals(beforeStale.top, afterStale.top, 0.0001f)

    // 4. HandInteractionProcessor preserves active drag when stale miss or stale frame arrives
    val dragEvents = CopyOnWriteArrayList<com.aistudio.gestocam.vnxrkq.vision.WandDragEvent>()
    val processor =
      HandInteractionProcessor(
        actionForGestureProvider = { DeviceAction.GLOBAL_HOME },
        onGestureDetected = {},
        onWandDrag = { dragEvents.add(it) },
      )
    val settings = CalibrationSettings.minimalistDefaults().copy(wandPointerMode = WandPointerMode.ALWAYS_ON)
    val idxFrame =
      NormalizedHandFrame(
        source = DetectionSource.MEDIAPIPE_21,
        smoothX = 0.6f,
        smoothY = 0.5f,
        fingerCount = 1,
        indexTipX = 0.6f,
        indexTipY = 0.5f,
        indexMcpX = 0.6f,
        indexMcpY = 0.56f,
        middleMcpX = 0.64f,
        middleMcpY = 0.56f,
        rawIndexTipX = 0.6f,
        rawIndexTipY = 0.5f,
        rawIndexMcpX = 0.6f,
        rawIndexMcpY = 0.56f,
        rawMiddleMcpX = 0.64f,
        rawMiddleMcpY = 0.56f,
        isOnlyIndexExtended = true,
      )
    processor.processHandFrame(idxFrame, settings, 1000L)
    processor.processHandFrame(idxFrame, settings, 1120L)
    val palmFrame = idxFrame.copy(fingerCount = 5, isOnlyIndexExtended = false, isThumbExtended = true, isOpenPalmNeutral = true)
    processor.processHandFrame(palmFrame, settings, 1160L)
    processor.processHandFrame(palmFrame, settings, 1220L)
    assertTrue(processor.buildTelemetrySnapshot(0, false, false).isPointerDragging)
    processor.resetHandTrackingOutputs(1000L, WandPointerMode.ALWAYS_ON)
    processor.processHandFrame(idxFrame, settings, 1050L)
    assertTrue(processor.buildTelemetrySnapshot(0, false, false).isPointerDragging)
    assertEquals(listOf(com.aistudio.gestocam.vnxrkq.vision.WandDragPhase.START), dragEvents.map { it.phase })
  }

  @Test
  fun `latency tracker measures 6000-frame prolonged sessions and flags latency drift degradation`() {
    val tracker = com.aistudio.gestocam.vnxrkq.vision.LatencyMetricsTracker(120)
    var tMs = 10_000L
    for (i in 0 until 3000) {
      tracker.record(11f + (i % 4), tMs)
      tMs += 33L
    }
    val healthy = tracker.sessionHealth(tMs)
    assertEquals(3000L, healthy.totalSampleCount)
    assertTrue(healthy.sessionDurationMs >= 98_000L)
    assertFalse(healthy.isPerformanceDegraded)

    for (i in 0 until 150) {
      tracker.record(45f + (i % 12), tMs)
      tMs += 50L
    }
    val degraded = tracker.sessionHealth(tMs)
    assertEquals(3150L, degraded.totalSampleCount)
    assertEquals(56f, degraded.maxLatencyMs, 0.05f)
    assertTrue(degraded.latencyDriftRatio >= 3.5f)
    assertTrue(degraded.isPerformanceDegraded)

    for (i in 0 until 2850) {
      tracker.record(11f + (i % 3), tMs)
      tMs += 33L
    }
    val recovered = tracker.sessionHealth(tMs)
    assertEquals(6000L, recovered.totalSampleCount)
    assertTrue(recovered.sessionDurationMs >= 195_000L)
    assertFalse(recovered.isPerformanceDegraded)
  }
}

