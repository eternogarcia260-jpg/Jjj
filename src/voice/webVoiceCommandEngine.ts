import { createModel, type KaldiRecognizer, type Model } from 'vosk-browser';
import { getLastWebActionExecutedMs } from '../control/webActionExecutor';
import { VoiceProtectionMode } from '../model/gestureModels';
import { AudioChunkFramer, PreVadGate, resampleTo16kHzMono } from './preVadGate';
import {
  VoiceCommandParser,
  type VoiceCommandIntent,
  VoiceGrammarBuilder,
  VoiceJsonDecoder,
} from './voiceCommandParser';
import { VoicePlaybackGuard } from './voicePlaybackGuard';
import { pruneStaleVoskIndexedDbEntries } from './webVoskModelManager';

const VOSK_SAMPLE_RATE = 16_000;
const COMMAND_COOLDOWN_MS = 1_200;
const POST_ACTION_SUPPRESS_MS = 280;
const WORKLET_PROCESSOR_NAME = 'gestocam-pcm-capture';

const WORKLET_PROCESSOR_SOURCE = `
class GestoCamPcmCaptureProcessor extends AudioWorkletProcessor {
  process(inputs) {
    const input = inputs[0];
    if (input && input[0] && input[0].length > 0) {
      const copy = new Float32Array(input[0].length);
      copy.set(input[0]);
      this.port.postMessage(copy, [copy.buffer]);
    }
    return true;
  }
}
registerProcessor('${WORKLET_PROCESSOR_NAME}', GestoCamPcmCaptureProcessor);
`;

export interface WebVoiceTelemetrySnapshot {
  isListening: boolean;
  isSpeechActive: boolean;
  isPlaybackGuarded: boolean;
  inferenceLatencyMs: number;
  lastCommandLabel?: string;
  lastCommandTimestamp?: number;
  lastCommandElapsedMs?: number;
  errorMessage?: string | null;
}

export interface WebVoiceCommandEngineCallbacks {
  onCommandAccepted: (intent: VoiceCommandIntent, nowMs: number, nowPerfMs: number) => void;
  onTelemetryChanged: (snapshot: WebVoiceTelemetrySnapshot) => void;
}

function toExactArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  if (
    bytes.buffer instanceof ArrayBuffer &&
    bytes.byteOffset === 0 &&
    bytes.byteLength === bytes.buffer.byteLength
  ) {
    return bytes.buffer;
  }
  return bytes.slice().buffer;
}

/**
 * Real-time browser Vosk voice command engine:
 * - Decodes in Vosk's dedicated WASM Web Worker.
 * - Pre-filters silence with PreVadGate (~0.02 ms) so silent frames use near-0% CPU.
 * - Guards against speaker/video bleed via VoicePlaybackGuard & wake-word rules.
 */
export class WebVoiceCommandEngine {
  private readonly callbacks: WebVoiceCommandEngineCallbacks;
  private readonly preVad = new PreVadGate();
  private readonly framer = new AudioChunkFramer(1600);
  private readonly playbackGuard = new VoicePlaybackGuard();

  private model: Model | null = null;
  private recognizer: KaldiRecognizer | null = null;
  private mediaStream: MediaStream | null = null;
  private audioCtx: AudioContext | null = null;
  private sourceNode: MediaStreamAudioSourceNode | null = null;
  private workletNode: AudioWorkletNode | null = null;
  private scriptNode: ScriptProcessorNode | null = null;
  private zeroGainNode: GainNode | null = null;

  private protectionMode: VoiceProtectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD;
  private systemConstrained = false;
  private running = false;
  private destroyed = false;
  private startGen = 0;
  private loadedArchiveSize = 0;

  private speechActive = false;
  private playbackGuarded = false;
  private continuousSpeechMs = 0;
  private lastAcceptedCommandMs = 0;
  private lastInferenceLatencyMs = 0;
  private lastStatusEmitMs = 0;

  constructor(callbacks: WebVoiceCommandEngineCallbacks) {
    this.callbacks = callbacks;
  }

  setProtectionMode(mode: VoiceProtectionMode): void {
    this.protectionMode = mode;
  }

  setSystemConstrained(constrained: boolean): void {
    this.systemConstrained = constrained;
  }

  isRunning(): boolean {
    return this.running;
  }

