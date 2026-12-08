import type {
  HandLandmarkerWorkerRequest,
  HandLandmarkerWorkerResponse,
  WorkerDetectResponse,
  WorkerInitResponse,
  WorkerStatusResponse,
} from './handLandmarker.worker';

export interface WorkerPortLike {
  postMessage(message: HandLandmarkerWorkerRequest, transfer?: Transferable[]): void;
  terminate(): void;
  addEventListener(type: 'message' | 'error', listener: (ev: MessageEvent | ErrorEvent) => void): void;
  removeEventListener(type: 'message' | 'error', listener: (ev: MessageEvent | ErrorEvent) => void): void;
}

export type WorkerFactory = () => WorkerPortLike;

export function supportsOffscreenHandWorker(): boolean {
  return (
    typeof Worker !== 'undefined' &&
    typeof createImageBitmap === 'function' &&
    typeof OffscreenCanvas !== 'undefined'
  );
}

const DEFAULT_IN_FLIGHT_STALL_MS = 1800;
const CPU_IN_FLIGHT_STALL_FLOOR_MS = 3200;
const WARMUP_STALL_BONUS_MS = 2200;
const MAX_ADAPTIVE_STALL_MS = 7000;
const DEFAULT_INIT_TIMEOUT_MS = 15000;
const DEFAULT_REINIT_TIMEOUT_MS = 8000;

/**
 * Coordinates lifecycle, strict max-1 in-flight frame backpressure, monotonic timestamps,
 * init timeout, stall termination & recovery, and clean teardown for `handLandmarker.worker.ts`.
 */
export class WorkerHandLandmarkerClient {
  private worker: WorkerPortLike | null = null;
  private readonly workerFactory: WorkerFactory;
  private ready = false;
  private reinitializing = false;
  private disposed = false;
  private nextRequestId = 1;
  private nextFrameId = 1;
  private inFlightFrameId: number | null = null;
  private inFlightStartedAtMs = 0;
  private inFlightSubmittedPerfMs = 0;
  private lastCompletedFrameAgeMs = 0;
  private pendingInitRequestId: number | null = null;
  private pendingInitResolve: ((ok: boolean) => void) | null = null;
  private pendingInitPromise: Promise<boolean> | null = null;
  private initTimeoutTimer: ReturnType<typeof setTimeout> | null = null;
  private reinitTimeoutTimer: ReturnType<typeof setTimeout> | null = null;
  private pendingFrameResolve: ((res: WorkerDetectResponse | null) => void) | null = null;
  private lastSubmittedTimestampMs = 0;
  private lastErrorMessage: string | null = null;
  private activeDelegate: 'GPU' | 'CPU' | null = null;
  private lastInferenceLatencyMs = 0;
  private ewmaLatencyMs = 0;
  private warmupFramesRemaining = 3;
  private stallCount = 0;
  private droppedFramesCount = 0;
  private readonly customStallTimeoutMs: number | null;
  private readonly initTimeoutMs: number;
  private readonly reinitTimeoutMs: number;
  private frameListener: ((res: WorkerDetectResponse) => void) | null = null;
  private statusListener: ((status: WorkerStatusResponse) => void) | null = null;

  constructor(
    workerFactory?: WorkerFactory,
    options?: { stallTimeoutMs?: number; initTimeoutMs?: number; reinitTimeoutMs?: number },
  ) {
    this.workerFactory =
      workerFactory ??
      (() =>
        new Worker(new URL('./handLandmarker.worker.ts', import.meta.url), {
          type: 'module',
        }) as unknown as WorkerPortLike);
    this.customStallTimeoutMs = options?.stallTimeoutMs ?? null;
    this.initTimeoutMs = options?.initTimeoutMs ?? DEFAULT_INIT_TIMEOUT_MS;
    this.reinitTimeoutMs = options?.reinitTimeoutMs ?? DEFAULT_REINIT_TIMEOUT_MS;
  }

  private clearInitTimeout(): void {
    if (this.initTimeoutTimer !== null) {
      clearTimeout(this.initTimeoutTimer);
      this.initTimeoutTimer = null;
    }
  }

  private clearReinitTimeout(): void {
    if (this.reinitTimeoutTimer !== null) {
      clearTimeout(this.reinitTimeoutTimer);
      this.reinitTimeoutTimer = null;
    }
  }

  private startReinitTimeout(): void {
    this.clearReinitTimeout();
    this.reinitTimeoutTimer = setTimeout(() => {
      this.reinitTimeoutTimer = null;
      if (!this.disposed && !this.ready && this.worker !== null) {
        this.stallCount += 1;
        this.terminateActiveWorker(
          'Tiempo de espera agotado al reinicializar el Worker de visión',
          true,
        );
      }
    }, this.reinitTimeoutMs);
  }

