import assert from 'node:assert/strict';
import test from 'node:test';
import {
  decideAnalysisFrameRoute,
  normalizeAnalysisClockMs,
  shouldCountExternalDrop,
  shouldDispatchWebActions,
} from './frameLoopController';
import { classify21Landmarks, type Landmark3D } from './handClassifier';

test('normalizeAnalysisClockMs recovers from Document PiP popup zero-based rAF clock without 1ms compression', () => {
  const mainLastMs = 24_500;
  const mainSystemNowMs = 24_516.7;
  // Document PiP popup fires rAF with ~16.6ms since popup opened
  const normalized = normalizeAnalysisClockMs({
    rawNowMs: 16.6,
    lastAnalysisMs: mainLastMs,
    systemNowMs: mainSystemNowMs,
  });
  assert.equal(normalized, mainSystemNowMs);

  // Regular main-window rAF clock within drift budget is preserved
  const normal = normalizeAnalysisClockMs({
    rawNowMs: 24_512,
    lastAnalysisMs: 24_500,
    systemNowMs: 24_516.7,
  });
  assert.equal(normal, 24_512);
});

test('decideAnalysisFrameRoute never falls through to main engine when worker is ready and video is stalled', () => {
  assert.equal(
    decideAnalysisFrameRoute({
      isUserSoftPaused: false,
      workerReady: true,
      engineReady: true,
      workerReinitializing: false,
      decisionStatus: 'stalled',
      fromVideoFrameCallback: false,
      trackLive: true,
      videoReadyState: 4,
      videoWidth: 640,
    }),
    'worker_stalled',
  );

  assert.equal(
    decideAnalysisFrameRoute({
      isUserSoftPaused: false,
      workerReady: false,
      engineReady: false,
      workerReinitializing: true,
      decisionStatus: 'new_frame',
      fromVideoFrameCallback: true,
      trackLive: true,
      videoReadyState: 4,
      videoWidth: 640,
    }),
    'waiting_reinit',
  );
});

test('shouldCountExternalDrop ignores repeated 6ms rAF ticks on the same video.currentTime frame', () => {
  assert.equal(
    shouldCountExternalDrop({
      currentTime: 12.345,
      lastDroppedVideoTime: 12.345,
      fromVideoFrameCallback: false,
    }),
    false,
  );
  assert.equal(
    shouldCountExternalDrop({
      currentTime: 12.378,
      lastDroppedVideoTime: 12.345,
      fromVideoFrameCallback: false,
    }),
    true,
  );
  assert.equal(
    shouldCountExternalDrop({
      currentTime: 12.345,
      lastDroppedVideoTime: 12.345,
      fromVideoFrameCallback: true,
    }),
    true,
  );
});

test('shouldDispatchWebActions strictly gates execution behind Control en pantalla switch', () => {
  assert.equal(shouldDispatchWebActions(false), false);
  assert.equal(shouldDispatchWebActions(true), true);
});

test('classify21Landmarks clamps indexReachRatio to [0,3] and MCP anchors to [0,1]', () => {
  const landmarks: Landmark3D[] = Array.from({ length: 21 }, () => ({ x: 0.5, y: 0.5, z: 0 }));
  landmarks[0] = { x: 0.5, y: 0.85, z: 0 };
  landmarks[5] = { x: -0.2, y: 1.15, z: 0 }; // deliberately out-of-frame slightly
  landmarks[6] = { x: 0.5, y: 0.4, z: 0 };
  landmarks[7] = { x: 0.5, y: 0.25, z: 0 };
  landmarks[8] = { x: 0.5, y: -3.5, z: 0 }; // extreme outlier tip
  landmarks[9] = { x: 1.1, y: 0.65, z: 0 };
  landmarks[17] = { x: 0.6, y: 0.72, z: 0 };

  const res = classify21Landmarks(landmarks, landmarks, 'Right');
  assert.ok(res.indexReachRatio >= 0 && res.indexReachRatio <= 3);
  assert.ok(res.indexMcp.x >= 0 && res.indexMcp.x <= 1);
  assert.ok(res.indexMcp.y >= 0 && res.indexMcp.y <= 1);
  assert.ok(res.middleMcp.x >= 0 && res.middleMcp.x <= 1);
  assert.ok(res.middleMcp.y >= 0 && res.middleMcp.y <= 1);
});
