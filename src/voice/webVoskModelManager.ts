import {
  hasStorageQuotaForBytes,
  requestPersistentStorage,
} from '../data/webPreferences';
import type { VoiceModelState } from '../model/gestureModels';
import type { CacheStorageLike } from '../vision/webHandLandmarker';

export const VOSK_MODEL_CACHE_NAME = 'gestocam-vosk-model-v1';
export const VOSK_MODEL_CACHE_KEY = '/models/vosk-model-small-es-0.42.tar.gz';

export const OFFICIAL_VOSK_ZIP_URLS = [
  'https://huggingface.co/rhasspy/vosk-models/resolve/main/es/vosk-model-small-es-0.42.zip',
  '/models/vosk-model-small-es-0.42.zip',
];

export const OFFICIAL_VOSK_TARGZ_URLS = ['/models/vosk-model-small-es-0.42.tar.gz'];

const MAX_ARCHIVE_BYTES = 96 * 1024 * 1024;
const MAX_TOTAL_DECOMPRESSED_BYTES = 160 * 1024 * 1024;
const MAX_ZIP_ENTRIES = 256;
const ESTIMATED_DOWNLOAD_BYTES = 39_817_833;
const MODEL_DOWNLOAD_STALL_TIMEOUT_MS = 25_000;

export interface VoskArchiveValidationResult {
  valid: boolean;
  format?: 'zip' | 'targz';
  errorReason?: string;
}

