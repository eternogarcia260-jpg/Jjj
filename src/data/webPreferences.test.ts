import test from 'node:test';
import assert from 'node:assert/strict';
import {
  minimalistDefaults,
  VoiceProtectionMode,
  WandPointerMode,
} from '../model/gestureModels';
import {
  allocateWebPreferenceRevision,
  hasStorageQuotaForBytes,
  migrateWebPreferencesIfNeeded,
  readStoredAccessibilityEnabled,
  readStoredCalibrationSettings,
  readStoredPreferencesRevision,
  readStoredVoiceControlEnabled,
  readStoredVoiceProtectionMode,
  readStoredWandMode,
  resetWebPreferences,
  sanitizeCalibrationSettings,
  STORAGE_KEY_ACCESSIBILITY,
  STORAGE_KEY_CALIBRATION,
  STORAGE_KEY_PREFS_SCHEMA_VERSION,
  STORAGE_KEY_VOICE_ENABLED,
  STORAGE_KEY_VOICE_PROTECTION_MODE,
  STORAGE_KEY_WAND_MODE,
  type StorageLike,
  WEB_PREFS_SCHEMA_VERSION,
  writeStoredAccessibilityEnabled,
  writeStoredCalibrationSettings,
  writeStoredVoiceControlEnabled,
  writeStoredVoiceProtectionMode,
  writeStoredWandMode,
} from './webPreferences';
import { evaluateVideoFrameProcessing } from '../vision/videoFrameGuard';

function createMemoryStorage(initial: Record<string, string> = {}): StorageLike & {
  dump(): Record<string, string>;
} {
  const map = new Map<string, string>(Object.entries(initial));
  return {
    getItem: (key) => map.get(key) ?? null,
    setItem: (key, value) => {
      map.set(key, value);
    },
    removeItem: (key) => {
      map.delete(key);
    },
    dump: () => Object.fromEntries(map.entries()),
  };
}

test('webPreferences round-trips WandPointerMode and accessibility safely and rejects corrupt values', () => {
  const store = createMemoryStorage({
    [STORAGE_KEY_WAND_MODE]: 'INVALID_MODE',
    [STORAGE_KEY_ACCESSIBILITY]: 'yes',
  });

  assert.equal(readStoredWandMode(store), WandPointerMode.AUTO_WAND);
  assert.equal(readStoredAccessibilityEnabled(store), false);

  assert.equal(writeStoredWandMode(WandPointerMode.ALWAYS_ON, store), true);
  assert.equal(readStoredWandMode(store), WandPointerMode.ALWAYS_ON);

  assert.equal(writeStoredWandMode(WandPointerMode.OFF, store), true);
  assert.equal(readStoredWandMode(store), WandPointerMode.OFF);

  assert.equal(writeStoredAccessibilityEnabled(true, store), true);
  assert.equal(readStoredAccessibilityEnabled(store), true);

  resetWebPreferences(store);
  assert.deepEqual(store.dump(), {});
  assert.equal(readStoredWandMode(store), WandPointerMode.AUTO_WAND);
  assert.equal(readStoredAccessibilityEnabled(store), false);
});

