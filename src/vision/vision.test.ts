import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import {
  defaultActionFor,
  DetectionSource,
  DeviceAction,
  GestureType,
  MINIMALIST_ACTIVE_GESTURES,
  minimalistDefaults,
  PipelineStage,
  WandPointerMode,
} from '../model/gestureModels';
import { GestureKinematicsFsm } from './gestureKinematicsFsm';
import { classify21Landmarks, type Landmark3D, mapHandednessLabel } from './handClassifier';
import {
  computeEffectiveBodyScale,
  HandInteractionProcessor,
  type RawGestureDetection,
} from './handInteractionProcessor';
import { HandResultPostProcessor } from './handResultPostProcessor';
import { OneEuroFilter } from './oneEuroFilter';
import {
  computeAdaptiveRoi,
  computeProgressiveDragDelta,
  ENTRY_HOLD_MS,
  mapCameraPointToScreen,
  OPEN_PALM_DRAG_CONFIRM_MS,
  TWO_FINGER_CLICK_DWELL_MS,
  WAND_INACTIVITY_EXIT_MS,
  WandPointerFsm,
  type WandPointerInput,
  WandPointerState,
} from './wandPointerFsm';
import {
  isValidWasmBinary,
  resolveMirrorForFacingMode,
  resolveWasmCandidateBases,
  validateMediaPipeTaskBytes,
  WebHandLandmarkerEngine,
} from './webHandLandmarker';
import {
  computeVelocityLeadSec,
  stepCursorInterpolation,
  updateSampleVelocity,
} from '../components/wandCursorSmoothing';

function makeOpenPalmLandmarks(cx = 0.5, cy = 0.5): Landmark3D[] {
  return [
    { x: cx, y: cy + 0.2, z: 0 }, // 0 WRIST
    { x: cx - 0.06, y: cy + 0.14, z: 0 }, // 1 THUMB_CMC
    { x: cx - 0.1, y: cy + 0.08, z: 0 }, // 2 THUMB_MCP
    { x: cx - 0.14, y: cy + 0.03, z: 0 }, // 3 THUMB_IP
    { x: cx - 0.18, y: cy - 0.02, z: 0 }, // 4 THUMB_TIP
    { x: cx - 0.05, y: cy + 0.04, z: 0 }, // 5 INDEX_MCP
    { x: cx - 0.055, y: cy - 0.05, z: 0 }, // 6 INDEX_PIP
    { x: cx - 0.06, y: cy - 0.11, z: 0 }, // 7 INDEX_DIP
    { x: cx - 0.065, y: cy - 0.17, z: 0 }, // 8 INDEX_TIP
    { x: cx, y: cy + 0.02, z: 0 }, // 9 MIDDLE_MCP
    { x: cx, y: cy - 0.07, z: 0 }, // 10 MIDDLE_PIP
    { x: cx, y: cy - 0.14, z: 0 }, // 11 MIDDLE_DIP
    { x: cx, y: cy - 0.2, z: 0 }, // 12 MIDDLE_TIP
    { x: cx + 0.05, y: cy + 0.04, z: 0 }, // 13 RING_MCP
    { x: cx + 0.055, y: cy - 0.05, z: 0 }, // 14 RING_PIP
    { x: cx + 0.06, y: cy - 0.11, z: 0 }, // 15 RING_DIP
    { x: cx + 0.065, y: cy - 0.17, z: 0 }, // 16 RING_TIP
    { x: cx + 0.09, y: cy + 0.07, z: 0 }, // 17 PINKY_MCP
    { x: cx + 0.1, y: cy, z: 0 }, // 18 PINKY_PIP
    { x: cx + 0.11, y: cy - 0.05, z: 0 }, // 19 PINKY_DIP
    { x: cx + 0.12, y: cy - 0.1, z: 0 }, // 20 PINKY_TIP
  ];
}

function makeClosedFistLandmarks(cx = 0.5, cy = 0.5): Landmark3D[] {
  return [
    { x: cx, y: cy + 0.2, z: 0 }, // 0 WRIST
    { x: cx - 0.05, y: cy + 0.14, z: 0 }, // 1
    { x: cx - 0.09, y: cy + 0.08, z: 0 }, // 2
    { x: cx - 0.01, y: cy + 0.04, z: 0 }, // 3
    { x: cx + 0.04, y: cy + 0.03, z: 0 }, // 4 THUMB curled
    { x: cx - 0.06, y: cy + 0.0, z: 0 }, // 5
    { x: cx - 0.06, y: cy - 0.05, z: 0 }, // 6
    { x: cx - 0.06, y: cy + 0.02, z: 0 }, // 7
    { x: cx - 0.06, y: cy + 0.07, z: 0 }, // 8 INDEX curled
    { x: cx, y: cy - 0.01, z: 0 }, // 9
    { x: cx, y: cy - 0.06, z: 0 }, // 10
    { x: cx, y: cy + 0.01, z: 0 }, // 11
    { x: cx, y: cy + 0.06, z: 0 }, // 12 MIDDLE curled
    { x: cx + 0.06, y: cy + 0.0, z: 0 }, // 13
    { x: cx + 0.06, y: cy - 0.05, z: 0 }, // 14
    { x: cx + 0.06, y: cy + 0.02, z: 0 }, // 15
    { x: cx + 0.06, y: cy + 0.07, z: 0 }, // 16 RING curled
    { x: cx + 0.11, y: cy + 0.02, z: 0 }, // 17
    { x: cx + 0.11, y: cy - 0.02, z: 0 }, // 18
    { x: cx + 0.11, y: cy + 0.04, z: 0 }, // 19
    { x: cx + 0.11, y: cy + 0.08, z: 0 }, // 20 PINKY curled
  ];
}

test('MINIMALIST_ACTIVE maps exact 5 orthogonal Plan A device actions', () => {
  assert.deepEqual(MINIMALIST_ACTIVE_GESTURES, [
    GestureType.SWIPE_RIGHT,
    GestureType.SWIPE_LEFT,
    GestureType.PEACE_V,
    GestureType.THREE_FINGERS,
    GestureType.FIST_GRAB,
  ]);
  assert.equal(defaultActionFor(GestureType.SWIPE_RIGHT), DeviceAction.TOUCH_SWIPE_LEFT);
  assert.equal(defaultActionFor(GestureType.SWIPE_LEFT), DeviceAction.GLOBAL_BACK);
  assert.equal(defaultActionFor(GestureType.PEACE_V), DeviceAction.GLOBAL_HOME);
  assert.equal(defaultActionFor(GestureType.THREE_FINGERS), DeviceAction.GLOBAL_RECENTS);
  assert.equal(defaultActionFor(GestureType.FIST_GRAB), DeviceAction.MEDIA_PLAY_PAUSE);
  assert.equal(defaultActionFor(GestureType.PALM_HOLD), DeviceAction.NONE);
  assert.equal(defaultActionFor(GestureType.PINCH_TAP), DeviceAction.NONE);
  assert.equal(defaultActionFor(GestureType.AIR_PUSH), DeviceAction.NONE);
});

test('OneEuroFilter smooths jitter, responds at 120Hz dt without clamping lag, and resets cleanly', () => {
  const filter = new OneEuroFilter(1.9, 14.0, 1.5);
  assert.equal(filter.filter(0.5, 0), 0.5);
  const s1 = filter.filter(0.55, 8);
  assert.ok(s1 > 0.5 && s1 < 0.55);
  filter.reset();
  assert.equal(filter.filter(0.2, 100), 0.2);
});

test('GestureKinematicsFsm requires 3+ monotonic samples over 120ms and suppresses return rebound', () => {
  const fsm = new GestureKinematicsFsm();
  const baseParams = {
    y: 0.45,
    shoulderY: 0.86,
    bodyScale: 0.35,
    sensitivity: 0.55,
    holdDurationMs: 340,
    allowSwipes: true,
    allowVerticalSwipes: false,
    allowHold: false,
  };

  // 2-frame jump must NOT fire
  fsm.update({ ...baseParams, x: 0.2, nowMs: 0 });
  const twoFrame = fsm.update({ ...baseParams, x: 0.65, nowMs: 160 });
  assert.equal(twoFrame.detectedGesture, null);
  fsm.reset();

  // Zigzag path must NOT fire
  fsm.update({ ...baseParams, x: 0.2, nowMs: 0 });
  fsm.update({ ...baseParams, x: 0.68, nowMs: 80 });
  const zigzag = fsm.update({ ...baseParams, x: 0.52, nowMs: 160 });
  assert.equal(zigzag.detectedGesture, null);
  fsm.reset();

  // 3 monotonic samples over 160ms fires SWIPE_RIGHT cleanly
  fsm.update({ ...baseParams, x: 0.2, nowMs: 100 });
  fsm.update({ ...baseParams, x: 0.42, nowMs: 180 });
  const swipeRight = fsm.update({ ...baseParams, x: 0.65, nowMs: 260 });
  assert.equal(swipeRight.detectedGesture, GestureType.SWIPE_RIGHT);

  // Immediate rebound to left inside 780ms refractory window must be suppressed
  fsm.update({ ...baseParams, x: 0.64, nowMs: 360 });
  fsm.update({ ...baseParams, x: 0.42, nowMs: 440 });
  const reboundLeft = fsm.update({ ...baseParams, x: 0.18, nowMs: 520 });
  assert.equal(reboundLeft.detectedGesture, null);
});

test('classify21Landmarks cleanly separates neutral open palm, fist grab, peace v, and three fingers', () => {
  const openPalm = makeOpenPalmLandmarks();
  const palmRes = classify21Landmarks(openPalm, null, 'Izq.');
  assert.ok(palmRes.fingerCount >= 4);
  assert.equal(palmRes.isPinched, false);
  assert.equal(palmRes.staticPose, null);
  assert.equal(palmRes.staticPoseLabel, 'Palma neutra (lista)');

  const fist = makeClosedFistLandmarks();
  const fistRes = classify21Landmarks(fist, null, 'Der.');
  assert.equal(fistRes.staticPose, GestureType.FIST_GRAB);
  assert.equal(fistRes.staticPoseLabel, 'Puño cerrado');
  assert.equal(fistRes.fingerCount, 0);

  const openPts = makeOpenPalmLandmarks();
  const twoTogetherPts = makeClosedFistLandmarks();
  twoTogetherPts[6] = openPts[6];
  twoTogetherPts[7] = openPts[7];
  twoTogetherPts[8] = openPts[8];
  twoTogetherPts[10] = openPts[10];
  twoTogetherPts[11] = openPts[11];
  twoTogetherPts[12] = openPts[12];
  const togetherRes = classify21Landmarks(twoTogetherPts, null, 'Der.');
  assert.equal(togetherRes.isTwoFingersTogether, true);
  assert.equal(togetherRes.staticPose, null);
  assert.equal(togetherRes.staticPoseLabel, 'Dos dedos juntos');

  const peaceV = [...twoTogetherPts];
  peaceV[6] = { x: 0.42, y: 0.44, z: 0 };
  peaceV[7] = { x: 0.39, y: 0.37, z: 0 };
  peaceV[8] = { x: 0.36, y: 0.3, z: 0 };
  peaceV[10] = { x: 0.52, y: 0.43, z: 0 };
  peaceV[11] = { x: 0.55, y: 0.36, z: 0 };
  peaceV[12] = { x: 0.58, y: 0.29, z: 0 };
  const peaceRes = classify21Landmarks(peaceV, null, 'Der.');
  assert.equal(peaceRes.isTwoFingersTogether, false);
  assert.equal(peaceRes.staticPose, GestureType.PEACE_V);
  assert.equal(peaceRes.staticPoseLabel, 'Dos dedos (V)');

  const threeFingers = [...twoTogetherPts];
  threeFingers[14] = openPts[14];
  threeFingers[15] = openPts[15];
  threeFingers[16] = openPts[16];
  const threeRes = classify21Landmarks(threeFingers, null, 'Der.');
  assert.equal(threeRes.staticPose, GestureType.THREE_FINGERS);
  assert.equal(threeRes.staticPoseLabel, 'Tres dedos');

  assert.equal(mapHandednessLabel('Left', true), 'Izq.');
  assert.equal(mapHandednessLabel('Left', false), 'Der.');
});

