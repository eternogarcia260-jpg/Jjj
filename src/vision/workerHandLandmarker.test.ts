import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { HandLandmarker } from '@mediapipe/tasks-vision';
import type {
  HandLandmarkerWorkerRequest,
  HandLandmarkerWorkerResponse,
} from './handLandmarker.worker';
import {
  supportsOffscreenHandWorker,
  WorkerHandLandmarkerClient,
  type WorkerPortLike,
} from './workerHandLandmarkerClient';
import { WorkerFallbackCoordinator } from './workerFallbackCoordinator';
import {
  computeSha256Hex,
  fetchBytesResilient,
  OFFICIAL_WASM_BINARY_SHA256,
  OFFICIAL_WASM_LOADER_SHA256,
  readCachedWasmAssets,
  verifyWasmBinaryIntegrity,
  verifyWasmLoaderIntegrity,
  WASM_BIN_CACHE_KEY,
  WASM_CACHE_NAME,
  WASM_JS_CACHE_KEY,
  writeCachedWasmAssets,
} from './webHandLandmarker';

class MockBitmap {
  closed = false;
  width = 640;
  height = 480;
  close(): void {
    this.closed = true;
  }
}

class FakeWorkerPort implements WorkerPortLike {
  readonly messages: Array<{ msg: HandLandmarkerWorkerRequest; transfer?: Transferable[] }> = [];
  terminated = false;
  private readonly listeners = new Map<string, Set<(ev: MessageEvent | ErrorEvent) => void>>();

  postMessage(message: HandLandmarkerWorkerRequest, transfer?: Transferable[]): void {
    this.messages.push({ msg: message, transfer });
  }

  terminate(): void {
    this.terminated = true;
  }

  addEventListener(type: 'message' | 'error', listener: (ev: MessageEvent | ErrorEvent) => void): void {
    if (!this.listeners.has(type)) {
      this.listeners.set(type, new Set());
    }
    this.listeners.get(type)!.add(listener);
  }

  removeEventListener(
    type: 'message' | 'error',
    listener: (ev: MessageEvent | ErrorEvent) => void,
  ): void {
    this.listeners.get(type)?.delete(listener);
  }

  emitMessage(data: HandLandmarkerWorkerResponse): void {
    const ev = { data } as unknown as MessageEvent;
    this.listeners.get('message')?.forEach((fn) => fn(ev));
  }

  emitError(message: string): void {
    const ev = { message } as unknown as ErrorEvent;
    this.listeners.get('error')?.forEach((fn) => fn(ev));
  }
}

function buildValidSyntheticTaskBytes(fillByte = 0x18): Uint8Array {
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
  fakeTask.set([fillByte, 0x00, 0x00, 0x00, 0x54, 0x46, 0x4c, 0x33], lfhSize);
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
  return fakeTask.slice(0, eocdOffset + 22);
}

function buildValidSyntheticWasmPair(): { fakeJs: Uint8Array; fakeWasm: Uint8Array } {
  const fakeWasm = new Uint8Array(120_000);
  fakeWasm.set([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00], 0);
  const fakeJsText = 'var ModuleFactory = function() {};\n' + '// ' + 'x'.repeat(12_000);
  const fakeJs = new TextEncoder().encode(fakeJsText);
  return { fakeJs, fakeWasm };
}