test('webPreferences migrates legacy storage, repairs corrupt JSON, and clamps CalibrationSettings', () => {
  const store = createMemoryStorage({
    [STORAGE_KEY_WAND_MODE]: 'BAD_VALUE',
    [STORAGE_KEY_ACCESSIBILITY]: 'maybe',
    [STORAGE_KEY_CALIBRATION]: '{not-valid-json',
  });

  const migratedVersion = migrateWebPreferencesIfNeeded(store);
  assert.equal(migratedVersion, WEB_PREFS_SCHEMA_VERSION);
  assert.equal(store.getItem(STORAGE_KEY_PREFS_SCHEMA_VERSION), String(WEB_PREFS_SCHEMA_VERSION));
  assert.equal(store.getItem(STORAGE_KEY_WAND_MODE), WandPointerMode.AUTO_WAND);
  assert.equal(store.getItem(STORAGE_KEY_ACCESSIBILITY), 'false');
  assert.equal(store.getItem(STORAGE_KEY_CALIBRATION), null);

  const custom = {
    ...minimalistDefaults(),
    sensitivity: 0.8,
    cooldownMs: 700,
    holdDurationMs: 420,
    mirrorHorizontal: false,
    hapticFeedback: false,
    targetFps: 24,
    intervalMs: 42,
    wandPointerMode: WandPointerMode.ALWAYS_ON,
  };
  assert.equal(writeStoredCalibrationSettings(custom, store), true);
  assert.deepEqual(readStoredCalibrationSettings(store), custom);
  assert.equal(readStoredWandMode(store), WandPointerMode.ALWAYS_ON);

  const clamped = sanitizeCalibrationSettings({
    sensitivity: 99,
    cooldownMs: 5,
    holdDurationMs: 99999,
    targetFps: 120,
    intervalMs: 1,
    wandPointerMode: 'NOPE',
  });
  assert.equal(clamped.sensitivity, 1.0);
  assert.equal(clamped.cooldownMs, 250);
  assert.equal(clamped.holdDurationMs, 1500);
  assert.equal(clamped.targetFps, 60);
  assert.equal(clamped.intervalMs, 16);
  assert.equal(clamped.wandPointerMode, WandPointerMode.AUTO_WAND);
});

test('hasStorageQuotaForBytes checks available quota with safety headroom and degrades gracefully', async () => {
  const enough = await hasStorageQuotaForBytes(8 * 1024 * 1024, async () => ({
    usage: 2 * 1024 * 1024,
    quota: 20 * 1024 * 1024,
  }));
  assert.equal(enough, true);

  const insufficient = await hasStorageQuotaForBytes(8 * 1024 * 1024, async () => ({
    usage: 11 * 1024 * 1024,
    quota: 20 * 1024 * 1024,
  }));
  assert.equal(insufficient, false);

  const onError = await hasStorageQuotaForBytes(8 * 1024 * 1024, async () => {
    throw new Error('Estimate blocked');
  });
  assert.equal(onError, true);
});

test('webPreferences degrades gracefully when storage throws QuotaExceeded or SecurityError', () => {
  const throwingStorage: StorageLike = {
    getItem: () => {
      throw new Error('SecurityError');
    },
    setItem: () => {
      throw new Error('QuotaExceededError');
    },
    removeItem: () => {
      throw new Error('SecurityError');
    },
  };

  assert.equal(readStoredWandMode(throwingStorage), WandPointerMode.AUTO_WAND);
  assert.equal(readStoredAccessibilityEnabled(throwingStorage), false);
  assert.equal(writeStoredWandMode(WandPointerMode.OFF, throwingStorage), false);
  assert.equal(writeStoredAccessibilityEnabled(true, throwingStorage), false);
  assert.doesNotThrow(() => resetWebPreferences(throwingStorage));
  assert.doesNotThrow(() => migrateWebPreferencesIfNeeded(throwingStorage));
});

test('evaluateVideoFrameProcessing handles new frames, brief duplicate skips, frozen stream stalls, and ended tracks', () => {
  const first = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 640,
    videoHeight: 480,
    trackLive: true,
    currentTime: 0.0,
    lastProcessedVideoTime: -1,
    lastTimeAdvancedAtMs: 0,
    nowMs: 1000,
  });
  assert.equal(first.status, 'new_frame');

  const dup = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 640,
    videoHeight: 480,
    trackLive: true,
    currentTime: 0.0,
    lastProcessedVideoTime: first.nextProcessedVideoTime,
    lastTimeAdvancedAtMs: first.nextTimeAdvancedAtMs,
    nowMs: 1060,
  });
  assert.equal(dup.status, 'duplicate_skip');

  const stalled = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 640,
    videoHeight: 480,
    trackLive: true,
    currentTime: 0.0,
    lastProcessedVideoTime: first.nextProcessedVideoTime,
    lastTimeAdvancedAtMs: first.nextTimeAdvancedAtMs,
    nowMs: 1400,
  });
  assert.equal(stalled.status, 'stalled');

  const ended = evaluateVideoFrameProcessing({
    readyState: 4,
    videoWidth: 640,
    videoHeight: 480,
    trackLive: false,
    currentTime: 0.5,
    lastProcessedVideoTime: 0.4,
    lastTimeAdvancedAtMs: 1400,
    nowMs: 1450,
  });
  assert.equal(ended.status, 'not_ready');
});

