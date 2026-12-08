import { FilesetResolver, HandLandmarker, type HandLandmarkerResult } from '@mediapipe/tasks-vision';
import {
  hasStorageQuotaForBytes,
  requestPersistentStorage,
} from '../data/webPreferences';
import { GestureType, type HandModelState } from '../model/gestureModels';
import { HAND_CONNECTIONS } from './handClassifier';
import {
  HandResultPostProcessor,
  type ProcessedHandFrameOutput,
  type WebMediaPipeFrameOutput,
} from './handResultPostProcessor';

export const MODEL_CACHE_NAME = 'gestocam-mediapipe-model-v1';
export const MODEL_CACHE_KEY = '/models/hand_landmarker.task';
export const WASM_CACHE_NAME = 'gestocam-mediapipe-wasm-v1';
export const WASM_JS_CACHE_KEY = '/wasm/vision_wasm_internal.js';
export const WASM_BIN_CACHE_KEY = '/wasm/vision_wasm_internal.wasm';
export const OFFICIAL_WASM_LOADER_SHA256 =
  '63ccda62678e13d5070d638e067406717c299a6e72936979d7c6efc4ae9c272d';
export const OFFICIAL_WASM_BINARY_SHA256 =
  'c17c385bfc0000852dacf350f92c19a0e4bc353c2e17d96a866259bc9f68fe8e';
const OFFICIAL_MODEL_URLS = [
  'https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task',
  'https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/latest/hand_landmarker.task',
];
const OFFICIAL_WASM_CDN_BASES = [
  'https://cdn.jsdelivr.net/npm/@mediapipe/tasks-vision@1.3.0/wasm',
  'https://unpkg.com/@mediapipe/tasks-vision@1.3.0/wasm',
];
const MAX_MODEL_BYTES = 64 * 1024 * 1024;
const MAX_TOTAL_DECOMPRESSED_BYTES = 96 * 1024 * 1024;
const MAX_ZIP_ENTRIES = 64;
const MIN_TFLITE_BYTES = 50_000;
const MIN_WASM_BYTES = 100_000;
const DEFAULT_FETCH_TIMEOUT_MS = 10_000;
const MODEL_DOWNLOAD_STALL_TIMEOUT_MS = 20_000;

export function toExactArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  if (
    bytes.buffer instanceof ArrayBuffer &&
    bytes.byteOffset === 0 &&
    bytes.byteLength === bytes.buffer.byteLength
  ) {
    return bytes.buffer;
  }
  return bytes.slice().buffer;
}

export function looksLikeWasmLoaderJs(bytes: Uint8Array): boolean {
  if (bytes.byteLength < 10_000) return false;
  const head = new TextDecoder('utf-8', { fatal: false }).decode(
    bytes.subarray(0, Math.min(2048, bytes.byteLength)),
  );
  return !head.trimStart().toLowerCase().startsWith('<');
}

export function isValidWasmBinary(bytes: Uint8Array): boolean {
  return (
    bytes.byteLength >= 8 &&
    bytes[0] === 0x00 &&
    bytes[1] === 0x61 &&
    bytes[2] === 0x73 &&
    bytes[3] === 0x6d
  );
}

export async function computeSha256Hex(bytes: Uint8Array): Promise<string | null> {
  const subtle = globalThis.crypto?.subtle;
  if (!subtle) return null;
  try {
    const digest = await subtle.digest('SHA-256', toExactArrayBuffer(bytes));
    const view = new Uint8Array(digest);
    let hex = '';
    for (let i = 0; i < view.length; i++) {
      hex += view[i].toString(16).padStart(2, '0');
    }
    return hex;
  } catch {
    return null;
  }
}

export async function verifyBytesSha256(
  bytes: Uint8Array,
  expectedSha256: string | null | undefined,
): Promise<boolean> {
  if (!expectedSha256) return true;
  const actual = await computeSha256Hex(bytes);
  if (actual === null) {
    // Fail closed when a SHA-256 checksum is required but WebCrypto digest is unavailable
    return false;
  }
  return actual.toLowerCase() === expectedSha256.toLowerCase();
}

export async function verifyWasmBinaryIntegrity(
  bytes: Uint8Array,
  expectedSha256: string | null = OFFICIAL_WASM_BINARY_SHA256,
): Promise<boolean> {
  if (bytes.byteLength < MIN_WASM_BYTES || !isValidWasmBinary(bytes)) {
    return false;
  }
  return verifyBytesSha256(bytes, expectedSha256);
}

export async function verifyWasmLoaderIntegrity(
  bytes: Uint8Array,
  expectedSha256: string | null = OFFICIAL_WASM_LOADER_SHA256,
): Promise<boolean> {
  if (!looksLikeWasmLoaderJs(bytes)) {
    return false;
  }
  return verifyBytesSha256(bytes, expectedSha256);
}