test('WorkerHandLandmarkerClient enforces max-1 in-flight backpressure, tracks dropped frames, and keeps monotonic timestamps', async () => {
  const fakeWorker = new FakeWorkerPort();
  const client = new WorkerHandLandmarkerClient(() => fakeWorker, { stallTimeoutMs: 2500 });

  const initPromise = client.init({ modelBytes: new Uint8Array([1, 2, 3, 4]) });
  assert.equal(fakeWorker.messages.length, 1);
  assert.equal(fakeWorker.messages[0].msg.type, 'init');

  fakeWorker.emitMessage({
    type: 'init_result',
    requestId: fakeWorker.messages[0].msg.requestId,
    ok: true,
    delegate: 'GPU',
  });
  const initOk = await initPromise;
  assert.equal(initOk, true);
  assert.equal(client.isReady(), true);
  assert.equal(client.getActiveDelegate(), 'GPU');

  const bmp1 = new MockBitmap();
  const p1 = client.submitBitmapFrame({
    bitmap: bmp1 as unknown as ImageBitmap,
    nowMs: 100.4,
    mirrorHorizontal: true,
    enableAirPush: false,
    frameWidth: 640,
    frameHeight: 480,
  });
  assert.ok(p1 !== null);
  assert.equal(client.isInFlight(100.4), true);

  // Second frame while first is still in flight MUST be dropped and its bitmap closed immediately
  const bmp2 = new MockBitmap();
  const p2 = client.submitBitmapFrame({
    bitmap: bmp2 as unknown as ImageBitmap,
    nowMs: 116.2,
    mirrorHorizontal: true,
    enableAirPush: false,
    frameWidth: 640,
    frameHeight: 480,
  });
  assert.equal(p2, null);
  assert.equal(bmp2.closed, true);
  assert.equal(client.getDroppedFramesCount(), 1);
  assert.equal(fakeWorker.messages.length, 2);

  const detectReq1 = fakeWorker.messages[1].msg;
  assert.equal(detectReq1.type, 'detect');
  assert.equal(detectReq1.nowMs, 100);

  fakeWorker.emitMessage({
    type: 'detect_result',
    frameId: detectReq1.frameId,
    nowMs: detectReq1.nowMs,
    frameWidth: 640,
    frameHeight: 480,
    output: null,
    inferenceLatencyMs: 9.5,
    delegate: 'GPU',
  });
  const res1 = await p1;
  assert.ok(res1 !== null);
  assert.equal(client.isInFlight(120), false);
  assert.equal(client.getLastInferenceLatencyMs(), 9.5);

  // Out-of-order / equal timestamp increments strictly monotonically
  const bmp3 = new MockBitmap();
  const p3 = client.submitBitmapFrame({
    bitmap: bmp3 as unknown as ImageBitmap,
    nowMs: 90,
    mirrorHorizontal: true,
    enableAirPush: false,
    frameWidth: 640,
    frameHeight: 480,
  });
  assert.ok(p3 !== null);
  const detectReq2 = fakeWorker.messages[2].msg;
  assert.equal(detectReq2.type, 'detect');
  assert.equal(detectReq2.nowMs, 101);

  // Dispose posts dispose, terminates worker, resolves pending frame cleanly, and rejects further submits
  client.dispose();
  assert.equal(await p3, null);
  assert.equal(fakeWorker.terminated, true);
  assert.equal(client.isReady(), false);
  const lastMsg = fakeWorker.messages[fakeWorker.messages.length - 1].msg;
  assert.equal(lastMsg.type, 'dispose');

  const bmpAfterDispose = new MockBitmap();
  const p4 = client.submitBitmapFrame({
    bitmap: bmpAfterDispose as unknown as ImageBitmap,
    nowMs: 200,
    mirrorHorizontal: true,
    enableAirPush: false,
    frameWidth: 640,
    frameHeight: 480,
  });
  assert.equal(p4, null);
  assert.equal(bmpAfterDispose.closed, true);
});

