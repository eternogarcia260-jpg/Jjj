import test from 'node:test';
import assert from 'node:assert/strict';
import type { CacheStorageLike } from '../vision/webHandLandmarker';
import {
  isGzipBytes,
  repackVoskZipToTarGz,
  validateAndExtractVoskZipEntries,
  validateVoskTarGzBytes,
  VOSK_MODEL_CACHE_KEY,
  VOSK_MODEL_CACHE_NAME,
  WebVoskModelManager,
} from './webVoskModelManager';

function writeU16(buf: Uint8Array, offset: number, val: number): void {
  buf[offset] = val & 0xff;
  buf[offset + 1] = (val >> 8) & 0xff;
}

function writeU32(buf: Uint8Array, offset: number, val: number): void {
  buf[offset] = val & 0xff;
  buf[offset + 1] = (val >> 8) & 0xff;
  buf[offset + 2] = (val >> 16) & 0xff;
  buf[offset + 3] = (val >>> 24) & 0xff;
}

function buildStoredZip(files: Array<{ name: string; data: Uint8Array }>): Uint8Array {
  const enc = new TextEncoder();
  const localParts: Uint8Array[] = [];
  const cdParts: Uint8Array[] = [];
  let offset = 0;

  for (const f of files) {
    const nameBytes = enc.encode(f.name);
    const local = new Uint8Array(30 + nameBytes.length + f.data.length);
    writeU32(local, 0, 0x04034b50);
    writeU16(local, 4, 20);
    writeU16(local, 8, 0);
    writeU32(local, 18, f.data.length);
    writeU32(local, 22, f.data.length);
    writeU16(local, 26, nameBytes.length);
    local.set(nameBytes, 30);
    local.set(f.data, 30 + nameBytes.length);
    localParts.push(local);

    const cd = new Uint8Array(46 + nameBytes.length);
    writeU32(cd, 0, 0x02014b50);
    writeU16(cd, 4, 20);
    writeU16(cd, 6, 20);
    writeU16(cd, 10, 0);
    writeU32(cd, 20, f.data.length);
    writeU32(cd, 24, f.data.length);
    writeU16(cd, 28, nameBytes.length);
    writeU32(cd, 42, offset);
    cd.set(nameBytes, 46);
    cdParts.push(cd);

    offset += local.length;
  }

  const cdSize = cdParts.reduce((s, p) => s + p.length, 0);
  const eocd = new Uint8Array(22);
  writeU32(eocd, 0, 0x06054b50);
  writeU16(eocd, 8, files.length);
  writeU16(eocd, 10, files.length);
  writeU32(eocd, 12, cdSize);
  writeU32(eocd, 16, offset);

  const total = offset + cdSize + eocd.length;
  const out = new Uint8Array(total);
  let cursor = 0;
  for (const p of localParts) {
    out.set(p, cursor);
    cursor += p.length;
  }
  for (const p of cdParts) {
    out.set(p, cursor);
    cursor += p.length;
  }
  out.set(eocd, cursor);
  return out;
}

test('validateAndExtractVoskZipEntries and repackVoskZipToTarGz convert valid Spanish Vosk ZIP into valid .tar.gz', async () => {
  const zip = buildStoredZip([
    { name: 'vosk-model-small-es-0.42/am/final.mdl', data: new Uint8Array([1, 2, 3, 4]) },
    { name: 'vosk-model-small-es-0.42/conf/mfcc.conf', data: new TextEncoder().encode('--sample-frequency=16000\n') },
  ]);

  const parsed = validateAndExtractVoskZipEntries(zip);
  assert.equal(parsed.valid, true);
  assert.equal(parsed.entries.length, 2);

  const tarGz = await repackVoskZipToTarGz(zip);
  assert.equal(isGzipBytes(tarGz), true);
  assert.equal(validateVoskTarGzBytes(tarGz).valid, true);
});

test('validateAndExtractVoskZipEntries rejects HTML captive portals, incomplete archives, and path traversal', () => {
  const html = new TextEncoder().encode('<!DOCTYPE html><html><body>Captive Wi-Fi</body></html>'.padEnd(100, ' '));
  const portalRes = validateAndExtractVoskZipEntries(html);
  assert.equal(portalRes.valid, false);
  assert.ok(portalRes.errorReason?.includes('portal Wi-Fi'));

  const incompleteZip = buildStoredZip([
    { name: 'vosk-model-small-es-0.42/README', data: new Uint8Array([1, 2, 3]) },
  ]);
  assert.equal(validateAndExtractVoskZipEntries(incompleteZip).valid, false);

  const traversalZip = buildStoredZip([
    { name: '../am/final.mdl', data: new Uint8Array([1, 2]) },
    { name: 'conf/mfcc.conf', data: new Uint8Array([1, 2]) },
  ]);
  assert.equal(validateAndExtractVoskZipEntries(traversalZip).valid, false);
});

test('WebVoskModelManager checks cached .tar.gz model and detects ready state', async () => {
  const zip = buildStoredZip([
    { name: 'vosk-model-small-es-0.42/am/final.mdl', data: new Uint8Array(64) },
    { name: 'vosk-model-small-es-0.42/conf/mfcc.conf', data: new TextEncoder().encode('--sample-frequency=16000') },
  ]);
  const tarGz = await repackVoskZipToTarGz(zip);
  const store = new Map<string, ArrayBuffer>();
  const mockStorage: CacheStorageLike = {
    open: async (name) => {
      assert.equal(name, VOSK_MODEL_CACHE_NAME);
      return {
        match: async (key) => {
          const buf = store.get(key);
          if (!buf) return undefined;
          return new Response(buf);
        },
        put: async (key, resp) => {
          store.set(key, await resp.arrayBuffer());
        },
        delete: async (key) => store.delete(key),
      };
    },
  };

  const manager = new WebVoskModelManager();
  assert.equal((await manager.checkCachedModel(mockStorage)).status, 'not_installed');

  store.set(VOSK_MODEL_CACHE_KEY, tarGz.slice().buffer);
  const readyState = await manager.checkCachedModel(mockStorage);
  assert.equal(readyState.status, 'ready');
  assert.ok(manager.getCachedModelBytes()?.byteLength === tarGz.byteLength);
  manager.close();
});