test('HandInteractionProcessor enforces entry gate, shape-transition swipe guard, single-fire pose dwell, and soft pause', () => {
  const detected: RawGestureDetection[] = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (d) => detected.push(d),
  });
  const settings = minimalistDefaults();

  // 1. Entry gate blocks swipes in first 220ms
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.2,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 5,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: null,
      airPushDetected: false,
    },
    settings,
    1000,
  );
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.48,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 5,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: null,
      airPushDetected: false,
    },
    settings,
    1080,
  );
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.78,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 5,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: null,
      airPushDetected: false,
    },
    settings,
    1160,
  );
  assert.equal(detected.length, 0);

  // 2. Neutral open palm held steady NEVER fires any action
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.5,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 5,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: null,
      airPushDetected: false,
    },
    settings,
    1500,
  );
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.5,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 5,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: null,
      airPushDetected: false,
    },
    settings,
    2400,
  );
  assert.equal(detected.length, 0);

  // 3. Static pose dwell (PEACE_V for >= 340ms) fires ONCE per hold
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.5,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 2,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: GestureType.PEACE_V,
      airPushDetected: false,
    },
    settings,
    2600,
  );
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.502,
      smoothY: 0.501,
      palmSpan: 0.18,
      fingerCount: 2,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: GestureType.PEACE_V,
      airPushDetected: false,
    },
    settings,
    2960,
  );
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.502,
      smoothY: 0.501,
      palmSpan: 0.18,
      fingerCount: 2,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 6.5,
      staticPose: GestureType.PEACE_V,
      airPushDetected: false,
    },
    settings,
    4000,
  );
  assert.equal(detected.length, 1);
  assert.equal(detected[0].gesture, GestureType.PEACE_V);

  // 4. Soft pause suppresses gestures
  processor.setUserSoftPaused(true);
  assert.equal(processor.buildTelemetrySnapshot().pipelineStage, PipelineStage.SLEEP_USER_PAUSED);
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.5,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 0,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: false,
      pinchDistanceCm: 6.5,
      staticPose: GestureType.FIST_GRAB,
      airPushDetected: false,
    },
    settings,
    5000,
  );
  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.5,
      smoothY: 0.5,
      palmSpan: 0.18,
      fingerCount: 0,
      pinchRatio: 0.85,
      isPinched: false,
      isOpenPinch: false,
      pinchDistanceCm: 6.5,
      staticPose: GestureType.FIST_GRAB,
      airPushDetected: false,
    },
    settings,
    5400,
  );
  assert.equal(detected.length, 1);
});

test('HandInteractionProcessor allows lateral swipes ONLY for 4 fingers (except thumb), never open palm, 2 fingers together, or V', () => {
  const detected: RawGestureDetection[] = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (d) => detected.push(d),
  });
  const settings = { ...minimalistDefaults(), cooldownMs: 200 };

  const mkFrame = (overrides: Record<string, unknown>) => ({
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    palmSpan: 0.18,
    fingerCount: 5,
    pinchRatio: 0.85,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 6.5,
    staticPose: null as GestureType | null,
    airPushDetected: false,
    isTwoFingersTogether: false,
    twoFingerCenterX: 0.5,
    twoFingerCenterY: 0.35,
    isFourFingersNoThumb: false,
    fourFingerCenterX: 0.5,
    fourFingerCenterY: 0.42,
    isOpenPalmNeutral: true,
    ...overrides,
  });

  // Settle past 220ms entry gate with open palm
  processor.processHandFrame(mkFrame({ smoothX: 0.2 }), settings, 1000);
  processor.processHandFrame(mkFrame({ smoothX: 0.2 }), settings, 1260);

  // 1. Rapid horizontal sweep with OPEN PALM -> NEVER triggers SWIPE_RIGHT
  processor.processHandFrame(mkFrame({ smoothX: 0.2 }), settings, 1800);
  processor.processHandFrame(mkFrame({ smoothX: 0.52 }), settings, 1880);
  processor.processHandFrame(mkFrame({ smoothX: 0.85 }), settings, 1960);
  assert.equal(detected.length, 0);

  // 1b. Horizontal sweep with 2 fingers together -> NEVER triggers SWIPE_RIGHT
  processor.processHandFrame(
    mkFrame({
      fingerCount: 2,
      isTwoFingersTogether: true,
      twoFingerCenterX: 0.2,
      isOpenPalmNeutral: false,
      smoothX: 0.2,
    }),
    settings,
    2100,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 2,
      isTwoFingersTogether: true,
      twoFingerCenterX: 0.52,
      isOpenPalmNeutral: false,
      smoothX: 0.52,
    }),
    settings,
    2180,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 2,
      isTwoFingersTogether: true,
      twoFingerCenterX: 0.85,
      isOpenPalmNeutral: false,
      smoothX: 0.85,
    }),
    settings,
    2260,
  );
  assert.equal(detected.length, 0);

  // 2. Rapid horizontal sweep with wide PEACE_V -> NEVER triggers SWIPE_RIGHT
  processor.processHandFrame(
    mkFrame({
      fingerCount: 2,
      staticPose: GestureType.PEACE_V,
      twoFingerSpreadRatio: 2.4,
      twoFingerSpreadCos: 0.86,
      isOpenPalmNeutral: false,
      smoothX: 0.2,
    }),
    settings,
    2500,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 2,
      staticPose: GestureType.PEACE_V,
      twoFingerSpreadRatio: 2.4,
      twoFingerSpreadCos: 0.86,
      isOpenPalmNeutral: false,
      smoothX: 0.52,
    }),
    settings,
    2580,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 2,
      staticPose: GestureType.PEACE_V,
      twoFingerSpreadRatio: 2.4,
      twoFingerSpreadCos: 0.86,
      isOpenPalmNeutral: false,
      smoothX: 0.85,
    }),
    settings,
    2660,
  );
  assert.equal(detected.length, 0);

  // 3. Holding 4 fingers still -> NEVER triggers PEACE_V, THREE_FINGERS, or swipes
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.5,
      fourFingerCenterX: 0.5,
    }),
    settings,
    3000,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.5,
      fourFingerCenterX: 0.5,
    }),
    settings,
    3900,
  );
  assert.equal(detected.length, 0);

  // 4. Right sweep with 4 fingers (no thumb) -> SWIPE_RIGHT
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.44,
      fourFingerCenterX: 0.22,
    }),
    settings,
    4200,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.48,
      fourFingerCenterX: 0.48,
    }),
    settings,
    4280,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.52,
      fourFingerCenterX: 0.76,
    }),
    settings,
    4360,
  );
  assert.deepEqual(
    detected.map((d) => d.gesture),
    [GestureType.SWIPE_RIGHT],
  );

  // 5. Left sweep with 1-frame pinky-drop flicker to THREE_FINGERS (< 190ms) after refractory -> SWIPE_LEFT still fires!
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.62,
      fourFingerCenterX: 0.78,
    }),
    settings,
    5300,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 3,
      staticPose: GestureType.THREE_FINGERS,
      isFourFingersNoThumb: false,
      isOpenPalmNeutral: false,
      smoothX: 0.49,
      fourFingerCenterX: 0.50,
    }),
    settings,
    5370,
  );
  processor.processHandFrame(
    mkFrame({
      fingerCount: 4,
      isFourFingersNoThumb: true,
      isOpenPalmNeutral: false,
      smoothX: 0.36,
      fourFingerCenterX: 0.20,
    }),
    settings,
    5460,
  );
  assert.deepEqual(
    detected.map((d) => d.gesture),
    [GestureType.SWIPE_RIGHT, GestureType.SWIPE_LEFT],
  );
});

test('classify21Landmarks detects only-index pose with relaxed thumb, 2-finger click, and open-palm drag/scroll', () => {
  const openPts = makeOpenPalmLandmarks();
  const closedFist = makeClosedFistLandmarks();
  const wandIndex = makeClosedFistLandmarks();
  wandIndex[5] = openPts[5];
  wandIndex[6] = openPts[6];
  wandIndex[7] = openPts[7];
  wandIndex[8] = openPts[8];
  // Natural relaxed thumb outward must still arm Wand mode when not pinched
  wandIndex[2] = openPts[2];
  wandIndex[3] = openPts[3];
  wandIndex[4] = openPts[4];

  const straightRes = classify21Landmarks(wandIndex, null, 'Der.');
  assert.equal(straightRes.isOnlyIndexExtended, true);
  assert.equal(straightRes.isThumbExtended, true);
  assert.equal(straightRes.isOpenPalmNeutral, false);
  assert.equal(straightRes.staticPose, null);
  assert.equal(straightRes.staticPoseLabel, 'Índice (varita)');
  assert.ok(straightRes.indexStraightnessCos > 0.9);
  assert.ok(straightRes.indexReachRatio > 0.85);

  // Raise index + middle with thumb folded -> 2-finger click pose (even with slight V gap)
  const twoFingerClickPts = [...wandIndex];
  twoFingerClickPts[2] = closedFist[2];
  twoFingerClickPts[3] = closedFist[3];
  twoFingerClickPts[4] = closedFist[4];
  twoFingerClickPts[6] = { x: 0.42, y: 0.44, z: 0 };
  twoFingerClickPts[7] = { x: 0.39, y: 0.37, z: 0 };
  twoFingerClickPts[8] = { x: 0.36, y: 0.30, z: 0 };
  twoFingerClickPts[9] = { x: 0.50, y: 0.52, z: 0 };
  twoFingerClickPts[10] = { x: 0.53, y: 0.43, z: 0 };
  twoFingerClickPts[11] = { x: 0.56, y: 0.36, z: 0 };
  twoFingerClickPts[12] = { x: 0.59, y: 0.29, z: 0 };
  const clickPoseRes = classify21Landmarks(twoFingerClickPts, null, 'Der.');
  assert.equal(clickPoseRes.isOnlyIndexExtended, false);
  assert.equal(clickPoseRes.isTwoFingerWand, true);
  assert.equal(clickPoseRes.isThumbExtended, false);
  assert.equal(clickPoseRes.isOpenPalmNeutral, false);

  // Open full palm -> isOpenPalmNeutral = true for drag/scroll/left-right navigation
  const openPalmRes = classify21Landmarks(openPts, null, 'Der.');
  assert.equal(openPalmRes.isOpenPalmNeutral, true);
});

