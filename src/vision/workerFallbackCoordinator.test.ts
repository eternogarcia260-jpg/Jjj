import test from 'node:test';
import assert from 'node:assert/strict';
import {
  WorkerFallbackCoordinator,
  type WorkerRecoveryContext,
} from './workerFallbackCoordinator';
import { WebHandLandmarkerEngine, type MainEngineStatus } from './webHandLandmarker';

test('WorkerFallbackCoordinator disposes dead worker and transitions silently when main-thread fallback succeeds', async () => {
  const coordinator = new WorkerFallbackCoordinator();
  const events: string[] = [];

  const ctx: WorkerRecoveryContext = {
    isActiveAndValid: () => true,
    disableWorker: () => events.push('disable_worker'),
    disposeWorker: () => events.push('dispose_worker'),
    initMainEngine: async (preferCpu) => {
      events.push(`init_main:cpu=${preferCpu}`);
      return true;
    },
    getMainEngineError: () => null,
    onFallbackError: (msg) => events.push(`error:${msg}`),
    onFallbackRecovered: () => events.push('recovered'),
  };

  const ok = await coordinator.recoverFromWorkerFailure(ctx, {
    workerError: 'Synthetic runtime crash',
    preferCpu: true,
  });

  assert.equal(ok, true);
  assert.deepEqual(events, [
    'disable_worker',
    'dispose_worker',
    'init_main:cpu=true',
    'recovered',
  ]);
  assert.equal(coordinator.isRecovering(), false);
});

test('WorkerFallbackCoordinator coalesces concurrent crashes and surfaces error only if main-thread fallback also fails', async () => {
  const coordinator = new WorkerFallbackCoordinator();
  const events: string[] = [];
  let resolveInit!: (ok: boolean) => void;
  let initCalls = 0;

  const ctx: WorkerRecoveryContext = {
    isActiveAndValid: () => true,
    disableWorker: () => events.push('disable_worker'),
    disposeWorker: () => events.push('dispose_worker'),
    initMainEngine: () => {
      initCalls += 1;
      return new Promise<boolean>((resolve) => {
        resolveInit = resolve;
      });
    },
    getMainEngineError: () => 'WebAssembly fallback failed',
    onFallbackError: (msg) => events.push(`error:${msg}`),
  };

  const p1 = coordinator.recoverFromWorkerFailure(ctx, { workerError: 'Worker crash 1' });
  const p2 = coordinator.recoverFromWorkerFailure(ctx, { workerError: 'Worker crash 2' });

  assert.equal(p1, p2);
  assert.equal(initCalls, 1);
  assert.equal(coordinator.isRecovering(), true);

  resolveInit(false);
  const results = await Promise.all([p1, p2]);
  assert.deepEqual(results, [false, false]);
  assert.equal(coordinator.isRecovering(), false);
  assert.deepEqual(events, [
    'disable_worker',
    'dispose_worker',
    'error:WebAssembly fallback failed',
  ]);
});

test('WorkerFallbackCoordinator skips callbacks when controller unmounts during recovery', async () => {
  const coordinator = new WorkerFallbackCoordinator();
  const events: string[] = [];
  let active = true;
  let resolveInit!: (ok: boolean) => void;

  const ctx: WorkerRecoveryContext = {
    isActiveAndValid: () => active,
    disableWorker: () => events.push('disable_worker'),
    disposeWorker: () => events.push('dispose_worker'),
    initMainEngine: () =>
      new Promise<boolean>((resolve) => {
        resolveInit = resolve;
      }),
    getMainEngineError: () => 'Should not surface after unmount',
    onFallbackError: (msg) => events.push(`error:${msg}`),
    onFallbackRecovered: () => events.push('recovered'),
  };

  const recovery = coordinator.recoverFromWorkerFailure(ctx);
  active = false;
  resolveInit(false);
  assert.equal(await recovery, false);
  assert.deepEqual(events, ['disable_worker', 'dispose_worker']);
});

