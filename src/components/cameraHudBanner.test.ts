import test from 'node:test';
import assert from 'node:assert/strict';
import { GestureType } from '../model/gestureModels';
import {
  createInitialHudBannerState,
  hideHudBannerForToken,
  type HudBannerWatermark,
  resolveNextHudBanner,
  showWandNavHudBanner,
} from './cameraHudBanner';

test('resolveNextHudBanner is pure, preserves watermark immutability, handles StrictMode double-invocation, and hides only for matching token', () => {
  const initialWatermark: HudBannerWatermark = {
    lastShownTs: 0,
    lastShownElapsed: 0,
    lastShownWandClickTs: 0,
  };
  let watermark = initialWatermark;
  let state = createInitialHudBannerState();

  // 1. Fresh gesture fires at t=1000ms
  const res1 = resolveNextHudBanner(
    true,
    {
      lastDetectionTimestamp: 1000,
      lastDetectionElapsedMs: 1000,
      lastDetectedGesture: GestureType.SWIPE_RIGHT,
      lastCustomGestureName: null,
      lastWandClickTimestamp: 0,
    },
    watermark,
    1000,
    1000,
    state,
  );
  assert.ok(res1 !== null);
  // Original watermark object must never be mutated (StrictMode purity)
  assert.deepEqual(watermark, {
    lastShownTs: 0,
    lastShownElapsed: 0,
    lastShownWandClickTs: 0,
  });

  // StrictMode simulated second call with identical inputs produces identical result cleanly
  const res1StrictRepeat = resolveNextHudBanner(
    true,
    {
      lastDetectionTimestamp: 1000,
      lastDetectionElapsedMs: 1000,
      lastDetectedGesture: GestureType.SWIPE_RIGHT,
      lastCustomGestureName: null,
      lastWandClickTimestamp: 0,
    },
    watermark,
    1000,
    1000,
    state,
  );
  assert.deepEqual(res1StrictRepeat, res1);

  state = res1.banner;
  watermark = res1.nextWatermark;
  assert.equal(state.visible, true);
  assert.equal(state.token, 1);
  assert.equal(state.durationMs, 1300);
  assert.equal(watermark.lastShownElapsed, 1000);
  assert.equal(watermark.lastShownTs, 1000);

  // 2. Unrelated telemetry update arrives 200ms later while !isFresh -> must return null so active dismiss timer isn't reset/cancelled
  const nonFresh = resolveNextHudBanner(
    true,
    {
      lastDetectionTimestamp: 1000,
      lastDetectionElapsedMs: 1000,
      lastDetectedGesture: GestureType.SWIPE_RIGHT,
      lastCustomGestureName: null,
      lastWandClickTimestamp: 0,
    },
    watermark,
    1200,
    1200,
    state,
  );
  assert.equal(nonFresh, null);

  // 3. New wandnav event supersedes gesture banner with token=2
  state = showWandNavHudBanner(state, 'back');
  assert.equal(state.visible, true);
  assert.equal(state.token, 2);
  assert.equal(state.label, 'Pantalla atrás');
  assert.equal(state.durationMs, 1100);

  // 4. Stale token=1 timer firing must NOT hide token=2 banner
  const afterStaleHide = hideHudBannerForToken(state, 1);
  assert.equal(afterStaleHide.visible, true);

  // 5. Matching token=2 timer hides banner cleanly
  const afterValidHide = hideHudBannerForToken(state, 2);
  assert.equal(afterValidHide.visible, false);
});

test('resolveNextHudBanner prioritizes fresh wand click over stale gesture', () => {
  const watermark: HudBannerWatermark = {
    lastShownTs: 500,
    lastShownElapsed: 500,
    lastShownWandClickTs: 0,
  };
  const state = createInitialHudBannerState();
  const res = resolveNextHudBanner(
    true,
    {
      lastDetectionTimestamp: 500,
      lastDetectionElapsedMs: 500,
      lastDetectedGesture: GestureType.SWIPE_LEFT,
      lastCustomGestureName: null,
      lastWandClickTimestamp: 2000,
    },
    watermark,
    2050,
    2050,
    state,
  );
  assert.ok(res !== null);
  assert.equal(watermark.lastShownWandClickTs, 0);
  assert.equal(res.banner.visible, true);
  assert.equal(res.banner.label, 'Clic con varita');
  assert.equal(res.banner.gesture, null);
  assert.equal(res.banner.durationMs, 1100);
  assert.equal(res.nextWatermark.lastShownWandClickTs, 2000);
});

test('resolveNextHudBanner surfaces fresh voice commands even when camera is off', () => {
  const watermark: HudBannerWatermark = {
    lastShownTs: 0,
    lastShownElapsed: 0,
    lastShownWandClickTs: 0,
    lastShownVoiceTs: 0,
    lastShownVoiceElapsed: 0,
  };
  const state = createInitialHudBannerState();
  const res = resolveNextHudBanner(
    false,
    {
      lastDetectionTimestamp: 0,
      lastDetectionElapsedMs: 0,
      lastDetectedGesture: null,
      lastCustomGestureName: null,
      lastWandClickTimestamp: 0,
      lastVoiceCommandLabel: 'Abrir Controles',
      lastVoiceCommandTimestamp: 4000,
      lastVoiceCommandElapsedMs: 4000,
    },
    watermark,
    4050,
    4050,
    state,
  );
  assert.ok(res !== null);
  assert.equal(res.banner.visible, true);
  assert.equal(res.banner.isVoice, true);
  assert.equal(res.banner.label, 'Abrir Controles');
  assert.equal(res.banner.durationMs, 1500);
  assert.equal(res.nextWatermark.lastShownVoiceElapsed, 4000);
});
