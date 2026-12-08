import { GestureType, type NormalizedPoint, type NormalizedRect } from '../model/gestureModels';

export interface Landmark3D {
  x: number;
  y: number;
  z: number;
}

export interface HandPoseAnalysis {
  points21: NormalizedPoint[];
  landmarks3d: Landmark3D[];
  worldLandmarks3d: Landmark3D[];
  bounds: NormalizedRect;
  primaryIndexTip: NormalizedPoint;
  indexMcp: NormalizedPoint;
  middleMcp: NormalizedPoint;
  rawIndexTip?: NormalizedPoint;
  rawIndexMcp?: NormalizedPoint;
  rawMiddleMcp?: NormalizedPoint;
  palmCenter: NormalizedPoint;
  twoFingerCenter: NormalizedPoint;
  fourFingerCenter: NormalizedPoint;
  pinchRatio: number;
  pinchDistanceCm: number | null;
  isPinched: boolean;
  fingerCount: number;
  indexStraightnessCos: number;
  indexReachRatio: number;
  isOnlyIndexExtended: boolean;
  isThumbExtended: boolean;
  isTwoFingerWand: boolean;
  isTwoFingerSympathetic: boolean;
  isTwoFingersTogether: boolean;
  isFourFingersNoThumb: boolean;
  twoFingerSpreadCos: number;
  twoFingerSpreadRatio: number;
  isOpenPalmNeutral: boolean;
  staticPose: GestureType | null;
  staticPoseLabel: string | null;
  wristAngleRad: number;
  wristAngleDeg: number;
  avgZ: number;
  palmSpan: number;
  primaryHandSide: string | null;
}

export const METRIC_PINCH_THRESHOLD_CM = 3.2;

export const HAND_CONNECTIONS: ReadonlyArray<readonly [number, number]> = [
  [0, 1], [1, 2], [2, 3], [3, 4],
  [0, 5], [5, 6], [6, 7], [7, 8],
  [5, 9], [9, 10], [10, 11], [11, 12],
  [9, 13], [13, 14], [14, 15], [15, 16],
  [13, 17], [17, 18], [18, 19], [19, 20],
  [0, 17],
];

export function mapHandednessLabel(
  rawCategory: string | null | undefined,
  mirrorHorizontal: boolean,
): string | null {
  if (!rawCategory || !rawCategory.trim()) return null;
  const lower = rawCategory.toLowerCase();
  const isLeftRaw = lower === 'left';
  const isRightRaw = lower === 'right';
  if (!isLeftRaw && !isRightRaw) return null;
  const isLeftUser = mirrorHorizontal ? isLeftRaw : !isLeftRaw;
  return isLeftUser ? 'Izq.' : 'Der.';
}

export function phalanxStraightnessCos3D(a: Landmark3D, b: Landmark3D, c: Landmark3D): number {
  const v1x = b.x - a.x;
  const v1y = b.y - a.y;
  const v1z = b.z - a.z;
  const v2x = c.x - b.x;
  const v2y = c.y - b.y;
  const v2z = c.z - b.z;
  const m1 = Math.sqrt(v1x * v1x + v1y * v1y + v1z * v1z);
  const m2 = Math.sqrt(v2x * v2x + v2y * v2y + v2z * v2z);
  if (m1 < 1e-5 || m2 < 1e-5) return 0;
  const dot = (v1x * v2x + v1y * v2y + v1z * v2z) / (m1 * m2);
  return Math.min(1, Math.max(-1, dot));
}

function dist3D(a: Landmark3D, b: Landmark3D): number {
  const dx = a.x - b.x;
  const dy = a.y - b.y;
  const dz = a.z - b.z;
  return Math.sqrt(dx * dx + dy * dy + dz * dz);
}

function dist2D(a: Landmark3D, b: Landmark3D): number {
  return Math.hypot(a.x - b.x, a.y - b.y);
}