test('WebHandLandmarkerEngine notifies statusListener on GPU fallback failure and repeated CPU detect failures', async () => {
  const engine = new WebHandLandmarkerEngine();
  const statuses: MainEngineStatus[] = [];
  engine.setStatusListener((s) => statuses.push(s));

  let closedGpu = false;
  let closedCpu = false;

  const internals = engine as unknown as {
    handLandmarker: { detectForVideo: () => never; close: () => void } | null;
    activeDelegate: 'GPU' | 'CPU';
    ensureDetectorInitialized: () => Promise<boolean>;
    lastErrorMessage: string | null;
  };

  internals.handLandmarker = {
    detectForVideo: () => {
      throw new Error('Synthetic GPU GL error');
    },
    close: () => {
      closedGpu = true;
    },
  };
  internals.activeDelegate = 'GPU';
  internals.ensureDetectorInitialized = async () => {
    internals.lastErrorMessage = 'CPU fallback init failed';
    return false;
  };

  const mockVideo = {
    readyState: 4,
    videoWidth: 640,
    videoHeight: 480,
  } as unknown as HTMLVideoElement;

  assert.equal(engine.detectVideoFrame(mockVideo, 100, true), null);
  assert.equal(engine.detectVideoFrame(mockVideo, 120, true), null);
  await Promise.resolve();
  await Promise.resolve();

  assert.equal(closedGpu, true);
  assert.deepEqual(statuses, [
    { status: 'reinitializing', delegate: 'CPU' },
    { status: 'error', error: 'CPU fallback init failed' },
  ]);

  // Repeated CPU detect errors attempt single recovery then emit terminal error
  statuses.length = 0;
  let cpuInits = 0;
  internals.activeDelegate = 'CPU';
  internals.ensureDetectorInitialized = async () => {
    cpuInits += 1;
    internals.activeDelegate = 'CPU';
    internals.handLandmarker = {
      detectForVideo: () => {
        throw new Error('Synthetic CPU boom');
      },
      close: () => {
        closedCpu = true;
      },
    };
    return true;
  };
  internals.handLandmarker = {
    detectForVideo: () => {
      throw new Error('Synthetic CPU boom');
    },
    close: () => {
      closedCpu = true;
    },
  };

  for (let i = 0; i < 5; i += 1) {
    engine.detectVideoFrame(mockVideo, 200 + i * 20, true);
  }
  await Promise.resolve();
  await Promise.resolve();
  assert.equal(closedCpu, true);
  assert.equal(cpuInits, 1);

  for (let i = 0; i < 5; i += 1) {
    engine.detectVideoFrame(mockVideo, 400 + i * 20, true);
  }
  const lastStatus = statuses[statuses.length - 1];
  assert.equal(lastStatus?.status, 'error');
  assert.ok(lastStatus?.error?.includes('falló repetidamente'));

  engine.close();
});