export async function fetchBytesResilient(
  url: string,
  validate: (bytes: Uint8Array) => boolean | Promise<boolean>,
  options?: {
    timeoutMs?: number;
    expectedSha256?: string | null;
    signal?: AbortSignal;
  },
): Promise<Uint8Array | null> {
  const timeoutMs = options?.timeoutMs ?? DEFAULT_FETCH_TIMEOUT_MS;
  const isRemoteCdn = url.startsWith('https://') || url.startsWith('http://');
  const credentialModes: RequestCredentials[] = isRemoteCdn
    ? ['omit', 'same-origin']
    : ['same-origin', 'omit'];

  for (const credentials of credentialModes) {
    for (let attempt = 0; attempt < 2; attempt++) {
      if (options?.signal?.aborted) return null;
      const attemptController = new AbortController();
      const onExternalAbort = () => attemptController.abort();
      options?.signal?.addEventListener('abort', onExternalAbort, { once: true });
      const timer = setTimeout(() => attemptController.abort(), timeoutMs);
      try {
        const resp = await fetch(url, {
          credentials,
          signal: attemptController.signal,
        });
        if (!resp.ok) continue;
        const contentType = (resp.headers.get('content-type') ?? '').toLowerCase();
        if (contentType.includes('text/html')) continue;
        const bytes = new Uint8Array(await resp.arrayBuffer());
        if (
          (await validate(bytes)) &&
          (await verifyBytesSha256(bytes, options?.expectedSha256))
        ) {
          return bytes;
        }
      } catch {
        // Retry next attempt/credential
      } finally {
        clearTimeout(timer);
        options?.signal?.removeEventListener('abort', onExternalAbort);
      }
    }
  }
  return null;
}

export interface CacheStorageLike {
  open(cacheName: string): Promise<{
    match(request: string): Promise<Response | undefined>;
    put(request: string, response: Response): Promise<void>;
    delete?(request: string): Promise<boolean>;
  }>;
}

export async function readCachedWasmAssets(
  cacheStorage?: CacheStorageLike | null,
  options?: {
    expectedJsSha256?: string | null;
    expectedWasmSha256?: string | null;
  },
): Promise<{ wasmJsBytes: Uint8Array | null; wasmBytes: Uint8Array | null }> {
  const storage =
    cacheStorage !== undefined
      ? cacheStorage
      : typeof caches !== 'undefined'
        ? caches
        : null;
  if (!storage) return { wasmJsBytes: null, wasmBytes: null };

  const expectedJsSha256 =
    options?.expectedJsSha256 === undefined ? OFFICIAL_WASM_LOADER_SHA256 : options.expectedJsSha256;
  const expectedWasmSha256 =
    options?.expectedWasmSha256 === undefined ? OFFICIAL_WASM_BINARY_SHA256 : options.expectedWasmSha256;

  let wasmBytes: Uint8Array | null = null;
  let wasmJsBytes: Uint8Array | null = null;
  try {
    const cache = await storage.open(WASM_CACHE_NAME);
    const [cachedWasm, cachedJs] = await Promise.all([
      cache.match(WASM_BIN_CACHE_KEY),
      cache.match(WASM_JS_CACHE_KEY),
    ]);
    if (cachedWasm) {
      const candidate = new Uint8Array(await cachedWasm.arrayBuffer());
      if (await verifyWasmBinaryIntegrity(candidate, expectedWasmSha256)) {
        wasmBytes = candidate;
      } else {
        await cache.delete?.(WASM_BIN_CACHE_KEY).catch(() => {});
      }
    }
    if (cachedJs) {
      const candidate = new Uint8Array(await cachedJs.arrayBuffer());
      if (await verifyWasmLoaderIntegrity(candidate, expectedJsSha256)) {
        wasmJsBytes = candidate;
      } else {
        await cache.delete?.(WASM_JS_CACHE_KEY).catch(() => {});
      }
    }
  } catch {
    // Cache API unavailable
  }
  return { wasmJsBytes, wasmBytes };
}

export async function writeCachedWasmAssets(
  wasmJsBytes: Uint8Array,
  wasmBytes: Uint8Array,
  cacheStorage?: CacheStorageLike | null,
): Promise<boolean> {
  const storage =
    cacheStorage !== undefined
      ? cacheStorage
      : typeof caches !== 'undefined'
        ? caches
        : null;
  if (!storage) return false;
  try {
    const totalBytes = wasmJsBytes.byteLength + wasmBytes.byteLength;
    const hasQuota = await hasStorageQuotaForBytes(totalBytes);
    if (!hasQuota) return false;
    await requestPersistentStorage();
    const cache = await storage.open(WASM_CACHE_NAME);
    await Promise.all([
      cache.put(
        WASM_BIN_CACHE_KEY,
        new Response(toExactArrayBuffer(wasmBytes), {
          headers: { 'Content-Type': 'application/wasm' },
        }),
      ),
      cache.put(
        WASM_JS_CACHE_KEY,
        new Response(toExactArrayBuffer(wasmJsBytes), {
          headers: { 'Content-Type': 'text/javascript' },
        }),
      ),
    ]);
    return true;
  } catch {
    return false;
  }
}

