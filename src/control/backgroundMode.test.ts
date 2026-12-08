import test from 'node:test';
import assert from 'node:assert/strict';
import {
  activateBackgroundMode,
  detectBackgroundCapabilities,
  formatBackgroundFailureMessage,
} from './backgroundMode';

test('detectBackgroundCapabilities identifies documentPiP, videoPiP, iframe, mobile, and native bridge cleanly', () => {
  const caps = detectBackgroundCapabilities({
    win: {
      AndroidGestoCam: { setBackgroundMode: () => true },
      documentPictureInPicture: { requestWindow: async () => ({} as Window) },
      self: { id: 1 },
      top: { id: 2 },
      matchMedia: () => ({ matches: true }),
    },
    doc: { pictureInPictureEnabled: true },
    nav: { userAgent: 'Mozilla/5.0 (Linux; Android 14)' },
    videoEl: { requestPictureInPicture: async () => ({}) },
  });

  assert.deepEqual(caps, {
    hasNativeBridge: true,
    supportsDocumentPip: true,
    supportsVideoPip: true,
    isEmbeddedIframe: true,
    isTouchMobileDevice: true,
  });
});

test('formatBackgroundFailureMessage explains mobile, iframe, desktop unsupported, and blocked states clearly', () => {
  const mobileMsg = formatBackgroundFailureMessage('pip_unsupported', {
    hasNativeBridge: false,
    supportsDocumentPip: false,
    supportsVideoPip: false,
    isEmbeddedIframe: false,
    isTouchMobileDevice: true,
  });
  assert.match(mobileMsg, /móvil/i);
  assert.match(mobileMsg, /Accesibilidad/i);

  const iframeMsg = formatBackgroundFailureMessage('pip_blocked', {
    hasNativeBridge: false,
    supportsDocumentPip: false,
    supportsVideoPip: false,
    isEmbeddedIframe: true,
    isTouchMobileDevice: false,
  });
  assert.match(iframeMsg, /incrustado|pestaña/i);

  const deniedMsg = formatBackgroundFailureMessage(
    'camera_denied',
    {
      hasNativeBridge: false,
      supportsDocumentPip: true,
      supportsVideoPip: true,
      isEmbeddedIframe: false,
      isTouchMobileDevice: false,
    },
    'Permiso de cámara requerido o revocado',
  );
  assert.equal(deniedMsg, 'Permiso de cámara requerido o revocado');
});

test('activateBackgroundMode uses native Android bridge when present and rolls back if camera fails', async () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const bridgeStates: boolean[] = [];

  g.window = {
    AndroidGestoCam: {
      setBackgroundMode: (enable: boolean) => {
        bridgeStates.push(enable);
        return true;
      },
    },
  };

  try {
    const failed = await activateBackgroundMode({
      ensureCameraReady: async () => ({
        active: false,
        cameraError: 'Permiso denegado',
        denied: true,
      }),
      getPrimaryVideo: () => null,
      onToggleSoftPause: () => {},
      onStopDetector: () => {},
      onExternalClose: () => {},
    });
    assert.equal(failed.ok, false);
    if (!failed.ok) {
      assert.equal(failed.reason, 'camera_denied');
    }
    assert.deepEqual(bridgeStates, [true, false]);

    bridgeStates.length = 0;
    const succeeded = await activateBackgroundMode({
      ensureCameraReady: async () => ({ active: true, cameraError: null, denied: false }),
      getPrimaryVideo: () => null,
      onToggleSoftPause: () => {},
      onStopDetector: () => {},
      onExternalClose: () => {},
    });
    assert.equal(succeeded.ok, true);
    if (succeeded.ok) {
      assert.equal(succeeded.session.kind, 'native_bridge');
      await succeeded.session.close();
      assert.deepEqual(bridgeStates, [true, false]);
    }
  } finally {
    g.window = prevWindow;
  }
});