test('WandPointerFsm enforces adaptive ROI, 2-finger click, open-palm drag/scroll/nav (never 3-finger thumb), and 1s AUTO_WAND auto-exit', () => {
  const center = mapCameraPointToScreen(0.5, 0.48);
  assert.ok(Math.abs(center.x - 0.5) < 0.02);
  assert.ok(Math.abs(center.y - 0.5) < 0.02);

  const portraitRoi = computeAdaptiveRoi(3 / 4, 9 / 16);
  const landscapeRoi = computeAdaptiveRoi(16 / 9, 16 / 9);
  assert.ok(portraitRoi.maxY - portraitRoi.minY < landscapeRoi.maxY - landscapeRoi.minY);
  const portraitCenter = mapCameraPointToScreen(0.5, 0.48, 3 / 4, 9 / 16);
  const landscapeCenter = mapCameraPointToScreen(0.5, 0.48, 16 / 9, 16 / 9);
  assert.ok(Math.abs(portraitCenter.x - 0.5) < 0.02);
  assert.ok(Math.abs(portraitCenter.y - 0.5) < 0.02);
  assert.ok(Math.abs(landscapeCenter.x - 0.5) < 0.02);
  assert.ok(Math.abs(landscapeCenter.y - 0.5) < 0.02);

  const fsm = new WandPointerFsm();
  const mkInput = (overrides: Partial<WandPointerInput> = {}): WandPointerInput => ({
    indexTipX: 0.5,
    indexTipY: 0.48,
    indexMcpX: 0.5,
    indexMcpY: 0.58,
    middleMcpX: 0.54,
    middleMcpY: 0.58,
    indexStraightnessCos: 0.96,
    indexReachRatio: 0.88,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    palmVelocity: 0.1,
    ...overrides,
  });

  // OFF never activates
  assert.equal(fsm.update(mkInput(), WandPointerMode.OFF, 100).isActive, false);
  assert.equal(fsm.state, WandPointerState.INACTIVE);

  // AUTO_WAND activates after ENTRY_HOLD_MS (280ms)
  const t0 = fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 1000);
  assert.equal(t0.isActive, false);
  assert.ok(t0.entryProgress > 0);

  const armed = fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 1000 + ENTRY_HOLD_MS + 10);
  assert.equal(armed.isActive, true);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  const lockedPos = armed.cursorPosition!;

  // 1. Lift middle finger (even with slight V spread, thumb folded!) -> locks cursor into TWO_FINGER_PENDING
  const twoFingerUp = fsm.update(
    mkInput({
      indexTipX: 0.62,
      indexTipY: 0.54,
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
      twoFingerSpreadCos: 0.89,
      twoFingerSpreadRatio: 2.15,
    }),
    WandPointerMode.AUTO_WAND,
    1340,
  );
  assert.equal(fsm.state, WandPointerState.TWO_FINGER_PENDING);
  assert.equal(twoFingerUp.isClickLocked, true);
  assert.equal(twoFingerUp.clickTriggeredAt, null);
  assert.ok(Math.abs(twoFingerUp.cursorPosition!.x - lockedPos.x) < 0.001);
  assert.ok(Math.abs(twoFingerUp.cursorPosition!.y - lockedPos.y) < 0.001);

  // Quick drop back to 1 finger (< TWO_FINGER_CLICK_DWELL_MS) -> Click fires cleanly at lockedPos!
  const quickClick = fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 1400);
  assert.ok(quickClick.clickTriggeredAt !== null);
  assert.ok(Math.abs(quickClick.clickTriggeredAt!.x - lockedPos.x) < 0.001);
  assert.ok(Math.abs(quickClick.clickTriggeredAt!.y - lockedPos.y) < 0.001);
  assert.equal(quickClick.dragEvent, null);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);

  // 2. Sustained two fingers without thumb (>= TWO_FINGER_CLICK_DWELL_MS) fires ONCE without repeat while still held
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
      twoFingerSpreadCos: 0.89,
      twoFingerSpreadRatio: 2.15,
    }),
    WandPointerMode.AUTO_WAND,
    1700,
  );
  const dwellClick = fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
      twoFingerSpreadCos: 0.89,
      twoFingerSpreadRatio: 2.15,
    }),
    WandPointerMode.AUTO_WAND,
    1700 + TWO_FINGER_CLICK_DWELL_MS + 10,
  );
  assert.ok(dwellClick.clickTriggeredAt !== null);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);

  const stillHeldTwo = fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
    }),
    WandPointerMode.AUTO_WAND,
    1700 + TWO_FINGER_CLICK_DWELL_MS + 90,
  );
  assert.equal(stillHeldTwo.clickTriggeredAt, null);

  // Return to 1 finger re-arms cleanly
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 2000);
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 2120);

  // 2b. Legacy 3-finger (+thumb) pose with closed ring/pinky must NOT enter DRAGGING
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: true,
      isOpenPalmNeutral: false,
    }),
    WandPointerMode.AUTO_WAND,
    2140,
  );
  const notThreeFingerDrag = fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: true,
      isOpenPalmNeutral: false,
    }),
    WandPointerMode.AUTO_WAND,
    2140 + OPEN_PALM_DRAG_CONFIRM_MS + 20,
  );
  assert.notEqual(fsm.state, WandPointerState.DRAGGING);
  assert.equal(notThreeFingerDrag.dragEvent, null);
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 2240);

  // 3. Open the palm (isOpenPalmNeutral = true >= OPEN_PALM_DRAG_CONFIRM_MS) -> enters DRAGGING (start) & drags left/right without stray click
  const openPalmPending = fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: false,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.AUTO_WAND,
    2300,
  );
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  assert.equal(openPalmPending.clickTriggeredAt, null);

  const dragStart = fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: false,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.AUTO_WAND,
    2300 + OPEN_PALM_DRAG_CONFIRM_MS + 6,
  );
  assert.equal(fsm.state, WandPointerState.DRAGGING);
  assert.equal(dragStart.isDragging, true);
  assert.equal(dragStart.dragEvent?.phase, 'start');
  assert.equal(dragStart.clickTriggeredAt, null);

  // Move open palm to the right -> cursor remains visually anchored while deltaX advances right
  const dragRight = fsm.update(
    mkInput({
      indexMcpX: 0.58,
      middleMcpX: 0.62,
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.AUTO_WAND,
    2400,
  );
  assert.equal(dragRight.dragEvent?.phase, 'move');
  assert.ok(Math.abs(dragRight.cursorPosition!.x - lockedPos.x) < 0.001);
  assert.ok((dragRight.dragEvent?.deltaX ?? 0) > 0);

  // Move open palm to the left -> keeps DRAGGING alive, cursor anchored, deltaX tracks left
  const dragLeft = fsm.update(
    mkInput({
      indexMcpX: 0.43,
      middleMcpX: 0.47,
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.AUTO_WAND,
    2450,
  );
  assert.equal(fsm.state, WandPointerState.DRAGGING);
  assert.equal(dragLeft.dragEvent?.phase, 'move');
  assert.ok(Math.abs(dragLeft.cursorPosition!.x - lockedPos.x) < 0.001);
  assert.ok((dragLeft.dragEvent?.deltaX ?? 0) < 0);

  // Fold back to 1 finger (>= 50ms) ends drag cleanly with ZERO click
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 2500);
  const dragEnd = fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 2560);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  assert.equal(dragEnd.dragEvent?.phase, 'end');
  assert.equal(dragEnd.clickTriggeredAt, null);

  // 3b. Folding back to 2 fingers (>= 110ms) also ends drag cleanly without firing a stray click
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 2650);
  fsm.update(mkInput({ isOnlyIndexExtended: false, isOpenPalmNeutral: true }), WandPointerMode.AUTO_WAND, 2700);
  fsm.update(mkInput({ isOnlyIndexExtended: false, isOpenPalmNeutral: true }), WandPointerMode.AUTO_WAND, 2750);
  assert.equal(fsm.state, WandPointerState.DRAGGING);
  fsm.update(mkInput({ isOnlyIndexExtended: false, isTwoFingerWand: true, isThumbExtended: false, isOpenPalmNeutral: false }), WandPointerMode.AUTO_WAND, 2790);
  const twoFingerReleaseEnd = fsm.update(mkInput({ isOnlyIndexExtended: false, isTwoFingerWand: true, isThumbExtended: false, isOpenPalmNeutral: false }), WandPointerMode.AUTO_WAND, 2910);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  assert.equal(twoFingerReleaseEnd.dragEvent?.phase, 'end');
  assert.equal(twoFingerReleaseEnd.clickTriggeredAt, null);

  // 4. AUTO_WAND automatically exits after WAND_INACTIVITY_EXIT_MS (1000ms) without index/wand posture (e.g. fist/hand down)
  const fistFrame = mkInput({
    isOnlyIndexExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    isOpenPalmNeutral: false,
  });
  const idleWait = fsm.update(fistFrame, WandPointerMode.AUTO_WAND, 3000);
  assert.equal(idleWait.isActive, true);
  assert.equal(idleWait.exitProgress, 0);

  const halfwayIdle = fsm.update(fistFrame, WandPointerMode.AUTO_WAND, 3500);
  assert.equal(halfwayIdle.isActive, true);
  assert.ok(halfwayIdle.exitProgress >= 0.49);

  // Brief transient miss preserves inactivity timer and exits cleanly once 1000ms elapses
  const missedMidIdle = fsm.onHandMissed(WandPointerMode.AUTO_WAND, 4010);
  assert.equal(missedMidIdle.isActive, false);
  assert.equal(missedMidIdle.justExited, true);
  assert.equal(fsm.state, WandPointerState.INACTIVE);

  // Re-arm and confirm continuous non-wand frames also auto-exit at WAND_INACTIVITY_EXIT_MS
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 4200);
  fsm.update(mkInput(), WandPointerMode.AUTO_WAND, 4200 + ENTRY_HOLD_MS + 10);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  fsm.update(fistFrame, WandPointerMode.AUTO_WAND, 4600);
  const autoExitByPose = fsm.update(fistFrame, WandPointerMode.AUTO_WAND, 4600 + WAND_INACTIVITY_EXIT_MS);
  assert.equal(autoExitByPose.isActive, false);
  assert.equal(autoExitByPose.justExited, true);
});

test('HandInteractionProcessor isolates Plan A gestures in Wand mode and auto-exits after 1s to re-enable Plan A gestures', () => {
  const gestures: RawGestureDetection[] = [];
  const clicks: Array<{ x: number; y: number }> = [];
  const drags: Array<{ phase: string; position: { x: number; y: number } }> = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (g) => gestures.push(g),
    onWandClick: (pt) => clicks.push(pt),
    onWandDrag: (ev) => drags.push(ev),
  });
  processor.updateViewportMetrics(1280, 720);
  processor.updateFrameMetrics(640, 480, false);
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.AUTO_WAND };

  const mkWandFrame = (
    overrides: Partial<{
      smoothX: number;
      smoothY: number;
      indexTipX: number;
      indexTipY: number;
      indexMcpX: number;
      indexMcpY: number;
      middleMcpX: number;
      middleMcpY: number;
      fingerCount: number;
      staticPose: GestureType | null;
      isOnlyIndexExtended: boolean;
      isThumbExtended: boolean;
      isTwoFingerWand: boolean;
      isTwoFingerSympathetic: boolean;
      twoFingerSpreadCos: number;
      twoFingerSpreadRatio: number;
      isOpenPalmNeutral: boolean;
      speed: number;
    }> = {},
  ) => ({
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    palmSpan: 0.18,
    fingerCount: 1,
    pinchRatio: 0.8,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 5.5,
    staticPose: null,
    airPushDetected: false,
    speed: 0.15,
    indexTipX: 0.5,
    indexTipY: 0.45,
    indexMcpX: 0.5,
    indexMcpY: 0.56,
    middleMcpX: 0.54,
    middleMcpY: 0.56,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.25,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    ...overrides,
  });

  // Arm wand
  processor.processHandFrame(mkWandFrame(), settings, 1000);
  processor.processHandFrame(mkWandFrame(), settings, 1320);
  assert.equal(processor.isWandCursorActive(), true);

  // Lift middle finger (thumb folded) -> drop back to 1 finger -> triggers 1 Wand click ONLY (NEVER PEACE_V)
  processor.processHandFrame(
    mkWandFrame({
      fingerCount: 2,
      staticPose: GestureType.PEACE_V,
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
    }),
    settings,
    1400,
  );
  processor.processHandFrame(mkWandFrame(), settings, 1460);
  assert.equal(clicks.length, 1);
  assert.equal(gestures.length, 0);
  assert.equal(drags.length, 0);

  // Open the palm (isOpenPalmNeutral = true) -> starts Drag, pausing guarantees clean 'cancel' drag event
  processor.processHandFrame(
    mkWandFrame({
      fingerCount: 5,
      staticPose: null,
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: false,
      isOpenPalmNeutral: true,
    }),
    settings,
    1700,
  );
  processor.processHandFrame(
    mkWandFrame({
      fingerCount: 5,
      staticPose: null,
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: false,
      isOpenPalmNeutral: true,
    }),
    settings,
    1755,
  );
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);
  assert.equal(drags[0]?.phase, 'start');

  processor.setUserSoftPaused(true);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, false);
  assert.equal(processor.hasRecentHandPresence(1760, 500), false);
  assert.equal(drags[drags.length - 1]?.phase, 'cancel');
  processor.setUserSoftPaused(false);
  // Soft-paused frame must not refresh lastHandSeenAtMs or cursor
  assert.equal(processor.hasRecentHandPresence(1760, 500), false);
  assert.equal(processor.hasRecentHandPresence(5000, 500), false);

  // Re-arm wand, then stop showing index finger (hold closed fist for >= 1000ms) -> auto-exits & triggers FIST_GRAB!
  processor.processHandFrame(mkWandFrame(), settings, 2200);
  processor.processHandFrame(mkWandFrame(), settings, 2520);
  assert.equal(processor.isWandCursorActive(), true);

  const fistFrame = mkWandFrame({
    fingerCount: 0,
    staticPose: GestureType.FIST_GRAB,
    isOnlyIndexExtended: false,
    isTwoFingerWand: false,
    isOpenPalmNeutral: false,
  });
  processor.processHandFrame(fistFrame, settings, 2600);
  processor.processHandFrame(fistFrame, settings, 3620);
  assert.equal(processor.isWandCursorActive(), false);

  processor.processHandFrame(fistFrame, settings, 4000);
  assert.equal(gestures.some((g) => g.gesture === GestureType.FIST_GRAB), true);
});

test('HandInteractionProcessor.updateWandMode(OFF) synchronously resets active pointer and telemetry', () => {
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: () => {},
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.ALWAYS_ON };
  const frame = {
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    palmSpan: 0.18,
    fingerCount: 1,
    pinchRatio: 0.8,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 5.5,
    staticPose: null,
    airPushDetected: false,
    speed: 0.1,
    indexTipX: 0.5,
    indexTipY: 0.45,
    indexMcpX: 0.5,
    indexMcpY: 0.56,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.25,
    isOnlyIndexExtended: true,
    isOpenPalmNeutral: false,
  };
  processor.processHandFrame(frame, settings, 850);
  processor.processHandFrame(frame, settings, 1000);
  assert.equal(processor.isWandCursorActive(), true);
  assert.ok(processor.buildTelemetrySnapshot().pointerPosition !== null);

  processor.updateWandMode(WandPointerMode.OFF);
  const snap = processor.buildTelemetrySnapshot();
  assert.equal(processor.isWandCursorActive(), false);
  assert.equal(snap.wandMode, WandPointerMode.OFF);
  assert.equal(snap.isWandActive, false);
  assert.equal(snap.pointerPosition, null);
});

test('WandPointerFsm ignores 1-frame thumb-extension glitch on lift and does not pollute click cooldown on aborted open-palm transition', () => {
  const fsm = new WandPointerFsm();
  const mkInput = (overrides: Partial<WandPointerInput> = {}): WandPointerInput => ({
    indexTipX: 0.5,
    indexTipY: 0.48,
    indexMcpX: 0.5,
    indexMcpY: 0.58,
    middleMcpX: 0.54,
    middleMcpY: 0.58,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.2,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    palmVelocity: 0.05,
    ...overrides,
  });

  // Arm wand
  fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1000);
  fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1120);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);

  // 1-frame thumb-extension glitch on lift -> settles to 2 fingers (thumb folded) -> drops to 1 finger -> click STILL fires
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: true,
      isTwoFingerWand: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1200,
  );
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1216,
  );
  const clickAfterGlitch = fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1236);
  assert.ok(clickAfterGlitch.clickTriggeredAt !== null, 'Single-frame thumb glitch must not cancel click');

  // After 150ms cooldown, multi-frame open-palm transition (2 frames < OPEN_PALM_DRAG_CONFIRM_MS) aborted back to 1 finger must NOT click AND must NOT set fake click cooldown
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isTwoFingerWand: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1440,
  );
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1455,
  );
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1470,
  );
  const abortedDrag = fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1475);
  assert.equal(abortedDrag.clickTriggeredAt, null, 'Aborted open-palm drag must not fire stray click');

  // Immediate subsequent two-finger click succeeds cleanly
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1490,
  );
  const immediateClick = fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1510);
  assert.ok(immediateClick.clickTriggeredAt !== null, 'Aborted open-palm drag must not pollute click cooldown');
});