test('webPreferences rejects stale out-of-order revisions and tracks monotonic preference revisions', () => {
  const store = createMemoryStorage();
  const rev1 = allocateWebPreferenceRevision(store);
  const rev2 = allocateWebPreferenceRevision(store);
  assert.ok(rev2 > rev1);

  assert.equal(writeStoredWandMode(WandPointerMode.OFF, store, rev2), true);
  assert.equal(readStoredPreferencesRevision(store), rev2);
  assert.equal(readStoredWandMode(store), WandPointerMode.OFF);

  // Stale writes arriving later must be rejected without clobbering newer state
  assert.equal(writeStoredWandMode(WandPointerMode.ALWAYS_ON, store, rev1), false);
  assert.equal(readStoredWandMode(store), WandPointerMode.OFF);

  const rev3 = allocateWebPreferenceRevision(store);
  assert.equal(writeStoredAccessibilityEnabled(true, store, rev3), true);
  assert.equal(writeStoredAccessibilityEnabled(false, store, rev1), false);
  assert.equal(readStoredAccessibilityEnabled(store), true);

  const rev4 = allocateWebPreferenceRevision(store);
  assert.equal(
    writeStoredCalibrationSettings({ ...minimalistDefaults(), sensitivity: 0.9, wandPointerMode: WandPointerMode.ALWAYS_ON }, store, rev4),
    true,
  );
  assert.equal(
    writeStoredCalibrationSettings({ ...minimalistDefaults(), sensitivity: 0.2, wandPointerMode: WandPointerMode.OFF }, store, rev2),
    false,
  );
  assert.equal(readStoredCalibrationSettings(store).sensitivity, 0.9);
  assert.equal(readStoredWandMode(store), WandPointerMode.ALWAYS_ON);

  resetWebPreferences(store);
  assert.equal(readStoredPreferencesRevision(store), 0);
});

test('webPreferences round-trips voice control toggle and VoiceProtectionMode with stale-revision protection', () => {
  const store = createMemoryStorage({
    [STORAGE_KEY_VOICE_ENABLED]: 'corrupt',
    [STORAGE_KEY_VOICE_PROTECTION_MODE]: 'UNKNOWN_MODE',
  });

  assert.equal(readStoredVoiceControlEnabled(store), false);
  assert.equal(readStoredVoiceProtectionMode(store), VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD);

  migrateWebPreferencesIfNeeded(store);
  assert.equal(store.getItem(STORAGE_KEY_VOICE_ENABLED), 'false');
  assert.equal(
    store.getItem(STORAGE_KEY_VOICE_PROTECTION_MODE),
    VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
  );

  const r1 = allocateWebPreferenceRevision(store);
  const r2 = allocateWebPreferenceRevision(store);
  assert.equal(writeStoredVoiceControlEnabled(true, store, r2), true);
  assert.equal(writeStoredVoiceControlEnabled(false, store, r1), false);
  assert.equal(readStoredVoiceControlEnabled(store), true);

  assert.equal(writeStoredVoiceProtectionMode(VoiceProtectionMode.ALWAYS_WAKE_WORD, store, r2), true);
  assert.equal(writeStoredVoiceProtectionMode(VoiceProtectionMode.DIRECT, store, r1), false);
  assert.equal(readStoredVoiceProtectionMode(store), VoiceProtectionMode.ALWAYS_WAKE_WORD);
});