test('WorkerHandLandmarkerClient terminates stalled or timing-out workers and triggers automatic fallback recovery', async () => {
  // 1. Worker error on init and runtime ErrorEvent
  const fakeWorker = new FakeWorkerPort();
  const client = new WorkerHandLandmarkerClient(() => fakeWorker, { stallTimeoutMs: 500 });
  const initErrors: string[] = [];
  client.setStatusListener((status) => {
    if (status.status === 'error' && status.error) {
      initErrors.push(status.error);
    }
  });

  const initPromise = client.init({ modelBytes: new Uint8Array([5, 6, 7, 8]) });
  fakeWorker.emitError('Synthetic worker init boom');
  const ok = await initPromise;
  assert.equal(ok, false);
  assert.equal(client.isReady(), false);
  assert.equal(fakeWorker.terminated, true);
  assert.equal(client.getLastErrorMessage(), 'Synthetic worker init boom');
  assert.deepEqual(initErrors, ['Synthetic worker init boom']);
  client.dispose();

  // 2. Runtime ErrorEvent terminates worker, clears in-flight, and notifies statusListener
  const runtimeWorker = new FakeWorkerPort();
  const runtimeClient = new WorkerHandLandmarkerClient(() => runtimeWorker, { stallTimeoutMs: 500 });
  const runtimeStatuses: Array<{ status: string; error?: string }> = [];
  runtimeClient.setStatusListener((s) => runtimeStatuses.push({ status: s.status, error: s.error }));

  const runtimeInit = runtimeClient.init({ modelBytes: new Uint8Array([1, 2, 3, 4]) });
  const runtimeInitMsg = runtimeWorker.messages[0].msg;
  if (runtimeInitMsg.type !== 'init') throw new Error('Expected init worker message');
  runtimeWorker.emitMessage({ type: 'init_result', requestId: runtimeInitMsg.requestId, ok: true });
  assert.equal(await runtimeInit, true);

  const activeBmp = new MockBitmap();
  const framePromise = runtimeClient.submitBitmapFrame({
    bitmap: activeBmp as unknown as ImageBitmap,
    nowMs: 500,
    mirrorHorizontal: true,
    enableAirPush: false,
    frameWidth: 640,
    frameHeight: 480,
  });
  runtimeWorker.emitError('Synthetic runtime WASM abort');
  assert.equal(await framePromise, null);
  assert.equal(runtimeClient.isReady(), false);
  assert.equal(runtimeWorker.terminated, true);
  assert.deepEqual(runtimeStatuses, [{ status: 'error', error: 'Synthetic runtime WASM abort' }]);
  runtimeClient.dispose();

  // 3. Init timeout terminates unresponsive worker and resolves false + emits error
  const hangingInitWorker = new FakeWorkerPort();
  const hangingInitClient = new WorkerHandLandmarkerClient(() => hangingInitWorker, {
    initTimeoutMs: 30,
  });
  const initTimeoutStatuses: string[] = [];
  hangingInitClient.setStatusListener((s) => initTimeoutStatuses.push(s.status));
  const hungOk = await hangingInitClient.init({ modelBytes: new Uint8Array([1, 2, 3]) });
  assert.equal(hungOk, false);
  assert.equal(hangingInitWorker.terminated, true);
  assert.equal(hangingInitClient.getStallCount(), 1);
  assert.deepEqual(initTimeoutStatuses, ['error']);
  hangingInitClient.dispose();

  // 4. Frame stall terminates dead worker, increments stallCount, and triggers WorkerFallbackCoordinator recovery
  const stalledWorker = new FakeWorkerPort();
  let currentClient: WorkerHandLandmarkerClient | null = new WorkerHandLandmarkerClient(
    () => stalledWorker,
    { stallTimeoutMs: 300 },
  );
  const coordinator = new WorkerFallbackCoordinator();
  let mainRecovered = false;
  let recoveryPromise: Promise<boolean> | null = null;
  const stallStatuses: string[] = [];
  currentClient.setStatusListener((s) => {
    stallStatuses.push(s.status);
    if (s.status === 'error') {
      recoveryPromise = coordinator.recoverFromWorkerFailure(
        {
          isActiveAndValid: () => true,
          disableWorker: () => {},
          disposeWorker: () => {
            currentClient?.dispose();
            currentClient = null;
          },
          initMainEngine: async () => {
            mainRecovered = true;
            return true;
          },
          getMainEngineError: () => null,
          onFallbackError: () => {},
        },
        { workerError: s.error },
      );
    }
  });

  const init2 = currentClient.init({ modelBytes: new Uint8Array([9, 10]) });
  const initMsg = stalledWorker.messages[0].msg;
  if (initMsg.type !== 'init') throw new Error('Expected init worker message');
  stalledWorker.emitMessage({ type: 'init_result', requestId: initMsg.requestId, ok: true });
  await init2;

  const stalledBmp = new MockBitmap();
  const stalledPromise = currentClient.submitBitmapFrame({
    bitmap: stalledBmp as unknown as ImageBitmap,
    nowMs: 1000,
    mirrorHorizontal: true,
    enableAirPush: false,
    frameWidth: 640,
    frameHeight: 480,
  });
  assert.equal(currentClient.isInFlight(1200), true);
  // Exceeding stallTimeoutMs terminates the worker and triggers recovery!
  assert.equal(currentClient.isInFlight(1400), false);
  assert.equal(stalledWorker.terminated, true);
  assert.equal(await stalledPromise, null);
  assert.deepEqual(stallStatuses, ['error']);
  assert.ok(recoveryPromise !== null);
  assert.equal(await recoveryPromise, true);
  assert.equal(mainRecovered, true);

  // Node test runtime lacks Worker/OffscreenCanvas unless browser exists
  assert.equal(typeof supportsOffscreenHandWorker(), 'boolean');
});

