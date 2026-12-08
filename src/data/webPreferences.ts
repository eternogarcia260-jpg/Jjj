import {
  type CalibrationSettings,
  minimalistDefaults,
  VoiceProtectionMode,
  WandPointerMode,
} from '../model/gestureModels';

export const STORAGE_KEY_ACCESSIBILITY = 'gestocam_accessibility_enabled';
export const STORAGE_KEY_WAND_MODE = 'gestocam_wand_mode';
export const STORAGE_KEY_VOICE_ENABLED = 'gestocam_voice_enabled';
export const STORAGE_KEY_VOICE_PROTECTION_MODE = 'gestocam_voice_protection_mode';
export const STORAGE_KEY_CALIBRATION = 'gestocam_calibration_v1';
export const STORAGE_KEY_PREFS_SCHEMA_VERSION = 'gestocam_prefs_schema_version';
export const STORAGE_KEY_PREFS_REVISION = 'gestocam_prefs_revision';
export const WEB_PREFS_SCHEMA_VERSION = 1;

const STORAGE_QUOTA_HEADROOM_BYTES = 2 * 1024 * 1024;
const allocatedRevisionsByStore = new WeakMap<StorageLike, number>();

export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem?(key: string): void;
}

function resolveDefaultStorage(storage?: StorageLike | null): StorageLike | null {
  if (storage !== undefined) {
    return storage;
  }
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null;
  } catch {
    return null;
  }
}

function clampNumber(value: unknown, min: number, max: number, fallback: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return fallback;
  }
  return Math.min(max, Math.max(min, value));
}

export function isValidWandPointerMode(raw: unknown): raw is WandPointerMode {
  return (
    raw === WandPointerMode.AUTO_WAND ||
    raw === WandPointerMode.ALWAYS_ON ||
    raw === WandPointerMode.OFF
  );
}

export function isValidVoiceProtectionMode(raw: unknown): raw is VoiceProtectionMode {
  return (
    raw === VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD ||
    raw === VoiceProtectionMode.ALWAYS_WAKE_WORD ||
    raw === VoiceProtectionMode.DIRECT
  );
}

export function sanitizeCalibrationSettings(
  raw: unknown,
  fallback: CalibrationSettings = minimalistDefaults(),
): CalibrationSettings {
  if (!raw || typeof raw !== 'object') {
    return { ...fallback };
  }
  const obj = raw as Record<string, unknown>;
  const targetFps = Math.round(clampNumber(obj.targetFps, 5, 60, fallback.targetFps));
  const defaultInterval = Math.max(16, Math.round(1000 / targetFps));
  return {
    sensitivity: clampNumber(obj.sensitivity, 0.1, 1.0, fallback.sensitivity),
    cooldownMs: Math.round(clampNumber(obj.cooldownMs, 250, 3000, fallback.cooldownMs)),
    holdDurationMs: Math.round(clampNumber(obj.holdDurationMs, 180, 1500, fallback.holdDurationMs)),
    mirrorHorizontal:
      typeof obj.mirrorHorizontal === 'boolean' ? obj.mirrorHorizontal : fallback.mirrorHorizontal,
    hapticFeedback:
      typeof obj.hapticFeedback === 'boolean' ? obj.hapticFeedback : fallback.hapticFeedback,
    targetFps,
    intervalMs: Math.round(
      clampNumber(obj.intervalMs, 16, 250, typeof obj.targetFps === 'number' ? defaultInterval : fallback.intervalMs),
    ),
    wandPointerMode: isValidWandPointerMode(obj.wandPointerMode)
      ? obj.wandPointerMode
      : fallback.wandPointerMode,
  };
}

export function migrateWebPreferencesIfNeeded(storage?: StorageLike | null): number {
  const store = resolveDefaultStorage(storage);
  if (!store) return WEB_PREFS_SCHEMA_VERSION;
  try {
    const rawVer = store.getItem(STORAGE_KEY_PREFS_SCHEMA_VERSION);
    const parsedVer = rawVer ? Number.parseInt(rawVer, 10) : 0;
    if (Number.isFinite(parsedVer) && parsedVer >= WEB_PREFS_SCHEMA_VERSION) {
      return parsedVer;
    }

    const rawWand = store.getItem(STORAGE_KEY_WAND_MODE);
    if (rawWand !== null && !isValidWandPointerMode(rawWand)) {
      store.setItem(STORAGE_KEY_WAND_MODE, WandPointerMode.AUTO_WAND);
    }

    const rawAcc = store.getItem(STORAGE_KEY_ACCESSIBILITY);
    if (rawAcc !== null && rawAcc !== 'true' && rawAcc !== 'false') {
      store.setItem(STORAGE_KEY_ACCESSIBILITY, 'false');
    }

    const rawVoiceEnabled = store.getItem(STORAGE_KEY_VOICE_ENABLED);
    if (rawVoiceEnabled !== null && rawVoiceEnabled !== 'true' && rawVoiceEnabled !== 'false') {
      store.setItem(STORAGE_KEY_VOICE_ENABLED, 'false');
    }

    const rawVoiceMode = store.getItem(STORAGE_KEY_VOICE_PROTECTION_MODE);
    if (rawVoiceMode !== null && !isValidVoiceProtectionMode(rawVoiceMode)) {
      store.setItem(
        STORAGE_KEY_VOICE_PROTECTION_MODE,
        VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
      );
    }

    const rawCal = store.getItem(STORAGE_KEY_CALIBRATION);
    if (rawCal !== null) {
      try {
        const parsed = JSON.parse(rawCal) as unknown;
        const sanitized = sanitizeCalibrationSettings(parsed);
        store.setItem(STORAGE_KEY_CALIBRATION, JSON.stringify(sanitized));
      } catch {
        store.removeItem?.(STORAGE_KEY_CALIBRATION);
      }
    }

    store.setItem(STORAGE_KEY_PREFS_SCHEMA_VERSION, String(WEB_PREFS_SCHEMA_VERSION));
    return WEB_PREFS_SCHEMA_VERSION;
  } catch {
    return WEB_PREFS_SCHEMA_VERSION;
  }
}