export interface ParsedZipEntry {
  name: string;
  method: number;
  compressedSize: number;
  uncompressedSize: number;
  compressedData: Uint8Array;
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

function hasCaptivePortalPrefix(bytes: Uint8Array): boolean {
  const headSlice = bytes.subarray(0, Math.min(64, bytes.byteLength));
  let headText = '';
  for (let i = 0; i < headSlice.length; i++) {
    headText += String.fromCharCode(headSlice[i]);
  }
  const trimmedHead = headText.trimStart().toLowerCase();
  return (
    trimmedHead.startsWith('<html') ||
    trimmedHead.startsWith('<!doc') ||
    trimmedHead.startsWith('<head') ||
    trimmedHead.startsWith('<?xml') ||
    trimmedHead.startsWith('{')
  );
}

export function isGzipBytes(bytes: Uint8Array): boolean {
  return bytes.byteLength >= 10 && bytes[0] === 0x1f && bytes[1] === 0x8b && bytes[2] === 0x08;
}

export function validateVoskTarGzBytes(bytes: Uint8Array): VoskArchiveValidationResult {
  if (bytes.byteLength < 64) {
    return { valid: false, errorReason: 'Archivo de voz inválido o incompleto' };
  }
  if (hasCaptivePortalPrefix(bytes)) {
    return {
      valid: false,
      errorReason: 'Tu conexión bloqueó la descarga del modelo de voz (portal Wi-Fi)',
    };
  }
  if (bytes.byteLength > MAX_ARCHIVE_BYTES) {
    return { valid: false, errorReason: 'El archivo de voz supera el tamaño máximo permitido' };
  }
  if (!isGzipBytes(bytes)) {
    return { valid: false, errorReason: 'Archivo de voz .tar.gz inválido' };
  }
  return { valid: true, format: 'targz' };
}

export function validateAndExtractVoskZipEntries(bytes: Uint8Array): {
  valid: boolean;
  errorReason?: string;
  entries: ParsedZipEntry[];
} {
  if (bytes.byteLength < 64) {
    return { valid: false, errorReason: 'Archivo de voz inválido o incompleto', entries: [] };
  }
  if (hasCaptivePortalPrefix(bytes)) {
    return {
      valid: false,
      errorReason: 'Tu conexión bloqueó la descarga del modelo de voz (portal Wi-Fi)',
      entries: [],
    };
  }
  if (bytes.byteLength > MAX_ARCHIVE_BYTES) {
    return {
      valid: false,
      errorReason: 'El archivo de voz supera el tamaño máximo permitido',
      entries: [],
    };
  }

  let pkOffset = -1;
  const limit = Math.min(60, bytes.byteLength - 4);
  for (let i = 0; i <= limit; i++) {
    if (
      bytes[i] === 0x50 &&
      bytes[i + 1] === 0x4b &&
      bytes[i + 2] === 0x03 &&
      bytes[i + 3] === 0x04
    ) {
      pkOffset = i;
      break;
    }
    if (bytes[i] !== 0) break;
  }
  if (pkOffset < 0) {
    return { valid: false, errorReason: 'Archivo ZIP de voz dañado o incompleto', entries: [] };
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
    return { valid: false, errorReason: 'Archivo ZIP de voz dañado o incompleto', entries: [] };
  }

  const cdEnd = cdOffset + cdSize;
  const decoder = new TextDecoder('utf-8', { fatal: false });
  let cursor = cdOffset;
  let entryCount = 0;
  let totalUncompressedBytes = 0;
  let hasAcousticModel = false;
  let hasMfccConfig = false;
  const entries: ParsedZipEntry[] = [];

  while (cursor + 46 <= cdEnd) {
    if (
      bytes[cursor] !== 0x50 ||
      bytes[cursor + 1] !== 0x4b ||
      bytes[cursor + 2] !== 0x01 ||
      bytes[cursor + 3] !== 0x02
    ) {
      return { valid: false, errorReason: 'Archivo ZIP de voz dañado o incompleto', entries: [] };
    }
    entryCount++;
    if (entryCount > MAX_ZIP_ENTRIES) {
      return { valid: false, errorReason: 'Archivo ZIP demasiado complejo o no seguro', entries: [] };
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
      return { valid: false, errorReason: 'Archivo ZIP de voz dañado o incompleto', entries: [] };
    }

    const name = decoder.decode(bytes.subarray(nameStart, nameEnd));
    if (name.includes('..') || name.startsWith('/') || name.includes('\\')) {
      return { valid: false, errorReason: 'Archivo ZIP de voz no seguro', entries: [] };
    }

    if (uncompressedSize > MAX_TOTAL_DECOMPRESSED_BYTES) {
      return { valid: false, errorReason: 'Archivo ZIP demasiado grande o no seguro', entries: [] };
    }
    totalUncompressedBytes += uncompressedSize;
    if (totalUncompressedBytes > MAX_TOTAL_DECOMPRESSED_BYTES) {
      return { valid: false, errorReason: 'Archivo ZIP demasiado grande o no seguro', entries: [] };
    }

    const lowerName = name.toLowerCase();
    if (lowerName.endsWith('am/final.mdl')) hasAcousticModel = true;
    if (lowerName.endsWith('conf/mfcc.conf')) hasMfccConfig = true;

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
      return { valid: false, errorReason: 'Archivo ZIP de voz dañado o incompleto', entries: [] };
    }

    const localNameLen = readUint16LE(bytes, matchedLocalHeader + 26);
    const localExtraLen = readUint16LE(bytes, matchedLocalHeader + 28);
    const dataStart = matchedLocalHeader + 30 + localNameLen + localExtraLen;
    if (dataStart + compressedSize > cdOffset) {
      return { valid: false, errorReason: 'Archivo ZIP de voz dañado o incompleto', entries: [] };
    }

    if (method !== 0 && method !== 8) {
      return {
        valid: false,
        errorReason: `Método ZIP no compatible (${method})`,
        entries: [],
      };
    }

    entries.push({
      name,
      method,
      compressedSize,
      uncompressedSize,
      compressedData: bytes.subarray(dataStart, dataStart + compressedSize),
    });

    cursor = nextCursor;
  }

  if (!hasAcousticModel || !hasMfccConfig) {
    return {
      valid: false,
      errorReason: 'El archivo descargado no contiene un modelo Vosk completo',
      entries: [],
    };
  }

  return { valid: true, entries };
}

async function decompressDeflateRaw(compressed: Uint8Array): Promise<Uint8Array> {
  if (typeof DecompressionStream === 'undefined') {
    throw new Error('DecompressionStream no disponible en este navegador');
  }
  const stream = new Blob([compressed.slice().buffer])
    .stream()
    .pipeThrough(new DecompressionStream('deflate-raw'));
  const ab = await new Response(stream).arrayBuffer();
  return new Uint8Array(ab);
}

async function compressGzip(rawBytes: Uint8Array): Promise<Uint8Array> {
  if (typeof CompressionStream === 'undefined') {
    throw new Error('CompressionStream no disponible en este navegador');
  }
  const stream = new Blob([rawBytes.slice().buffer])
    .stream()
    .pipeThrough(new CompressionStream('gzip'));
  const ab = await new Response(stream).arrayBuffer();
  return new Uint8Array(ab);
}