export function resolveWasmCandidateBases(origin?: string): string[] {
  const candidates: string[] = [];
  if (origin && (origin.startsWith('http://') || origin.startsWith('https://'))) {
    candidates.push(`${origin.replace(/\/$/, '')}/wasm`);
  }
  candidates.push('/wasm');
  for (const cdnBase of OFFICIAL_WASM_CDN_BASES) {
    if (!candidates.includes(cdnBase)) {
      candidates.push(cdnBase);
    }
  }
  return Array.from(new Set(candidates));
}

export interface TaskValidationResult {
  valid: boolean;
  errorReason?: string;
}

function readUint16LE(bytes: Uint8Array, offset: number): number {
  return bytes[offset] | (bytes[offset + 1] << 8);
}

function readUint32LE(bytes: Uint8Array, offset: number): number {
  return (
    (bytes[offset] |
      (bytes[offset + 1] << 8) |
      (bytes[offset + 2] << 16) |
      (bytes[offset + 3] << 24)) >>>
    0
  );
}

function findLocalZipHeaderOffset(bytes: Uint8Array): number {
  const limit = Math.min(60, bytes.byteLength - 4);
  for (let i = 0; i <= limit; i++) {
    if (
      bytes[i] === 0x50 &&
      bytes[i + 1] === 0x4b &&
      bytes[i + 2] === 0x03 &&
      bytes[i + 3] === 0x04
    ) {
      return i;
    }
    if (bytes[i] !== 0) {
      return -1;
    }
  }
  return -1;
}

/**
 * Validates MediaPipe `.task` bytes (captive-portal rejection, 2-byte NUL alignment tolerance,
 * ZIP End-of-Central-Directory verification, Central Directory anti-bomb bounds, and `.tflite` / `TFL3` verification).
 */
