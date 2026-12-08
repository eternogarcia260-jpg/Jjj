import {
  DEVICE_ACTION_METADATA,
  defaultActionFor,
  type GestureType,
} from '../model/gestureModels';

export interface HudBannerState {
  visible: boolean;
  label: string | null;
  gesture: GestureType | null;
  isVoice?: boolean;
  token: number;
  durationMs: number;
}

export interface HudBannerWatermark {
  lastShownTs: number;
  lastShownElapsed: number;
  lastShownWandClickTs: number;
  lastShownVoiceTs?: number;
  lastShownVoiceElapsed?: number;
}

export interface HudBannerTelemetryInput {
  lastDetectionTimestamp: number;
  lastDetectionElapsedMs: number;
  lastDetectedGesture: GestureType | null;
  lastCustomGestureName: string | null;
  lastWandClickTimestamp: number;
  lastVoiceCommandLabel?: string | null;
  lastVoiceCommandTimestamp?: number;
  lastVoiceCommandElapsedMs?: number;
}

export function createInitialHudBannerState(): HudBannerState {
  return {
    visible: false,
    label: null,
    gesture: null,
    isVoice: false,
    token: 0,
    durationMs: 1300,
  };
}

export interface HudBannerResolution {
  banner: HudBannerState;
  nextWatermark: HudBannerWatermark;
}

export function resolveNextHudBanner(
  isDetectorActive: boolean,
  telemetry: HudBannerTelemetryInput,
  watermark: HudBannerWatermark,
  nowMs: number,
  nowPerfMs: number,
  prevState: HudBannerState,
): HudBannerResolution | null {
  const voiceElapsed = telemetry.lastVoiceCommandElapsedMs ?? 0;
  const voiceTs = telemetry.lastVoiceCommandTimestamp ?? 0;
  const voiceLabel = telemetry.lastVoiceCommandLabel ?? null;
  const lastVoiceElapsedWatermark = watermark.lastShownVoiceElapsed ?? 0;
  const lastVoiceTsWatermark = watermark.lastShownVoiceTs ?? 0;

  const isVoiceFresh =
    Boolean(voiceLabel) &&
    (voiceElapsed > 0
      ? voiceElapsed > lastVoiceElapsedWatermark &&
        nowPerfMs - voiceElapsed >= 0 &&
        nowPerfMs - voiceElapsed <= 2500
      : voiceTs > lastVoiceTsWatermark && nowMs - voiceTs >= 0 && nowMs - voiceTs <= 2500);

  if (isVoiceFresh && voiceLabel) {
    return {
      banner: {
        visible: true,
        label: voiceLabel,
        gesture: null,
        isVoice: true,
        token: prevState.token + 1,
        durationMs: 1500,
      },
      nextWatermark: {
        ...watermark,
        lastShownVoiceElapsed: voiceElapsed > 0 ? voiceElapsed : lastVoiceElapsedWatermark,
        lastShownVoiceTs: voiceTs,
      },
    };
  }

  if (!isDetectorActive) {
    return null;
  }

  const wandClickTs = telemetry.lastWandClickTimestamp;
  if (
    wandClickTs > watermark.lastShownWandClickTs &&
    nowMs - wandClickTs >= 0 &&
    nowMs - wandClickTs <= 2500
  ) {
    return {
      banner: {
        visible: true,
        label: 'Clic con varita',
        gesture: null,
        isVoice: false,
        token: prevState.token + 1,
        durationMs: 1100,
      },
      nextWatermark: {
        ...watermark,
        lastShownWandClickTs: wandClickTs,
      },
    };
  }

  const elapsed = telemetry.lastDetectionElapsedMs;
  const ts = telemetry.lastDetectionTimestamp;
  const detected = telemetry.lastDetectedGesture;
  const customName = telemetry.lastCustomGestureName;

  const isFresh =
    elapsed > 0
      ? elapsed > watermark.lastShownElapsed &&
        nowPerfMs - elapsed >= 0 &&
        nowPerfMs - elapsed <= 2500
      : ts > watermark.lastShownTs && nowMs - ts >= 0 && nowMs - ts <= 2500;

  if ((detected || customName) && isFresh) {
    const actionLabel = detected
      ? DEVICE_ACTION_METADATA[defaultActionFor(detected)].displayName
      : null;
    const label = customName ?? actionLabel ?? null;
    return {
      banner: {
        visible: true,
        label,
        gesture: detected,
        isVoice: false,
        token: prevState.token + 1,
        durationMs: 1300,
      },
      nextWatermark: {
        ...watermark,
        lastShownElapsed: elapsed > 0 ? elapsed : watermark.lastShownElapsed,
        lastShownTs: ts,
      },
    };
  }

  return null;
}

export function showWandNavHudBanner(
  prevState: HudBannerState,
  direction: 'back' | 'forward',
): HudBannerState {
  return {
    visible: true,
    label: direction === 'back' ? 'Pantalla atrás' : 'Pantalla delante',
    gesture: null,
    isVoice: false,
    token: prevState.token + 1,
    durationMs: 1100,
  };
}

export function hideHudBannerForToken(
  prevState: HudBannerState,
  expectedToken: number,
): HudBannerState {
  if (!prevState.visible || prevState.token !== expectedToken) {
    return prevState;
  }
  return {
    ...prevState,
    visible: false,
  };
}
