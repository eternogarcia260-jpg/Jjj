import test from 'node:test';
import assert from 'node:assert/strict';
import {
  defaultActionFor,
  DetectionSource,
  GestureType,
  minimalistDefaults,
  WandPointerMode,
} from '../model/gestureModels';
import {
  decideAnalysisFrameRoute,
  normalizeAnalysisClockMs,
  shouldCountExternalDrop,
} from './frameLoopController';
import type { Landmark3D } from './handClassifier';
import { HandInteractionProcessor } from './handInteractionProcessor';
import { HandResultPostProcessor } from './handResultPostProcessor';
import { evaluateVideoFrameProcessing } from './videoFrameGuard';
import { resolveMirrorForFacingMode } from './webHandLandmarker';

function buildSyntheticHandLandmarks(
  wristX: number,
  wristY: number,
  pose: 'open_palm' | 'four_fingers_no_thumb' | 'index_only',
): Landmark3D[] {
  const dx = wristX - 0.5;
  const dy = wristY - 0.7;
  const shift = (x: number, y: number): Landmark3D => ({ x: x + dx, y: y + dy, z: 0 });

  if (pose === 'open_palm') {
    return [
      shift(0.50, 0.70),
      shift(0.44, 0.64),
      shift(0.40, 0.58),
      shift(0.36, 0.53),
      shift(0.32, 0.48),
      shift(0.45, 0.54),
      shift(0.445, 0.45),
      shift(0.44, 0.39),
      shift(0.435, 0.33),
      shift(0.50, 0.52),
      shift(0.50, 0.43),
      shift(0.50, 0.36),
      shift(0.50, 0.30),
      shift(0.55, 0.54),
      shift(0.555, 0.45),
      shift(0.56, 0.39),
      shift(0.565, 0.33),
      shift(0.59, 0.57),
      shift(0.60, 0.50),
      shift(0.61, 0.45),
      shift(0.62, 0.40),
    ];
  }

  if (pose === 'index_only') {
    return [
      shift(0.50, 0.70),
      shift(0.45, 0.64),
      shift(0.41, 0.58),
      shift(0.49, 0.54),
      shift(0.54, 0.53),
      shift(0.45, 0.50),
      shift(0.445, 0.45),
      shift(0.44, 0.39),
      shift(0.435, 0.33),
      shift(0.50, 0.49),
      shift(0.50, 0.44),
      shift(0.50, 0.51),
      shift(0.50, 0.56),
      shift(0.56, 0.50),
      shift(0.56, 0.45),
      shift(0.56, 0.52),
      shift(0.56, 0.57),
      shift(0.61, 0.52),
      shift(0.61, 0.48),
      shift(0.61, 0.54),
      shift(0.61, 0.58),
    ];
  }

  // four_fingers_no_thumb (index + middle + ring + pinky extended, thumb folded)
  return [
    shift(0.50, 0.70),
    shift(0.45, 0.64),
    shift(0.41, 0.58),
    shift(0.49, 0.54),
    shift(0.54, 0.53),
    shift(0.45, 0.54),
    shift(0.445, 0.45),
    shift(0.44, 0.39),
    shift(0.435, 0.33),
    shift(0.50, 0.52),
    shift(0.50, 0.43),
    shift(0.50, 0.36),
    shift(0.50, 0.30),
    shift(0.55, 0.54),
    shift(0.555, 0.45),
    shift(0.56, 0.39),
    shift(0.565, 0.33),
    shift(0.59, 0.57),
    shift(0.60, 0.50),
    shift(0.61, 0.45),
    shift(0.62, 0.40),
  ];
}