export function validateMediaPipeTaskBytes(bytes: Uint8Array): TaskValidationResult {
  if (bytes.byteLength < 64) {
    return { valid: false, errorReason: 'Archivo de modelo inválido o incompleto' };
  }

  const headSlice = bytes.subarray(0, Math.min(64, bytes.byteLength));
  let headText = '';
  for (let i = 0; i < headSlice.length; i++) {
    headText += String.fromCharCode(headSlice[i]);
  }
  const trimmedHead = headText.trimStart().toLowerCase();
  if (
    trimmedHead.startsWith('<html') ||
    trimmedHead.startsWith('<!doc') ||
    trimmedHead.startsWith('<head') ||
    trimmedHead.startsWith('<?xml') ||
    trimmedHead.startsWith('{')
  ) {
    return {
      valid: false,
      errorReason: 'Tu conexión bloqueó la descarga (página web o portal Wi-Fi)',
    };
  }

  if (bytes.byteLength < 100_000 || bytes.byteLength > MAX_MODEL_BYTES) {
    return { valid: false, errorReason: 'Archivo de modelo inválido o incompleto' };
  }

  const pkOffset = findLocalZipHeaderOffset(bytes);
  if (pkOffset < 0) {
    return { valid: false, errorReason: 'Archivo comprimido dañado o incompleto' };
  }

  const fileLen = bytes.byteLength;
  const minScan = Math.max(pkOffset, fileLen - 65_557);
  let cdOffset = -1;
  let cdSize = 0;
  let totalEntries = 0;

  for (let pos = fileLen - 22; pos >= minScan; pos--) {
    if (
      bytes[pos] === 0x50 &&
      bytes[pos + 1] === 0x4b &&
      bytes[pos + 2] === 0x05 &&
      bytes[pos + 3] === 0x06
    ) {
      const commentLen = readUint16LE(bytes, pos + 20);
      if (commentLen !== fileLen - (pos + 22)) continue;
      const candidateCdSize = readUint32LE(bytes, pos + 12);
      const candidateCdOffset = readUint32LE(bytes, pos + 16);
      const candidateEntries = readUint16LE(bytes, pos + 10);
      if (
        candidateCdOffset >= pkOffset &&
        candidateCdOffset + candidateCdSize <= pos &&
        candidateCdSize > 0
      ) {
        cdOffset = candidateCdOffset;
        cdSize = candidateCdSize;
        totalEntries = candidateEntries;
        break;
      }
    }
  }

  if (cdOffset < 0 || totalEntries === 0 || totalEntries > MAX_ZIP_ENTRIES) {
    return { valid: false, errorReason: 'Archivo comprimido dañado o incompleto' };
  }

  const cdEnd = cdOffset + cdSize;
  const decoder = new TextDecoder('utf-8', { fatal: false });
  let cursor = cdOffset;
  let entryCount = 0;
  let totalUncompressedBytes = 0;
  let hasValidTflite = false;

  while (cursor + 46 <= cdEnd) {
    if (
      bytes[cursor] !== 0x50 ||
      bytes[cursor + 1] !== 0x4b ||
      bytes[cursor + 2] !== 0x01 ||
      bytes[cursor + 3] !== 0x02
    ) {
      return { valid: false, errorReason: 'Archivo comprimido dañado o incompleto' };
    }
    entryCount++;
    if (entryCount > MAX_ZIP_ENTRIES) {
      return {
        valid: false,
        errorReason: 'Archivo comprimido demasiado complejo o no seguro',
      };
    }

    const method = readUint16LE(bytes, cursor + 10);
    const compressedSize = readUint32LE(bytes, cursor + 20);
    const uncompressedSize = readUint32LE(bytes, cursor + 24);
    const nameLen = readUint16LE(bytes, cursor + 28);
    const extraLen = readUint16LE(bytes, cursor + 30);
    const commentLen = readUint16LE(bytes, cursor + 32);
    const localHeaderRelOffset = readUint32LE(bytes, cursor + 42);

    const nameStart = cursor + 46;
    const nameEnd = nameStart + nameLen;
    const nextCursor = nameEnd + extraLen + commentLen;
    if (nextCursor > cdEnd) {
      return { valid: false, errorReason: 'Archivo comprimido dañado o incompleto' };
    }

    const name = decoder.decode(bytes.subarray(nameStart, nameEnd));
    if (name.includes('..') || name.startsWith('/') || name.includes('\\')) {
      return { valid: false, errorReason: 'Archivo comprimido no seguro' };
    }

    if (uncompressedSize > MAX_MODEL_BYTES) {
      return { valid: false, errorReason: 'Archivo comprimido demasiado grande o no seguro' };
    }
    totalUncompressedBytes += uncompressedSize;
    if (totalUncompressedBytes > MAX_TOTAL_DECOMPRESSED_BYTES) {
      return { valid: false, errorReason: 'Archivo comprimido demasiado grande o no seguro' };
    }

    if (!name.endsWith('/') && name.toLowerCase().endsWith('.tflite')) {
      // Locate actual local file header (try exact offset first, then pkOffset-shifted offset)
      const candidates =
        localHeaderRelOffset >= pkOffset
          ? [localHeaderRelOffset]
          : [pkOffset + localHeaderRelOffset, localHeaderRelOffset];

      let matchedLocalHeader = -1;
      for (const candidate of candidates) {
        if (
          candidate >= pkOffset &&
          candidate + 30 <= cdOffset &&
          bytes[candidate] === 0x50 &&
          bytes[candidate + 1] === 0x4b &&
          bytes[candidate + 2] === 0x03 &&
          bytes[candidate + 3] === 0x04
        ) {
          matchedLocalHeader = candidate;
          break;
        }
      }

      if (matchedLocalHeader < 0) {
        return { valid: false, errorReason: 'Archivo comprimido dañado o incompleto' };
      }

      const localNameLen = readUint16LE(bytes, matchedLocalHeader + 26);
      const localExtraLen = readUint16LE(bytes, matchedLocalHeader + 28);
      const dataStart = matchedLocalHeader + 30 + localNameLen + localExtraLen;
      if (dataStart + compressedSize > cdOffset) {
        return { valid: false, errorReason: 'Archivo comprimido dañado o incompleto' };
      }

      if (uncompressedSize >= MIN_TFLITE_BYTES) {
        if (method === 0) {
          // Stored FlatBuffer (.tflite): verify TFL3 file identifier at offset 4..7
          if (
            dataStart + 8 <= cdOffset &&
            bytes[dataStart + 4] === 0x54 &&
            bytes[dataStart + 5] === 0x46 &&
            bytes[dataStart + 6] === 0x4c &&
            bytes[dataStart + 7] === 0x33
          ) {
            hasValidTflite = true;
          }
        } else if (method === 8 && compressedSize > 0) {
          hasValidTflite = true;
        }
      }
    }

    cursor = nextCursor;
  }

  if (!hasValidTflite) {
    return {
      valid: false,
      errorReason: 'El archivo descargado no contiene un modelo válido (.tflite)',
    };
  }

  return { valid: true };
}

export type { WebMediaPipeFrameOutput, ProcessedHandFrameOutput };

export function resolveMirrorForFacingMode(facingMode?: string): boolean {
  return facingMode !== 'environment';
}

export interface MainEngineStatus {
  status: 'reinitializing' | 'ready' | 'error';
  delegate?: 'GPU' | 'CPU';
  error?: string;
}

/**
 * Browser MediaPipe HandLandmarker engine + official model downloader/validator.
 * Mirrors MediaPipeHandEngine.kt and HandModelManager.kt behavior.
 */
const SLOW_GPU_LATENCY_MS = 85;
const SLOW_GPU_CONSECUTIVE_FRAMES = 8;

export class WebHandLandmarkerEngine {
  private handLandmarker: HandLandmarker | null = null;
  private cachedModelBytes: Uint8Array | null = null;
  private cachedWasmBytes: Uint8Array | null = null;
  private cachedWasmJsBytes: Uint8Array | null = null;
  private abortController: AbortController | null = null;
  private downloadToken = 0;
  private initPromise: Promise<boolean> | null = null;
  private lastErrorMessage: string | null = null;

  private readonly postProcessor = new HandResultPostProcessor();
  private lastVideoTimestampMs = 0;
  private activeDelegate: 'GPU' | 'CPU' = 'GPU';
  private forceCpuDelegate = false;
  private consecutiveDetectErrors = 0;
  private consecutiveSlowGpuFrames = 0;
  private cpuRecoveryAttempts = 0;
  private lastInferenceLatencyMs = 0;
  private isClosed = false;
  private statusListener: ((status: MainEngineStatus) => void) | null = null;

