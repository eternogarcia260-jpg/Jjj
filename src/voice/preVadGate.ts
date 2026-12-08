export interface PreVadStepResult {
  shouldFeedRecognizer: boolean;
  isSpeechActive: boolean;
  flushUtterance: boolean;
  continuousSpeechMs: number;
  rms: number;
}

export interface PreVadOptions {
  /** Normalized amplitude RMS threshold (PCM16-equivalent ~260 / 32768). */
  minThresholdRms?: number;
  /** Raised normalized RMS threshold when system performance is degraded. */
  constrainedMinThresholdRms?: number;
  /** Trailing silence window (ms) kept open before flushing utterance to recognizer. */
  hangoverMs?: number;
}

const DEFAULT_MIN_RMS = 260 / 32768;
const DEFAULT_CONSTRAINED_MIN_RMS = 360 / 32768;
const INITIAL_NOISE_FLOOR_RMS = 110 / 32768;
const MIN_NOISE_FLOOR_RMS = 60 / 32768;
const MAX_NOISE_FLOOR_RMS = 900 / 32768;

/**
 * Ultra-fast (~0.02 ms) Pre-VAD gate that skips Vosk WASM inference completely during silence,
 * adapts to ambient background noise, and tracks continuous speech duration to reject video dialogue.
 */
export class PreVadGate {
  private readonly minThresholdRms: number;
  private readonly constrainedMinThresholdRms: number;
  private readonly hangoverMs: number;

  private noiseFloorRms = INITIAL_NOISE_FLOOR_RMS;
  private speechStartedElapsedMs = 0;
  private lastSpeechEnergyElapsedMs = 0;
  private wasActive = false;

  constructor(options?: PreVadOptions) {
    this.minThresholdRms = options?.minThresholdRms ?? DEFAULT_MIN_RMS;
    this.constrainedMinThresholdRms =
      options?.constrainedMinThresholdRms ?? DEFAULT_CONSTRAINED_MIN_RMS;
    this.hangoverMs = options?.hangoverMs ?? 700;
  }

  reset(): void {
    this.noiseFloorRms = INITIAL_NOISE_FLOOR_RMS;
    this.speechStartedElapsedMs = 0;
    this.lastSpeechEnergyElapsedMs = 0;
    this.wasActive = false;
  }

  /**
   * Analyzes float audio samples in [-1, 1] at 16 kHz.
   */
  analyzeFloatChunk(
    samples: Float32Array,
    nowElapsedMs: number,
    options?: {
      isSpeakerGuarded?: boolean;
      isConstrained?: boolean;
    },
  ): PreVadStepResult {
    const count = samples.length;
    if (count <= 0) {
      return {
        shouldFeedRecognizer: false,
        isSpeechActive: false,
        flushUtterance: false,
        continuousSpeechMs: 0,
        rms: 0,
      };
    }

    let sumSq = 0;
    let zeroCrossings = 0;
    let prevPositive = samples[0] >= 0;
    for (let i = 0; i < count; i++) {
      const s = samples[i];
      sumSq += s * s;
      const curPositive = s >= 0;
      if (i > 0 && curPositive !== prevPositive) {
        zeroCrossings++;
        prevPositive = curPositive;
      }
    }

    const rms = Math.sqrt(sumSq / count);
    const zcr = zeroCrossings / count;

    const isConstrained = options?.isConstrained ?? false;
    const isSpeakerGuarded = options?.isSpeakerGuarded ?? false;

    const baseFloor = isConstrained ? this.constrainedMinThresholdRms : this.minThresholdRms;
    const multiplier = isSpeakerGuarded ? 2.75 : isConstrained ? 2.55 : 2.25;
    const energyThreshold = Math.max(baseFloor, this.noiseFloorRms * multiplier);
    const speechLikeZcr = zcr >= 0.015 && zcr <= 0.48;
    const hasVoiceEnergy = rms >= energyThreshold && speechLikeZcr;

    if (!this.wasActive && !hasVoiceEnergy) {
      this.noiseFloorRms = Math.min(
        MAX_NOISE_FLOOR_RMS,
        Math.max(MIN_NOISE_FLOOR_RMS, this.noiseFloorRms * 0.94 + rms * 0.06),
      );
    }

    if (hasVoiceEnergy) {
      if (!this.wasActive) {
        this.speechStartedElapsedMs = nowElapsedMs;
      }
      this.lastSpeechEnergyElapsedMs = nowElapsedMs;
      this.wasActive = true;
      return {
        shouldFeedRecognizer: true,
        isSpeechActive: true,
        flushUtterance: false,
        continuousSpeechMs: Math.max(0, nowElapsedMs - this.speechStartedElapsedMs),
        rms,
      };
    }

    if (this.wasActive) {
      const silenceMs = nowElapsedMs - this.lastSpeechEnergyElapsedMs;
      if (silenceMs <= this.hangoverMs) {
        return {
          shouldFeedRecognizer: true,
          isSpeechActive: true,
          flushUtterance: false,
          continuousSpeechMs: Math.max(0, nowElapsedMs - this.speechStartedElapsedMs),
          rms,
        };
      }
      const totalSpeechMs = Math.max(
        0,
        this.lastSpeechEnergyElapsedMs - this.speechStartedElapsedMs,
      );
      this.wasActive = false;
      this.speechStartedElapsedMs = 0;
      return {
        shouldFeedRecognizer: false,
        isSpeechActive: false,
        flushUtterance: true,
        continuousSpeechMs: totalSpeechMs,
        rms,
      };
    }

    return {
      shouldFeedRecognizer: false,
      isSpeechActive: false,
      flushUtterance: false,
      continuousSpeechMs: 0,
      rms,
    };
  }
}