export function readStoredPreferencesRevision(storage?: StorageLike | null): number {
  const store = resolveDefaultStorage(storage);
  if (!store) return 0;
  try {
    const raw = store.getItem(STORAGE_KEY_PREFS_REVISION);
    const parsed = raw ? Number.parseInt(raw, 10) : 0;
    return Number.isFinite(parsed) && parsed > 0 ? parsed : 0;
  } catch {
    return 0;
  }
}

export function allocateWebPreferenceRevision(storage?: StorageLike | null): number {
  const store = resolveDefaultStorage(storage);
  const committed = readStoredPreferencesRevision(store);
  const prevAllocated = store ? (allocatedRevisionsByStore.get(store) ?? 0) : 0;
  const next = Math.max(committed, prevAllocated) + 1;
  if (store) {
    allocatedRevisionsByStore.set(store, next);
  }
  return next;
}

function shouldAcceptRevision(store: StorageLike, revision?: number): number | null {
  const committed = readStoredPreferencesRevision(store);
  if (revision === undefined) {
    const next = Math.max(committed, allocatedRevisionsByStore.get(store) ?? 0) + 1;
    allocatedRevisionsByStore.set(store, next);
    return next;
  }
  if (!Number.isFinite(revision) || revision < 0) {
    return null;
  }
  if (revision < committed) {
    return null;
  }
  const prevAllocated = allocatedRevisionsByStore.get(store) ?? 0;
  if (revision > prevAllocated) {
    allocatedRevisionsByStore.set(store, revision);
  }
  return Math.trunc(revision);
}

export function readStoredWandMode(storage?: StorageLike | null): WandPointerMode {
  const store = resolveDefaultStorage(storage);
  if (!store) return WandPointerMode.AUTO_WAND;
  try {
    const raw = store.getItem(STORAGE_KEY_WAND_MODE);
    return isValidWandPointerMode(raw) ? raw : WandPointerMode.AUTO_WAND;
  } catch {
    return WandPointerMode.AUTO_WAND;
  }
}

export function writeStoredWandMode(
  mode: WandPointerMode,
  storage?: StorageLike | null,
  revision?: number,
): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    const acceptedRevision = shouldAcceptRevision(store, revision);
    if (acceptedRevision === null) return false;
    store.setItem(STORAGE_KEY_WAND_MODE, mode);
    store.setItem(STORAGE_KEY_PREFS_SCHEMA_VERSION, String(WEB_PREFS_SCHEMA_VERSION));
    store.setItem(STORAGE_KEY_PREFS_REVISION, String(acceptedRevision));
    return true;
  } catch {
    return false;
  }
}

export function readStoredAccessibilityEnabled(storage?: StorageLike | null): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    return store.getItem(STORAGE_KEY_ACCESSIBILITY) === 'true';
  } catch {
    return false;
  }
}

export function writeStoredAccessibilityEnabled(
  enabled: boolean,
  storage?: StorageLike | null,
  revision?: number,
): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    const acceptedRevision = shouldAcceptRevision(store, revision);
    if (acceptedRevision === null) return false;
    store.setItem(STORAGE_KEY_ACCESSIBILITY, enabled ? 'true' : 'false');
    store.setItem(STORAGE_KEY_PREFS_SCHEMA_VERSION, String(WEB_PREFS_SCHEMA_VERSION));
    store.setItem(STORAGE_KEY_PREFS_REVISION, String(acceptedRevision));
    return true;
  } catch {
    return false;
  }
}

export function readStoredCalibrationSettings(storage?: StorageLike | null): CalibrationSettings {
  const defaults = minimalistDefaults();
  defaults.wandPointerMode = readStoredWandMode(storage);
  const store = resolveDefaultStorage(storage);
  if (!store) return defaults;
  try {
    const raw = store.getItem(STORAGE_KEY_CALIBRATION);
    if (!raw) return defaults;
    const parsed = JSON.parse(raw) as unknown;
    return sanitizeCalibrationSettings(parsed, defaults);
  } catch {
    return defaults;
  }
}