  setStatusListener(listener: ((status: MainEngineStatus) => void) | null): void {
    this.statusListener = listener;
  }

  preferCpuDelegate(): void {
    this.forceCpuDelegate = true;
  }

  getActiveDelegate(): 'GPU' | 'CPU' | null {
    return this.handLandmarker ? this.activeDelegate : null;
  }

  getLastInferenceLatencyMs(): number {
    return this.lastInferenceLatencyMs;
  }

  getLastErrorMessage(): string | null {
    return this.lastErrorMessage;
  }

  getCachedModelBytes(): Uint8Array | null {
    return this.cachedModelBytes;
  }

  getCachedWasmAssets(): { wasmJsBytes: Uint8Array | null; wasmBytes: Uint8Array | null } {
    return {
      wasmJsBytes: this.cachedWasmJsBytes,
      wasmBytes: this.cachedWasmBytes,
    };
  }

  releaseInMemoryBuffers(): void {
    this.cachedModelBytes = null;
    this.cachedWasmBytes = null;
    this.cachedWasmJsBytes = null;
  }

  async hasPersistedModelInCache(cacheStorage?: CacheStorageLike | null): Promise<boolean> {
    const storage =
      cacheStorage !== undefined
        ? cacheStorage
        : typeof caches !== 'undefined'
          ? caches
          : null;
    if (!storage) return false;
    try {
      const cache = await storage.open(MODEL_CACHE_NAME);
      const cachedResp = await cache.match(MODEL_CACHE_KEY);
      if (!cachedResp) return false;
      const buf = new Uint8Array(await cachedResp.arrayBuffer());
      return validateMediaPipeTaskBytes(buf).valid;
    } catch {
      return false;
    }
  }

  async releaseInMemoryBuffersIfCached(cacheStorage?: CacheStorageLike | null): Promise<boolean> {
    const persisted = await this.hasPersistedModelInCache(cacheStorage);
    if (!persisted || this.isClosed) {
      return false;
    }
    this.releaseInMemoryBuffers();
    return true;
  }

  async invalidateCachedModel(): Promise<void> {
    this.cachedModelBytes = null;
    this.handLandmarker?.close();
    this.handLandmarker = null;
    if (typeof caches !== 'undefined') {
      try {
        const cache = await caches.open(MODEL_CACHE_NAME);
        await cache.delete(MODEL_CACHE_KEY);
      } catch {
        // Cache API unavailable
      }
    }
  }

  async checkCachedModel(): Promise<HandModelState> {
    if (this.cachedModelBytes) {
      const check = validateMediaPipeTaskBytes(this.cachedModelBytes);
      if (check.valid) {
        return {
          status: 'ready',
          sourceLabel: 'Instalado en el navegador',
          sizeBytes: this.cachedModelBytes.byteLength,
        };
      }
      await this.invalidateCachedModel();
    }
    if (typeof caches === 'undefined') {
      return { status: 'not_installed' };
    }
    try {
      const cache = await caches.open(MODEL_CACHE_NAME);
      const cachedResp = await cache.match(MODEL_CACHE_KEY);
      if (!cachedResp) {
        return { status: 'not_installed' };
      }
      const buf = new Uint8Array(await cachedResp.arrayBuffer());
      const validation = validateMediaPipeTaskBytes(buf);
      if (validation.valid) {
        this.cachedModelBytes = buf;
        const mb = (buf.byteLength / 1_048_576).toFixed(1);
        return {
          status: 'ready',
          sourceLabel: `Descargado (${mb} MB)`,
          sizeBytes: buf.byteLength,
        };
      }
      await cache.delete(MODEL_CACHE_KEY);
    } catch {
      // Cache API unavailable (e.g. restricted context)
    }
    return { status: 'not_installed' };
  }