export function classify21Landmarks(
  landmarks3d: Landmark3D[],
  worldLandmarks3d: Landmark3D[] | null = null,
  primaryHandSide: string | null = null,
): HandPoseAnalysis {
  const pts: NormalizedPoint[] = landmarks3d.map((lm) => ({ x: lm.x, y: lm.y }));
  const wrist = landmarks3d[0];
  const middleMcp = landmarks3d[9];
  const indexMcp = landmarks3d[5];
  const indexTip = landmarks3d[8];

  let minX = 1;
  let minY = 1;
  let maxX = 0;
  let maxY = 0;
  let zSum = 0;
  for (const lm of landmarks3d) {
    if (lm.x < minX) minX = lm.x;
    if (lm.y < minY) minY = lm.y;
    if (lm.x > maxX) maxX = lm.x;
    if (lm.y > maxY) maxY = lm.y;
    zSum += lm.z;
  }
  const avgZ = zSum / Math.max(1, landmarks3d.length);
  const palmSpan = Math.max(0.03, dist2D(wrist, middleMcp));

  const hasWorld = worldLandmarks3d !== null && worldLandmarks3d.length >= 21;
  const bio = hasWorld ? worldLandmarks3d : landmarks3d;
  const bWrist = bio[0];
  const bThumbCmc = bio[1];
  const bThumbMcp = bio[2];
  const bThumbIp = bio[3];
  const bThumbTip = bio[4];
  const bIndexMcp = bio[5];
  const bIndexPip = bio[6];
  const bIndexDip = bio[7];
  const bIndexTip = bio[8];
  const bMiddleMcp = bio[9];
  const bMiddlePip = bio[10];
  const bMiddleTip = bio[12];
  const bRingMcp = bio[13];
  const bRingPip = bio[14];
  const bRingTip = bio[16];
  const bPinkyMcp = bio[17];
  const bPinkyPip = bio[18];
  const bPinkyTip = bio[20];
  const bioPalmSpan = Math.max(0.02, dist3D(bWrist, bMiddleMcp));

  const isFingerExtended = (
    mcp: Landmark3D,
    pip: Landmark3D,
    tip: Landmark3D,
    tipMinSpanRatio: number,
    minStraightness = 0.56,
    minRadialRatio = 1.1,
  ): boolean => {
    const straightness = phalanxStraightnessCos3D(mcp, pip, tip);
    const radialReach = dist3D(bWrist, tip) > dist3D(bWrist, pip) * minRadialRatio;
    const spanReach = dist3D(mcp, tip) > bioPalmSpan * tipMinSpanRatio;
    return straightness > minStraightness && radialReach && spanReach;
  };

  const indexExtended = isFingerExtended(bIndexMcp, bIndexPip, bIndexTip, 0.5, 0.48, 1.07);
  const middleExtended = isFingerExtended(bMiddleMcp, bMiddlePip, bMiddleTip, 0.5, 0.48, 1.07);
  const ringExtended = isFingerExtended(bRingMcp, bRingPip, bRingTip, 0.48, 0.58, 1.1);
  const pinkyExtended = isFingerExtended(bPinkyMcp, bPinkyPip, bPinkyTip, 0.44, 0.56, 1.1);

  const thumbStraight = phalanxStraightnessCos3D(bThumbCmc, bThumbMcp, bThumbTip) > 0.52;
  const thumbExtended =
    thumbStraight &&
    dist3D(bThumbTip, bPinkyMcp) > dist3D(bThumbIp, bPinkyMcp) * 1.06 &&
    dist3D(bThumbTip, bIndexMcp) > bioPalmSpan * 0.48;

  const fingerCount =
    (thumbExtended ? 1 : 0) +
    (indexExtended ? 1 : 0) +
    (middleExtended ? 1 : 0) +
    (ringExtended ? 1 : 0) +
    (pinkyExtended ? 1 : 0);

  const pinchDist = dist3D(bThumbTip, bIndexTip);
  const pinchRatio = Math.min(2.2, Math.max(0, pinchDist / bioPalmSpan));
  const pinchDistanceCm = hasWorld ? pinchDist * 100 : null;
  const isMetricPinched =
    pinchDistanceCm !== null
      ? pinchDistanceCm < METRIC_PINCH_THRESHOLD_CM && pinchRatio < 0.46
      : pinchRatio < 0.34;

  const wristAngleRad = Math.atan2(middleMcp.x - wrist.x, -(middleMcp.y - wrist.y));
  const wristAngleDeg = (wristAngleRad * 180) / Math.PI;

  const indexCompactForFist = dist3D(bIndexMcp, bIndexTip) < bioPalmSpan * 1.05;
  const middleCompactForFist = dist3D(bMiddleMcp, bMiddleTip) < bioPalmSpan * 1.05;
  const isFistClosed =
    !indexExtended &&
    !middleExtended &&
    !ringExtended &&
    !pinkyExtended &&
    !thumbExtended &&
    indexCompactForFist &&
    middleCompactForFist;

  const twoFingerBase =
    indexExtended &&
    middleExtended &&
    !ringExtended &&
    !pinkyExtended &&
    !isMetricPinched;

  // 3D scale- and orientation-invariant spread angle & tip/knuckle gap ratio between index and middle
  const iVecX = bIndexTip.x - bIndexMcp.x;
  const iVecY = bIndexTip.y - bIndexMcp.y;
  const iVecZ = bIndexTip.z - bIndexMcp.z;
  const mVecX = bMiddleTip.x - bMiddleMcp.x;
  const mVecY = bMiddleTip.y - bMiddleMcp.y;
  const mVecZ = bMiddleTip.z - bMiddleMcp.z;
  const iMag = Math.sqrt(iVecX * iVecX + iVecY * iVecY + iVecZ * iVecZ);
  const mMag = Math.sqrt(mVecX * mVecX + mVecY * mVecY + mVecZ * mVecZ);
  const twoFingerSpreadCos =
    iMag > 1e-5 && mMag > 1e-5
      ? Math.min(1, Math.max(-1, (iVecX * mVecX + iVecY * mVecY + iVecZ * mVecZ) / (iMag * mMag)))
      : 1;
  const knuckleGap3D = Math.max(0.008, dist3D(bIndexMcp, bMiddleMcp));
  const twoFingerSpreadRatio = Math.min(5, Math.max(0, dist3D(bIndexTip, bMiddleTip) / knuckleGap3D));

  const isTwoFingersTogether =
    twoFingerBase &&
    ((twoFingerSpreadRatio <= 1.74 && twoFingerSpreadCos >= 0.84) ||
      (twoFingerSpreadRatio <= 1.88 && twoFingerSpreadCos >= 0.915));
  const isPeaceV =
    twoFingerBase &&
    !isTwoFingersTogether &&
    (twoFingerSpreadRatio >= 1.9 ||
      (twoFingerSpreadRatio >= 1.75 && twoFingerSpreadCos <= 0.91));

  const isThreeFingers =
    indexExtended &&
    middleExtended &&
    ringExtended &&
    !pinkyExtended &&
    !isMetricPinched;
  const isFourFingersNoThumb =
    indexExtended &&
    middleExtended &&
    ringExtended &&
    pinkyExtended &&
    !thumbExtended &&
    !isMetricPinched;
  const isNeutralOpenPalm =
    thumbExtended &&
    indexExtended &&
    middleExtended &&
    ringExtended &&
    pinkyExtended &&
    !isMetricPinched;

  const indexPipCos = phalanxStraightnessCos3D(bIndexMcp, bIndexPip, bIndexTip);
  const indexDipCos = phalanxStraightnessCos3D(bIndexPip, bIndexDip, bIndexTip);
  const indexMcpCurlCos = phalanxStraightnessCos3D(bWrist, bIndexMcp, bIndexTip);
  const jointCos = indexPipCos * 0.6 + indexDipCos * 0.4;
  const mcpWeightedCos = jointCos * 0.55 + indexMcpCurlCos * 0.45;
  const indexStraightnessCos = Math.min(1, Math.max(-1, Math.min(jointCos, mcpWeightedCos)));
  const indexReachRatio = Math.min(3, Math.max(0, dist3D(bIndexMcp, bIndexTip) / bioPalmSpan));

  const isOnlyIndexExtended =
    indexExtended &&
    !middleExtended &&
    !ringExtended &&
    !pinkyExtended &&
    !isMetricPinched;
  const isTwoFingerWand = twoFingerBase;
  const isTwoFingerSympathetic =
    indexExtended &&
    middleExtended &&
    !pinkyExtended &&
    !isMetricPinched;

  const isOpenPalmNeutral = isNeutralOpenPalm;

  let staticPose: GestureType | null = null;
  let label = 'Mano visible';
  if (isFistClosed) {
    staticPose = GestureType.FIST_GRAB;
    label = 'Puño cerrado';
  } else if (isPeaceV) {
    staticPose = GestureType.PEACE_V;
    label = 'Dos dedos (V)';
  } else if (isFourFingersNoThumb) {
    staticPose = null;
    label = 'Cuatro dedos (← →)';
  } else if (isTwoFingersTogether) {
    staticPose = null;
    label = 'Dos dedos juntos';
  } else if (isThreeFingers) {
    staticPose = GestureType.THREE_FINGERS;
    label = 'Tres dedos';
  } else if (isOnlyIndexExtended) {
    staticPose = null;
    label = 'Índice (varita)';
  } else if (isNeutralOpenPalm) {
    staticPose = null;
    label = 'Palma neutra (lista)';
  }

  const palmCenter: NormalizedPoint = {
    x: Math.min(1, Math.max(0, (wrist.x + middleMcp.x) * 0.5)),
    y: Math.min(1, Math.max(0, (wrist.y + middleMcp.y) * 0.5)),
  };
  const middleTip = landmarks3d[12];
  const twoFingerTipMidX = (indexTip.x + middleTip.x) * 0.5;
  const twoFingerTipMidY = (indexTip.y + middleTip.y) * 0.5;
  const twoFingerMcpMidX = (indexMcp.x + middleMcp.x) * 0.5;
  const twoFingerMcpMidY = (indexMcp.y + middleMcp.y) * 0.5;
  const twoFingerCenter: NormalizedPoint = {
    x: Math.min(1, Math.max(0, twoFingerTipMidX * 0.75 + twoFingerMcpMidX * 0.25)),
    y: Math.min(1, Math.max(0, twoFingerTipMidY * 0.75 + twoFingerMcpMidY * 0.25)),
  };
  const indexPip = landmarks3d[6];
  const middlePip = landmarks3d[10];
  const ringMcp = landmarks3d[13];
  const ringPip = landmarks3d[14];
  const pinkyMcp = landmarks3d[17];
  const pinkyPip = landmarks3d[18];
  const fourFingerCenter: NormalizedPoint = {
    x: Math.min(
      1,
      Math.max(
        0,
        ((indexPip.x + middlePip.x + ringPip.x + pinkyPip.x) * 0.25) * 0.6 +
          ((indexMcp.x + middleMcp.x + ringMcp.x + pinkyMcp.x) * 0.25) * 0.4,
      ),
    ),
    y: Math.min(
      1,
      Math.max(
        0,
        ((indexPip.y + middlePip.y + ringPip.y + pinkyPip.y) * 0.25) * 0.6 +
          ((indexMcp.y + middleMcp.y + ringMcp.y + pinkyMcp.y) * 0.25) * 0.4,
      ),
    ),
  };

  return {
    points21: pts,
    landmarks3d,
    worldLandmarks3d: bio,
    bounds: {
      left: Math.min(1, Math.max(0, minX)),
      top: Math.min(1, Math.max(0, minY)),
      right: Math.min(1, Math.max(0, maxX)),
      bottom: Math.min(1, Math.max(0, maxY)),
    },
    primaryIndexTip: { x: indexTip.x, y: indexTip.y },
    indexMcp: {
      x: Math.min(1, Math.max(0, indexMcp.x)),
      y: Math.min(1, Math.max(0, indexMcp.y)),
    },
    middleMcp: {
      x: Math.min(1, Math.max(0, middleMcp.x)),
      y: Math.min(1, Math.max(0, middleMcp.y)),
    },
    rawIndexTip: { x: indexTip.x, y: indexTip.y },
    rawIndexMcp: { x: indexMcp.x, y: indexMcp.y },
    rawMiddleMcp: { x: middleMcp.x, y: middleMcp.y },
    palmCenter,
    twoFingerCenter,
    fourFingerCenter,
    pinchRatio,
    pinchDistanceCm,
    isPinched: isMetricPinched,
    fingerCount,
    indexStraightnessCos,
    indexReachRatio,
    isOnlyIndexExtended,
    isThumbExtended: thumbExtended,
    isTwoFingerWand,
    isTwoFingerSympathetic,
    isTwoFingersTogether,
    isFourFingersNoThumb,
    twoFingerSpreadCos,
    twoFingerSpreadRatio,
    isOpenPalmNeutral,
    staticPose,
    staticPoseLabel: label,
    wristAngleRad,
    wristAngleDeg,
    avgZ,
    palmSpan,
    primaryHandSide,
  };
}