test('activateBackgroundMode fails honestly when PiP is unsupported instead of faking active state', async () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;

  g.window = {
    self: {},
    top: undefined,
  };
  g.document = {
    pictureInPictureEnabled: false,
  };

  try {
    const res = await activateBackgroundMode({
      ensureCameraReady: async () => ({ active: true, cameraError: null, denied: false }),
      getPrimaryVideo: () => null,
      onToggleSoftPause: () => {},
      onStopDetector: () => {},
      onExternalClose: () => {},
    });
    assert.equal(res.ok, false);
    if (!res.ok) {
      assert.equal(res.reason, 'pip_unsupported');
      assert.ok(res.message.length > 20);
    }
  } finally {
    g.window = prevWindow;
    g.document = prevDocument;
  }
});

test('activateBackgroundMode reports pip_blocked when Document PiP throws NotAllowedError and no video fallback works', async () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;

  g.window = {
    self: {},
    top: {},
    documentPictureInPicture: {
      requestWindow: async () => {
        throw new DOMException('Blocked', 'NotAllowedError');
      },
    },
  };
  g.document = {
    pictureInPictureEnabled: false,
  };

  try {
    const res = await activateBackgroundMode({
      ensureCameraReady: async () => ({ active: true, cameraError: null, denied: false }),
      getPrimaryVideo: () => null,
      onToggleSoftPause: () => {},
      onStopDetector: () => {},
      onExternalClose: () => {},
    });
    assert.equal(res.ok, false);
    if (!res.ok) {
      assert.equal(res.reason, 'pip_blocked');
    }
  } finally {
    g.window = prevWindow;
    g.document = prevDocument;
  }
});

test('activateBackgroundMode returns pip_cancelled when Document PiP window is closed before camera resolves', async () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;

  const listeners = new Map<string, Set<() => void>>();
  const fakePipDoc = {
    title: '',
    head: null,
    body: {
      innerHTML: '',
      append: () => {},
      appendChild: () => {},
    },
    createElement: (tag: string) => ({
      tagName: tag,
      className: '',
      textContent: '',
      clientWidth: 320,
      clientHeight: 176,
      width: 320,
      height: 176,
      type: '',
      style: {},
      classList: {
        add: () => {},
        remove: () => {},
        contains: () => false,
      },
      append: () => {},
      appendChild: () => {},
      addEventListener: () => {},
      removeEventListener: () => {},
      getContext: () => null,
    }),
  };

  const fakePipWin = {
    closed: false,
    document: fakePipDoc,
    addEventListener: (type: string, cb: () => void) => {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type)!.add(cb);
    },
    removeEventListener: (type: string, cb: () => void) => {
      listeners.get(type)?.delete(cb);
    },
    close: () => {
      fakePipWin.closed = true;
    },
  };

  g.window = {
    self: {},
    top: {},
    documentPictureInPicture: {
      requestWindow: async () => fakePipWin as unknown as Window,
    },
  };
  g.document = {
    pictureInPictureEnabled: false,
  };

  let externalCloseCalls = 0;
  try {
    const res = await activateBackgroundMode({
      ensureCameraReady: async () => {
        fakePipWin.closed = true;
        for (const cb of [...(listeners.get('pagehide') ?? [])]) {
          cb();
        }
        return { active: true, cameraError: null, denied: false };
      },
      getPrimaryVideo: () => null,
      onToggleSoftPause: () => {},
      onStopDetector: () => {},
      onExternalClose: () => {
        externalCloseCalls += 1;
      },
    });
    assert.equal(res.ok, false);
    if (!res.ok) {
      assert.equal(res.reason, 'pip_cancelled');
    }
    assert.equal(
      externalCloseCalls,
      0,
      'Closing Document PiP before camera resolves must not trigger onExternalClose',
    );

    // Now test normal activation followed by user closing PiP later -> onExternalClose fires once
    fakePipWin.closed = false;
    listeners.clear();
    const okRes = await activateBackgroundMode({
      ensureCameraReady: async () => ({ active: true, cameraError: null, denied: false }),
      getPrimaryVideo: () => null,
      onToggleSoftPause: () => {},
      onStopDetector: () => {},
      onExternalClose: () => {
        externalCloseCalls += 1;
      },
    });
    assert.equal(okRes.ok, true);
    fakePipWin.closed = true;
    for (const cb of [...(listeners.get('pagehide') ?? [])]) {
      cb();
    }
    assert.equal(externalCloseCalls, 1);
  } finally {
    g.window = prevWindow;
    g.document = prevDocument;
  }
});