  async downloadOfficialModel(onState: (state: HandModelState) => void): Promise<HandModelState> {
    this.abortController?.abort();
    const token = ++this.downloadToken;
    const controller = new AbortController();
    this.abortController = controller;
    this.lastErrorMessage = null;
    const isCancelled = () => controller.signal.aborted || token !== this.downloadToken || this.isClosed;
    onState({ status: 'downloading', progress: 0.02 });

    let lastError = 'No se pudo descargar el modo de máxima precisión';
    for (const url of OFFICIAL_MODEL_URLS) {
      if (isCancelled()) {
        return { status: 'not_installed' };
      }
      let stallTimer: ReturnType<typeof setTimeout> | null = null;
      const bumpStallTimer = () => {
        if (stallTimer) clearTimeout(stallTimer);
        stallTimer = setTimeout(() => {
          controller.abort();
        }, MODEL_DOWNLOAD_STALL_TIMEOUT_MS);
      };
      try {
        bumpStallTimer();
        const resp = await fetch(url, { signal: controller.signal });
        if (isCancelled()) {
          return { status: 'not_installed' };
        }
        if (!resp.ok) {
          lastError = `Error del servidor (HTTP ${resp.status}) al descargar`;
          continue;
        }
        const contentType = (resp.headers.get('content-type') ?? '').toLowerCase();
        if (
          contentType.includes('text/html') ||
          contentType.includes('application/json') ||
          contentType.includes('text/plain')
        ) {
          lastError = 'Tu conexión o Wi-Fi devolvió una página web en vez del archivo del modelo';
          continue;
        }

        const totalHeader = Number(resp.headers.get('content-length') ?? '0');
        if (totalHeader > MAX_MODEL_BYTES) {
          lastError = 'El archivo pesa más de lo permitido (64 MB)';
          continue;
        }

        const totalBytes = Math.max(totalHeader, 7_500_000);
        const reader = resp.body?.getReader();
        let bytes: Uint8Array;
        if (reader) {
          const chunks: Uint8Array[] = [];
          let received = 0;
          while (true) {
            bumpStallTimer();
            const { done, value } = await reader.read();
            if (isCancelled()) {
              await reader.cancel().catch(() => {});
              return { status: 'not_installed' };
            }
            if (done) break;
            if (value) {
              received += value.byteLength;
              if (received > MAX_MODEL_BYTES) {
                await reader.cancel();
                throw new Error('El archivo pesa más de lo permitido (64 MB)');
              }
              chunks.push(value);
              onState({
                status: 'downloading',
                progress: Math.min(0.99, Math.max(0.02, received / totalBytes)),
              });
            }
          }
          bytes = new Uint8Array(received);
          let offset = 0;
          for (const chunk of chunks) {
            bytes.set(chunk, offset);
            offset += chunk.byteLength;
          }
        } else {
          bumpStallTimer();
          bytes = new Uint8Array(await resp.arrayBuffer());
        }

        if (isCancelled()) {
          return { status: 'not_installed' };
        }

        const validation = validateMediaPipeTaskBytes(bytes);
        if (!validation.valid) {
          lastError = validation.errorReason ?? 'Archivo comprimido dañado o incompleto';
          continue;
        }

        if (typeof caches !== 'undefined') {
          try {
            const hasQuota = await hasStorageQuotaForBytes(bytes.byteLength);
            if (hasQuota) {
              await requestPersistentStorage();
              const cache = await caches.open(MODEL_CACHE_NAME);
              if (isCancelled()) {
                return { status: 'not_installed' };
              }
              await cache.put(
                MODEL_CACHE_KEY,
                new Response(toExactArrayBuffer(bytes), {
                  headers: { 'Content-Type': 'application/octet-stream' },
                }),
              );
            }
          } catch {
            // Non-fatal if cache storage is full
          }
        }

        if (isCancelled()) {
          return { status: 'not_installed' };
        }

        this.cachedModelBytes = bytes;
        const mb = (bytes.byteLength / 1_048_576).toFixed(1);
        const readyState: HandModelState = {
          status: 'ready',
          sourceLabel: `Descargado (${mb} MB)`,
          sizeBytes: bytes.byteLength,
        };
        onState(readyState);
        return readyState;
      } catch (err) {
        if (isCancelled()) {
          return { status: 'not_installed' };
        }
        lastError =
          err instanceof Error
            ? `Sin conexión o error de red: ${err.message}`
            : 'Sin conexión o error de red';
      } finally {
        if (stallTimer) clearTimeout(stallTimer);
      }
    }

    if (isCancelled()) {
      return { status: 'not_installed' };
    }

    this.lastErrorMessage = lastError;
    const errState: HandModelState = { status: 'error', message: lastError };
    onState(errState);
    return errState;
  }

  cancelDownload(): void {
    this.downloadToken += 1;
    this.abortController?.abort();
    this.abortController = null;
  }