  async start(tarGzBytes: Uint8Array): Promise<boolean> {
    if (this.destroyed) return false;
    if (this.running && this.loadedArchiveSize === tarGzBytes.byteLength) {
      return true;
    }

    const gen = ++this.startGen;
    this.stop();
    if (this.destroyed || gen !== this.startGen) return false;

    if (
      typeof window === 'undefined' ||
      typeof navigator === 'undefined' ||
      !navigator.mediaDevices?.getUserMedia
    ) {
      this.callbacks.onTelemetryChanged({
        isListening: false,
        isSpeechActive: false,
        isPlaybackGuarded: false,
        inferenceLatencyMs: 0,
        errorMessage: 'Micrófono no disponible en este navegador',
      });
      return false;
    }

    try {
      await pruneStaleVoskIndexedDbEntries();
      if (this.destroyed || gen !== this.startGen) return false;

      if (!this.model || this.loadedArchiveSize !== tarGzBytes.byteLength) {
        if (this.model) {
          this.model.terminate();
          this.model = null;
        }
        const blob = new Blob([toExactArrayBuffer(tarGzBytes)], { type: 'application/gzip' });
        const modelUrl = URL.createObjectURL(blob);
        try {
          const loadedModel = await createModel(modelUrl, -1);
          if (this.destroyed || gen !== this.startGen) {
            loadedModel.terminate();
            return false;
          }
          this.model = loadedModel;
          this.loadedArchiveSize = tarGzBytes.byteLength;
        } finally {
          URL.revokeObjectURL(modelUrl);
        }
      }

      if (!this.model || this.destroyed || gen !== this.startGen) return false;

      const grammarJson = VoiceGrammarBuilder.buildGrammarJson();
      const recognizer = new this.model.KaldiRecognizer(VOSK_SAMPLE_RATE, grammarJson);
      recognizer.setWords(true);
      recognizer.on('result', (message) => {
        if (!this.running || this.destroyed) return;
        const msg = message as { event: string; result?: unknown };
        if (msg.event !== 'result' || !msg.result) return;
        this.handleDecodedVoskResult(msg.result as { text?: unknown; result?: unknown });
      });
      recognizer.on('error', (message) => {
        if (!this.running || this.destroyed) return;
        const err = (message as { error?: string }).error;
        if (err) {
          this.callbacks.onTelemetryChanged({
            isListening: false,
            isSpeechActive: false,
            isPlaybackGuarded: this.playbackGuarded,
            inferenceLatencyMs: this.lastInferenceLatencyMs,
            errorMessage: err,
          });
        }
      });
      this.recognizer = recognizer;

      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
          channelCount: 1,
          sampleRate: { ideal: VOSK_SAMPLE_RATE },
        },
        video: false,
      });

      if (this.destroyed || gen !== this.startGen) {
        stream.getTracks().forEach((t) => t.stop());
        this.cleanupRecognizer();
        return false;
      }
      this.mediaStream = stream;

      const AudioCtx =
        window.AudioContext ||
        (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
      if (!AudioCtx) {
        throw new Error('AudioContext no compatible');
      }

      const audioCtx = new AudioCtx({ sampleRate: VOSK_SAMPLE_RATE });
      this.audioCtx = audioCtx;
      if (audioCtx.state === 'suspended') {
        await audioCtx.resume().catch(() => {});
      }
      if (this.destroyed || gen !== this.startGen) {
        this.stop();
        return false;
      }

      const sourceNode = audioCtx.createMediaStreamSource(stream);
      const zeroGainNode = audioCtx.createGain();
      zeroGainNode.gain.value = 0;
      zeroGainNode.connect(audioCtx.destination);
      this.sourceNode = sourceNode;
      this.zeroGainNode = zeroGainNode;

      this.preVad.reset();
      this.framer.reset();
      this.playbackGuard.start();
      this.speechActive = false;
      this.playbackGuarded = false;
      this.continuousSpeechMs = 0;

      const actualSampleRate = audioCtx.sampleRate || VOSK_SAMPLE_RATE;
      const useWorklet = await this.tryAttachWorklet(audioCtx, sourceNode, zeroGainNode, actualSampleRate);
      if (!useWorklet) {
        if (this.destroyed || gen !== this.startGen) {
          this.stop();
          return false;
        }
        this.attachScriptProcessor(audioCtx, sourceNode, zeroGainNode, actualSampleRate);
      }

      this.running = true;
      this.callbacks.onTelemetryChanged({
        isListening: true,
        isSpeechActive: false,
        isPlaybackGuarded: false,
        inferenceLatencyMs: this.lastInferenceLatencyMs,
        errorMessage: null,
      });
      return true;
    } catch (err) {
      this.stop();
      const message =
        err instanceof DOMException &&
        (err.name === 'NotAllowedError' || err.name === 'PermissionDeniedError')
          ? 'Permiso de micrófono denegado'
          : err instanceof Error
            ? `Error al iniciar voz: ${err.message}`
            : 'No se pudo iniciar el micrófono';
      this.callbacks.onTelemetryChanged({
        isListening: false,
        isSpeechActive: false,
        isPlaybackGuarded: false,
        inferenceLatencyMs: 0,
        errorMessage: message,
      });
      return false;
    }
  }

  private async tryAttachWorklet(
    audioCtx: AudioContext,
    sourceNode: MediaStreamAudioSourceNode,
    zeroGainNode: GainNode,
    inputSampleRate: number,
  ): Promise<boolean> {
    if (
      typeof AudioWorkletNode === 'undefined' ||
      !audioCtx.audioWorklet ||
      typeof audioCtx.audioWorklet.addModule !== 'function'
    ) {
      return false;
    }
    const blob = new Blob([WORKLET_PROCESSOR_SOURCE], { type: 'application/javascript' });
    const moduleUrl = URL.createObjectURL(blob);
    try {
      await audioCtx.audioWorklet.addModule(moduleUrl);
      if (!this.audioCtx || this.audioCtx !== audioCtx || this.destroyed) {
        return false;
      }
      const workletNode = new AudioWorkletNode(audioCtx, WORKLET_PROCESSOR_NAME, {
        numberOfInputs: 1,
        numberOfOutputs: 1,
        channelCount: 1,
      });
      workletNode.port.onmessage = (event: MessageEvent<Float32Array>) => {
        if (event.data instanceof Float32Array) {
          this.processAudioSamples(event.data, inputSampleRate);
        }
      };
      sourceNode.connect(workletNode);
      workletNode.connect(zeroGainNode);
      this.workletNode = workletNode;
      return true;
    } catch {
      return false;
    } finally {
      URL.revokeObjectURL(moduleUrl);
    }
  }

  private attachScriptProcessor(
    audioCtx: AudioContext,
    sourceNode: MediaStreamAudioSourceNode,
    zeroGainNode: GainNode,
    inputSampleRate: number,
  ): void {
    const scriptNode = audioCtx.createScriptProcessor(2048, 1, 1);
    scriptNode.onaudioprocess = (ev) => {
      const channelData = ev.inputBuffer.getChannelData(0);
      if (channelData && channelData.length > 0) {
        this.processAudioSamples(new Float32Array(channelData), inputSampleRate);
      }
    };
    sourceNode.connect(scriptNode);
    scriptNode.connect(zeroGainNode);
    this.scriptNode = scriptNode;
  }

  private processAudioSamples(rawSamples: Float32Array, inputSampleRate: number): void {
    if (!this.running || this.destroyed || !this.recognizer) return;

    const mono16k = resampleTo16kHzMono(rawSamples, inputSampleRate);
    if (mono16k.length === 0) return;

    const frames = this.framer.push(mono16k);
    for (const frame of frames) {
      if (!this.running || this.destroyed || !this.recognizer) break;

      const nowElapsedMs = performance.now();
      const nowEpochMs = Date.now();
      const guard = this.playbackGuard.currentSnapshot(nowElapsedMs);
      const isGuardedMode =
        this.protectionMode === VoiceProtectionMode.ALWAYS_WAKE_WORD ||
        (this.protectionMode === VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD &&
          guard.isSpeakerBleedRisk);

      const postActionSuppress = nowEpochMs - getLastWebActionExecutedMs() <= POST_ACTION_SUPPRESS_MS;
      const vad = this.preVad.analyzeFloatChunk(frame, nowElapsedMs, {
        isSpeakerGuarded: isGuardedMode,
        isConstrained: this.systemConstrained,
      });

      if (vad.isSpeechActive) {
        this.continuousSpeechMs = vad.continuousSpeechMs;
      }

      if (vad.shouldFeedRecognizer && !postActionSuppress) {
        const inferStart = performance.now();
        this.recognizer.acceptWaveformFloat(frame, VOSK_SAMPLE_RATE);
        this.lastInferenceLatencyMs = Number(
          Math.max(0.05, performance.now() - inferStart).toFixed(2),
        );
      } else if (vad.flushUtterance) {
        this.recognizer.retrieveFinalResult();
      }

      const stateEdge =
        vad.isSpeechActive !== this.speechActive || guard.isSpeakerBleedRisk !== this.playbackGuarded;
      this.speechActive = vad.isSpeechActive;
      this.playbackGuarded = guard.isSpeakerBleedRisk;

      if (stateEdge || nowElapsedMs - this.lastStatusEmitMs >= 350) {
        this.lastStatusEmitMs = nowElapsedMs;
        this.callbacks.onTelemetryChanged({
          isListening: true,
          isSpeechActive: this.speechActive,
          isPlaybackGuarded: this.playbackGuarded,
          inferenceLatencyMs: this.lastInferenceLatencyMs,
          errorMessage: null,
        });
      }
    }
  }

  private handleDecodedVoskResult(rawResult: { text?: unknown; result?: unknown }): void {
    const payload = VoiceJsonDecoder.decodeResult(rawResult);
    if (!payload.text) {
      this.continuousSpeechMs = 0;
      return;
    }

    const nowElapsedMs = performance.now();
    const nowEpochMs = Date.now();
    const guard = this.playbackGuard.currentSnapshot(nowElapsedMs);
    const decision = VoiceCommandParser.evaluate({
      payload,
      protectionMode: this.protectionMode,
      isSpeakerMediaPlaying: guard.isMediaPlaying,
      hasHeadphones: guard.hasHeadphonesConnected,
      continuousSpeechMs: this.continuousSpeechMs,
    });

    this.continuousSpeechMs = 0;

    if (decision.status !== 'accepted') {
      return;
    }
    if (nowEpochMs - this.lastAcceptedCommandMs < COMMAND_COOLDOWN_MS) {
      return;
    }

    this.lastAcceptedCommandMs = nowEpochMs;
    this.callbacks.onCommandAccepted(decision.intent, nowEpochMs, nowElapsedMs);
  }

  private cleanupRecognizer(): void {
    if (this.recognizer) {
      try {
        this.recognizer.remove();
      } catch {
        // Ignore recognizer disposal errors
      }
      this.recognizer = null;
    }
  }

  stop(): void {
    this.startGen += 1;
    this.running = false;
    this.speechActive = false;
    this.playbackGuarded = false;
    this.continuousSpeechMs = 0;
    this.playbackGuard.stop();
    this.preVad.reset();
    this.framer.reset();

    if (this.workletNode) {
      try {
        this.workletNode.port.onmessage = null;
        this.workletNode.disconnect();
      } catch {
        // Ignore worklet disconnect
      }
      this.workletNode = null;
    }
    if (this.scriptNode) {
      try {
        this.scriptNode.onaudioprocess = null;
        this.scriptNode.disconnect();
      } catch {
        // Ignore scriptNode disconnect
      }
      this.scriptNode = null;
    }
    if (this.sourceNode) {
      try {
        this.sourceNode.disconnect();
      } catch {
        // Ignore source disconnect
      }
      this.sourceNode = null;
    }
    if (this.zeroGainNode) {
      try {
        this.zeroGainNode.disconnect();
      } catch {
        // Ignore gain disconnect
      }
      this.zeroGainNode = null;
    }
    if (this.audioCtx) {
      const ctx = this.audioCtx;
      this.audioCtx = null;
      try {
        if (ctx.state !== 'closed') {
          void ctx.close().catch(() => {});
        }
      } catch {
        // Ignore close error
      }
    }
    if (this.mediaStream) {
      this.mediaStream.getTracks().forEach((t) => t.stop());
      this.mediaStream = null;
    }
    this.cleanupRecognizer();

    if (!this.destroyed) {
      this.callbacks.onTelemetryChanged({
        isListening: false,
        isSpeechActive: false,
        isPlaybackGuarded: false,
        inferenceLatencyMs: 0,
      });
    }
  }

  destroy(): void {
    this.destroyed = true;
    this.stop();
    if (this.model) {
      try {
        this.model.terminate();
      } catch {
        // Ignore terminate errors
      }
      this.model = null;
    }
    this.loadedArchiveSize = 0;
  }
}
