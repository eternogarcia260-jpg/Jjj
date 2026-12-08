package com.aistudio.gestocam.vnxrkq.vision

import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.NormalizedRect
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

data class Landmark3D(val x: Float, val y: Float, val z: Float)

data class HandPoseAnalysis(
  val points21: List<NormalizedPoint>,
  val landmarks3d: List<Landmark3D>,
  val worldLandmarks3d: List<Landmark3D>,
  val bounds: NormalizedRect,
  val primaryIndexTip: NormalizedPoint,
  val indexMcp: NormalizedPoint = primaryIndexTip,
  val middleMcp: NormalizedPoint = indexMcp,
  val rawIndexTip: NormalizedPoint = primaryIndexTip,
  val rawIndexMcp: NormalizedPoint = indexMcp,
  val rawMiddleMcp: NormalizedPoint = middleMcp,
  val palmCenter: NormalizedPoint = primaryIndexTip,
  val twoFingerCenter: NormalizedPoint = palmCenter,
  val fourFingerCenter: NormalizedPoint = palmCenter,
  val pinchRatio: Float,
  val pinchDistanceCm: Float? = null,
  val isPinched: Boolean = false,
  val fingerCount: Int,
  val staticPose: GestureType?,
  val staticPoseLabel: String?,
  val wristAngleRad: Float,
  val wristAngleDeg: Float,
  val avgZ: Float,
  val palmSpan: Float,
  val primaryHandSide: String? = null,
  val indexStraightnessCos: Float = 1f,
  val indexReachRatio: Float = 1.2f,
  val isOnlyIndexExtended: Boolean = false,
  val isThumbExtended: Boolean = false,
  val isTwoFingerWand: Boolean = false,
  val isTwoFingerSympathetic: Boolean = false,
  val isTwoFingersTogether: Boolean = false,
  val isFourFingersNoThumb: Boolean = false,
  val twoFingerSpreadCos: Float = 1f,
  val twoFingerSpreadRatio: Float = 1f,
  val isOpenPalmNeutral: Boolean = false,
)

data class MediaPipeFrameOutput(
  val analysis: HandPoseAnalysis,
  val secondaryHandPoints: List<NormalizedPoint>,
  val handsDetectedCount: Int,
  val primaryHandSide: String?,
  val airPushDetected: Boolean,
  val bimanualGesture: GestureType?,
  val inferenceAgeMs: Long = 0L,
)

/**
 * Per-landmark 21-point One-Euro filter bank to suppress joint jitter in HUD rendering and
 * index pointer tracking while preserving instant snap on rapid motion.
 */
class HandSkeletonSmoother(
  minCutoff: Float = 2.2f,
  beta: Float = 6.5f,
) {
  private val xFilters = Array(21) { OneEuroFilter(minCutoff = minCutoff, beta = beta) }
  private val yFilters = Array(21) { OneEuroFilter(minCutoff = minCutoff, beta = beta) }

  fun smooth(points: List<NormalizedPoint>, nowMs: Long): List<NormalizedPoint> {
    if (points.size != 21) return points
    return List(21) { i ->
      val p = points[i]
      NormalizedPoint(
        x = xFilters[i].filter(p.x, nowMs).coerceIn(0f, 1f),
        y = yFilters[i].filter(p.y, nowMs).coerceIn(0f, 1f),
      )
    }
  }

  fun reset() {
    for (i in 0 until 21) {
      xFilters[i].reset()
      yFilters[i].reset()
    }
  }
}

/**
 * Orientation- and scale-invariant 21-point hand biomechanics classifier and handedness helper.
 */
object HandLandmarkerClassifier {
  const val METRIC_PINCH_THRESHOLD_CM = 3.2f

  /** Standard MediaPipe 21-point hand skeleton bone edges. */
  val HAND_CONNECTIONS: List<Pair<Int, Int>> =
    listOf(
      0 to 1, 1 to 2, 2 to 3, 3 to 4,         // Thumb
      0 to 5, 5 to 6, 6 to 7, 7 to 8,         // Index
      5 to 9, 9 to 10, 10 to 11, 11 to 12,    // Middle
      9 to 13, 13 to 14, 14 to 15, 15 to 16,  // Ring
      13 to 17, 17 to 18, 18 to 19, 19 to 20, // Pinky
      0 to 17,                                // Palm base
    )