  private async resolveVisionFileset(): Promise<{
    fileset: Awaited<ReturnType<typeof FilesetResolver.forVisionTasks>>;
    revokeBlobUrls: () => void;
  }> {
    let wasmBytes = this.cachedWasmBytes;
    let jsBytes = this.cachedWasmJsBytes;

    if (wasmBytes && !(await verifyWasmBinaryIntegrity(wasmBytes))) {
      wasmBytes = null;
      this.cachedWasmBytes = null;
    }
    if (jsBytes && !(await verifyWasmLoaderIntegrity(jsBytes))) {
      jsBytes = null;
      this.cachedWasmJsBytes = null;
    }

    if (!wasmBytes || !jsBytes) {
      const cachedWasm = await readCachedWasmAssets();
      if (!wasmBytes && cachedWasm.wasmBytes) {
        wasmBytes = cachedWasm.wasmBytes;
        this.cachedWasmBytes = cachedWasm.wasmBytes;
      }
      if (!jsBytes && cachedWasm.wasmJsBytes) {
        jsBytes = cachedWasm.wasmJsBytes;
        this.cachedWasmJsBytes = cachedWasm.wasmJsBytes;
      }
    }

    if (!wasmBytes || !jsBytes) {
      const origin = typeof window !== 'undefined' ? window.location?.origin : undefined;
      const bases = resolveWasmCandidateBases(origin);
      for (const base of bases) {
        if (this.isClosed) break;
        const binUrl = `${base}/vision_wasm_internal.wasm`;
        const loaderUrl = `${base}/vision_wasm_internal.js`;
        const [fetchedWasm, fetchedJs] = await Promise.all([
          wasmBytes
            ? Promise.resolve(wasmBytes)
            : fetchBytesResilient(binUrl, (b) => verifyWasmBinaryIntegrity(b)),
          jsBytes
            ? Promise.resolve(jsBytes)
            : fetchBytesResilient(loaderUrl, (b) => verifyWasmLoaderIntegrity(b)),
        ]);

        if (fetchedWasm && fetchedJs) {
          wasmBytes = fetchedWasm;
          jsBytes = fetchedJs;
          this.cachedWasmBytes = fetchedWasm;
          this.cachedWasmJsBytes = fetchedJs;
          await writeCachedWasmAssets(fetchedJs, fetchedWasm);
          break;
        }
      }
    }

    if (wasmBytes && jsBytes && typeof URL !== 'undefined' && typeof URL.createObjectURL === 'function') {
      const jsBlobUrl = URL.createObjectURL(
        new Blob([toExactArrayBuffer(jsBytes)], { type: 'text/javascript' }),
      );
      const wasmBlobUrl = URL.createObjectURL(
        new Blob([toExactArrayBuffer(wasmBytes)], { type: 'application/wasm' }),
      );
      return {
        fileset: {
          wasmLoaderPath: jsBlobUrl,
          wasmBinaryPath: wasmBlobUrl,
        },
        revokeBlobUrls: () => {
          URL.revokeObjectURL(jsBlobUrl);
          URL.revokeObjectURL(wasmBlobUrl);
        },
      };
    }

    // Final fallback to MediaPipe's built-in resolver if Blob URLs are unavailable
    const fallbackFileset = await FilesetResolver.forVisionTasks('/wasm');
    return {
      fileset: fallbackFileset,
      revokeBlobUrls: () => {},
    };
  }

  async ensureDetectorInitialized(): Promise<boolean> {
    if (this.isClosed) return false;
    if (this.handLandmarker) return true;
    if (!this.cachedModelBytes) {
      const checked = await this.checkCachedModel();
      if (this.isClosed) return false;
      if (checked.status !== 'ready') {
        this.lastErrorMessage =
          checked.status === 'error'
            ? checked.message
            : 'Falta descargar el modelo de mano (IA)';
        return false;
      }
    }
    if (this.initPromise) return this.initPromise;

    this.initPromise = (async () => {
      let resolved: Awaited<ReturnType<WebHandLandmarkerEngine['resolveVisionFileset']>>;
      try {
        resolved = await this.resolveVisionFileset();
      } catch {
        this.lastErrorMessage = 'No se pudo cargar el motor WebAssembly de visión (/wasm)';
        return false;
      }

      try {
        if (this.isClosed) return false;

        const modelBytes = this.cachedModelBytes;
        if (!modelBytes || !validateMediaPipeTaskBytes(modelBytes).valid) {
          await this.invalidateCachedModel();
          this.lastErrorMessage = 'El modelo en caché estaba dañado; descárgalo de nuevo.';
          return false;
        }
        const baseOptions = {
          modelAssetBuffer: modelBytes.slice(),
        };
        this.lastVideoTimestampMs = 0;
        this.consecutiveDetectErrors = 0;
        this.consecutiveSlowGpuFrames = 0;

        if (!this.forceCpuDelegate) {
          try {
            const gpuInstance = await HandLandmarker.createFromOptions(resolved.fileset, {
              baseOptions: { ...baseOptions, delegate: 'GPU' },
              runningMode: 'VIDEO',
              numHands: 1,
              minHandDetectionConfidence: 0.42,
              minHandPresenceConfidence: 0.4,
              minTrackingConfidence: 0.3,
            });
            if (this.isClosed) {
              gpuInstance.close();
              return false;
            }
            this.handLandmarker = gpuInstance;
            this.activeDelegate = 'GPU';
            this.lastErrorMessage = null;
            return true;
          } catch {
            if (this.isClosed) return false;
            this.forceCpuDelegate = true;
          }
        }

        const cpuInstance = await HandLandmarker.createFromOptions(resolved.fileset, {
          baseOptions: { ...baseOptions, delegate: 'CPU' },
          runningMode: 'VIDEO',
          numHands: 1,
          minHandDetectionConfidence: 0.42,
          minHandPresenceConfidence: 0.4,
          minTrackingConfidence: 0.3,
        });
        if (this.isClosed) {
          cpuInstance.close();
          return false;
        }
        this.handLandmarker = cpuInstance;
        this.activeDelegate = 'CPU';
        this.lastErrorMessage = null;
        return true;
      } catch {
        if (!this.cachedWasmBytes) {
          this.lastErrorMessage = 'No se pudo cargar el motor WebAssembly de visión (/wasm)';
        } else {
          await this.invalidateCachedModel();
          this.lastErrorMessage = 'El modelo guardado no se pudo abrir; toca Reintentar.';
        }
        return false;
      } finally {
        resolved.revokeBlobUrls();
        this.initPromise = null;
      }
    })();

    return this.initPromise;
  }