test('WorkerHandLandmarkerClient coalesces concurrent init() calls and supports retry after init failure', async () => {
  const fakeWorker = new FakeWorkerPort();
  const client = new WorkerHandLandmarkerClient(() => fakeWorker);

  const p1 = client.init({ modelBytes: new Uint8Array([1, 2, 3]) });
  const p2 = client.init({ modelBytes: new Uint8Array([1, 2, 3]) });

  assert.equal(p1, p2);
  assert.equal(fakeWorker.messages.length, 1);
  const firstReq = fakeWorker.messages[0].msg;
  if (firstReq.type !== 'init') throw new Error('Expected init message');

  fakeWorker.emitMessage({
    type: 'init_result',
    requestId: firstReq.requestId,
    ok: false,
    error: 'Synthetic GPU init failure',
  });
  assert.deepEqual(await Promise.all([p1, p2]), [false, false]);
  assert.equal(client.isReady(), false);

  const retry1 = client.init({ modelBytes: new Uint8Array([4, 5, 6]) });
  const retry2 = client.init({ modelBytes: new Uint8Array([4, 5, 6]) });
  assert.equal(retry1, retry2);
  assert.equal(fakeWorker.messages.length, 2);
  const secondReq = fakeWorker.messages[1].msg;
  if (secondReq.type !== 'init') throw new Error('Expected second init message');

  fakeWorker.emitMessage({
    type: 'init_result',
    requestId: secondReq.requestId,
    ok: true,
    delegate: 'CPU',
  });
  assert.deepEqual(await Promise.all([retry1, retry2]), [true, true]);
  assert.equal(client.isReady(), true);
  assert.equal(client.getActiveDelegate(), 'CPU');
  client.dispose();
});

test('WorkerHandLandmarkerClient handles reinitializing -> ready -> error transitions on live worker', async () => {
  const fakeWorker = new FakeWorkerPort();
  const client = new WorkerHandLandmarkerClient(() => fakeWorker, { stallTimeoutMs: 5000 });
  const receivedStatuses: string[] = [];
  client.setStatusListener((s) => receivedStatuses.push(s.status));

  const initPromise = client.init({ modelBytes: new Uint8Array([1, 2, 3, 4]) });
  const initReq = fakeWorker.messages[0].msg;
  if (initReq.type !== 'init') throw new Error('Expected init');
  fakeWorker.emitMessage({ type: 'init_result', requestId: initReq.requestId, ok: true, delegate: 'GPU' });
  await initPromise;

  // Late response matching wrong frameId is silently discarded
  const receivedFrames: number[] = [];
  client.setFrameListener((res) => receivedFrames.push(res.frameId));
  fakeWorker.emitMessage({
    type: 'detect_result',
    frameId: 999,
    nowMs: 1000,
    frameWidth: 640,
    frameHeight: 480,
    output: null,
  });
  assert.deepEqual(receivedFrames, []);

  // Status transition during GPU->CPU fallback toggles ready accurately
  fakeWorker.emitMessage({ type: 'status', status: 'reinitializing', delegate: 'CPU' });
  assert.equal(client.isReady(), false);
  fakeWorker.emitMessage({ type: 'status', status: 'ready', delegate: 'CPU' });
  assert.equal(client.isReady(), true);
  assert.equal(client.getActiveDelegate(), 'CPU');
  fakeWorker.emitMessage({ type: 'status', status: 'error', error: 'CPU init failed' });
  assert.equal(client.isReady(), false);
  assert.equal(client.getLastErrorMessage(), 'CPU init failed');
  assert.deepEqual(receivedStatuses, ['reinitializing', 'ready', 'error']);

  client.dispose();
});