test('HandInteractionProcessor clears stale telemetry and emits drag end when camera feed stalls', () => {
  const drags: Array<{ phase: string; position: { x: number; y: number } }> = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: () => {},
    onWandDrag: (ev) => drags.push(ev),
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.ALWAYS_ON };
  const pts21 = Array.from({ length: 21 }, (_, i) => ({ x: 0.5 + i * 0.001, y: 0.5 }));

  processor.updateMediaPipeTelemetry({
    points21: pts21,
    handSide: 'Der.',
    connections: [],
    staticPoseLabel: 'Índice (varita)',
    fingerCount: 1,
    wristAngleDeg: 0,
    avgZ: 0,
    pinchRatio: 0.8,
    pinchDistanceCm: 5,
    speed: 0.1,
  });

  const baseFrame = {
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    palmSpan: 0.18,
    fingerCount: 1,
    pinchRatio: 0.8,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 5.5,
    staticPose: null,
    airPushDetected: false,
    speed: 0.1,
    indexTipX: 0.5,
    indexTipY: 0.45,
    indexMcpX: 0.5,
    indexMcpY: 0.56,
    middleMcpX: 0.54,
    middleMcpY: 0.56,
    isOnlyIndexExtended: true,
    isTwoFingerWand: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
  };

  processor.processHandFrame(baseFrame, settings, 850);
  processor.processHandFrame(baseFrame, settings, 1000);
  // Start open-palm drag
  const dragFrame = {
    ...baseFrame,
    fingerCount: 5,
    isOnlyIndexExtended: false,
    isThumbExtended: true,
    isTwoFingerWand: false,
    isOpenPalmNeutral: true,
  };
  processor.processHandFrame(dragFrame, settings, 1040);
  processor.processHandFrame(dragFrame, settings, 1095);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);
  assert.equal(drags[0]?.phase, 'start');

  // Simulate video stall (> 160ms clears skeleton, >= 600ms exits wand + emits drag end)
  processor.onMediaPipeTransientMiss();
  processor.resetHandTrackingOutputs(1120, WandPointerMode.ALWAYS_ON);
  assert.equal(processor.buildTelemetrySnapshot().handPoints.length, 21);

  processor.onMediaPipeTransientMiss();
  processor.resetHandTrackingOutputs(1300, WandPointerMode.ALWAYS_ON);
  assert.equal(processor.buildTelemetrySnapshot().handPoints.length, 0);
  assert.equal(processor.buildTelemetrySnapshot().fingerCount, null);

  processor.onMediaPipeTransientMiss();
  processor.resetHandTrackingOutputs(1740, WandPointerMode.ALWAYS_ON);
  const afterStall = processor.buildTelemetrySnapshot();
  assert.equal(afterStall.isWandDragging, false);
  assert.equal(afterStall.isWandActive, false);
  assert.equal(afterStall.pointerPosition, null);
  assert.equal(drags[drags.length - 1]?.phase, 'end');
});

test('resolveMirrorForFacingMode disables mirroring only for environment back cameras', () => {
  assert.equal(resolveMirrorForFacingMode('environment'), false);
  assert.equal(resolveMirrorForFacingMode('user'), true);
  assert.equal(resolveMirrorForFacingMode(undefined), true);
});

function buildSyntheticStoredTaskArchive(options?: {
  prependNulPadding?: number;
  entryName?: string;
  includeTfl3?: boolean;
  reportedUncompressedSize?: number;
}): Uint8Array {
  const pad = options?.prependNulPadding ?? 2;
  const entryName = options?.entryName ?? 'hand_landmarks_detector.tflite';
  const includeTfl3 = options?.includeTfl3 ?? true;
  const nameBytes = new TextEncoder().encode(entryName);

  const payloadSize = 110_000;
  const payload = new Uint8Array(payloadSize);
  payload[0] = 0x18;
  if (includeTfl3) {
    payload[4] = 0x54; // T
    payload[5] = 0x46; // F
    payload[6] = 0x4c; // L
    payload[7] = 0x33; // 3
  }

  const localHeaderLen = 30 + nameBytes.length;
  const cdEntryLen = 46 + nameBytes.length;
  const eocdLen = 22;
  const totalLen = pad + localHeaderLen + payloadSize + cdEntryLen + eocdLen;
  const buf = new Uint8Array(totalLen);
  const view = new DataView(buf.buffer);

  const localOffset = pad;
  // PK\x03\x04 Local File Header
  buf[localOffset] = 0x50;
  buf[localOffset + 1] = 0x4b;
  buf[localOffset + 2] = 0x03;
  buf[localOffset + 3] = 0x04;
  view.setUint16(localOffset + 4, 20, true);
  view.setUint16(localOffset + 8, 0, true); // stored
  view.setUint32(localOffset + 18, payloadSize, true);
  view.setUint32(localOffset + 22, payloadSize, true);
  view.setUint16(localOffset + 26, nameBytes.length, true);
  buf.set(nameBytes, localOffset + 30);

  const dataOffset = localOffset + localHeaderLen;
  buf.set(payload, dataOffset);

  const cdOffset = dataOffset + payloadSize;
  // PK\x01\x02 Central Directory Header
  buf[cdOffset] = 0x50;
  buf[cdOffset + 1] = 0x4b;
  buf[cdOffset + 2] = 0x01;
  buf[cdOffset + 3] = 0x02;
  view.setUint16(cdOffset + 4, 20, true);
  view.setUint16(cdOffset + 6, 20, true);
  view.setUint16(cdOffset + 10, 0, true); // stored
  view.setUint32(cdOffset + 20, payloadSize, true);
  view.setUint32(
    cdOffset + 24,
    options?.reportedUncompressedSize ?? payloadSize,
    true,
  );
  view.setUint16(cdOffset + 28, nameBytes.length, true);
  view.setUint32(cdOffset + 42, localOffset, true);
  buf.set(nameBytes, cdOffset + 46);

  const eocdOffset = cdOffset + cdEntryLen;
  // PK\x05\x06 End of Central Directory
  buf[eocdOffset] = 0x50;
  buf[eocdOffset + 1] = 0x4b;
  buf[eocdOffset + 2] = 0x05;
  buf[eocdOffset + 3] = 0x06;
  view.setUint16(eocdOffset + 8, 1, true);
  view.setUint16(eocdOffset + 10, 1, true);
  view.setUint32(eocdOffset + 12, cdEntryLen, true);
  view.setUint32(eocdOffset + 16, cdOffset, true);
  return buf;
}

test('validateMediaPipeTaskBytes validates aligned TFL3 archives and rejects portals, truncations, fake payloads, and zip bombs', () => {
  const validAligned = buildSyntheticStoredTaskArchive({ prependNulPadding: 2 });
  assert.equal(validateMediaPipeTaskBytes(validAligned).valid, true);

  const portalHtml = new TextEncoder().encode(
    `<!DOCTYPE html><html><body>Captive Wi-Fi</body></html>${' '.repeat(105_000)}`,
  );
  const portalRes = validateMediaPipeTaskBytes(portalHtml);
  assert.equal(portalRes.valid, false);
  assert.ok(portalRes.errorReason?.toLowerCase().includes('wi-fi'));

  const truncated = validAligned.slice(0, validAligned.length - 30);
  assert.equal(validateMediaPipeTaskBytes(truncated).valid, false);

  const noTfl3 = buildSyntheticStoredTaskArchive({ includeTfl3: false });
  assert.equal(validateMediaPipeTaskBytes(noTfl3).valid, false);

  const wrongExt = buildSyntheticStoredTaskArchive({ entryName: 'weights.bin' });
  assert.equal(validateMediaPipeTaskBytes(wrongExt).valid, false);

  const bomb = buildSyntheticStoredTaskArchive({
    reportedUncompressedSize: 70 * 1024 * 1024,
  });
  assert.equal(validateMediaPipeTaskBytes(bomb).valid, false);
});

test('WandPointerFsm Bloque 1: progressive drag curve, aiming blur continuity, and brief thumb-drop flicker tolerance', () => {
  // 1. Progressive drag stays 1:1 near origin and accelerates monotonically across wide sweeps
  assert.ok(Math.abs(computeProgressiveDragDelta(0.02) - 0.02) < 1e-6);
  assert.ok(Math.abs(computeProgressiveDragDelta(-0.03) + 0.03) < 1e-6);
  const halfSweep = computeProgressiveDragDelta(0.35);
  const fullSweep = computeProgressiveDragDelta(0.55);
  assert.ok(halfSweep > 0.35 && fullSweep > halfSweep && fullSweep > 0.90);

  const fsm = new WandPointerFsm();
  const mkInput = (overrides: Partial<WandPointerInput> = {}): WandPointerInput => ({
    indexTipX: 0.5,
    indexTipY: 0.48,
    indexMcpX: 0.5,
    indexMcpY: 0.58,
    middleMcpX: 0.54,
    middleMcpY: 0.58,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.25,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    palmVelocity: 0.08,
    ...overrides,
  });

  // Arm wand
  fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1000);
  const armed = fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1120);
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  const initialX = armed.cursorPosition!.x;

  // 2. Brief motion-blur dip (isOnlyIndexExtended=false, partial index extension) within 85ms must keep moving cursor smoothly
  const blurredMove = fsm.update(
    mkInput({
      indexTipX: 0.64,
      indexTipY: 0.48,
      isOnlyIndexExtended: false,
      indexStraightnessCos: 0.62,
      indexReachRatio: 0.98,
    }),
    WandPointerMode.ALWAYS_ON,
    1155,
  );
  assert.equal(fsm.state, WandPointerState.AIMING_ARMED);
  assert.ok(blurredMove.cursorPosition!.x > initialX + 0.05, 'Aiming blur bridge must prevent cursor freeze');

  // Recover clean index and enter open-palm drag
  fsm.update(mkInput({ indexTipX: 0.64 }), WandPointerMode.ALWAYS_ON, 1180);
  fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1220,
  );
  const dragStart = fsm.update(
    mkInput({
      isOnlyIndexExtended: false,
      isOpenPalmNeutral: true,
    }),
    WandPointerMode.ALWAYS_ON,
    1270,
  );
  assert.equal(dragStart.dragEvent?.phase, 'start');

  // 85ms brief 2-finger flicker (< 110ms) must NOT drop DRAGGING
  const flickerMove = fsm.update(
    mkInput({
      indexMcpX: 0.42,
      middleMcpX: 0.46,
      isOnlyIndexExtended: false,
      isThumbExtended: false,
      isTwoFingerWand: true,
      isOpenPalmNeutral: false,
    }),
    WandPointerMode.ALWAYS_ON,
    1355,
  );
  assert.equal(fsm.state, WandPointerState.DRAGGING);
  assert.equal(flickerMove.dragEvent?.phase, 'move');
});

test('WandPointerFsm eliminates slow micro-stutters and spans full viewport width in open-palm touch-hold mode', () => {
  const fsm = new WandPointerFsm();
  const mkInput = (overrides: Partial<WandPointerInput> = {}): WandPointerInput => ({
    indexTipX: 0.5,
    indexTipY: 0.48,
    indexMcpX: 0.5,
    indexMcpY: 0.58,
    middleMcpX: 0.54,
    middleMcpY: 0.58,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.25,
    isOnlyIndexExtended: true,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    palmVelocity: 0.04,
    ...overrides,
  });

  fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1000);
  const armed = fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1120);
  let prevX = armed.cursorPosition!.x;

  // Slow continuous micro-glide should advance every frame rather than stalling on legacy 0.0005 deadzone
  let monotonicSteps = 0;
  for (let i = 1; i <= 10; i += 1) {
    const out = fsm.update(
      mkInput({ indexTipX: 0.5 + i * 0.0012 }),
      WandPointerMode.ALWAYS_ON,
      1120 + i * 16,
    );
    if (out.cursorPosition!.x > prevX) {
      monotonicSteps += 1;
    }
    prevX = out.cursorPosition!.x;
  }
  assert.ok(monotonicSteps >= 8, `Expected smooth micro-glide across >=8 frames, got ${monotonicSteps}`);

  // Blur retention up to 130ms keeps moving instead of freezing cursor mid-glide
  const blurredHold = fsm.update(
    mkInput({
      indexTipX: 0.62,
      isOnlyIndexExtended: false,
      indexStraightnessCos: 0.42,
      indexReachRatio: 0.82,
    }),
    WandPointerMode.ALWAYS_ON,
    1405,
  );
  assert.ok(blurredHold.cursorPosition!.x > prevX + 0.02);

  // Boosted progressive drag reaches edge-to-edge smoothly
  assert.ok(computeProgressiveDragDelta(0.5) > 0.92);
});