  isReady(): boolean {
    return this.handLandmarker !== null;
  }

  detectVideoFrame(
    video: HTMLVideoElement,
    nowMs: number,
    mirrorHorizontal: boolean,
    enableAirPush = false,
  ): ProcessedHandFrameOutput | null {
    if (!this.handLandmarker || video.readyState < 2 || video.videoWidth === 0 || video.videoHeight === 0) {
      return null;
    }

    this.postProcessor.syncFrameDimensions(video.videoWidth, video.videoHeight);

    // Strictly monotonic integer millisecond timestamp required by MediaPipe Tasks VIDEO mode
    const rawRounded = Math.max(1, Math.round(nowMs));
    const safeTimestampMs =
      rawRounded > this.lastVideoTimestampMs ? rawRounded : this.lastVideoTimestampMs + 1;
    this.lastVideoTimestampMs = safeTimestampMs;

    let result: HandLandmarkerResult;
    const detectStartMs = performance.now();
    try {
      result = this.handLandmarker.detectForVideo(video, safeTimestampMs);
      this.lastInferenceLatencyMs = Math.max(0, performance.now() - detectStartMs);
      this.consecutiveDetectErrors = 0;
      this.cpuRecoveryAttempts = 0;
      if (this.activeDelegate === 'GPU' && !this.forceCpuDelegate) {
        if (this.lastInferenceLatencyMs > SLOW_GPU_LATENCY_MS) {
          this.consecutiveSlowGpuFrames += 1;
          if (this.consecutiveSlowGpuFrames >= SLOW_GPU_CONSECUTIVE_FRAMES) {
            this.consecutiveSlowGpuFrames = 0;
            this.forceCpuDelegate = true;
            this.handLandmarker.close();
            this.handLandmarker = null;
            this.lastVideoTimestampMs = 0;
            this.statusListener?.({ status: 'reinitializing', delegate: 'CPU' });
            void this.ensureDetectorInitialized().then((ok) => {
              if (this.isClosed) return;
              if (ok) {
                this.statusListener?.({ status: 'ready', delegate: this.activeDelegate });
              } else {
                this.statusListener?.({
                  status: 'error',
                  error:
                    this.lastErrorMessage ??
                    'No se pudo cambiar el motor de visión a modo CPU en este navegador.',
                });
              }
            });
          }
        } else {
          this.consecutiveSlowGpuFrames = 0;
        }
      } else {
        this.consecutiveSlowGpuFrames = 0;
      }
    } catch {
      this.consecutiveSlowGpuFrames = 0;
      this.consecutiveDetectErrors++;
      if (this.activeDelegate === 'GPU' && this.consecutiveDetectErrors >= 2 && !this.forceCpuDelegate) {
        this.forceCpuDelegate = true;
        this.handLandmarker?.close();
        this.handLandmarker = null;
        this.lastVideoTimestampMs = 0;
        this.consecutiveDetectErrors = 0;
        this.statusListener?.({ status: 'reinitializing', delegate: 'CPU' });
        void this.ensureDetectorInitialized().then((ok) => {
          if (this.isClosed) return;
          if (ok) {
            this.statusListener?.({ status: 'ready', delegate: this.activeDelegate });
          } else {
            this.statusListener?.({
              status: 'error',
              error:
                this.lastErrorMessage ??
                'No se pudo cambiar el motor de visión a modo CPU en este navegador.',
            });
          }
        });
      } else if (this.activeDelegate === 'CPU' && this.consecutiveDetectErrors >= 5) {
        this.handLandmarker?.close();
        this.handLandmarker = null;
        this.lastVideoTimestampMs = 0;
        this.consecutiveDetectErrors = 0;
        if (this.cpuRecoveryAttempts < 1) {
          this.cpuRecoveryAttempts += 1;
          this.statusListener?.({ status: 'reinitializing', delegate: 'CPU' });
          void this.ensureDetectorInitialized().then((ok) => {
            if (this.isClosed) return;
            if (ok) {
              this.statusListener?.({ status: 'ready', delegate: this.activeDelegate });
            } else {
              this.statusListener?.({
                status: 'error',
                error:
                  this.lastErrorMessage ??
                  'El motor de visión en modo CPU falló al procesar vídeo.',
              });
            }
          });
        } else {
          const msg = 'El motor de visión falló repetidamente durante el análisis.';
          this.lastErrorMessage = msg;
          this.statusListener?.({ status: 'error', error: msg });
        }
      }
      return null;
    }

    return this.postProcessor.process(result, nowMs, mirrorHorizontal, enableAirPush);
  }

  resetTransientStates(): void {
    this.postProcessor.resetTransientStates();
  }

  close(): void {
    this.isClosed = true;
    this.statusListener = null;
    this.cpuRecoveryAttempts = 0;
    this.abortController?.abort();
    this.handLandmarker?.close();
    this.handLandmarker = null;
    this.lastVideoTimestampMs = 0;
    this.resetTransientStates();
  }
}

export { HAND_CONNECTIONS, GestureType };
