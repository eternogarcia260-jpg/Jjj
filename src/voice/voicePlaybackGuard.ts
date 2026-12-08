export interface VoiceGuardSnapshot {
  isMediaPlaying: boolean;
  hasHeadphonesConnected: boolean;
  isSpeakerBleedRisk: boolean;
}

const HEADPHONE_KEYWORDS = [
  'headphone',
  'headset',
  'auricular',
  'airpods',
  'buds',
  'earbud',
  'earpiece',
  'bluetooth',
  'jabra',
  'bose',
  'sony wh',
  'sony wf',
  'usb audio',
] as const;

const BUILTIN_SPEAKER_KEYWORDS = ['speaker', 'altavoz', 'built-in', 'interno'] as const;

export interface MediaPlaybackStateProbe {
  hasPlayingMediaElement: boolean;
  mediaSessionPlaying: boolean;
  hasHeadphonesConnected: boolean;
  lastActiveMediaElapsedMs: number;
  nowElapsedMs: number;
  tailHoldMs?: number;
}

export function detectHeadphonesFromDeviceLabels(
  devices: ReadonlyArray<{ kind?: string; label?: string }>,
): boolean {
  for (const device of devices) {
    if (device.kind !== 'audiooutput') continue;
    const label = (device.label ?? '').toLowerCase();
    if (!label) continue;
    const isSpeakerOnly = BUILTIN_SPEAKER_KEYWORDS.some((kw) => label.includes(kw));
    if (isSpeakerOnly) continue;
    if (HEADPHONE_KEYWORDS.some((kw) => label.includes(kw))) {
      return true;
    }
  }
  return false;
}

export function evaluateVoiceGuardSnapshot(probe: MediaPlaybackStateProbe): VoiceGuardSnapshot {
  const tailHoldMs = probe.tailHoldMs ?? 2_000;
  const recentMedia =
    probe.lastActiveMediaElapsedMs > 0 &&
    probe.nowElapsedMs - probe.lastActiveMediaElapsedMs >= 0 &&
    probe.nowElapsedMs - probe.lastActiveMediaElapsedMs <= tailHoldMs;
  const isMediaPlaying =
    probe.hasPlayingMediaElement || probe.mediaSessionPlaying || recentMedia;
  const hasHeadphonesConnected = probe.hasHeadphonesConnected;
  return {
    isMediaPlaying,
    hasHeadphonesConnected,
    isSpeakerBleedRisk: isMediaPlaying && !hasHeadphonesConnected,
  };
}

/**
 * Tracks active media playback in the page & MediaSession plus audiooutput device changes
 * so speaker playback activates anti-bleed wake-word protection ("gesto <comando>").
 */
export class VoicePlaybackGuard {
  private lastActiveMediaElapsedMs = 0;
  private hasHeadphonesConnected = false;
  private started = false;
  private deviceChangeHandler: (() => void) | null = null;

  start(): void {
    if (this.started) return;
    this.started = true;
    this.refreshAudioOutputs();
    if (typeof navigator !== 'undefined' && navigator.mediaDevices?.addEventListener) {
      this.deviceChangeHandler = () => {
        this.refreshAudioOutputs();
      };
      navigator.mediaDevices.addEventListener('devicechange', this.deviceChangeHandler);
    }
  }

  stop(): void {
    if (!this.started) return;
    this.started = false;
    if (
      this.deviceChangeHandler &&
      typeof navigator !== 'undefined' &&
      navigator.mediaDevices?.removeEventListener
    ) {
      navigator.mediaDevices.removeEventListener('devicechange', this.deviceChangeHandler);
    }
    this.deviceChangeHandler = null;
    this.lastActiveMediaElapsedMs = 0;
  }

  refreshAudioOutputs(): void {
    if (typeof navigator === 'undefined' || !navigator.mediaDevices?.enumerateDevices) {
      this.hasHeadphonesConnected = false;
      return;
    }
    void navigator.mediaDevices
      .enumerateDevices()
      .then((devices) => {
        if (!this.started) return;
        this.hasHeadphonesConnected = detectHeadphonesFromDeviceLabels(devices);
      })
      .catch(() => {
        if (!this.started) return;
        this.hasHeadphonesConnected = false;
      });
  }

  currentSnapshot(nowElapsedMs: number): VoiceGuardSnapshot {
    let hasPlayingMediaElement = false;
    if (typeof document !== 'undefined') {
      const mediaEls = document.querySelectorAll<HTMLMediaElement>('video, audio');
      for (const el of mediaEls) {
        if (!el.paused && !el.ended && !el.muted && el.volume > 0.01) {
          hasPlayingMediaElement = true;
          break;
        }
      }
    }

    const mediaSessionPlaying =
      typeof navigator !== 'undefined' &&
      'mediaSession' in navigator &&
      navigator.mediaSession.playbackState === 'playing';

    if (hasPlayingMediaElement || mediaSessionPlaying) {
      this.lastActiveMediaElapsedMs = nowElapsedMs;
    }

    return evaluateVoiceGuardSnapshot({
      hasPlayingMediaElement,
      mediaSessionPlaying,
      hasHeadphonesConnected: this.hasHeadphonesConnected,
      lastActiveMediaElapsedMs: this.lastActiveMediaElapsedMs,
      nowElapsedMs,
    });
  }
}