  private terminateActiveWorker(errorMessage: string, notifyStatus: boolean): void {
    this.clearInitTimeout();
    this.clearReinitTimeout();
    this.lastErrorMessage = errorMessage;
    this.ready = false;
    this.reinitializing = false;
    this.inFlightFrameId = null;
    this.inFlightStartedAtMs = 0;
    this.inFlightSubmittedPerfMs = 0;
    this.lastCompletedFrameAgeMs = 0;

    const initResolve = this.pendingInitResolve;
    this.pendingInitResolve = null;
    this.pendingInitRequestId = null;
    this.pendingInitPromise = null;

    const frameResolve = this.pendingFrameResolve;
    this.pendingFrameResolve = null;

    const deadWorker = this.worker;
    this.worker = null;
    if (deadWorker) {
      deadWorker.removeEventListener('message', this.handleMessage);
      deadWorker.removeEventListener('error', this.handleError);
      try {
        deadWorker.terminate();
      } catch {
        // Ignore terminate error on dead worker
      }
    }

    initResolve?.(false);
    frameResolve?.(null);

    if (notifyStatus && !this.disposed) {
      this.statusListener?.({
        type: 'status',
        status: 'error',
        error: errorMessage,
      });
    }
  }

  private readonly handleMessage = (ev: MessageEvent | ErrorEvent): void => {
    if (!('data' in ev)) return;
    const msg = ev.data as HandLandmarkerWorkerResponse | undefined;
    if (!msg) return;

    if (msg.type === 'init_result') {
      const initMsg = msg as WorkerInitResponse;
      if (this.pendingInitRequestId === initMsg.requestId && this.pendingInitResolve) {
        this.clearInitTimeout();
        const resolve = this.pendingInitResolve;
        this.pendingInitResolve = null;
        this.pendingInitRequestId = null;
        this.pendingInitPromise = null;
        this.ready = initMsg.ok && !this.disposed;
        this.reinitializing = false;
        this.activeDelegate = initMsg.ok ? initMsg.delegate ?? this.activeDelegate : null;
        if (initMsg.ok) {
          this.warmupFramesRemaining = 3;
          this.ewmaLatencyMs = 0;
        }
        this.lastErrorMessage = initMsg.ok ? null : initMsg.error ?? 'Error inicializando Worker';
        resolve(this.ready);
      }
      return;
    }

    if (msg.type === 'status') {
      const statusMsg = msg as WorkerStatusResponse;
      if (this.disposed) return;
      if (statusMsg.delegate) {
        this.activeDelegate = statusMsg.delegate;
      }
      if (statusMsg.status === 'reinitializing') {
        this.ready = false;
        this.reinitializing = true;
        this.warmupFramesRemaining = 3;
        this.startReinitTimeout();
      } else if (statusMsg.status === 'ready') {
        this.clearReinitTimeout();
        this.reinitializing = false;
        this.ready = this.worker !== null;
        this.lastErrorMessage = null;
        this.warmupFramesRemaining = 3;
      } else if (statusMsg.status === 'error') {
        this.clearReinitTimeout();
        this.reinitializing = false;
        this.ready = false;
        this.lastErrorMessage = statusMsg.error ?? 'Error reinicializando Worker de visión';
      }
      this.statusListener?.(statusMsg);
      return;
    }

    if (msg.type === 'detect_result') {
      const detectMsg = msg as WorkerDetectResponse;
      if (detectMsg.delegate) {
        this.activeDelegate = detectMsg.delegate;
      }
      if (typeof detectMsg.inferenceLatencyMs === 'number' && Number.isFinite(detectMsg.inferenceLatencyMs)) {
        const latency = Math.max(0, detectMsg.inferenceLatencyMs);
        this.lastInferenceLatencyMs = latency;
        this.ewmaLatencyMs =
          this.ewmaLatencyMs === 0 ? latency : this.ewmaLatencyMs * 0.8 + latency * 0.2;
      }
      const expected = this.inFlightFrameId;
      // Reject late stale responses whose frameId was already cleared by timeout/reset
      if (expected !== null && detectMsg.frameId === expected) {
        this.inFlightFrameId = null;
        this.inFlightStartedAtMs = 0;
        this.lastCompletedFrameAgeMs =
          this.inFlightSubmittedPerfMs > 0
            ? Math.max(0, performance.now() - this.inFlightSubmittedPerfMs)
            : 0;
        this.inFlightSubmittedPerfMs = 0;
        if (this.warmupFramesRemaining > 0) {
          this.warmupFramesRemaining -= 1;
        }
        const resolve = this.pendingFrameResolve;
        this.pendingFrameResolve = null;
        if (!this.disposed) {
          this.frameListener?.(detectMsg);
        }
        resolve?.(this.disposed ? null : detectMsg);
      }
    }
  };