test('camera frame loop recovers from video stalls, handles PiP clock resets, and preserves rear/front mirror rules', () => {
  // Front camera mirrors when enabled; rear ("environment") camera never horizontally mirrors user actions
  assert.equal(resolveMirrorForFacingMode('user'), true);
  assert.equal(resolveMirrorForFacingMode(undefined), true);
  assert.equal(resolveMirrorForFacingMode('environment'), false);

  // Simulate main camera frame advancing at 30fps, stalling, and recovering
  let lastVideoTime = -1;
  let lastAdvanceAt = 0;

  const f1 = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 1280,
    videoHeight: 720,
    trackLive: true,
    currentTime: 0.033,
    lastProcessedVideoTime: lastVideoTime,
    lastTimeAdvancedAtMs: lastAdvanceAt,
    nowMs: 1000,
  });
  assert.equal(f1.status, 'new_frame');
  lastVideoTime = f1.nextProcessedVideoTime;
  lastAdvanceAt = f1.nextTimeAdvancedAtMs;

  // rAF polling the exact same decoded frame within 20ms is skipped cleanly without inflating drop counts
  const dup = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 1280,
    videoHeight: 720,
    trackLive: true,
    currentTime: 0.033,
    lastProcessedVideoTime: lastVideoTime,
    lastTimeAdvancedAtMs: lastAdvanceAt,
    nowMs: 1020,
  });
  assert.equal(dup.status, 'duplicate_skip');
  assert.equal(
    shouldCountExternalDrop({
      currentTime: 0.033,
      lastDroppedVideoTime: 0.033,
      fromVideoFrameCallback: false,
    }),
    false,
  );

  // Stall detected after 400ms with frozen video.currentTime
  const stalled = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 1280,
    videoHeight: 720,
    trackLive: true,
    currentTime: 0.033,
    lastProcessedVideoTime: lastVideoTime,
    lastTimeAdvancedAtMs: lastAdvanceAt,
    nowMs: 1400,
  });
  assert.equal(stalled.status, 'stalled');
  assert.equal(
    decideAnalysisFrameRoute({
      isUserSoftPaused: false,
      workerReady: true,
      engineReady: false,
      workerReinitializing: false,
      decisionStatus: stalled.status,
      fromVideoFrameCallback: false,
      trackLive: true,
      videoReadyState: 4,
      videoWidth: 1280,
    }),
    'worker_stalled',
  );

  // Camera track recovers with new decoded frame
  const recovered = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 1280,
    videoHeight: 720,
    trackLive: true,
    currentTime: 0.45,
    lastProcessedVideoTime: lastVideoTime,
    lastTimeAdvancedAtMs: lastAdvanceAt,
    nowMs: 1433,
  });
  assert.equal(recovered.status, 'new_frame');

  // Document PiP window switch produces rawNowMs near 4ms while lastAnalysisMs is 1433ms -> stays monotonic
  const pipClock = normalizeAnalysisClockMs({
    rawNowMs: 4.2,
    lastAnalysisMs: 1433,
    systemNowMs: 1466,
  });
  assert.ok(pipClock >= 1466);
});