test('HandInteractionProcessor open-palm drag lifecycle suppresses stray clicks and cleans up on Wand OFF or stop', () => {
  const drags: Array<{ phase: string; position: { x: number; y: number } }> = [];
  const clicks: number[] = [];
  const gestures: GestureType[] = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (d) => gestures.push(d.gesture),
    onWandClick: (pt) => clicks.push(pt.x),
    onWandDrag: (ev) => drags.push(ev),
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.ALWAYS_ON };

  const mkFrame = (overrides: Record<string, unknown> = {}) => ({
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    palmSpan: 0.18,
    fingerCount: 1,
    pinchRatio: 0.85,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 6.0,
    staticPose: null,
    airPushDetected: false,
    speed: 0.08,
    indexTipX: 0.5,
    indexTipY: 0.45,
    indexMcpX: 0.5,
    indexMcpY: 0.56,
    middleMcpX: 0.54,
    middleMcpY: 0.56,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    ...overrides,
  });

  // 1. Arm Wand mode
  processor.processHandFrame(mkFrame(), settings, 900);
  processor.processHandFrame(mkFrame(), settings, 1020);
  assert.equal(processor.buildTelemetrySnapshot().isWandActive, true);

  // 2. Open the palm -> drag starts, sweeps across screen, releases cleanly
  const dragBase = {
    fingerCount: 5,
    isOnlyIndexExtended: false,
    isThumbExtended: true,
    isTwoFingerWand: false,
    isOpenPalmNeutral: true,
  };
  processor.processHandFrame(mkFrame({ ...dragBase, indexMcpX: 0.72, middleMcpX: 0.76 }), settings, 1060);
  processor.processHandFrame(mkFrame({ ...dragBase, indexMcpX: 0.72, middleMcpX: 0.76 }), settings, 1115);
  assert.equal(drags[0]?.phase, 'start');

  processor.processHandFrame(
    mkFrame({ ...dragBase, indexMcpX: 0.36, middleMcpX: 0.40, smoothX: 0.36, speed: 1.4 }),
    settings,
    1160,
  );
  assert.equal(drags.some((d) => d.phase === 'move'), true);

  // Release back to index -> after >= 50ms confirmation window emits 'end' with zero stray clicks or Plan A leak
  processor.processHandFrame(mkFrame({ indexTipX: 0.36 }), settings, 1210);
  processor.processHandFrame(mkFrame({ indexTipX: 0.36 }), settings, 1270);
  assert.equal(drags[drags.length - 1]?.phase, 'end');
  assert.equal(clicks.length, 0);
  assert.equal(gestures.length, 0);

  // 3. Re-arm past cooldown, enter open-palm drag, and toggle WandMode.OFF mid-drag -> must synchronously emit 'cancel'
  processor.processHandFrame(mkFrame({ indexTipX: 0.36 }), settings, 1440);
  processor.processHandFrame(mkFrame(dragBase), settings, 1470);
  processor.processHandFrame(mkFrame(dragBase), settings, 1525);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);
  const countBeforeOff = drags.length;
  processor.updateWandMode(WandPointerMode.OFF);
  assert.equal(drags.length, countBeforeOff + 1);
  assert.equal(drags[drags.length - 1]?.phase, 'cancel');
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, false);
  assert.equal(processor.buildTelemetrySnapshot().isWandActive, false);

  // 4. Re-enable ALWAYS_ON, re-enter open-palm drag, and stop detector -> must emit 'cancel' cleanly
  processor.updateWandMode(WandPointerMode.ALWAYS_ON);
  processor.processHandFrame(mkFrame(), settings, 1600);
  processor.processHandFrame(mkFrame(), settings, 1720);
  processor.processHandFrame(mkFrame(dragBase), settings, 1760);
  processor.processHandFrame(mkFrame(dragBase), settings, 1815);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);
  const countBeforeStop = drags.length;
  processor.resetTransientTrackingOnStop(1860);
  assert.equal(drags.length, countBeforeStop + 1);
  assert.equal(drags[drags.length - 1]?.phase, 'cancel');
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, false);
});

test('wandCursorSmoothing eliminates sawtooth lead drops across 15Hz-120Hz cadence and interpolates monotonically', () => {
  // 1. Velocity lead curve must be continuous (C0) every 1ms across 0..130ms with NO 55ms cliff
  let prevLead = computeVelocityLeadSec(0, 1.0, false);
  let maxJump = 0;
  for (let ms = 1; ms <= 130; ms += 1) {
    const lead = computeVelocityLeadSec(ms / 1000, 1.0, false);
    maxJump = Math.max(maxJump, Math.abs(lead - prevLead));
    prevLead = lead;
  }
  assert.ok(maxJump < 0.0005, `Expected continuous C0 lead taper, saw jump ${maxJump}`);
  assert.equal(computeVelocityLeadSec(0.12, 1.0, false), 0);
  assert.equal(computeVelocityLeadSec(0.02, 1.0, true), 0);

  // 2. Sample velocity works smoothly at 120Hz (8ms), 30Hz (33ms), preserves velocity on sub-4ms bursts, and decays smoothly on skipped frames (220ms)
  const v120 = updateSampleVelocity(0.5, 0, 0.008, 0, 0.008);
  assert.ok(v120.vx > 0.5 && v120.vx <= 1.0);
  const vBurst = updateSampleVelocity(0.85, -0.25, 0.001, 0, 0.002);
  assert.equal(vBurst.vx, 0.85);
  assert.equal(vBurst.vy, -0.25);
  const vSkipped = updateSampleVelocity(1.0, 0, 0.1, 0, 0.22);
  assert.ok(vSkipped.vx > 0.2 && vSkipped.vx < 1.0, `Expected smooth decay on brief skip, got ${vSkipped.vx}`);

  // 3. Simulating 15fps camera samples (every 66.7ms) rendered at 60Hz display VSync (every 16.67ms) produces smooth strictly forward progression
  const camRateMs = 1000 / 15;
  const vsyncRateMs = 1000 / 60;
  let camX = 0.2;
  let lastCamX = 0.2;
  let vx = 0;
  let vy = 0;
  let lastCamMs = 0;
  let renderX = 0.2;
  let renderY = 0.5;
  const renderedPositions: number[] = [];

  for (let tick = 1; tick <= 36; tick += 1) {
    const now = tick * vsyncRateMs;
    if (now - lastCamMs >= camRateMs) {
      const dtCamSec = (now - lastCamMs) / 1000;
      const nextCamX = Math.min(0.85, 0.2 + (now / 1000) * 0.9);
      const nextVel = updateSampleVelocity(vx, vy, nextCamX - lastCamX, 0, dtCamSec);
      vx = nextVel.vx;
      vy = nextVel.vy;
      camX = nextCamX;
      lastCamX = nextCamX;
      lastCamMs = now;
    }
    const stepped = stepCursorInterpolation({
      renderX,
      renderY,
      sampleX: camX,
      sampleY: 0.5,
      vx,
      vy,
      sinceSampleSec: (now - lastCamMs) / 1000,
      dtSec: vsyncRateMs / 1000,
      isClickLocked: false,
    });
    renderX = stepped.x;
    renderY = stepped.y;
    renderedPositions.push(renderX);
  }

  for (let i = 1; i < renderedPositions.length; i += 1) {
    assert.ok(
      renderedPositions[i] >= renderedPositions[i - 1] - 1e-6,
      `Cursor reversed at frame ${i}: ${renderedPositions[i - 1]} -> ${renderedPositions[i]}`,
    );
  }
  assert.ok(renderedPositions[renderedPositions.length - 1] > 0.7);
});

test('classify21Landmarks keeps isOpenPalmNeutral false when ring finger extends sympathetically without pinky', () => {
  const openPts = makeOpenPalmLandmarks();
  const dragSymp = makeClosedFistLandmarks();
  // Extended thumb + index & middle + sympathetic ring (NO pinky)
  dragSymp[2] = openPts[2];
  dragSymp[3] = openPts[3];
  dragSymp[4] = openPts[4];
  dragSymp[5] = openPts[5];
  dragSymp[6] = { x: 0.42, y: 0.44, z: 0 };
  dragSymp[7] = { x: 0.39, y: 0.37, z: 0 };
  dragSymp[8] = { x: 0.36, y: 0.30, z: 0 };
  dragSymp[9] = { x: 0.50, y: 0.52, z: 0 };
  dragSymp[10] = { x: 0.53, y: 0.43, z: 0 };
  dragSymp[11] = { x: 0.56, y: 0.36, z: 0 };
  dragSymp[12] = { x: 0.59, y: 0.29, z: 0 };
  dragSymp[13] = openPts[13];
  dragSymp[14] = openPts[14];
  dragSymp[15] = openPts[15];
  dragSymp[16] = openPts[16];

  const res = classify21Landmarks(dragSymp, null, 'Der.');
  assert.equal(res.isOpenPalmNeutral, false);
  assert.equal(res.isThumbExtended, true);
  assert.equal(res.isTwoFingerSympathetic, true);
});

test('WandPointerFsm freezes drag cursor during release confirmation so finger-fold recoil never pulls touch backward', () => {
  const fsm = new WandPointerFsm();
  const baseAim = {
    indexTipX: 0.78,
    indexTipY: 0.5,
    indexMcpX: 0.74,
    indexMcpY: 0.58,
    middleMcpX: 0.78,
    middleMcpY: 0.58,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.32,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    palmVelocity: 0.04,
  };

  fsm.update(baseAim, WandPointerMode.ALWAYS_ON, 1000);
  fsm.update(baseAim, WandPointerMode.ALWAYS_ON, 1110);

  // Open the palm and sweep left strongly to committed endpoint
  const dragSweep = {
    ...baseAim,
    isOnlyIndexExtended: false,
    isOpenPalmNeutral: true,
  };
  fsm.update(dragSweep, WandPointerMode.ALWAYS_ON, 1130);
  const startOut = fsm.update(dragSweep, WandPointerMode.ALWAYS_ON, 1180);
  assert.equal(startOut.dragEvent?.phase, 'start');

  const sweptOut = fsm.update(
    { ...dragSweep, indexMcpX: 0.32, middleMcpX: 0.36 },
    WandPointerMode.ALWAYS_ON,
    1215,
  );
  assert.equal(sweptOut.dragEvent?.phase, 'move');
  const peakAnchoredX = sweptOut.dragEvent!.position.x;
  const peakLeftDeltaX = sweptOut.dragEvent?.deltaX ?? 0;
  assert.ok(peakLeftDeltaX < -0.1);

  // Release fingers while wrist/knuckle recoils backward toward start (0.58)
  const recoilPending = fsm.update(
    {
      ...baseAim,
      indexMcpX: 0.58,
      middleMcpX: 0.62,
      isOnlyIndexExtended: true,
      isTwoFingerWand: false,
    },
    WandPointerMode.ALWAYS_ON,
    1245,
  );
  assert.equal(recoilPending.isDragging, true);
  assert.equal(recoilPending.dragEvent?.position.x, peakAnchoredX);
  assert.equal(
    recoilPending.dragEvent?.deltaX,
    peakLeftDeltaX,
    'Release-confirmation frame must freeze anchored deltaX instead of recoiling backward',
  );

  const endOut = fsm.update(
    {
      ...baseAim,
      indexMcpX: 0.62,
      middleMcpX: 0.66,
      isOnlyIndexExtended: true,
      isTwoFingerWand: false,
    },
    WandPointerMode.ALWAYS_ON,
    1305,
  );
  assert.equal(endOut.dragEvent?.phase, 'end');
  assert.equal(endOut.dragEvent?.position.x, peakAnchoredX);
  assert.equal(endOut.dragEvent?.deltaX, peakLeftDeltaX);
});

test('isValidWasmBinary and resolveWasmCandidateBases validate magic header and prioritize local then CDN bases', () => {
  assert.equal(isValidWasmBinary(new Uint8Array([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00])), true);
  assert.equal(isValidWasmBinary(new Uint8Array([0x3c, 0x21, 0x44, 0x4f, 0x43, 0x54, 0x59, 0x50])), false);
  assert.equal(isValidWasmBinary(new Uint8Array([0x00, 0x61, 0x73])), false);

  const bases = resolveWasmCandidateBases('https://example.run.app');
  assert.equal(bases[0], 'https://example.run.app/wasm');
  assert.equal(bases[1], '/wasm');
  assert.ok(bases.some((b) => b.includes('cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.3.0/wasm')));
  assert.ok(bases.some((b) => b.includes('unpkg.com/@mediapipe/tasks-vision@1.3.0/wasm')));
});