  /**
   * MediaPipe HandLandmarker predicts handedness assuming a selfie/mirrored camera feed.
   * Invert labels only when [mirrorHorizontal] is false.
   */
  fun mapHandednessLabel(rawCategory: String?, mirrorHorizontal: Boolean): String? {
    if (rawCategory.isNullOrBlank()) return null
    val isLeftRaw = rawCategory.equals("Left", ignoreCase = true)
    val isRightRaw = rawCategory.equals("Right", ignoreCase = true)
    if (!isLeftRaw && !isRightRaw) return null
    val isLeftUser = if (mirrorHorizontal) isLeftRaw else !isLeftRaw
    return if (isLeftUser) "Izq." else "Der."
  }

  /**
   * 3D cosine alignment between bone segments (a->b) and (b->c).
   * Returns +1.0 for a straight finger, ~0.0 for 90 deg curl, < 0 for tight fist.
   */
  fun phalanxStraightnessCos3D(a: Landmark3D, b: Landmark3D, c: Landmark3D): Float {
    val v1x = b.x - a.x
    val v1y = b.y - a.y
    val v1z = b.z - a.z
    val v2x = c.x - b.x
    val v2y = c.y - b.y
    val v2z = c.z - b.z
    val m1 = sqrt(v1x * v1x + v1y * v1y + v1z * v1z)
    val m2 = sqrt(v2x * v2x + v2y * v2y + v2z * v2z)
    if (m1 < 1e-5f || m2 < 1e-5f) return 0f
    return ((v1x * v2x + v1y * v2y + v1z * v2z) / (m1 * m2)).coerceIn(-1f, 1f)
  }

  private fun dist3D(a: Landmark3D, b: Landmark3D): Float {
    val dx = a.x - b.x
    val dy = a.y - b.y
    val dz = a.z - b.z
    return sqrt(dx * dx + dy * dy + dz * dz)
  }

  private fun dist2D(a: Landmark3D, b: Landmark3D): Float = hypot(a.x - b.x, a.y - b.y)