test('Public WASM assets match pinned SHA-256 hashes and Cache API rejects tampered binaries', async () => {
  const publicDir = path.resolve(process.cwd(), 'public/wasm');
  const [diskJs, diskWasm] = await Promise.all([
    fs.readFile(path.join(publicDir, 'vision_wasm_internal.js')),
    fs.readFile(path.join(publicDir, 'vision_wasm_internal.wasm')),
  ]);

  assert.equal(await computeSha256Hex(diskJs), OFFICIAL_WASM_LOADER_SHA256);
  assert.equal(await computeSha256Hex(diskWasm), OFFICIAL_WASM_BINARY_SHA256);
  assert.equal(await verifyWasmLoaderIntegrity(diskJs), true);
  assert.equal(await verifyWasmBinaryIntegrity(diskWasm), true);

  // Tampering a single byte must fail SHA-256 verification and purge Cache Storage entries
  const tamperedWasm = new Uint8Array(diskWasm);
  tamperedWasm[128] ^= 0xff;
  assert.equal(await verifyWasmBinaryIntegrity(tamperedWasm), false);

  const cacheMap = new Map<string, Response>();
  const deletedKeys: string[] = [];
  const mockStorage = {
    async open(cacheName: string) {
      assert.equal(cacheName, WASM_CACHE_NAME);
      return {
        async match(key: string) {
          return cacheMap.get(key)?.clone();
        },
        async put(key: string, response: Response) {
          cacheMap.set(key, response);
        },
        async delete(key: string) {
          deletedKeys.push(key);
          return cacheMap.delete(key);
        },
      };
    },
  };

  // Valid round-trip with matching explicit SHA-256
  const { fakeJs, fakeWasm } = buildValidSyntheticWasmPair();
  const [fakeJsSha, fakeWasmSha] = await Promise.all([
    computeSha256Hex(fakeJs),
    computeSha256Hex(fakeWasm),
  ]);
  const saved = await writeCachedWasmAssets(fakeJs, fakeWasm, mockStorage);
  assert.equal(saved, true);

  const restored = await readCachedWasmAssets(mockStorage, {
    expectedJsSha256: fakeJsSha,
    expectedWasmSha256: fakeWasmSha,
  });
  assert.ok(restored.wasmBytes);
  assert.ok(restored.wasmJsBytes);

  // Reading with pinned official SHA-256 rejects non-matching synthetic cache and deletes poisoned keys
  const rejected = await readCachedWasmAssets(mockStorage);
  assert.equal(rejected.wasmBytes, null);
  assert.equal(rejected.wasmJsBytes, null);
  assert.ok(deletedKeys.includes(WASM_BIN_CACHE_KEY));
  assert.ok(deletedKeys.includes(WASM_JS_CACHE_KEY));
});

test('fetchBytesResilient enforces SHA-256 integrity and aborts stalled fetches cleanly', async () => {
  const originalFetch = globalThis.fetch;
  try {
    const { fakeWasm } = buildValidSyntheticWasmPair();
    const expectedSha = await computeSha256Hex(fakeWasm);
    const tampered = new Uint8Array(fakeWasm);
    tampered[200] ^= 0xaa;

    // 1. Mismatched SHA-256 fails all retries and returns null
    globalThis.fetch = (async () =>
      new Response(tampered.slice().buffer, {
        status: 200,
        headers: { 'Content-Type': 'application/wasm' },
      })) as typeof fetch;
    const mismatchRes = await fetchBytesResilient(
      'https://example.invalid/wasm/vision_wasm_internal.wasm',
      () => true,
      { expectedSha256: expectedSha, timeoutMs: 200 },
    );
    assert.equal(mismatchRes, null);

    // 2. Hung fetch aborts cleanly when timeoutMs expires
    let abortObserved = false;
    globalThis.fetch = ((_url: RequestInfo | URL, init?: RequestInit) =>
      new Promise<Response>((_resolve, reject) => {
        init?.signal?.addEventListener(
          'abort',
          () => {
            abortObserved = true;
            reject(new DOMException('Aborted', 'AbortError'));
          },
          { once: true },
        );
      })) as typeof fetch;
    const timeoutRes = await fetchBytesResilient(
      'https://example.invalid/wasm/hung.wasm',
      () => true,
      { timeoutMs: 25 },
    );
    assert.equal(timeoutRes, null);
    assert.equal(abortObserved, true);
  } finally {
    globalThis.fetch = originalFetch;
  }
});