function writeOctalField(
  buf: Uint8Array,
  offset: number,
  length: number,
  value: number,
): void {
  const octal = Math.max(0, Math.floor(value)).toString(8).padStart(length - 1, '0');
  for (let i = 0; i < length - 1; i++) {
    buf[offset + i] = octal.charCodeAt(i);
  }
  buf[offset + length - 1] = 0;
}

function createUstarHeader(name: string, size: number, isDir: boolean): Uint8Array {
  const header = new Uint8Array(512);
  const encoder = new TextEncoder();
  const cleanName = name.replace(/^\/+/, '');

  let fileName = cleanName;
  let prefix = '';
  const nameBytes = encoder.encode(cleanName);
  if (nameBytes.length > 100) {
    const slashIdx = cleanName.lastIndexOf('/');
    if (slashIdx > 0) {
      prefix = cleanName.slice(0, slashIdx);
      fileName = cleanName.slice(slashIdx + 1);
    }
  }

  const encodedName = encoder.encode(fileName);
  header.set(encodedName.subarray(0, Math.min(100, encodedName.length)), 0);
  writeOctalField(header, 100, 8, isDir ? 0o755 : 0o644);
  writeOctalField(header, 108, 8, 0);
  writeOctalField(header, 116, 8, 0);
  writeOctalField(header, 124, 12, isDir ? 0 : size);
  writeOctalField(header, 136, 12, Math.floor(Date.now() / 1000));

  for (let i = 148; i < 156; i++) {
    header[i] = 0x20;
  }
  header[156] = isDir ? 0x35 : 0x30; // '5' dir, '0' file
  header.set(encoder.encode('ustar\0'), 257);
  header.set(encoder.encode('00'), 263);

  if (prefix) {
    const encodedPrefix = encoder.encode(prefix);
    header.set(encodedPrefix.subarray(0, Math.min(155, encodedPrefix.length)), 345);
  }

  let checksum = 0;
  for (let i = 0; i < 512; i++) {
    checksum += header[i];
  }
  const chkStr = checksum.toString(8).padStart(6, '0');
  for (let i = 0; i < 6; i++) {
    header[148 + i] = chkStr.charCodeAt(i);
  }
  header[154] = 0;
  header[155] = 0x20;
  return header;
}

/**
 * Converts a validated Vosk ZIP archive into a deterministic `.tar.gz` archive
 * compatible with `vosk-browser`'s WebAssembly loader (`Model(url)`).
 */