  private readonly handleError = (ev: MessageEvent | ErrorEvent): void => {
    const message = 'message' in ev && ev.message ? ev.message : 'Error interno en Worker de visión';
    this.terminateActiveWorker(message, true);
  };

  setFrameListener(listener: ((res: WorkerDetectResponse) => void) | null): void {
    this.frameListener = listener;
  }

  setStatusListener(listener: ((status: WorkerStatusResponse) => void) | null): void {
    this.statusListener = listener;
  }

  isReady(): boolean {
    return this.ready && !this.disposed && this.worker !== null;
  }

  isReinitializing(): boolean {
    return this.reinitializing && !this.disposed && this.worker !== null;
  }

  getEffectiveStallTimeoutMs(): number {
    if (this.customStallTimeoutMs !== null) {
      return this.customStallTimeoutMs;
    }
    const floorMs =
      this.activeDelegate === 'CPU' ? CPU_IN_FLIGHT_STALL_FLOOR_MS : DEFAULT_IN_FLIGHT_STALL_MS;
    const warmupBonusMs = this.warmupFramesRemaining > 0 ? WARMUP_STALL_BONUS_MS : 0;
    const adaptiveHeadroom = Math.round(this.ewmaLatencyMs * 4 + 1200);
    return Math.min(MAX_ADAPTIVE_STALL_MS, Math.max(floorMs, adaptiveHeadroom + warmupBonusMs));
  }

  isInFlight(nowMs: number = performance.now()): boolean {
    if (this.inFlightFrameId === null) return false;
    if (this.inFlightStartedAtMs > 0 && nowMs - this.inFlightStartedAtMs > this.getEffectiveStallTimeoutMs()) {
      // Terminate stalled worker immediately so queued frames cannot pile up and fallback activates
      this.stallCount += 1;
      this.terminateActiveWorker(
        'Tiempo de espera agotado en análisis de Worker de visión',
        true,
      );
      return false;
    }
    return true;
  }

  recordExternalFrameDrop(): void {
    this.droppedFramesCount += 1;
  }

  getActiveDelegate(): 'GPU' | 'CPU' | null {
    return this.activeDelegate;
  }

  getLastInferenceLatencyMs(): number {
    return this.lastInferenceLatencyMs;
  }

  getLastCompletedFrameAgeMs(): number {
    return this.lastCompletedFrameAgeMs;
  }

  getStallCount(): number {
    return this.stallCount;
  }

  getDroppedFramesCount(): number {
    return this.droppedFramesCount;
  }

  getLastErrorMessage(): string | null {
    return this.lastErrorMessage;
  }

  init(params: {
    modelBytes: Uint8Array;
    wasmJsBytes?: Uint8Array | null;
    wasmBytes?: Uint8Array | null;
    origin?: string;
    numHands?: number;
  }): Promise<boolean> {
    if (this.disposed) return Promise.resolve(false);
    if (this.ready && this.worker) return Promise.resolve(true);
    if (this.pendingInitPromise) return this.pendingInitPromise;

    try {
      if (!this.worker) {
        this.worker = this.workerFactory();
        this.worker.addEventListener('message', this.handleMessage);
        this.worker.addEventListener('error', this.handleError);
      }
    } catch (err) {
      this.lastErrorMessage = err instanceof Error ? err.message : 'Worker no disponible';
      this.ready = false;
      return Promise.resolve(false);
    }

    const requestId = this.nextRequestId++;
    this.pendingInitRequestId = requestId;

    const modelCopy = params.modelBytes.slice().buffer;
    const wasmJsCopy = params.wasmJsBytes ? params.wasmJsBytes.slice().buffer : undefined;
    const wasmCopy = params.wasmBytes ? params.wasmBytes.slice().buffer : undefined;
    const transfers: Transferable[] = [modelCopy];
    if (wasmJsCopy) transfers.push(wasmJsCopy);
    if (wasmCopy) transfers.push(wasmCopy);

    const initPromise = new Promise<boolean>((resolve) => {
      this.pendingInitResolve = resolve;
      this.clearInitTimeout();
      this.initTimeoutTimer = setTimeout(() => {
        if (this.pendingInitRequestId === requestId && !this.disposed) {
          this.stallCount += 1;
          this.terminateActiveWorker(
            'Tiempo de espera agotado al iniciar el Worker de visión',
            true,
          );
        }
      }, this.initTimeoutMs);
      try {
        this.worker!.postMessage(
          {
            type: 'init',
            requestId,
            modelBytes: modelCopy,
            wasmJsBytes: wasmJsCopy,
            wasmBytes: wasmCopy,
            origin: params.origin,
            numHands: params.numHands ?? 1,
          },
          transfers,
        );
      } catch (err) {
        this.clearInitTimeout();
        this.pendingInitResolve = null;
        this.pendingInitRequestId = null;
        this.pendingInitPromise = null;
        this.lastErrorMessage = err instanceof Error ? err.message : 'No se pudo iniciar Worker';
        this.ready = false;
        resolve(false);
      }
    });
    if (this.pendingInitResolve) {
      this.pendingInitPromise = initPromise;
    }
    return initPromise;
  }