/**
 * Downsamples or resamples mono Float32 PCM audio from browser AudioContext rate (e.g. 48 kHz / 44.1 kHz)
 * to 16,000 Hz required by Vosk acoustic models using boxcar averaging on downsampling.
 */
export function resampleTo16kHzMono(input: Float32Array, inputSampleRate: number): Float32Array {
  const targetRate = 16_000;
  if (input.length === 0 || !Number.isFinite(inputSampleRate) || inputSampleRate <= 0) {
    return new Float32Array(0);
  }
  if (Math.round(inputSampleRate) === targetRate) {
    return input;
  }

  const ratio = inputSampleRate / targetRate;
  const outputLength = Math.max(1, Math.floor(input.length / ratio));
  const output = new Float32Array(outputLength);

  if (ratio > 1) {
    let offsetResult = 0;
    let offsetBuffer = 0;
    while (offsetResult < outputLength) {
      const nextOffsetBuffer = Math.min(input.length, Math.round((offsetResult + 1) * ratio));
      let accum = 0;
      let count = 0;
      for (let i = offsetBuffer; i < nextOffsetBuffer; i++) {
        accum += input[i];
        count++;
      }
      output[offsetResult] = count > 0 ? accum / count : 0;
      offsetResult++;
      offsetBuffer = nextOffsetBuffer;
    }
    return output;
  }

  // Linear interpolation for upsampling (<16 kHz)
  for (let i = 0; i < outputLength; i++) {
    const srcPos = i * ratio;
    const idx = Math.floor(srcPos);
    const frac = srcPos - idx;
    const s0 = input[Math.min(idx, input.length - 1)];
    const s1 = input[Math.min(idx + 1, input.length - 1)];
    output[i] = s0 + (s1 - s0) * frac;
  }
  return output;
}

/**
 * Fixed-size 1600-sample (100 ms @ 16 kHz) ring accumulator for smooth Pre-VAD + Vosk chunks.
 */
export class AudioChunkFramer {
  private readonly targetSamples: number;
  private buffer: Float32Array;
  private filled = 0;

  constructor(targetSamples = 1600) {
    this.targetSamples = Math.max(256, targetSamples);
    this.buffer = new Float32Array(this.targetSamples);
  }

  reset(): void {
    this.filled = 0;
  }

  push(samples: Float32Array): Float32Array[] {
    const frames: Float32Array[] = [];
    let offset = 0;
    while (offset < samples.length) {
      const remainingSpace = this.targetSamples - this.filled;
      const toCopy = Math.min(remainingSpace, samples.length - offset);
      this.buffer.set(samples.subarray(offset, offset + toCopy), this.filled);
      this.filled += toCopy;
      offset += toCopy;
      if (this.filled === this.targetSamples) {
        frames.push(this.buffer);
        this.buffer = new Float32Array(this.targetSamples);
        this.filled = 0;
      }
    }
    return frames;
  }
}