export async function repackVoskZipToTarGz(zipBytes: Uint8Array): Promise<Uint8Array> {
  const parsed = validateAndExtractVoskZipEntries(zipBytes);
  if (!parsed.valid) {
    throw new Error(parsed.errorReason ?? 'Archivo ZIP de voz inválido');
  }

  const tarBlocks: Uint8Array[] = [];
  let totalTarBytes = 0;

  for (const entry of parsed.entries) {
    const isDir = entry.name.endsWith('/');
    if (isDir) {
      const hdr = createUstarHeader(entry.name, 0, true);
      tarBlocks.push(hdr);
      totalTarBytes += hdr.byteLength;
      continue;
    }

    const fileData =
      entry.method === 0
        ? entry.compressedData
        : await decompressDeflateRaw(entry.compressedData);

    const hdr = createUstarHeader(entry.name, fileData.byteLength, false);
    tarBlocks.push(hdr, fileData);
    totalTarBytes += hdr.byteLength + fileData.byteLength;

    const remainder = fileData.byteLength % 512;
    if (remainder !== 0) {
      const pad = new Uint8Array(512 - remainder);
      tarBlocks.push(pad);
      totalTarBytes += pad.byteLength;
    }
  }

  // Two 512-byte EOF zero blocks
  const eofBlocks = new Uint8Array(1024);
  tarBlocks.push(eofBlocks);
  totalTarBytes += eofBlocks.byteLength;

  const tarBuffer = new Uint8Array(totalTarBytes);
  let cursor = 0;
  for (const block of tarBlocks) {
    tarBuffer.set(block, cursor);
    cursor += block.byteLength;
  }

  return compressGzip(tarBuffer);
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
 * Deletes stale `blob_` entries left behind in Emscripten's `/vosk` IDBFS store across sessions
 * so repeated Blob URL loads never accumulate duplicate extracted models in IndexedDB.
 */
export async function pruneStaleVoskIndexedDbEntries(): Promise<void> {
  if (typeof indexedDB === 'undefined') return;
  try {
    await new Promise<void>((resolve) => {
      const req = indexedDB.open('/vosk');
      req.onerror = () => resolve();
      req.onupgradeneeded = () => {
        // Do not initialize empty IDBFS schema manually
        req.transaction?.abort();
        resolve();
      };
      req.onsuccess = () => {
        const db = req.result;
        try {
          if (!db.objectStoreNames.contains('FILE_DATA')) {
            db.close();
            resolve();
            return;
          }
          const tx = db.transaction('FILE_DATA', 'readwrite');
          const store = tx.objectStore('FILE_DATA');
          const keysReq = store.getAllKeys();
          keysReq.onsuccess = () => {
            const keys = keysReq.result ?? [];
            for (const key of keys) {
              if (typeof key === 'string' && key.includes('/blob_')) {
                store.delete(key);
              }
            }
          };
          tx.oncomplete = () => {
            db.close();
            resolve();
          };
          tx.onerror = () => {
            db.close();
            resolve();
          };
        } catch {
          db.close();
          resolve();
        }
      };
    });
  } catch {
    // Ignore IDB cleanup failures in restricted contexts
  }
}

export class WebVoskModelManager {
  private cachedTarGzBytes: Uint8Array | null = null;
  private abortController: AbortController | null = null;
  private downloadToken = 0;
  private isClosed = false;

  getCachedModelBytes(): Uint8Array | null {
    return this.cachedTarGzBytes;
  }

  async invalidateCachedModel(cacheStorage?: CacheStorageLike | null): Promise<void> {
    this.cachedTarGzBytes = null;
    const storage =
      cacheStorage !== undefined
        ? cacheStorage
        : typeof caches !== 'undefined'
          ? caches
          : null;
    if (!storage) return;
    try {
      const cache = await storage.open(VOSK_MODEL_CACHE_NAME);
      await cache.delete?.(VOSK_MODEL_CACHE_KEY);
    } catch {
      // Cache API unavailable
    }
  }

  async checkCachedModel(cacheStorage?: CacheStorageLike | null): Promise<VoiceModelState> {
    if (this.cachedTarGzBytes) {
      const check = validateVoskTarGzBytes(this.cachedTarGzBytes);
      if (check.valid) {
        const mb = (this.cachedTarGzBytes.byteLength / 1_048_576).toFixed(1);
        return {
          status: 'ready',
          sourceLabel: `Instalado (${mb} MB)`,
          sizeBytes: this.cachedTarGzBytes.byteLength,
        };
      }
      await this.invalidateCachedModel(cacheStorage);
    }

    const storage =
      cacheStorage !== undefined
        ? cacheStorage
        : typeof caches !== 'undefined'
          ? caches
          : null;
    if (!storage) {
      return { status: 'not_installed' };
    }

    try {
      const cache = await storage.open(VOSK_MODEL_CACHE_NAME);
      const cachedResp = await cache.match(VOSK_MODEL_CACHE_KEY);
      if (!cachedResp) {
        return { status: 'not_installed' };
      }
      const buf = new Uint8Array(await cachedResp.arrayBuffer());
      const validation = validateVoskTarGzBytes(buf);
      if (validation.valid) {
        this.cachedTarGzBytes = buf;
        const mb = (buf.byteLength / 1_048_576).toFixed(1);
        return {
          status: 'ready',
          sourceLabel: `Descargado (${mb} MB)`,
          sizeBytes: buf.byteLength,
        };
      }
      await cache.delete?.(VOSK_MODEL_CACHE_KEY);
    } catch {
      // Cache API unavailable
    }
    return { status: 'not_installed' };
  }

  async downloadOfficialModel(
    onState: (state: VoiceModelState) => void,
    cacheStorage?: CacheStorageLike | null,
  ): Promise<VoiceModelState> {
    this.abortController?.abort();
    const token = ++this.downloadToken;
    const controller = new AbortController();
    this.abortController = controller;
    const isCancelled = () =>
      controller.signal.aborted || token !== this.downloadToken || this.isClosed;

    onState({ status: 'downloading', progress: 0.02 });

    const candidateSources: Array<{ url: string; kind: 'targz' | 'zip' }> = [
      ...OFFICIAL_VOSK_TARGZ_URLS.map((url) => ({ url, kind: 'targz' as const })),
      ...OFFICIAL_VOSK_ZIP_URLS.map((url) => ({ url, kind: 'zip' as const })),
    ];

    let lastError = 'No se pudo descargar el modelo de voz español';
    for (const candidate of candidateSources) {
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
        const resp = await fetch(candidate.url, {
          credentials: 'omit',
          signal: controller.signal,
        });
        if (isCancelled()) {
          return { status: 'not_installed' };
        }
        if (!resp.ok) {
          lastError = `Error del servidor (HTTP ${resp.status}) al descargar voz`;
          continue;
        }
        const contentType = (resp.headers.get('content-type') ?? '').toLowerCase();
        if (
          contentType.includes('text/html') ||
          contentType.includes('application/json') ||
          contentType.includes('text/plain')
        ) {
          lastError = 'Tu conexión devolvió una página web en vez del modelo de voz';
          continue;
        }

        const totalHeader = Number(resp.headers.get('content-length') ?? '0');
        if (totalHeader > MAX_ARCHIVE_BYTES) {
          lastError = 'El modelo de voz supera el límite permitido (96 MB)';
          continue;
        }

        const totalBytes = Math.max(totalHeader, ESTIMATED_DOWNLOAD_BYTES);
        const reader = resp.body?.getReader();
        let downloadedBytes: Uint8Array;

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
              if (received > MAX_ARCHIVE_BYTES) {
                await reader.cancel();
                throw new Error('El archivo supera el límite permitido');
              }
              chunks.push(value);
              onState({
                status: 'downloading',
                progress: Math.min(0.92, Math.max(0.02, (received / totalBytes) * 0.92)),
              });
            }
          }
          downloadedBytes = new Uint8Array(received);
          let offset = 0;
          for (const chunk of chunks) {
            downloadedBytes.set(chunk, offset);
            offset += chunk.byteLength;
          }
        } else {
          bumpStallTimer();
          downloadedBytes = new Uint8Array(await resp.arrayBuffer());
        }

        if (isCancelled()) {
          return { status: 'not_installed' };
        }

        let tarGzBytes: Uint8Array;
        if (candidate.kind === 'targz') {
          const check = validateVoskTarGzBytes(downloadedBytes);
          if (!check.valid) {
            lastError = check.errorReason ?? 'Archivo .tar.gz de voz inválido';
            continue;
          }
          tarGzBytes = downloadedBytes;
        } else {
          onState({ status: 'downloading', progress: 0.95 });
          tarGzBytes = await repackVoskZipToTarGz(downloadedBytes);
          const check = validateVoskTarGzBytes(tarGzBytes);
          if (!check.valid) {
            lastError = check.errorReason ?? 'Error al preparar modelo Vosk';
            continue;
          }
        }

        if (isCancelled()) {
          return { status: 'not_installed' };
        }

        const storage =
          cacheStorage !== undefined
            ? cacheStorage
            : typeof caches !== 'undefined'
              ? caches
              : null;
        if (storage) {
          try {
            const hasQuota = await hasStorageQuotaForBytes(tarGzBytes.byteLength);
            if (hasQuota) {
              await requestPersistentStorage();
              const cache = await storage.open(VOSK_MODEL_CACHE_NAME);
              if (isCancelled()) {
                return { status: 'not_installed' };
              }
              await cache.put(
                VOSK_MODEL_CACHE_KEY,
                new Response(toExactArrayBuffer(tarGzBytes), {
                  headers: { 'Content-Type': 'application/gzip' },
                }),
              );
            }
          } catch {
            // Non-fatal if browser quota is tight; still usable in memory
          }
        }

        if (isCancelled()) {
          return { status: 'not_installed' };
        }

        this.cachedTarGzBytes = tarGzBytes;
        const mb = (tarGzBytes.byteLength / 1_048_576).toFixed(1);
        const readyState: VoiceModelState = {
          status: 'ready',
          sourceLabel: `Descargado (${mb} MB)`,
          sizeBytes: tarGzBytes.byteLength,
        };
        onState(readyState);
        return readyState;
      } catch (err) {
        if (isCancelled()) {
          return { status: 'not_installed' };
        }
        lastError =
          err instanceof Error
            ? `Error de red al descargar voz: ${err.message}`
            : 'Sin conexión para descargar modelo de voz';
      } finally {
        if (stallTimer) clearTimeout(stallTimer);
      }
    }

    if (isCancelled()) {
      return { status: 'not_installed' };
    }

    const errState: VoiceModelState = { status: 'error', message: lastError };
    onState(errState);
    return errState;
  }

  cancelDownload(): void {
    this.downloadToken += 1;
    this.abortController?.abort();
    this.abortController = null;
  }

  close(): void {
    this.isClosed = true;
    this.cancelDownload();
  }
}