  submitBitmapFrame(params: {
    bitmap: ImageBitmap;
    nowMs: number;
    mirrorHorizontal: boolean;
    enableAirPush: boolean;
    frameWidth: number;
    frameHeight: number;
  }): Promise<WorkerDetectResponse | null> | null {
    if (!this.isReady() || this.isInFlight(params.nowMs)) {
      this.droppedFramesCount += 1;
      try {
        params.bitmap.close();
      } catch {
        // Already closed or invalid
      }
      return null;
    }

    const rawMs = Math.max(1, Math.round(params.nowMs));
    const monotonicMs =
      rawMs > this.lastSubmittedTimestampMs ? rawMs : this.lastSubmittedTimestampMs + 1;
    this.lastSubmittedTimestampMs = monotonicMs;

    const frameId = this.nextFrameId++;
    this.inFlightFrameId = frameId;
    this.inFlightStartedAtMs = params.nowMs;
    this.inFlightSubmittedPerfMs = performance.now();

    return new Promise<WorkerDetectResponse | null>((resolve) => {
      this.pendingFrameResolve = resolve;
      try {
        this.worker!.postMessage(
          {
            type: 'detect',
            frameId,
            bitmap: params.bitmap,
            nowMs: monotonicMs,
            mirrorHorizontal: params.mirrorHorizontal,
            enableAirPush: params.enableAirPush,
            frameWidth: params.frameWidth,
            frameHeight: params.frameHeight,
          },
          [params.bitmap as unknown as Transferable],
        );
      } catch {
        this.inFlightFrameId = null;
        this.inFlightStartedAtMs = 0;
        this.inFlightSubmittedPerfMs = 0;
        this.pendingFrameResolve = null;
        try {
          params.bitmap.close();
        } catch {
          // Ignore close error
        }
        resolve(null);
      }
    });
  }

  reset(): void {
    this.reinitializing = false;
    this.inFlightFrameId = null;
    this.inFlightStartedAtMs = 0;
    this.inFlightSubmittedPerfMs = 0;
    this.lastCompletedFrameAgeMs = 0;
    this.lastSubmittedTimestampMs = 0;
    const staleResolve = this.pendingFrameResolve;
    this.pendingFrameResolve = null;
    staleResolve?.(null);
    try {
      this.worker?.postMessage({ type: 'reset' });
    } catch {
      // Ignore reset error if worker terminated
    }
  }

  dispose(): void {
    if (this.disposed) return;
    this.disposed = true;
    this.clearInitTimeout();
    this.clearReinitTimeout();
    this.ready = false;
    this.reinitializing = false;
    this.inFlightFrameId = null;
    this.inFlightStartedAtMs = 0;
    this.inFlightSubmittedPerfMs = 0;
    this.lastCompletedFrameAgeMs = 0;
    this.frameListener = null;
    this.statusListener = null;

    const initResolve = this.pendingInitResolve;
    this.pendingInitResolve = null;
    this.pendingInitRequestId = null;
    this.pendingInitPromise = null;
    initResolve?.(false);

    const frameResolve = this.pendingFrameResolve;
    this.pendingFrameResolve = null;
    frameResolve?.(null);

    const worker = this.worker;
    this.worker = null;
    if (worker) {
      try {
        worker.postMessage({ type: 'dispose' });
      } catch {
        // Ignore postMessage on dead worker
      }
      worker.removeEventListener('message', this.handleMessage);
      worker.removeEventListener('error', this.handleError);
      try {
        worker.terminate();
      } catch {
        // Ignore terminate error
      }
    }
  }
}