test('end-to-end camera cadence pipeline (HandResultPostProcessor -> HandInteractionProcessor) handles mirror, wand, and swipe accurately', () => {
  const postProcessor = new HandResultPostProcessor();
  const detectedGestures: GestureType[] = [];
  const wandClicks: number[] = [];

  const processor = new HandInteractionProcessor({
    actionForGestureProvider: defaultActionFor,
    onGestureDetected: (d) => detectedGestures.push(d.gesture),
    onWandClick: () => wandClicks.push(1),
  });

  const frameWidth = 1280;
  const frameHeight = 720;
  postProcessor.syncFrameDimensions(frameWidth, frameHeight);
  processor.updateFrameMetrics(frameWidth, frameHeight, false);
  processor.updateViewportMetrics(1440, 900);

  const settings = {
    ...minimalistDefaults(),
    mirrorHorizontal: false,
    cooldownMs: 300,
    wandPointerMode: WandPointerMode.AUTO_WAND,
  };

  let nowMs = 2000;
  const stepCameraFrame = (
    landmarks: Landmark3D[],
    dtMs = 33,
    latencyMs = 11.5,
  ) => {
    nowMs += dtMs;
    processor.recordCommittedFrame(nowMs);
    processor.updatePipelineDiagnostics({
      pipelineBackend: 'worker',
      activeDelegate: 'GPU',
      inferenceLatencyMs: latencyMs,
      recordLatencySample: true,
      nowMs,
      droppedFramesCount: 0,
      workerStallCount: 0,
    });
    const normalizedLandmarks = landmarks.map((pt) => ({ ...pt, visibility: 1 }));
    const handCategory = [[{ categoryName: 'Right', score: 0.98, index: 0, displayName: 'Right' }]];
    const output = postProcessor.process(
      {
        landmarks: [normalizedLandmarks],
        worldLandmarks: [],
        handedness: handCategory,
        handednesses: handCategory,
      },
      nowMs,
      settings.mirrorHorizontal && resolveMirrorForFacingMode('environment'),
      false,
    );
    assert.ok(output !== null);
    const { analysis, pointerSpeed } = output;
    processor.updatePredictedRoi(analysis.bounds);
    processor.updateMediaPipeTelemetry({
      points21: analysis.points21,
      handSide: output.primaryHandSide,
      connections: [],
      staticPoseLabel: analysis.staticPoseLabel,
      fingerCount: analysis.fingerCount,
      wristAngleDeg: analysis.wristAngleDeg,
      avgZ: analysis.avgZ,
      pinchRatio: analysis.pinchRatio,
      pinchDistanceCm: analysis.pinchDistanceCm,
      speed: pointerSpeed,
    });
    processor.processHandFrame(
      {
        source: DetectionSource.MEDIAPIPE_21,
        smoothX: analysis.palmCenter.x,
        smoothY: analysis.palmCenter.y,
        avgZ: analysis.avgZ,
        palmSpan: analysis.palmSpan,
        wristAngleDeg: analysis.wristAngleDeg,
        wristAngleRad: analysis.wristAngleRad,
        fingerCount: analysis.fingerCount,
        pinchRatio: analysis.pinchRatio,
        isPinched: analysis.isPinched,
        isOpenPinch: !analysis.isPinched,
        pinchDistanceCm: analysis.pinchDistanceCm,
        hasPinchDistance: analysis.pinchDistanceCm !== null,
        staticPose: analysis.staticPose,
        airPushDetected: output.airPushDetected,
        speed: pointerSpeed,
        indexTipX: analysis.primaryIndexTip.x,
        indexTipY: analysis.primaryIndexTip.y,
        indexMcpX: analysis.indexMcp.x,
        indexMcpY: analysis.indexMcp.y,
        middleMcpX: analysis.middleMcp.x,
        middleMcpY: analysis.middleMcp.y,
        rawIndexTipX: analysis.rawIndexTip?.x,
        rawIndexTipY: analysis.rawIndexTip?.y,
        rawIndexMcpX: analysis.rawIndexMcp?.x,
        rawIndexMcpY: analysis.rawIndexMcp?.y,
        rawMiddleMcpX: analysis.rawMiddleMcp?.x,
        rawMiddleMcpY: analysis.rawMiddleMcp?.y,
        indexStraightnessCos: analysis.indexStraightnessCos,
        indexReachRatio: analysis.indexReachRatio,
        isOnlyIndexExtended: analysis.isOnlyIndexExtended,
        isThumbExtended: analysis.isThumbExtended,
        isTwoFingerWand: analysis.isTwoFingerWand,
        isTwoFingerSympathetic: analysis.isTwoFingerSympathetic,
        isTwoFingersTogether: analysis.isTwoFingersTogether,
        twoFingerCenterX: analysis.twoFingerCenter.x,
        twoFingerCenterY: analysis.twoFingerCenter.y,
        isFourFingersNoThumb: analysis.isFourFingersNoThumb,
        fourFingerCenterX: analysis.fourFingerCenter.x,
        fourFingerCenterY: analysis.fourFingerCenter.y,
        twoFingerSpreadCos: analysis.twoFingerSpreadCos,
        twoFingerSpreadRatio: analysis.twoFingerSpreadRatio,
        isOpenPalmNeutral: analysis.isOpenPalmNeutral,
      },
      settings,
      nowMs,
    );
  };

  // 1. Hold open palm for 350ms settle
  for (let i = 0; i < 11; i += 1) {
    stepCameraFrame(buildSyntheticHandLandmarks(0.28, 0.70, 'open_palm'), 33, 10.5);
  }

  // 2. Four fingers (except thumb) move left->right smoothly at ~30 FPS -> triggers SWIPE_RIGHT
  const swipeX = [0.28, 0.30, 0.36, 0.45, 0.55, 0.65, 0.75];
  for (const x of swipeX) {
    stepCameraFrame(buildSyntheticHandLandmarks(x, 0.70, 'four_fingers_no_thumb'), 45, 11.2);
  }
  assert.ok(detectedGestures.includes(GestureType.SWIPE_RIGHT), `Expected SWIPE_RIGHT, got ${detectedGestures}`);

  // 3. Index pointing settled at (0.55, 0.65) arms Wand pointer cleanly once entry dwell completes
  for (let i = 0; i < 24; i += 1) {
    stepCameraFrame(buildSyntheticHandLandmarks(0.55, 0.65, 'index_only'), 35, 10.8);
  }
  const snap = processor.buildTelemetrySnapshot();
  assert.equal(snap.isWandActive, true);
  assert.equal(snap.sessionTotalFrames, 42);
  assert.equal(snap.isPerformanceDegraded, false);
  assert.ok(wandClicks.length === 0);
});