test('high-speed wand cursor sweeps stay fluid without speed clipping, blur freeze, or stale anchor snaps', () => {
  // 1. Sample velocity supports rapid sweeps (> 4.5 norm/s) instead of clipping at legacy 2.6 norm/s
  const rapidVel = updateSampleVelocity(2.0, 0, 0.085, 0, 0.016);
  assert.ok(rapidVel.vx > 3.6, `Expected rapid velocity > 3.6 norm/s, got ${rapidVel.vx}`);

  // 2. Trapezoid velocity lead holds flat 18ms plateau across 43..72ms jitter frames
  const lead45 = computeVelocityLeadSec(0.045, 2.5, false);
  const lead68 = computeVelocityLeadSec(0.068, 2.5, false);
  assert.equal(lead45, lead68);
  assert.equal(lead45, 0.018);

  // 3. Fast fingertip sweep with 1 blurry middle-finger frame does NOT freeze cursor in TWO_FINGER_PENDING,
  //    and stopping + clicking after rapid motion clicks cleanly at the final tip instead of snapping back
  const fsm = new WandPointerFsm();
  const mkInput = (overrides: Partial<WandPointerInput> = {}): WandPointerInput => ({
    indexTipX: 0.25,
    indexTipY: 0.48,
    indexMcpX: 0.30,
    indexMcpY: 0.58,
    middleMcpX: 0.34,
    middleMcpY: 0.58,
    indexStraightnessCos: 0.96,
    indexReachRatio: 1.25,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isTwoFingerSympathetic: false,
    twoFingerSpreadCos: 1,
    twoFingerSpreadRatio: 1,
    isOpenPalmNeutral: false,
    palmVelocity: 0.1,
    indexTipVelocity: 0.1,
    ...overrides,
  });

  fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1000);
  const armed = fsm.update(mkInput(), WandPointerMode.ALWAYS_ON, 1100);
  const startX = armed.cursorPosition!.x;

  // Sweep right rapidly across 4 frames; frame 3 has single-frame motion blur -> must NOT lock click
  fsm.update(mkInput({ indexTipX: 0.36, indexTipVelocity: 2.2 }), WandPointerMode.ALWAYS_ON, 1116);
  fsm.update(mkInput({ indexTipX: 0.48, indexTipVelocity: 2.4 }), WandPointerMode.ALWAYS_ON, 1132);
  const blurDuringFastSweep = fsm.update(
    mkInput({
      indexTipX: 0.60,
      isOnlyIndexExtended: false,
      isTwoFingerWand: true,
      palmVelocity: 0.4,
      indexTipVelocity: 2.4,
    }),
    WandPointerMode.ALWAYS_ON,
    1148,
  );
  assert.equal(
    blurDuringFastSweep.isClickLocked,
    false,
    'Single blurred middle-finger frame during fast fingertip whip must not freeze cursor',
  );
  assert.ok(blurDuringFastSweep.cursorPosition!.x > startX + 0.15);

  // Land at target x=0.72 and click cleanly -> click lands near landed tip (not snapped back to stale anchor)
  const landed = fsm.update(
    mkInput({ indexTipX: 0.72, indexTipVelocity: 0.05 }),
    WandPointerMode.ALWAYS_ON,
    1168,
  );
  const landedX = landed.cursorPosition!.x;
  const pendingClick = fsm.update(
    mkInput({
      indexTipX: 0.72,
      isOnlyIndexExtended: false,
      isTwoFingerWand: true,
      palmVelocity: 0.04,
      indexTipVelocity: 0.04,
    }),
    WandPointerMode.ALWAYS_ON,
    1186,
  );
  assert.equal(pendingClick.isClickLocked, true);
  assert.ok(Math.abs(pendingClick.cursorPosition!.x - landedX) <= 0.045);
});

test('four-fingers (except thumb) SWIPE_RIGHT and SWIPE_LEFT fire reliably after pre-hold, shape transitions, close distance, and pinky-drop flicker', () => {
  const detected: RawGestureDetection[] = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (d) => detected.push(d),
  });
  processor.updateFrameMetrics(1280, 720, false);
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.OFF };

  const mkFrame = (overrides: Record<string, unknown> = {}) => ({
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    palmSpan: 0.18,
    fingerCount: 4,
    pinchRatio: 0.85,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 6,
    staticPose: null,
    airPushDetected: false,
    speed: 0.1,
    indexTipX: 0.5,
    indexTipY: 0.35,
    indexMcpX: 0.5,
    indexMcpY: 0.52,
    isOnlyIndexExtended: false,
    isFourFingersNoThumb: true,
    fourFingerCenterX: 0.5,
    fourFingerCenterY: 0.42,
    isOpenPalmNeutral: false,
    ...overrides,
  });

  // 1. Enter view and settle, then hold 4 fingers stationary for 280ms before swiping right
  processor.processHandFrame(
    mkFrame({ fingerCount: 5, isFourFingersNoThumb: false, isOpenPalmNeutral: true, smoothX: 0.3 }),
    settings,
    1000,
  );
  processor.processHandFrame(
    mkFrame({ fingerCount: 5, isFourFingersNoThumb: false, isOpenPalmNeutral: true, smoothX: 0.3 }),
    settings,
    1260,
  );

  // Immediately fold thumb into 4-finger swipe pose while staying still 280ms, then sweep right
  processor.processHandFrame(mkFrame({ smoothX: 0.3, fourFingerCenterX: 0.28, fourFingerCenterY: 0.42 }), settings, 1300);
  processor.processHandFrame(mkFrame({ smoothX: 0.3, fourFingerCenterX: 0.285, fourFingerCenterY: 0.42 }), settings, 1450);
  processor.processHandFrame(mkFrame({ smoothX: 0.31, fourFingerCenterX: 0.29, fourFingerCenterY: 0.42 }), settings, 1580);

  // Active sweep right (160ms total active stroke) at close-to-camera palmSpan=0.28 with brief THREE_FINGERS pinky-drop glitch
  processor.processHandFrame(mkFrame({ palmSpan: 0.28, smoothX: 0.4, fourFingerCenterX: 0.42, fourFingerCenterY: 0.43 }), settings, 1635);
  processor.processHandFrame(
    mkFrame({
      palmSpan: 0.28,
      fingerCount: 3,
      staticPose: GestureType.THREE_FINGERS,
      isFourFingersNoThumb: false,
      smoothX: 0.5,
      fourFingerCenterX: 0.54,
      fourFingerCenterY: 0.44,
    }),
    settings,
    1685,
  );
  processor.processHandFrame(mkFrame({ palmSpan: 0.28, smoothX: 0.58, fourFingerCenterX: 0.66, fourFingerCenterY: 0.45 }), settings, 1740);
  assert.equal(detected[0]?.gesture, GestureType.SWIPE_RIGHT);

  // 2. After cooldown, shape transition OPEN_PALM -> THREE_FINGERS -> FOUR_FINGERS + instant left sweep fires SWIPE_LEFT!
  processor.processHandFrame(
    mkFrame({ fingerCount: 5, isFourFingersNoThumb: false, isOpenPalmNeutral: true, smoothX: 0.72 }),
    settings,
    2700,
  );
  processor.processHandFrame(
    mkFrame({ fingerCount: 3, staticPose: GestureType.THREE_FINGERS, isFourFingersNoThumb: false, smoothX: 0.7 }),
    settings,
    2740,
  );
  processor.processHandFrame(mkFrame({ smoothX: 0.68, fourFingerCenterX: 0.72 }), settings, 2770);
  processor.processHandFrame(mkFrame({ smoothX: 0.54, fourFingerCenterX: 0.54 }), settings, 2840);
  processor.processHandFrame(mkFrame({ smoothX: 0.40, fourFingerCenterX: 0.36 }), settings, 2910);
  assert.deepEqual(
    detected.map((d) => d.gesture),
    [GestureType.SWIPE_RIGHT, GestureType.SWIPE_LEFT],
  );
});

test('shared golden vectors match classify21Landmarks and GestureKinematicsFsm contract', () => {
  const vectorsPath = path.resolve(process.cwd(), 'shared/vision-golden-vectors.json');
  const raw = JSON.parse(fs.readFileSync(vectorsPath, 'utf-8')) as {
    poseVectors: Array<{
      name: string;
      primaryHandSide: string | null;
      landmarks: Landmark3D[];
      expected: {
        staticPose: GestureType | null;
        staticPoseLabel: string;
        isOpenPalmNeutral: boolean;
        isTwoFingersTogether: boolean;
        isFourFingersNoThumb: boolean;
        isOnlyIndexExtended: boolean;
        isTwoFingerWand: boolean;
        isPinched: boolean;
        minFingerCount?: number;
        exactFingerCount?: number;
      };
    }>;
    kinematicsVectors: {
      swipeRightSamples: Array<{ x: number; y: number; nowMs: number }>;
      reboundLeftSamples: Array<{ x: number; y: number; nowMs: number }>;
    };
  };

  for (const vec of raw.poseVectors) {
    const res = classify21Landmarks(vec.landmarks, null, vec.primaryHandSide);
    assert.equal(res.staticPose, vec.expected.staticPose, `${vec.name}: staticPose`);
    assert.equal(res.staticPoseLabel, vec.expected.staticPoseLabel, `${vec.name}: staticPoseLabel`);
    assert.equal(res.isOpenPalmNeutral, vec.expected.isOpenPalmNeutral, `${vec.name}: isOpenPalmNeutral`);
    assert.equal(res.isTwoFingersTogether, vec.expected.isTwoFingersTogether, `${vec.name}: isTwoFingersTogether`);
    assert.equal(res.isFourFingersNoThumb, vec.expected.isFourFingersNoThumb, `${vec.name}: isFourFingersNoThumb`);
    assert.equal(res.isOnlyIndexExtended, vec.expected.isOnlyIndexExtended, `${vec.name}: isOnlyIndexExtended`);
    assert.equal(res.isTwoFingerWand, vec.expected.isTwoFingerWand, `${vec.name}: isTwoFingerWand`);
    assert.equal(res.isPinched, vec.expected.isPinched, `${vec.name}: isPinched`);
    if (vec.expected.minFingerCount !== undefined) {
      assert.ok(res.fingerCount >= vec.expected.minFingerCount, `${vec.name}: minFingerCount`);
    }
    if (vec.expected.exactFingerCount !== undefined) {
      assert.equal(res.fingerCount, vec.expected.exactFingerCount, `${vec.name}: exactFingerCount`);
    }
  }

  const fsm = new GestureKinematicsFsm();
  let lastOut: ReturnType<GestureKinematicsFsm['update']> | null = null;
  for (const s of raw.kinematicsVectors.swipeRightSamples) {
    lastOut = fsm.update({
      x: s.x,
      y: s.y,
      shoulderY: 0.86,
      bodyScale: 0.35,
      sensitivity: 0.55,
      holdDurationMs: 340,
      allowSwipes: true,
      allowVerticalSwipes: false,
      allowHold: false,
      nowMs: s.nowMs,
    });
  }
  assert.equal(lastOut?.detectedGesture, GestureType.SWIPE_RIGHT);

  let reboundOut: ReturnType<GestureKinematicsFsm['update']> | null = null;
  for (const s of raw.kinematicsVectors.reboundLeftSamples) {
    reboundOut = fsm.update({
      x: s.x,
      y: s.y,
      shoulderY: 0.86,
      bodyScale: 0.35,
      sensitivity: 0.55,
      holdDurationMs: 340,
      allowSwipes: true,
      allowVerticalSwipes: false,
      allowHold: false,
      nowMs: s.nowMs,
    });
  }
  assert.equal(reboundOut?.detectedGesture, null);
});