test('WebHandLandmarkerEngine.releaseInMemoryBuffersIfCached retains model bytes when Cache Storage lacks a valid copy', async () => {
  const engine = new WebHandLandmarkerEngine();
  const fakeTask = new Uint8Array(110_000);
  const nameBytes = Buffer.from('hand.tflite', 'utf8');
  const tfliteSize = 102_000;
  const lfhSize = 30 + nameBytes.length;
  const cdOffset = lfhSize + tfliteSize;
  const cdSize = 46 + nameBytes.length;
  const view = new DataView(fakeTask.buffer);
  view.setUint32(0, 0x04034b50, true);
  view.setUint16(8, 0, true);
  view.setUint32(18, tfliteSize, true);
  view.setUint32(22, tfliteSize, true);
  view.setUint16(26, nameBytes.length, true);
  fakeTask.set(nameBytes, 30);
  fakeTask.set([0x18, 0x00, 0x00, 0x00, 0x54, 0x46, 0x4c, 0x33], lfhSize);
  view.setUint32(cdOffset, 0x02014b50, true);
  view.setUint16(cdOffset + 10, 0, true);
  view.setUint32(cdOffset + 20, tfliteSize, true);
  view.setUint32(cdOffset + 24, tfliteSize, true);
  view.setUint16(cdOffset + 28, nameBytes.length, true);
  view.setUint32(cdOffset + 42, 0, true);
  fakeTask.set(nameBytes, cdOffset + 46);
  const eocdOffset = cdOffset + cdSize;
  view.setUint32(eocdOffset, 0x06054b50, true);
  view.setUint16(eocdOffset + 8, 1, true);
  view.setUint16(eocdOffset + 10, 1, true);
  view.setUint32(eocdOffset + 12, cdSize, true);
  view.setUint32(eocdOffset + 16, cdOffset, true);
  const exactBytes = fakeTask.slice(0, eocdOffset + 22);

  (engine as unknown as { cachedModelBytes: Uint8Array | null }).cachedModelBytes = exactBytes;

  // 1. No Cache Storage -> keeps in-memory buffer for main-thread fallback
  assert.equal(await engine.releaseInMemoryBuffersIfCached(null), false);
  assert.ok(engine.getCachedModelBytes() !== null);

  // 2. Empty Cache Storage (e.g. quota skipped write) -> keeps in-memory buffer
  const emptyStorage = {
    open: async () => ({
      match: async () => undefined,
      put: async () => {},
    }),
  };
  assert.equal(await engine.releaseInMemoryBuffersIfCached(emptyStorage), false);
  assert.ok(engine.getCachedModelBytes() !== null);

  // 3. Valid persisted copy in Cache Storage -> safely releases main-thread copy
  const validStorage = {
    open: async () => ({
      match: async () => new Response(exactBytes),
      put: async () => {},
    }),
  };
  assert.equal(await engine.releaseInMemoryBuffersIfCached(validStorage), true);
  assert.equal(engine.getCachedModelBytes(), null);

  engine.close();
});

test('WorkerFallbackCoordinator.reset() cancels stale in-flight recovery and suppresses stale callbacks', async () => {
  const coordinator = new WorkerFallbackCoordinator();
  const events: string[] = [];
  let resolveStaleInit!: (ok: boolean) => void;

  const stalePromise = coordinator.recoverFromWorkerFailure(
    {
      isActiveAndValid: () => true,
      disableWorker: () => events.push('stale_disable'),
      disposeWorker: () => events.push('stale_dispose'),
      initMainEngine: () =>
        new Promise<boolean>((resolve) => {
          resolveStaleInit = resolve;
        }),
      getMainEngineError: () => 'Stale failure',
      onFallbackError: (msg) => events.push(`stale_error:${msg}`),
      onFallbackRecovered: () => events.push('stale_recovered'),
    },
    { workerError: 'Stale error' },
  );

  // Explicit reset invalidates the in-flight generation before it finishes
  coordinator.reset();
  assert.equal(coordinator.isRecovering(), false);

  // Subsequent recovery runs cleanly with the new generation
  const freshOk = await coordinator.recoverFromWorkerFailure({
    isActiveAndValid: () => true,
    disableWorker: () => events.push('fresh_disable'),
    disposeWorker: () => events.push('fresh_dispose'),
    initMainEngine: async () => {
      events.push('fresh_init');
      return true;
    },
    getMainEngineError: () => null,
    onFallbackError: (msg) => events.push(`fresh_error:${msg}`),
    onFallbackRecovered: () => events.push('fresh_recovered'),
  });
  assert.equal(freshOk, true);

  resolveStaleInit(true);
  assert.equal(await stalePromise, false);
  assert.deepEqual(events, [
    'stale_disable',
    'stale_dispose',
    'fresh_disable',
    'fresh_dispose',
    'fresh_init',
    'fresh_recovered',
  ]);
});