export function writeStoredCalibrationSettings(
  settings: CalibrationSettings,
  storage?: StorageLike | null,
  revision?: number,
): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    const acceptedRevision = shouldAcceptRevision(store, revision);
    if (acceptedRevision === null) return false;
    const sanitized = sanitizeCalibrationSettings(settings);
    store.setItem(STORAGE_KEY_CALIBRATION, JSON.stringify(sanitized));
    store.setItem(STORAGE_KEY_WAND_MODE, sanitized.wandPointerMode);
    store.setItem(STORAGE_KEY_PREFS_SCHEMA_VERSION, String(WEB_PREFS_SCHEMA_VERSION));
    store.setItem(STORAGE_KEY_PREFS_REVISION, String(acceptedRevision));
    return true;
  } catch {
    return false;
  }
}

export function readStoredVoiceControlEnabled(storage?: StorageLike | null): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    return store.getItem(STORAGE_KEY_VOICE_ENABLED) === 'true';
  } catch {
    return false;
  }
}

export function writeStoredVoiceControlEnabled(
  enabled: boolean,
  storage?: StorageLike | null,
  revision?: number,
): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    const acceptedRevision = shouldAcceptRevision(store, revision);
    if (acceptedRevision === null) return false;
    store.setItem(STORAGE_KEY_VOICE_ENABLED, enabled ? 'true' : 'false');
    store.setItem(STORAGE_KEY_PREFS_SCHEMA_VERSION, String(WEB_PREFS_SCHEMA_VERSION));
    store.setItem(STORAGE_KEY_PREFS_REVISION, String(acceptedRevision));
    return true;
  } catch {
    return false;
  }
}

export function readStoredVoiceProtectionMode(storage?: StorageLike | null): VoiceProtectionMode {
  const store = resolveDefaultStorage(storage);
  if (!store) return VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD;
  try {
    const raw = store.getItem(STORAGE_KEY_VOICE_PROTECTION_MODE);
    return isValidVoiceProtectionMode(raw) ? raw : VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD;
  } catch {
    return VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD;
  }
}

export function writeStoredVoiceProtectionMode(
  mode: VoiceProtectionMode,
  storage?: StorageLike | null,
  revision?: number,
): boolean {
  const store = resolveDefaultStorage(storage);
  if (!store) return false;
  try {
    const acceptedRevision = shouldAcceptRevision(store, revision);
    if (acceptedRevision === null) return false;
    store.setItem(STORAGE_KEY_VOICE_PROTECTION_MODE, mode);
    store.setItem(STORAGE_KEY_PREFS_SCHEMA_VERSION, String(WEB_PREFS_SCHEMA_VERSION));
    store.setItem(STORAGE_KEY_PREFS_REVISION, String(acceptedRevision));
    return true;
  } catch {
    return false;
  }
}

export function resetWebPreferences(storage?: StorageLike | null): void {
  const store = resolveDefaultStorage(storage);
  if (!store) return;
  try {
    allocatedRevisionsByStore.delete(store);
    store.removeItem?.(STORAGE_KEY_WAND_MODE);
    store.removeItem?.(STORAGE_KEY_ACCESSIBILITY);
    store.removeItem?.(STORAGE_KEY_VOICE_ENABLED);
    store.removeItem?.(STORAGE_KEY_VOICE_PROTECTION_MODE);
    store.removeItem?.(STORAGE_KEY_CALIBRATION);
    store.removeItem?.(STORAGE_KEY_PREFS_SCHEMA_VERSION);
    store.removeItem?.(STORAGE_KEY_PREFS_REVISION);
  } catch {
    // Ignore storage removal errors
  }
}

export async function requestPersistentStorage(): Promise<boolean> {
  try {
    const storageManager =
      typeof navigator !== 'undefined' ? navigator.storage : undefined;
    if (!storageManager) return false;
    if (typeof storageManager.persisted === 'function') {
      const alreadyPersisted = await storageManager.persisted();
      if (alreadyPersisted) return true;
    }
    if (typeof storageManager.persist === 'function') {
      return await storageManager.persist();
    }
  } catch {
    // Ignore restricted/unsupported StorageManager
  }
  return false;
}

export async function hasStorageQuotaForBytes(
  requiredBytes: number,
  estimateFn?: () => Promise<{ usage?: number; quota?: number }>,
): Promise<boolean> {
  if (!Number.isFinite(requiredBytes) || requiredBytes <= 0) {
    return true;
  }
  try {
    const estimator =
      estimateFn ??
      (typeof navigator !== 'undefined' && typeof navigator.storage?.estimate === 'function'
        ? () => navigator.storage.estimate()
        : null);
    if (!estimator) return true;
    const estimate = await estimator();
    const quota = estimate?.quota;
    const usage = estimate?.usage ?? 0;
    if (typeof quota !== 'number' || !Number.isFinite(quota) || quota <= 0) {
      return true;
    }
    const safeUsage = typeof usage === 'number' && Number.isFinite(usage) ? usage : 0;
    const available = quota - safeUsage;
    return available >= requiredBytes + STORAGE_QUOTA_HEADROOM_BYTES;
  } catch {
    return true;
  }
}