test('shared golden scaleVectors, wandRoiVectors, and multi-frame sequenceVectors match TypeScript processor contract', () => {
  const vectorsPath = path.resolve(process.cwd(), 'shared/vision-golden-vectors.json');
  const raw = JSON.parse(fs.readFileSync(vectorsPath, 'utf-8')) as {
    scaleVectors: Array<{
      name: string;
      palmSpan: number;
      frameWidth: number;
      frameHeight: number;
      expectedScale: number;
    }>;
    wandRoiVectors: Array<{
      name: string;
      rawX: number;
      rawY: number;
      frameAspectRatio: number;
      viewportAspectRatio: number;
      expectedScreenX: number;
      expectedScreenY: number;
      tolerance: number;
    }>;
    sequenceVectors: Array<{
      name: string;
      config: {
        wandPointerMode: WandPointerMode;
        frameWidth: number;
        frameHeight: number;
        viewportWidth: number;
        viewportHeight: number;
        sensitivity: number;
        cooldownMs: number;
        holdDurationMs: number;
      };
      steps: Array<{
        nowMs: number;
        smoothX: number;
        smoothY: number;
        palmSpan?: number;
        fingerCount: number;
        staticPose?: GestureType | null;
        airPushDetected?: boolean;
        speed?: number;
        indexTipX?: number;
        indexTipY?: number;
        indexMcpX?: number;
        indexMcpY?: number;
        middleMcpX?: number;
        middleMcpY?: number;
        indexStraightnessCos?: number;
        indexReachRatio?: number;
        isOnlyIndexExtended?: boolean;
        isThumbExtended?: boolean;
        isTwoFingerWand?: boolean;
        isTwoFingerSympathetic?: boolean;
        isTwoFingersTogether?: boolean;
        twoFingerCenterX?: number;
        twoFingerCenterY?: number;
        isFourFingersNoThumb?: boolean;
        fourFingerCenterX?: number;
        fourFingerCenterY?: number;
        inferenceAgeMs?: number;
        twoFingerSpreadCos?: number;
        twoFingerSpreadRatio?: number;
        isOpenPalmNeutral?: boolean;
      }>;
      expected: {
        gestures: GestureType[];
        clicksCount: number;
        dragPhases: string[];
        finalIsWandActive: boolean;
        finalIsWandDragging: boolean;
      };
    }>;
    wandDragInterruptionVectors: Array<{
      name: string;
      interruption: 'WAND_OFF' | 'SOFT_PAUSE';
      config: {
        wandPointerMode: WandPointerMode;
        frameWidth: number;
        frameHeight: number;
        viewportWidth: number;
        viewportHeight: number;
        sensitivity: number;
        cooldownMs: number;
        holdDurationMs: number;
      };
      steps: Array<{
        nowMs: number;
        smoothX: number;
        smoothY: number;
        palmSpan?: number;
        fingerCount: number;
        staticPose?: GestureType | null;
        airPushDetected?: boolean;
        speed?: number;
        indexTipX?: number;
        indexTipY?: number;
        indexMcpX?: number;
        indexMcpY?: number;
        middleMcpX?: number;
        middleMcpY?: number;
        indexStraightnessCos?: number;
        indexReachRatio?: number;
        isOnlyIndexExtended?: boolean;
        isThumbExtended?: boolean;
        isTwoFingerWand?: boolean;
        isTwoFingerSympathetic?: boolean;
        isTwoFingersTogether?: boolean;
        twoFingerCenterX?: number;
        twoFingerCenterY?: number;
        isFourFingersNoThumb?: boolean;
        fourFingerCenterX?: number;
        fourFingerCenterY?: number;
        inferenceAgeMs?: number;
        twoFingerSpreadCos?: number;
        twoFingerSpreadRatio?: number;
        isOpenPalmNeutral?: boolean;
      }>;
      expected: {
        gestures: GestureType[];
        clicksCount: number;
        dragPhases: string[];
        finalIsWandActive: boolean;
        finalIsWandDragging: boolean;
      };
    }>;
  };
  assert.ok(raw.sequenceVectors.length >= 8);
  assert.ok(raw.wandDragInterruptionVectors.length >= 2);

  for (const sv of raw.scaleVectors) {
    const actual = computeEffectiveBodyScale(sv.palmSpan, sv.frameWidth, sv.frameHeight);
    assert.ok(
      Math.abs(actual - sv.expectedScale) < 1e-4,
      `scaleVector ${sv.name}: expected ${sv.expectedScale}, got ${actual}`,
    );
  }

  for (const rv of raw.wandRoiVectors) {
    const mapped = mapCameraPointToScreen(
      rv.rawX,
      rv.rawY,
      rv.frameAspectRatio,
      rv.viewportAspectRatio,
    );
    assert.ok(
      Math.abs(mapped.x - rv.expectedScreenX) <= rv.tolerance,
      `wandRoiVector ${rv.name} x: expected ${rv.expectedScreenX}, got ${mapped.x}`,
    );
    assert.ok(
      Math.abs(mapped.y - rv.expectedScreenY) <= rv.tolerance,
      `wandRoiVector ${rv.name} y: expected ${rv.expectedScreenY}, got ${mapped.y}`,
    );
  }

  for (const seq of raw.sequenceVectors) {
    const gestures: GestureType[] = [];
    const clicks: Array<{ x: number; y: number }> = [];
    const dragPhases: string[] = [];
    const processor = new HandInteractionProcessor({
      actionForGestureProvider: defaultActionFor,
      onGestureDetected: (d) => gestures.push(d.gesture),
      onWandClick: (pt) => clicks.push(pt),
      onWandDrag: (ev) => dragPhases.push(ev.phase),
    });
    processor.updateFrameMetrics(seq.config.frameWidth, seq.config.frameHeight, false);
    processor.updateViewportMetrics(seq.config.viewportWidth, seq.config.viewportHeight);
    const settings = {
      ...minimalistDefaults(),
      wandPointerMode: seq.config.wandPointerMode,
      sensitivity: seq.config.sensitivity,
      cooldownMs: seq.config.cooldownMs,
      holdDurationMs: seq.config.holdDurationMs,
    };

    for (const s of seq.steps) {
      const indexMcpX = s.indexMcpX ?? s.smoothX;
      const indexMcpY = s.indexMcpY ?? s.smoothY + 0.1;
      processor.processHandFrame(
        {
          source: DetectionSource.MEDIAPIPE_21,
          smoothX: s.smoothX,
          smoothY: s.smoothY,
          palmSpan: s.palmSpan ?? 0.18,
          fingerCount: s.fingerCount,
          pinchRatio: 0.85,
          isPinched: false,
          isOpenPinch: true,
          pinchDistanceCm: 6.0,
          staticPose: s.staticPose ?? null,
          airPushDetected: s.airPushDetected ?? false,
          speed: s.speed ?? 0.08,
          indexTipX: s.indexTipX ?? s.smoothX,
          indexTipY: s.indexTipY ?? s.smoothY,
          indexMcpX,
          indexMcpY,
          middleMcpX: s.middleMcpX ?? indexMcpX + 0.04,
          middleMcpY: s.middleMcpY ?? indexMcpY,
          indexStraightnessCos: s.indexStraightnessCos ?? 0.96,
          indexReachRatio: s.indexReachRatio ?? 1.25,
          isOnlyIndexExtended: s.isOnlyIndexExtended ?? false,
          isThumbExtended: s.isThumbExtended ?? false,
          isTwoFingerWand: s.isTwoFingerWand ?? false,
          isTwoFingerSympathetic: s.isTwoFingerSympathetic ?? false,
          isTwoFingersTogether: s.isTwoFingersTogether ?? false,
          twoFingerCenterX: s.twoFingerCenterX ?? s.smoothX,
          twoFingerCenterY: s.twoFingerCenterY ?? s.smoothY,
          isFourFingersNoThumb: s.isFourFingersNoThumb ?? false,
          fourFingerCenterX: s.fourFingerCenterX ?? s.smoothX,
          fourFingerCenterY: s.fourFingerCenterY ?? s.smoothY,
          inferenceAgeMs: s.inferenceAgeMs ?? 0,
          twoFingerSpreadCos: s.twoFingerSpreadCos ?? 1.0,
          twoFingerSpreadRatio: s.twoFingerSpreadRatio ?? 1.0,
          isOpenPalmNeutral: s.isOpenPalmNeutral ?? false,
        },
        settings,
        s.nowMs,
      );
    }

    const finalSnap = processor.buildTelemetrySnapshot();
    assert.deepEqual(gestures, seq.expected.gestures, `sequence ${seq.name}: gestures`);
    assert.equal(clicks.length, seq.expected.clicksCount, `sequence ${seq.name}: clicksCount`);
    assert.deepEqual(dragPhases, seq.expected.dragPhases, `sequence ${seq.name}: dragPhases`);
    assert.equal(finalSnap.isWandActive, seq.expected.finalIsWandActive, `sequence ${seq.name}: finalIsWandActive`);
    assert.equal(finalSnap.isWandDragging, seq.expected.finalIsWandDragging, `sequence ${seq.name}: finalIsWandDragging`);
  }

  for (const seq of raw.wandDragInterruptionVectors) {
    const gestures: GestureType[] = [];
    const clicks: Array<{ x: number; y: number }> = [];
    const dragPhases: string[] = [];
    const processor = new HandInteractionProcessor({
      actionForGestureProvider: defaultActionFor,
      onGestureDetected: (d) => gestures.push(d.gesture),
      onWandClick: (pt) => clicks.push(pt),
      onWandDrag: (ev) => dragPhases.push(ev.phase),
    });
    processor.updateFrameMetrics(seq.config.frameWidth, seq.config.frameHeight, false);
    processor.updateViewportMetrics(seq.config.viewportWidth, seq.config.viewportHeight);
    const settings = {
      ...minimalistDefaults(),
      wandPointerMode: seq.config.wandPointerMode,
      sensitivity: seq.config.sensitivity,
      cooldownMs: seq.config.cooldownMs,
      holdDurationMs: seq.config.holdDurationMs,
    };

    for (const s of seq.steps) {
      const indexMcpX = s.indexMcpX ?? s.smoothX;
      const indexMcpY = s.indexMcpY ?? s.smoothY + 0.1;
      processor.processHandFrame(
        {
          source: DetectionSource.MEDIAPIPE_21,
          smoothX: s.smoothX,
          smoothY: s.smoothY,
          palmSpan: s.palmSpan ?? 0.18,
          fingerCount: s.fingerCount,
          pinchRatio: 0.85,
          isPinched: false,
          isOpenPinch: true,
          pinchDistanceCm: 6.0,
          staticPose: s.staticPose ?? null,
          airPushDetected: s.airPushDetected ?? false,
          speed: s.speed ?? 0.08,
          indexTipX: s.indexTipX ?? s.smoothX,
          indexTipY: s.indexTipY ?? s.smoothY,
          indexMcpX,
          indexMcpY,
          middleMcpX: s.middleMcpX ?? indexMcpX + 0.04,
          middleMcpY: s.middleMcpY ?? indexMcpY,
          indexStraightnessCos: s.indexStraightnessCos ?? 0.96,
          indexReachRatio: s.indexReachRatio ?? 1.25,
          isOnlyIndexExtended: s.isOnlyIndexExtended ?? false,
          isThumbExtended: s.isThumbExtended ?? false,
          isTwoFingerWand: s.isTwoFingerWand ?? false,
          isTwoFingerSympathetic: s.isTwoFingerSympathetic ?? false,
          isTwoFingersTogether: s.isTwoFingersTogether ?? false,
          twoFingerCenterX: s.twoFingerCenterX ?? s.smoothX,
          twoFingerCenterY: s.twoFingerCenterY ?? s.smoothY,
          isFourFingersNoThumb: s.isFourFingersNoThumb ?? false,
          fourFingerCenterX: s.fourFingerCenterX ?? s.smoothX,
          fourFingerCenterY: s.fourFingerCenterY ?? s.smoothY,
          inferenceAgeMs: s.inferenceAgeMs ?? 0,
          twoFingerSpreadCos: s.twoFingerSpreadCos ?? 1.0,
          twoFingerSpreadRatio: s.twoFingerSpreadRatio ?? 1.0,
          isOpenPalmNeutral: s.isOpenPalmNeutral ?? false,
        },
        settings,
        s.nowMs,
      );
    }

    if (seq.interruption === 'WAND_OFF') {
      processor.updateWandMode(WandPointerMode.OFF);
    } else {
      processor.setUserSoftPaused(true);
    }

    const finalSnap = processor.buildTelemetrySnapshot();
    assert.deepEqual(gestures, seq.expected.gestures, `interruption ${seq.name}: gestures`);
    assert.equal(clicks.length, seq.expected.clicksCount, `interruption ${seq.name}: clicksCount`);
    assert.deepEqual(dragPhases, seq.expected.dragPhases, `interruption ${seq.name}: dragPhases`);
    assert.equal(finalSnap.isWandActive, seq.expected.finalIsWandActive, `interruption ${seq.name}: finalIsWandActive`);
    assert.equal(finalSnap.isWandDragging, seq.expected.finalIsWandDragging, `interruption ${seq.name}: finalIsWandDragging`);
  }
});

test('WebHandLandmarkerEngine.cancelDownload prevents delayed cache completion from resolving ready', async () => {
  const g = globalThis as Record<string, unknown>;
  const prevFetch = g.fetch;
  const prevCaches = g.caches;

  const fakeTask = new Uint8Array(110_000);
  // Build minimal valid stored ZIP containing hand.tflite with TFL3 magic so validator passes
  const nameBytes = Buffer.from('hand.tflite', 'utf8');
  const tfliteSize = 102_000;
  const lfhSize = 30 + nameBytes.length;
  const cdOffset = lfhSize + tfliteSize;
  const cdSize = 46 + nameBytes.length;
  const view = new DataView(fakeTask.buffer);
  // Local file header
  view.setUint32(0, 0x04034b50, true);
  view.setUint16(8, 0, true);
  view.setUint32(18, tfliteSize, true);
  view.setUint32(22, tfliteSize, true);
  view.setUint16(26, nameBytes.length, true);
  fakeTask.set(nameBytes, 30);
  // TFL3 header inside stored .tflite payload
  fakeTask.set([0x18, 0x00, 0x00, 0x00, 0x54, 0x46, 0x4c, 0x33], lfhSize);
  // Central directory header
  view.setUint32(cdOffset, 0x02014b50, true);
  view.setUint16(cdOffset + 10, 0, true);
  view.setUint32(cdOffset + 20, tfliteSize, true);
  view.setUint32(cdOffset + 24, tfliteSize, true);
  view.setUint16(cdOffset + 28, nameBytes.length, true);
  view.setUint32(cdOffset + 42, 0, true);
  fakeTask.set(nameBytes, cdOffset + 46);
  // EOCD
  const eocdOffset = cdOffset + cdSize;
  view.setUint32(eocdOffset, 0x06054b50, true);
  view.setUint16(eocdOffset + 8, 1, true);
  view.setUint16(eocdOffset + 10, 1, true);
  view.setUint32(eocdOffset + 12, cdSize, true);
  view.setUint32(eocdOffset + 16, cdOffset, true);
  const exactBytes = fakeTask.slice(0, eocdOffset + 22);

  const engine = new WebHandLandmarkerEngine();
  let putCalled = false;

  g.fetch = async () =>
    new Response(exactBytes, {
      status: 200,
      headers: { 'Content-Type': 'application/octet-stream' },
    });
  g.caches = {
    open: async () => {
      engine.cancelDownload();
      return {
        match: async () => undefined,
        delete: async () => true,
        put: async () => {
          putCalled = true;
        },
      };
    },
  };

  try {
    const states: string[] = [];
    const result = await engine.downloadOfficialModel((st) => states.push(st.status));
    assert.equal(result.status, 'not_installed');
    assert.equal(putCalled, false);
    assert.ok(!states.includes('ready'));
    const postCheck = await engine.checkCachedModel();
    assert.equal(postCheck.status, 'not_installed');
  } finally {
    g.fetch = prevFetch;
    g.caches = prevCaches;
    engine.close();
  }
});