  /**
   * Orientation-invariant 3D 21-point hand classifier.
   * Uses metric `worldLandmarks3d` (meters) both for phalanx joint-angle straightness and
   * distance-invariant 3D pinch detection (`pinchDistanceCm`).
   */
  fun classify21Landmarks(
    landmarks3d: List<Landmark3D>,
    worldLandmarks3d: List<Landmark3D>? = null,
    primaryHandSide: String? = null,
  ): HandPoseAnalysis {
    val pts = landmarks3d.map { NormalizedPoint(it.x, it.y) }
    val wrist = landmarks3d[0]
    val indexMcp = landmarks3d[5]
    val middleMcp = landmarks3d[9]
    val indexTip = landmarks3d[8]

    var minX = 1f
    var minY = 1f
    var maxX = 0f
    var maxY = 0f
    var zSum = 0f
    for (lm in landmarks3d) {
      if (lm.x < minX) minX = lm.x
      if (lm.y < minY) minY = lm.y
      if (lm.x > maxX) maxX = lm.x
      if (lm.y > maxY) maxY = lm.y
      zSum += lm.z
    }
    val avgZ = zSum / landmarks3d.size.coerceAtLeast(1)
    val palmSpan = dist2D(wrist, middleMcp).coerceAtLeast(0.03f)

    val hasWorld = worldLandmarks3d != null && worldLandmarks3d.size >= 21
    val bio = if (hasWorld) worldLandmarks3d else landmarks3d
    val bWrist = bio[0]
    val bThumbCmc = bio[1]
    val bThumbMcp = bio[2]
    val bThumbIp = bio[3]
    val bThumbTip = bio[4]
    val bIndexMcp = bio[5]
    val bIndexPip = bio[6]
    val bIndexDip = bio[7]
    val bIndexTip = bio[8]
    val bMiddleMcp = bio[9]
    val bMiddlePip = bio[10]
    val bMiddleTip = bio[12]
    val bRingMcp = bio[13]
    val bRingPip = bio[14]
    val bRingTip = bio[16]
    val bPinkyMcp = bio[17]
    val bPinkyPip = bio[18]
    val bPinkyTip = bio[20]
    val bioPalmSpan = dist3D(bWrist, bMiddleMcp).coerceAtLeast(0.02f)

    fun isFingerExtended(
      mcp: Landmark3D,
      pip: Landmark3D,
      tip: Landmark3D,
      tipMinSpanRatio: Float,
      minStraightness: Float = 0.56f,
      minRadialRatio: Float = 1.10f,
    ): Boolean {
      val straightness = phalanxStraightnessCos3D(mcp, pip, tip)
      val radialReach = dist3D(bWrist, tip) > dist3D(bWrist, pip) * minRadialRatio
      val spanReach = dist3D(mcp, tip) > bioPalmSpan * tipMinSpanRatio
      return (straightness > minStraightness && radialReach) && spanReach
    }

    val indexExtended = isFingerExtended(bIndexMcp, bIndexPip, bIndexTip, 0.50f, 0.48f, 1.07f)
    val middleExtended = isFingerExtended(bMiddleMcp, bMiddlePip, bMiddleTip, 0.50f, 0.48f, 1.07f)
    val ringExtended = isFingerExtended(bRingMcp, bRingPip, bRingTip, 0.48f, 0.58f, 1.10f)
    val pinkyExtended = isFingerExtended(bPinkyMcp, bPinkyPip, bPinkyTip, 0.44f, 0.56f, 1.10f)

    val thumbStraight = phalanxStraightnessCos3D(bThumbCmc, bThumbMcp, bThumbTip) > 0.52f
    val thumbExtended =
      thumbStraight &&
        dist3D(bThumbTip, bPinkyMcp) > dist3D(bThumbIp, bPinkyMcp) * 1.06f &&
        dist3D(bThumbTip, bIndexMcp) > bioPalmSpan * 0.48f

    val fingerCount =
      (if (thumbExtended) 1 else 0) +
        (if (indexExtended) 1 else 0) +
        (if (middleExtended) 1 else 0) +
        (if (ringExtended) 1 else 0) +
        (if (pinkyExtended) 1 else 0)

    val pinchDist = dist3D(bThumbTip, bIndexTip)
    val pinchRatio = (pinchDist / bioPalmSpan).coerceIn(0f, 2.2f)
    val pinchDistanceCm = if (hasWorld) pinchDist * 100f else null
    val isMetricPinched =
      if (pinchDistanceCm != null) {
        pinchDistanceCm < METRIC_PINCH_THRESHOLD_CM && pinchRatio < 0.46f
      } else {
        pinchRatio < 0.34f
      }

    // Wrist orientation in camera plane: angle of WRIST(0) -> MIDDLE_MCP(9) around vertical (-PI/2)
    val wristAngleRad = atan2(middleMcp.x - wrist.x, -(middleMcp.y - wrist.y))
    val wristAngleDeg = Math.toDegrees(wristAngleRad.toDouble()).toFloat()

    val indexCompactForFist = dist3D(bIndexMcp, bIndexTip) < bioPalmSpan * 1.05f
    val middleCompactForFist = dist3D(bMiddleMcp, bMiddleTip) < bioPalmSpan * 1.05f
    val isFistClosed =
      !indexExtended &&
        !middleExtended &&
        !ringExtended &&
        !pinkyExtended &&
        !thumbExtended &&
        indexCompactForFist &&
        middleCompactForFist

    val twoFingerBase =
      indexExtended &&
        middleExtended &&
        !ringExtended &&
        !pinkyExtended &&
        !isMetricPinched

    val iVecX = bIndexTip.x - bIndexMcp.x
    val iVecY = bIndexTip.y - bIndexMcp.y
    val iVecZ = bIndexTip.z - bIndexMcp.z
    val mVecX = bMiddleTip.x - bMiddleMcp.x
    val mVecY = bMiddleTip.y - bMiddleMcp.y
    val mVecZ = bMiddleTip.z - bMiddleMcp.z
    val iMag = sqrt(iVecX * iVecX + iVecY * iVecY + iVecZ * iVecZ)
    val mMag = sqrt(mVecX * mVecX + mVecY * mVecY + mVecZ * mVecZ)
    val twoFingerSpreadCos =
      if (iMag > 1e-5f && mMag > 1e-5f) {
        ((iVecX * mVecX + iVecY * mVecY + iVecZ * mVecZ) / (iMag * mMag)).coerceIn(-1f, 1f)
      } else {
        1f
      }
    val knuckleGap3D = dist3D(bIndexMcp, bMiddleMcp).coerceAtLeast(0.008f)
    val twoFingerSpreadRatio = (dist3D(bIndexTip, bMiddleTip) / knuckleGap3D).coerceIn(0f, 5f)

    val isTwoFingersTogether =
      twoFingerBase &&
        ((twoFingerSpreadRatio <= 1.74f && twoFingerSpreadCos >= 0.84f) ||
          (twoFingerSpreadRatio <= 1.88f && twoFingerSpreadCos >= 0.915f))
    val isPeaceV =
      twoFingerBase &&
        !isTwoFingersTogether &&
        (twoFingerSpreadRatio >= 1.90f ||
          (twoFingerSpreadRatio >= 1.75f && twoFingerSpreadCos <= 0.91f))

    val isThreeFingers =
      indexExtended &&
        middleExtended &&
        ringExtended &&
        !pinkyExtended &&
        !isMetricPinched
    val isFourFingersNoThumb =
      indexExtended &&
        middleExtended &&
        ringExtended &&
        pinkyExtended &&
        !thumbExtended &&
        !isMetricPinched
    val isNeutralOpenPalm =
      thumbExtended &&
        indexExtended &&
        middleExtended &&
        ringExtended &&
        pinkyExtended &&
        !isMetricPinched

    val indexCosProximal = phalanxStraightnessCos3D(bIndexMcp, bIndexPip, bIndexTip)
    val indexCosDistal = phalanxStraightnessCos3D(bIndexPip, bIndexDip, bIndexTip)
    val indexMcpCurlCos = phalanxStraightnessCos3D(bWrist, bIndexMcp, bIndexTip)
    val jointCos = 0.60f * indexCosProximal + 0.40f * indexCosDistal
    val mcpWeightedCos = 0.55f * jointCos + 0.45f * indexMcpCurlCos
    val indexStraightnessCos = kotlin.math.min(jointCos, mcpWeightedCos).coerceIn(-1f, 1f)
    val indexReachRatio = (dist3D(bIndexMcp, bIndexTip) / bioPalmSpan).coerceIn(0f, 3f)
    val isOnlyIndexExtended =
      indexExtended &&
        !middleExtended &&
        !ringExtended &&
        !pinkyExtended &&
        !isMetricPinched
    val isTwoFingerWand = twoFingerBase
    val isTwoFingerSympathetic =
      indexExtended &&
        middleExtended &&
        !pinkyExtended &&
        !isMetricPinched

    val (staticPose, label) =
      when {
        isFistClosed -> GestureType.FIST_GRAB to "Puño cerrado"
        isPeaceV -> GestureType.PEACE_V to "Dos dedos (V)"
        isFourFingersNoThumb -> null to "Cuatro dedos (← →)"
        isTwoFingersTogether -> null to "Dos dedos juntos"
        isThreeFingers -> GestureType.THREE_FINGERS to "Tres dedos"
        isOnlyIndexExtended -> null to "Índice (varita)"
        isNeutralOpenPalm -> null to "Palma neutra (lista)"
        isMetricPinched -> null to "Mano visible"
        else -> null to "Mano visible"
      }

    val palmCenterPt =
      NormalizedPoint(
        x = ((wrist.x + middleMcp.x) * 0.5f).coerceIn(0f, 1f),
        y = ((wrist.y + middleMcp.y) * 0.5f).coerceIn(0f, 1f),
      )
    val middleTip = landmarks3d[12]
    val twoFingerCenterPt =
      NormalizedPoint(
        x = ((((indexTip.x + middleTip.x) * 0.5f) * 0.75f) + (((indexMcp.x + middleMcp.x) * 0.5f) * 0.25f)).coerceIn(0f, 1f),
        y = ((((indexTip.y + middleTip.y) * 0.5f) * 0.75f) + (((indexMcp.y + middleMcp.y) * 0.5f) * 0.25f)).coerceIn(0f, 1f),
      )
    val indexMcpPt =
      NormalizedPoint(
        x = landmarks3d[5].x.coerceIn(0f, 1f),
        y = landmarks3d[5].y.coerceIn(0f, 1f),
      )
    val middleMcpPt =
      NormalizedPoint(
        x = landmarks3d[9].x.coerceIn(0f, 1f),
        y = landmarks3d[9].y.coerceIn(0f, 1f),
      )

    val fourFingerCenterPt =
      NormalizedPoint(
        x =
          (
            ((landmarks3d[6].x + landmarks3d[10].x + landmarks3d[14].x + landmarks3d[18].x) * 0.25f) * 0.60f +
              ((landmarks3d[5].x + landmarks3d[9].x + landmarks3d[13].x + landmarks3d[17].x) * 0.25f) * 0.40f
            ).coerceIn(0f, 1f),
        y =
          (
            ((landmarks3d[6].y + landmarks3d[10].y + landmarks3d[14].y + landmarks3d[18].y) * 0.25f) * 0.60f +
              ((landmarks3d[5].y + landmarks3d[9].y + landmarks3d[13].y + landmarks3d[17].y) * 0.25f) * 0.40f
            ).coerceIn(0f, 1f),
      )

    return HandPoseAnalysis(
      points21 = pts,
      landmarks3d = landmarks3d,
      worldLandmarks3d = bio,
      bounds =
        NormalizedRect(
          left = minX.coerceIn(0f, 1f),
          top = minY.coerceIn(0f, 1f),
          right = maxX.coerceIn(0f, 1f),
          bottom = maxY.coerceIn(0f, 1f),
        ),
      primaryIndexTip = NormalizedPoint(indexTip.x, indexTip.y),
      indexMcp = indexMcpPt,
      middleMcp = middleMcpPt,
      rawIndexTip = NormalizedPoint(indexTip.x, indexTip.y),
      rawIndexMcp = indexMcpPt,
      rawMiddleMcp = middleMcpPt,
      palmCenter = palmCenterPt,
      twoFingerCenter = twoFingerCenterPt,
      fourFingerCenter = fourFingerCenterPt,
      pinchRatio = pinchRatio,
      pinchDistanceCm = pinchDistanceCm,
      isPinched = isMetricPinched,
      fingerCount = fingerCount,
      staticPose = staticPose,
      staticPoseLabel = label,
      wristAngleRad = wristAngleRad,
      wristAngleDeg = wristAngleDeg,
      avgZ = avgZ,
      palmSpan = palmSpan,
      primaryHandSide = primaryHandSide,
      indexStraightnessCos = indexStraightnessCos,
      indexReachRatio = indexReachRatio,
      isOnlyIndexExtended = isOnlyIndexExtended,
      isThumbExtended = thumbExtended,
      isTwoFingerWand = isTwoFingerWand,
      isTwoFingerSympathetic = isTwoFingerSympathetic,
      isTwoFingersTogether = isTwoFingersTogether,
      isFourFingersNoThumb = isFourFingersNoThumb,
      twoFingerSpreadCos = twoFingerSpreadCos,
      twoFingerSpreadRatio = twoFingerSpreadRatio,
      isOpenPalmNeutral = isNeutralOpenPalm,
    )
  }
}