test('handLandmarker.worker real module integration handles GPU->CPU fallback, latency telemetry, and terminal CPU error recovery', async () => {
  const originalSelf = (globalThis as { self?: unknown }).self;
  const originalCreateObjectURL = URL.createObjectURL;
  const originalRevokeObjectURL = URL.revokeObjectURL;
  const originalCreateFromOptions = HandLandmarker.createFromOptions;
  const originalFetch = globalThis.fetch;

  const postedMessages: HandLandmarkerWorkerResponse[] = [];
  const listeners = new Map<string, Array<(ev: MessageEvent) => void>>();
  const fakeSelf = {
    location: { origin: 'https://localhost:3000' },
    addEventListener(type: string, cb: (ev: MessageEvent) => void) {
      const list = listeners.get(type) ?? [];
      list.push(cb);
      listeners.set(type, list);
    },
    postMessage(msg: HandLandmarkerWorkerResponse) {
      postedMessages.push(msg);
    },
  };

  (globalThis as { self?: unknown }).self = fakeSelf;
  URL.createObjectURL = ((blob: Blob) => {
    if (blob.type === 'text/javascript') {
      const esm = 'const ModuleFactory = function() {}; export default ModuleFactory;';
      return `data:text/javascript;base64,${Buffer.from(esm, 'utf8').toString('base64')}`;
    }
    return 'blob:synthetic-wasm';
  }) as typeof URL.createObjectURL;
  URL.revokeObjectURL = () => {};

  const publicDir = path.resolve(process.cwd(), 'public/wasm');
  const [diskJs, diskWasm] = await Promise.all([
    fs.readFile(path.join(publicDir, 'vision_wasm_internal.js')),
    fs.readFile(path.join(publicDir, 'vision_wasm_internal.wasm')),
  ]);

  let mode: 'gpu_fail_init' | 'gpu_runtime_throw' | 'cpu_healthy' | 'cpu_always_throw' =
    'gpu_fail_init';
  let closedInstances = 0;
  let detectCalls = 0;

  HandLandmarker.createFromOptions = (async (_fileset, options) => {
    const delegate = options?.baseOptions?.delegate;
    if (delegate === 'GPU' && mode === 'gpu_fail_init') {
      throw new Error('Synthetic GPU unsupported');
    }
    if (delegate === 'GPU') {
      return {
        detectForVideo: () => {
          detectCalls += 1;
          throw new Error('Synthetic GPU runtime failure');
        },
        close: () => {
          closedInstances += 1;
        },
      } as unknown as HandLandmarker;
    }
    return {
      detectForVideo: () => {
        detectCalls += 1;
        if (mode === 'cpu_always_throw') {
          throw new Error('Synthetic CPU fatal runtime error');
        }
        return { landmarks: [], worldLandmarks: [], handedness: [] };
      },
      close: () => {
        closedInstances += 1;
      },
    } as unknown as HandLandmarker;
  }) as typeof HandLandmarker.createFromOptions;

  try {
    // Load the real worker module after `self` shim is installed
    await import(`./handLandmarker.worker?integration=${Date.now()}`);
    const onMessage = listeners.get('message')?.[0];
    assert.ok(onMessage, 'Worker message listener must register on self');

    const validModel = buildValidSyntheticTaskBytes();

    const waitForMessages = async (predicate: () => boolean, timeoutMs = 1500) => {
      const start = Date.now();
      while (!predicate()) {
        if (Date.now() - start > timeoutMs) {
          throw new Error(
            `Timed out waiting for worker messages. Got: ${JSON.stringify(postedMessages)}`,
          );
        }
        await new Promise((r) => setTimeout(r, 10));
      }
    };

    // 1. Corrupt model rejected on init
    postedMessages.length = 0;
    onMessage({
      data: {
        type: 'init',
        requestId: 1,
        modelBytes: new Uint8Array(64).buffer,
      },
    } as MessageEvent);
    await waitForMessages(() => postedMessages.some((m) => m.type === 'init_result'));
    const badInit = postedMessages.find((m) => m.type === 'init_result');
    assert.equal(badInit?.type === 'init_result' && badInit.ok, false);

    // 2. Real init with pinned WASM pair: GPU throws -> falls back to CPU delegate
    postedMessages.length = 0;
    mode = 'gpu_fail_init';
    onMessage({
      data: {
        type: 'init',
        requestId: 2,
        modelBytes: validModel.slice().buffer,
        wasmJsBytes: diskJs.slice().buffer,
        wasmBytes: diskWasm.slice().buffer,
        origin: 'https://localhost:3000',
      },
    } as MessageEvent);
    await waitForMessages(() => postedMessages.some((m) => m.type === 'init_result'));
    const okInit = postedMessages.find((m) => m.type === 'init_result');
    assert.ok(okInit && okInit.type === 'init_result');
    assert.equal(okInit.ok, true);
    assert.equal(okInit.delegate, 'CPU');

    // 3. Healthy detect closes bitmap and includes delegate + inferenceLatencyMs
    postedMessages.length = 0;
    const healthyBmp = new MockBitmap();
    onMessage({
      data: {
        type: 'detect',
        frameId: 10,
        bitmap: healthyBmp as unknown as ImageBitmap,
        nowMs: 1000,
        mirrorHorizontal: true,
        enableAirPush: false,
        frameWidth: 640,
        frameHeight: 480,
      },
    } as MessageEvent);
    assert.equal(healthyBmp.closed, true);
    assert.equal(postedMessages.length, 1);
    const detectRes = postedMessages[0];
    assert.equal(detectRes.type, 'detect_result');
    if (detectRes.type === 'detect_result') {
      assert.equal(detectRes.delegate, 'CPU');
      assert.equal(typeof detectRes.inferenceLatencyMs, 'number');
    }

    // 4. Repeated CPU runtime errors recover once (reinitializing -> ready), then emit terminal error
    postedMessages.length = 0;
    mode = 'cpu_always_throw';
    for (let i = 0; i < 5; i += 1) {
      const bmp = new MockBitmap();
      onMessage({
        data: {
          type: 'detect',
          frameId: 20 + i,
          bitmap: bmp as unknown as ImageBitmap,
          nowMs: 2000 + i * 20,
          mirrorHorizontal: true,
          enableAirPush: false,
          frameWidth: 640,
          frameHeight: 480,
        },
      } as MessageEvent);
      assert.equal(bmp.closed, true);
    }
    await waitForMessages(() =>
      postedMessages.some((m) => m.type === 'status' && m.status === 'ready'),
    );
    assert.ok(
      postedMessages.some((m) => m.type === 'status' && m.status === 'reinitializing'),
    );

    // Next 5 consecutive CPU failures exceed single recovery budget -> terminal error status
    postedMessages.length = 0;
    for (let i = 0; i < 5; i += 1) {
      onMessage({
        data: {
          type: 'detect',
          frameId: 30 + i,
          bitmap: new MockBitmap() as unknown as ImageBitmap,
          nowMs: 3000 + i * 20,
          mirrorHorizontal: true,
          enableAirPush: false,
          frameWidth: 640,
          frameHeight: 480,
        },
      } as MessageEvent);
    }
    const terminalErr = postedMessages.find((m) => m.type === 'status' && m.status === 'error');
    assert.ok(terminalErr && terminalErr.type === 'status');
    assert.equal(terminalErr.delegate, 'CPU');
    assert.ok(detectCalls >= 11);
    assert.ok(closedInstances >= 2);

    onMessage({ data: { type: 'dispose' } } as MessageEvent);
  } finally {
    globalThis.fetch = originalFetch;
    HandLandmarker.createFromOptions = originalCreateFromOptions;
    URL.createObjectURL = originalCreateObjectURL;
    URL.revokeObjectURL = originalRevokeObjectURL;
    if (originalSelf === undefined) {
      delete (globalThis as { self?: unknown }).self;
    } else {
      (globalThis as { self?: unknown }).self = originalSelf;
    }
  }
});