test('HandInteractionProcessor tracks recent hand presence window and inference latency percentiles', () => {
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: () => {},
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.AUTO_WAND };

  assert.equal(processor.hasRecentHandPresence(1000), false);

  processor.processHandFrame(
    {
      source: DetectionSource.MEDIAPIPE_21,
      smoothX: 0.5,
      smoothY: 0.5,
      fingerCount: 5,
      pinchRatio: 0.9,
      isPinched: false,
      isOpenPinch: true,
      pinchDistanceCm: 5,
      staticPose: null,
      airPushDetected: false,
      speed: 0.05,
      isOpenPalmNeutral: true,
    },
    settings,
    1000,
  );
  assert.equal(processor.hasRecentHandPresence(1050), true);

  processor.resetHandTrackingOutputs(1200, WandPointerMode.AUTO_WAND);
  assert.equal(processor.hasRecentHandPresence(1450, 500), true);
  assert.equal(processor.hasRecentHandPresence(1600, 500), false);

  for (const latency of [4, 8, 12, 16, 40]) {
    processor.updatePipelineDiagnostics({
      inferenceLatencyMs: latency,
      recordLatencySample: true,
      pipelineBackend: 'worker',
      activeDelegate: 'GPU',
    });
  }
  const snap = processor.buildTelemetrySnapshot();
  assert.equal(snap.inferenceLatencyP50Ms, 12);
  assert.equal(snap.inferenceLatencyP95Ms, 40);
  assert.equal(snap.inferenceLatencyP99Ms, 40);

  processor.resetTransientTrackingOnStop(2000);
  const afterStop = processor.buildTelemetrySnapshot();
  assert.equal(afterStop.inferenceLatencyP50Ms, 0);
  assert.equal(afterStop.inferenceLatencyP95Ms, 0);
  assert.equal(afterStop.inferenceLatencyP99Ms, 0);
});

test('shared golden oneEuroVectors match TypeScript OneEuroFilter and sanitize non-finite inputs', () => {
  const vectorsPath = path.resolve(process.cwd(), 'shared/vision-golden-vectors.json');
  const raw = JSON.parse(fs.readFileSync(vectorsPath, 'utf-8')) as {
    version: number;
    oneEuroVectors: Array<{
      name: string;
      minCutoff: number;
      beta: number;
      dCutoff: number;
      tolerance: number;
      samples: Array<{ value: number; nowMs: number; expected: number }>;
    }>;
  };
  assert.equal(raw.version, 4);
  assert.ok(raw.oneEuroVectors.length >= 3);

  for (const vec of raw.oneEuroVectors) {
    const filter = new OneEuroFilter(vec.minCutoff, vec.beta, vec.dCutoff);
    for (const sample of vec.samples) {
      const actual = filter.filter(sample.value, sample.nowMs);
      assert.ok(
        Math.abs(actual - sample.expected) <= vec.tolerance,
        `oneEuroVector ${vec.name} @ ${sample.nowMs}: expected ${sample.expected}, got ${actual}`,
      );
    }
  }

  // Non-finite values and invalid constructor config never poison state
  const safeFilter = new OneEuroFilter(Number.NaN, -5, 0);
  const initial = safeFilter.filter(0.42, 100);
  assert.equal(initial, 0.42);
  assert.equal(safeFilter.filter(Number.NaN, 116), 0.42);
  assert.equal(safeFilter.filter(Number.POSITIVE_INFINITY, 132), 0.42);
  assert.equal(safeFilter.filter(Number.NEGATIVE_INFINITY, 148), 0.42);
  assert.equal(Number.isFinite(safeFilter.filter(0.55, 164)), true);
});

test('HandInteractionProcessor.cancelActiveDrag emits cancel phase cleanly without clicks or gestures', () => {
  const clicks: Array<{ x: number; y: number }> = [];
  const drags: Array<{ phase: string; position: { x: number; y: number } }> = [];
  const gestures: RawGestureDetection[] = [];

  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (d) => gestures.push(d),
    onWandClick: (pt) => clicks.push(pt),
    onWandDrag: (ev) => drags.push(ev),
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.ALWAYS_ON };
  const mkFrame = (overrides: Record<string, unknown> = {}) => ({
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.6,
    smoothY: 0.5,
    fingerCount: 1,
    pinchRatio: 0.9,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 5,
    staticPose: null,
    airPushDetected: false,
    speed: 0.04,
    indexTipX: 0.6,
    indexTipY: 0.5,
    indexMcpX: 0.6,
    indexMcpY: 0.55,
    middleMcpX: 0.64,
    middleMcpY: 0.55,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isOpenPalmNeutral: false,
    ...overrides,
  });

  processor.processHandFrame(mkFrame(), settings, 900);
  processor.processHandFrame(mkFrame(), settings, 1020);
  const openPalm = {
    fingerCount: 5,
    isOnlyIndexExtended: false,
    isThumbExtended: true,
    isOpenPalmNeutral: true,
  };
  processor.processHandFrame(mkFrame(openPalm), settings, 1060);
  processor.processHandFrame(mkFrame(openPalm), settings, 1115);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);

  const cancelled = processor.cancelActiveDrag();
  assert.equal(cancelled, true);
  assert.equal(drags[drags.length - 1]?.phase, 'cancel');
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, false);
  assert.equal(processor.buildTelemetrySnapshot().isWandActive, false);
  assert.equal(clicks.length, 0);
  assert.equal(gestures.length, 0);
});

test('stale timestamps (>50ms behind latest) are discarded without mutating FSMs or post-processor', () => {
  // 1. HandResultPostProcessor rejects stale results (>50ms old)
  const postProcessor = new HandResultPostProcessor();
  const palm = makeOpenPalmLandmarks(0.5, 0.5).map((pt) => ({ ...pt, visibility: 1 }));
  const handCategory = [[{ categoryName: 'Right', score: 0.99, index: 0, displayName: 'Right' }]];
  const firstOut = postProcessor.process(
    { landmarks: [palm], worldLandmarks: [], handedness: handCategory, handednesses: handCategory },
    1000,
    false,
  );
  assert.ok(firstOut !== null);
  const stalePalm = makeOpenPalmLandmarks(0.1, 0.1).map((pt) => ({ ...pt, visibility: 1 }));
  const staleOut = postProcessor.process(
    { landmarks: [stalePalm], worldLandmarks: [], handedness: handCategory, handednesses: handCategory },
    900,
    false,
  );
  assert.equal(staleOut, null);

  // 2. GestureKinematicsFsm discards frames >50ms older without polluting swipe history
  const fsm = new GestureKinematicsFsm();
  fsm.update({ x: 0.25, y: 0.5, shoulderY: 0.65, bodyScale: 0.35, sensitivity: 0.55, holdDurationMs: 340, nowMs: 1000 });
  fsm.update({ x: 0.45, y: 0.5, shoulderY: 0.65, bodyScale: 0.35, sensitivity: 0.55, holdDurationMs: 340, nowMs: 1080 });
  const staleFsmOut = fsm.update({ x: 0.95, y: 0.5, shoulderY: 0.65, bodyScale: 0.35, sensitivity: 0.55, holdDurationMs: 340, nowMs: 900 });
  assert.equal(staleFsmOut.detectedGesture, null);
  const swipeOut = fsm.update({ x: 0.68, y: 0.5, shoulderY: 0.65, bodyScale: 0.35, sensitivity: 0.55, holdDurationMs: 340, nowMs: 1160 });
  assert.equal(swipeOut.detectedGesture, GestureType.SWIPE_RIGHT);

  // 3. HandInteractionProcessor ignores stale miss & stale frame mid-drag without breaking active drag
  const drags: Array<{ phase: string }> = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: () => {},
    onWandDrag: (ev) => drags.push({ phase: ev.phase }),
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.ALWAYS_ON };
  const idxFrame = {
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.6,
    smoothY: 0.5,
    fingerCount: 1,
    pinchRatio: 0.9,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 5,
    staticPose: null,
    airPushDetected: false,
    speed: 0.04,
    indexTipX: 0.6,
    indexTipY: 0.5,
    indexMcpX: 0.6,
    indexMcpY: 0.56,
    middleMcpX: 0.64,
    middleMcpY: 0.56,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isOpenPalmNeutral: false,
  };
  processor.processHandFrame(idxFrame, settings, 1000);
  processor.processHandFrame(idxFrame, settings, 1120);
  const dragFrame = { ...idxFrame, fingerCount: 5, isOnlyIndexExtended: false, isThumbExtended: true, isOpenPalmNeutral: true };
  processor.processHandFrame(dragFrame, settings, 1160);
  processor.processHandFrame(dragFrame, settings, 1220);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);

  // Stale resetHandTrackingOutputs(1000) & stale processHandFrame(..., 1050) must be ignored
  processor.resetHandTrackingOutputs(1000, WandPointerMode.ALWAYS_ON);
  processor.processHandFrame(idxFrame, settings, 1050);
  assert.equal(processor.buildTelemetrySnapshot().isWandDragging, true);
  assert.deepEqual(drags.map((d) => d.phase), ['start']);
});

test('classify21Landmarks distinguishes 4 fingers (no thumb) from full open palm and blocks stale-frame click/swipe bursts', () => {
  const openPts = makeOpenPalmLandmarks();
  const closedFist = makeClosedFistLandmarks();
  const fourNoThumbPts = [...openPts];
  fourNoThumbPts[2] = closedFist[2];
  fourNoThumbPts[3] = closedFist[3];
  fourNoThumbPts[4] = closedFist[4];

  const fourRes = classify21Landmarks(fourNoThumbPts, null, 'Der.');
  assert.equal(fourRes.isFourFingersNoThumb, true);
  assert.equal(fourRes.isOpenPalmNeutral, false);
  assert.equal(fourRes.staticPose, null);
  assert.equal(fourRes.staticPoseLabel, 'Cuatro dedos (← →)');

  const openRes = classify21Landmarks(openPts, null, 'Der.');
  assert.equal(openRes.isFourFingersNoThumb, false);
  assert.equal(openRes.isOpenPalmNeutral, true);

  // Stale inferenceAgeMs (> 200ms) keeps cursor alive without triggering click/drag/swipe bursts
  const clicks: Array<{ x: number; y: number }> = [];
  const gestures: RawGestureDetection[] = [];
  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (g) => gestures.push(g),
    onWandClick: (pt) => clicks.push(pt),
  });
  const settings = { ...minimalistDefaults(), wandPointerMode: WandPointerMode.ALWAYS_ON };
  const base = {
    source: DetectionSource.MEDIAPIPE_21,
    smoothX: 0.5,
    smoothY: 0.5,
    fingerCount: 1,
    pinchRatio: 0.9,
    isPinched: false,
    isOpenPinch: true,
    pinchDistanceCm: 5,
    staticPose: null,
    airPushDetected: false,
    speed: 0.04,
    indexTipX: 0.5,
    indexTipY: 0.5,
    indexMcpX: 0.5,
    indexMcpY: 0.56,
    middleMcpX: 0.54,
    middleMcpY: 0.56,
    isOnlyIndexExtended: true,
    isThumbExtended: false,
    isTwoFingerWand: false,
    isOpenPalmNeutral: false,
    inferenceAgeMs: 0,
  };
  processor.processHandFrame(base, settings, 1000);
  processor.processHandFrame(base, settings, 1120);
  // Stale click gesture frame (inferenceAgeMs = 240ms > 200ms) is ignored
  processor.processHandFrame(
    { ...base, fingerCount: 2, isOnlyIndexExtended: false, isTwoFingerWand: true, inferenceAgeMs: 240 },
    settings,
    1180,
  );
  processor.processHandFrame({ ...base, inferenceAgeMs: 240 }, settings, 1220);
  assert.equal(clicks.length, 0);
  assert.equal(gestures.length, 0);

  // When anchored (isDragging = true), smoothing zeroes velocity lead and stays locked at anchored target
  assert.equal(computeVelocityLeadSec(0.06, 2.5, false, true), 0);
  const anchoredStep = stepCursorInterpolation({
    renderX: 0.5,
    renderY: 0.5,
    sampleX: 0.5,
    sampleY: 0.5,
    vx: 2.0,
    vy: -1.5,
    sinceSampleSec: 0.05,
    dtSec: 0.016,
    isClickLocked: false,
    isDragging: true,
  });
  assert.equal(anchoredStep.x, 0.5);
  assert.equal(anchoredStep.y, 0.5);
  assert.equal(anchoredStep.settled, true);
});