test('WorkerHandLandmarkerClient uses adaptive stall timeouts and enforces reinitializing watchdog timeout', async () => {
  // 1. Adaptive timeout starts high during warmup, drops once settled, and raises floor for CPU delegate
  const gpuWorker = new FakeWorkerPort();
  const adaptiveClient = new WorkerHandLandmarkerClient(() => gpuWorker, { reinitTimeoutMs: 40 });
  const initPromise = adaptiveClient.init({ modelBytes: new Uint8Array([1, 2, 3, 4]) });
  const initReq = gpuWorker.messages[0].msg;
  if (initReq.type !== 'init') throw new Error('Expected init');
  gpuWorker.emitMessage({ type: 'init_result', requestId: initReq.requestId, ok: true, delegate: 'GPU' });
  await initPromise;

  const warmupTimeout = adaptiveClient.getEffectiveStallTimeoutMs();
  assert.ok(warmupTimeout >= 3400, `Expected warmup GPU timeout >= 3400ms, got ${warmupTimeout}`);

  for (let i = 0; i < 3; i += 1) {
    const bmp = new MockBitmap();
    const p = adaptiveClient.submitBitmapFrame({
      bitmap: bmp as unknown as ImageBitmap,
      nowMs: 100 + i * 20,
      mirrorHorizontal: true,
      enableAirPush: false,
      frameWidth: 640,
      frameHeight: 480,
    });
    const req = gpuWorker.messages[1 + i].msg;
    if (req.type !== 'detect') throw new Error('Expected detect');
    gpuWorker.emitMessage({
      type: 'detect_result',
      frameId: req.frameId,
      nowMs: req.nowMs,
      frameWidth: 640,
      frameHeight: 480,
      output: null,
      inferenceLatencyMs: 8,
      delegate: 'GPU',
    });
    await p;
  }

  const settledGpuTimeout = adaptiveClient.getEffectiveStallTimeoutMs();
  assert.equal(settledGpuTimeout, 1800);

  // 2. Reinitializing watchdog terminates worker if 'ready' never arrives within reinitTimeoutMs
  const statuses: Array<{ status: string; error?: string }> = [];
  adaptiveClient.setStatusListener((s) => statuses.push({ status: s.status, error: s.error }));
  gpuWorker.emitMessage({ type: 'status', status: 'reinitializing', delegate: 'CPU' });
  assert.equal(adaptiveClient.isReady(), false);
  // CPU floor should be >= 3200
  assert.ok(adaptiveClient.getEffectiveStallTimeoutMs() >= 3200);

  await new Promise((r) => setTimeout(r, 80));
  assert.equal(gpuWorker.terminated, true);
  assert.equal(adaptiveClient.getStallCount(), 1);
  assert.equal(statuses[statuses.length - 1]?.status, 'error');
  adaptiveClient.dispose();
});

test('verifyBytesSha256 fails closed when expected checksum is present but crypto.subtle is unavailable', async () => {
  const { verifyBytesSha256 } = await import('./webHandLandmarker');
  const cryptoDescriptor = Object.getOwnPropertyDescriptor(globalThis, 'crypto');
  Object.defineProperty(globalThis, 'crypto', {
    value: {},
    configurable: true,
    writable: true,
  });
  try {
    assert.equal(await verifyBytesSha256(new Uint8Array([1, 2, 3, 4]), OFFICIAL_WASM_BINARY_SHA256), false);
    assert.equal(await verifyBytesSha256(new Uint8Array([1, 2, 3, 4]), null), true);
  } finally {
    if (cryptoDescriptor) {
      Object.defineProperty(globalThis, 'crypto', cryptoDescriptor);
    }
  }
});

