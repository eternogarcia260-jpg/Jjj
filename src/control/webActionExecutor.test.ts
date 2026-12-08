import test from 'node:test';
import assert from 'node:assert/strict';
import { DeviceAction, GestureType, WandPointerMode } from '../model/gestureModels';
import {
  accumulateDragScrollStep,
  cancelActiveWebDrag,
  cleanupWebActionExecutor,
  computeTouchDragScrollDelta,
  dispatchWebWandClickAt,
  dispatchWebWandDragPhase,
  executeBrowserAndBridgeEffects,
  executeWebVoiceAction,
  getActionFeedbackFreq,
  mapNormalizedXToCanvas,
  resolveWandHorizontalNavigation,
  WAND_MIN_HORIZONTAL_NAV_NORM_DX,
} from './webActionExecutor';

test('mapNormalizedXToCanvas avoids double inversion regardless of mirror mode', () => {
  assert.equal(mapNormalizedXToCanvas(0.25, 10, 200), 60);
  assert.equal(mapNormalizedXToCanvas(0.75, 0, 400), 300);
});

test('computeTouchDragScrollDelta mirrors natural touchscreen drag scrolling', () => {
  assert.deepEqual(computeTouchDragScrollDelta(12, -45), { scrollX: -12, scrollY: 45 });
  assert.deepEqual(computeTouchDragScrollDelta(-20, 30), { scrollX: 20, scrollY: -30 });
});

test('accumulateDragScrollStep preserves fractional scroll remainders across slow drag frames', () => {
  const f1 = accumulateDragScrollStep(0, -0.4, 0, 0);
  assert.equal(f1.scrollStepY, 0);
  assert.ok(Math.abs(f1.nextRemainderY - 0.4) < 1e-6);

  const f2 = accumulateDragScrollStep(0, -0.4, f1.nextRemainderX, f1.nextRemainderY);
  assert.equal(f2.scrollStepY, 0);
  assert.ok(Math.abs(f2.nextRemainderY - 0.8) < 1e-6);

  const f3 = accumulateDragScrollStep(0, -0.4, f2.nextRemainderX, f2.nextRemainderY);
  assert.equal(f3.scrollStepY, 1);
  assert.ok(Math.abs(f3.nextRemainderY - 0.2) < 1e-6);
});

test('getActionFeedbackFreq returns distinct positive frequencies for core device actions', () => {
  const freqs = [
    getActionFeedbackFreq(DeviceAction.MEDIA_PLAY_PAUSE),
    getActionFeedbackFreq(DeviceAction.GLOBAL_HOME),
    getActionFeedbackFreq(DeviceAction.GLOBAL_RECENTS),
    getActionFeedbackFreq(DeviceAction.GLOBAL_BACK),
    getActionFeedbackFreq(DeviceAction.TOUCH_CENTER_TAP),
  ];
  for (const f of freqs) {
    assert.ok(Number.isFinite(f) && f > 100);
  }
  assert.equal(new Set(freqs).size, freqs.length);
});

test('executeBrowserAndBridgeEffects dispatches native bridge, BroadcastChannel, and gestocam:action event cleanly', () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevCustomEvent = g.CustomEvent;
  const prevBroadcastChannel = g.BroadcastChannel;

  const dispatchedEvents: Array<{ type: string; detail: unknown }> = [];
  const bridgeCalls: Array<{ action: string; gesture: string }> = [];
  const broadcastMessages: unknown[] = [];

  class MockCustomEvent {
    type: string;
    detail: unknown;
    constructor(type: string, init?: { detail?: unknown }) {
      this.type = type;
      this.detail = init?.detail;
    }
  }

  class MockBroadcastChannel {
    postMessage(msg: unknown) {
      broadcastMessages.push(msg);
    }
  }

  g.CustomEvent = MockCustomEvent;
  g.BroadcastChannel = MockBroadcastChannel;
  g.window = {
    AndroidGestoCam: {
      executeAction: (action: string, gesture: string) => {
        bridgeCalls.push({ action, gesture });
        return true;
      },
    },
    dispatchEvent: (ev: { type: string; detail?: unknown }) => {
      dispatchedEvents.push({ type: ev.type, detail: ev.detail });
      return true;
    },
    scrollTo: () => {},
    scrollBy: () => {},
  };

  try {
    const res = executeBrowserAndBridgeEffects({
      action: DeviceAction.GLOBAL_BACK,
      gesture: GestureType.SWIPE_LEFT,
      hapticFeedback: false,
    });
    assert.equal(res.handledByNativeBridge, true);
    assert.deepEqual(bridgeCalls, [
      { action: DeviceAction.GLOBAL_BACK, gesture: GestureType.SWIPE_LEFT },
    ]);
    assert.equal(dispatchedEvents.length, 1);
    assert.equal(dispatchedEvents[0].type, 'gestocam:action');
    assert.equal(broadcastMessages.length, 1);
  } finally {
    cleanupWebActionExecutor();
    g.window = prevWindow;
    g.CustomEvent = prevCustomEvent;
    g.BroadcastChannel = prevBroadcastChannel;
  }
});

test('dispatchWebWandDragPhase anchors cursor with zero touch-hold mouse events and scrolls/navigates cleanly via delta', () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;
  const prevCustomEvent = g.CustomEvent;
  const prevMouseEvent = g.MouseEvent;
  const prevHtmlElement = g.HTMLElement;

  const dispatchedWindowEvents: Array<{ type: string; detail: unknown }> = [];
  const dispatchedTargetEvents: string[] = [];
  const scrollCalls: Array<{ left?: number; top?: number }> = [];

  class MockHTMLElement {
    tagName = 'DIV';
    isConnected = true;
    parentElement = null;
    closest() {
      return null;
    }
    getAttribute() {
      return null;
    }
    dispatchEvent(ev: { type?: string }) {
      if (ev?.type) dispatchedTargetEvents.push(ev.type);
      return true;
    }
  }
  const mockTarget = new MockHTMLElement();

  class MockCustomEvent {
    type: string;
    detail: unknown;
    constructor(type: string, init?: { detail?: unknown }) {
      this.type = type;
      this.detail = init?.detail;
    }
  }
  class MockMouseEvent {
    type: string;
    constructor(type: string) {
      this.type = type;
    }
  }

  g.HTMLElement = MockHTMLElement;
  g.CustomEvent = MockCustomEvent;
  g.MouseEvent = MockMouseEvent;
  g.window = {
    innerWidth: 1000,
    innerHeight: 800,
    dispatchEvent: (ev: { type: string; detail?: unknown }) => {
      dispatchedWindowEvents.push({ type: ev.type, detail: ev.detail });
      return true;
    },
    scrollBy: (opts: { left?: number; top?: number }) => {
      scrollCalls.push(opts);
    },
    getComputedStyle: () => ({ overflowY: 'visible', overflowX: 'visible' }),
  };
  g.document = {
    elementFromPoint: () => mockTarget,
  };

  try {
    // 1. Anchoring cursor emits ZERO synthetic mouse/pointer touch-hold events
    dispatchWebWandDragPhase('start', 0.5, 0.5, false, 0, 0);
    dispatchWebWandDragPhase('move', 0.5, 0.5, false, 0, -0.25);
    dispatchWebWandDragPhase('end', 0.5, 0.5, false, 0, -0.25);
    assert.equal(dispatchedTargetEvents.length, 0);
    assert.ok(scrollCalls.some((c) => (c.top ?? 0) > 0), 'Expected positive vertical scrollBy on upward palm delta');
    assert.ok(dispatchedWindowEvents.some((e) => e.type === 'gestocam:wanddrag'));
    assert.equal(
      dispatchedWindowEvents.some((e) => e.type === 'gestocam:wandnav'),
      false,
      'Vertical scroll must not trigger horizontal screen nav',
    );

    // 2. Moving open palm left emits back navigation ONCE; moving right emits forward navigation ONCE
    dispatchedWindowEvents.length = 0;
    dispatchWebWandDragPhase('start', 0.5, 0.5, false, 0, 0);
    dispatchWebWandDragPhase('move', 0.5, 0.5, false, -0.17, 0.01);
    dispatchWebWandDragPhase('move', 0.5, 0.5, false, -0.24, 0.01);
    dispatchWebWandDragPhase('end', 0.5, 0.5, false, -0.24, 0.01);
    const leftNavs = dispatchedWindowEvents.filter((e) => e.type === 'gestocam:wandnav');
    assert.equal(leftNavs.length, 1, 'Expected single latched left wandnav');
    assert.equal((leftNavs[0]?.detail as { direction?: string })?.direction, 'back');

    dispatchedWindowEvents.length = 0;
    dispatchWebWandDragPhase('start', 0.5, 0.5, false, 0, 0);
    dispatchWebWandDragPhase('move', 0.5, 0.5, false, 0.19, 0.01);
    dispatchWebWandDragPhase('end', 0.5, 0.5, false, 0.22, 0.01);
    const rightNavs = dispatchedWindowEvents.filter((e) => e.type === 'gestocam:wandnav');
    assert.equal(rightNavs.length, 1, 'Expected single latched right wandnav');
    assert.equal((rightNavs[0]?.detail as { direction?: string })?.direction, 'forward');
    assert.equal(dispatchedTargetEvents.length, 0);
  } finally {
    g.window = prevWindow;
    g.document = prevDocument;
    g.CustomEvent = prevCustomEvent;
    g.MouseEvent = prevMouseEvent;
    g.HTMLElement = prevHtmlElement;
  }
});

test('dispatchWebWandClickAt blocks stale frames (>180ms) and throttles rapid burst clicks (<140ms)', async () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;
  const prevCustomEvent = g.CustomEvent;

  let clickCount = 0;
  class MockCustomEvent {
    type: string;
    detail: unknown;
    constructor(type: string, init?: { detail?: unknown }) {
      this.type = type;
      this.detail = init?.detail;
    }
  }
  const btn = {
    getAttribute: (name: string) => (name === 'aria-label' ? 'Reproducir' : null),
    hasAttribute: () => false,
    matches: () => false,
    closest: () => null as unknown,
    focus: () => {},
    click: () => {
      clickCount += 1;
    },
  };
  btn.closest = () => btn;

  g.CustomEvent = MockCustomEvent;
  g.document = { elementFromPoint: () => btn };
  g.window = {
    innerWidth: 1000,
    innerHeight: 800,
    dispatchEvent: () => true,
  };

  try {
    // Wait past any prior test click interval
    await new Promise((r) => setTimeout(r, 160));
    const staleRes = dispatchWebWandClickAt(0.5, 0.5, false, 240);
    assert.equal(staleRes.clickedLabel, null);
    assert.equal(clickCount, 0);

    const freshRes = dispatchWebWandClickAt(0.5, 0.5, false, 20);
    assert.equal(freshRes.clickedLabel, 'Reproducir');
    assert.equal(clickCount, 1);

    const burstRes = dispatchWebWandClickAt(0.5, 0.5, false, 10);
    assert.equal(burstRes.clickedLabel, null);
    assert.equal(clickCount, 1);
  } finally {
    g.window = prevWindow;
    g.document = prevDocument;
    g.CustomEvent = prevCustomEvent;
  }
});

test('resolveWandHorizontalNavigation distinguishes left/back, right/forward, short jitter, and vertical scroll', () => {
  assert.equal(resolveWandHorizontalNavigation(0.6, 0.5, 0.6 - WAND_MIN_HORIZONTAL_NAV_NORM_DX - 0.04, 0.52), 'back');
  assert.equal(resolveWandHorizontalNavigation(0.4, 0.5, 0.4 + WAND_MIN_HORIZONTAL_NAV_NORM_DX + 0.04, 0.51), 'forward');
  assert.equal(resolveWandHorizontalNavigation(0.5, 0.5, 0.56, 0.5), null);
  assert.equal(resolveWandHorizontalNavigation(0.5, 0.3, 0.68, 0.6), null);
});

test('cleanupWebActionExecutor closes shared BroadcastChannel/AudioContext and clears orphaned anchor session', () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;
  const prevCustomEvent = g.CustomEvent;
  const prevBroadcastChannel = g.BroadcastChannel;

  let broadcastClosed = false;
  const windowEvents: Array<{ type: string; detail: unknown }> = [];

  class MockBroadcastChannel {
    postMessage() {}
    close() {
      broadcastClosed = true;
    }
  }
  class MockCustomEvent {
    type: string;
    detail: unknown;
    constructor(type: string, init?: { detail?: unknown }) {
      this.type = type;
      this.detail = init?.detail;
    }
  }
  const target = {
    isConnected: true,
    closest: () => null,
  };

  g.BroadcastChannel = MockBroadcastChannel;
  g.CustomEvent = MockCustomEvent;
  g.document = { elementFromPoint: () => target };
  g.window = {
    innerWidth: 800,
    innerHeight: 600,
    dispatchEvent: (ev: { type: string; detail?: unknown }) => {
      windowEvents.push({ type: ev.type, detail: ev.detail });
      return true;
    },
    scrollTo: () => {},
    scrollBy: () => {},
    removeEventListener: () => {},
  };

  cleanupWebActionExecutor();
  try {
    executeBrowserAndBridgeEffects({
      action: DeviceAction.GLOBAL_HOME,
      gesture: null,
      hapticFeedback: false,
    });
    dispatchWebWandDragPhase('start', 0.5, 0.5, false, 0, 0);
    cleanupWebActionExecutor();
    assert.equal(broadcastClosed, true);
    assert.equal(
      windowEvents.some(
        (e) => e.type === 'gestocam:wanddrag' && (e.detail as { phase?: string })?.phase === 'cancel',
      ),
      true,
    );
  } finally {
    g.window = prevWindow;
    g.document = prevDocument;
    g.CustomEvent = prevCustomEvent;
    g.BroadcastChannel = prevBroadcastChannel;
  }
});

test('drag cancellation suppresses wand horizontal navigation and ignores stray move frames without active start', () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevDocument = g.document;
  const prevCustomEvent = g.CustomEvent;

  const windowEvents: Array<{ type: string; detail: unknown }> = [];
  const scrollCalls: Array<{ left?: number; top?: number }> = [];

  class MockCustomEvent {
    type: string;
    detail: unknown;
    constructor(type: string, init?: { detail?: unknown }) {
      this.type = type;
      this.detail = init?.detail;
    }
  }
  const target = {
    isConnected: true,
    closest: () => null,
  };

  g.CustomEvent = MockCustomEvent;
  g.document = { elementFromPoint: () => target };
  g.window = {
    innerWidth: 1000,
    innerHeight: 800,
    dispatchEvent: (ev: { type: string; detail?: unknown }) => {
      windowEvents.push({ type: ev.type, detail: ev.detail });
      return true;
    },
    scrollBy: (opts: { left?: number; top?: number }) => {
      scrollCalls.push(opts);
    },
  };

  cleanupWebActionExecutor();
  try {
    // 1. Cancel phase clears drag without triggering wandnav
    dispatchWebWandDragPhase('start', 0.5, 0.5, false, 0, 0);
    dispatchWebWandDragPhase('cancel', 0.5, 0.5, false, -0.30, 0);

    assert.equal(windowEvents.some((e) => e.type === 'gestocam:wandnav'), false);
    const cancelEv = windowEvents.find(
      (e) => e.type === 'gestocam:wanddrag' && (e.detail as { phase?: string })?.phase === 'cancel',
    );
    assert.ok(cancelEv, 'Expected cancel wanddrag event');

    // 2. Stray move after cancel (or without prior start) must not scroll or trigger nav
    scrollCalls.length = 0;
    windowEvents.length = 0;
    dispatchWebWandDragPhase('move', 0.5, 0.5, false, -0.30, -0.30);
    dispatchWebWandDragPhase('end', 0.5, 0.5, false, -0.30, -0.30);
    assert.equal(scrollCalls.length, 0);
    assert.equal(windowEvents.some((e) => e.type === 'gestocam:wandnav'), false);

    // 3. Explicit cancelActiveWebDrag aborts an active anchor cleanly
    windowEvents.length = 0;
    dispatchWebWandDragPhase('start', 0.5, 0.5, false, 0, 0);
    dispatchWebWandDragPhase('move', 0.5, 0.5, false, 0, -0.10);
    cancelActiveWebDrag();
    assert.equal(windowEvents.some((e) => e.type === 'gestocam:wandnav'), false);
    assert.equal(
      windowEvents.some(
        (e) => e.type === 'gestocam:wanddrag' && (e.detail as { phase?: string })?.phase === 'cancel',
      ),
      true,
    );
  } finally {
    cleanupWebActionExecutor();
    g.window = prevWindow;
    g.document = prevDocument;
    g.CustomEvent = prevCustomEvent;
  }
});

test('executeWebVoiceAction dispatches voice navigation, app launch bridge/event, wand mode updates, and cancelable back', () => {
  const g = globalThis as Record<string, unknown>;
  const prevWindow = g.window;
  const prevCustomEvent = g.CustomEvent;

  const dispatchedEvents: Array<{ type: string; detail: unknown }> = [];
  const launchedQueries: string[] = [];
  let historyBackCalls = 0;
  let navigatedTab: string | null = null;
  let updatedWandMode: WandPointerMode | null = null;

  class MockCustomEvent {
    type: string;
    detail: unknown;
    cancelable: boolean;
    defaultPrevented = false;
    constructor(type: string, init?: { detail?: unknown; cancelable?: boolean }) {
      this.type = type;
      this.detail = init?.detail;
      this.cancelable = Boolean(init?.cancelable);
    }
    preventDefault() {
      if (this.cancelable) this.defaultPrevented = true;
    }
  }

  g.CustomEvent = MockCustomEvent;
  g.window = {
    AndroidGestoCam: {
      launchApp: (q: string) => {
        launchedQueries.push(q);
        return true;
      },
      executeAction: () => false,
    },
    history: {
      length: 2,
      back: () => {
        historyBackCalls += 1;
      },
    },
    dispatchEvent: (ev: MockCustomEvent) => {
      dispatchedEvents.push({ type: ev.type, detail: ev.detail });
      if (ev.type === 'gestocam:voicenav' && (ev.detail as { direction?: string })?.direction === 'back') {
        ev.preventDefault();
      }
      return !ev.defaultPrevented;
    },
    scrollTo: () => {},
    scrollBy: () => {},
  };

  try {
    const navRes = executeWebVoiceAction({
      intent: {
        target: { kind: 'navigate_tab', tab: 'controls' },
        displayLabel: 'Abrir Controles',
        confidence: 0.94,
        usedWakeWord: true,
        rawText: 'gesto abre controles',
      },
      hapticFeedback: false,
      onNavigateTab: (t) => {
        navigatedTab = t;
      },
    });
    assert.equal(navRes.executed, true);
    assert.equal(navigatedTab, 'controls');

    executeWebVoiceAction({
      intent: {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.ALWAYS_ON },
        displayLabel: 'Voz: Solo puntero',
        confidence: 0.92,
        usedWakeWord: false,
        rawText: 'solo puntero',
      },
      hapticFeedback: false,
      onSetWandMode: (m) => {
        updatedWandMode = m;
      },
    });
    assert.equal(updatedWandMode, WandPointerMode.ALWAYS_ON);

    const launchRes = executeWebVoiceAction({
      intent: {
        target: { kind: 'launch_app_query', appQuery: 'youtube' },
        displayLabel: 'Abrir YouTube',
        confidence: 0.9,
        usedWakeWord: true,
        rawText: 'gesto abre youtube',
      },
      hapticFeedback: false,
    });
    assert.equal(launchRes.executed, true);
    assert.deepEqual(launchedQueries, ['youtube']);
    assert.ok(dispatchedEvents.some((e) => e.type === 'gestocam:voicelaunch'));

    // Cancelable gestocam:voicenav back stops browser history.back() when an open sheet intercepts it
    executeWebVoiceAction({
      intent: {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_BACK },
        displayLabel: 'Voz: Ir atrás',
        confidence: 0.93,
        usedWakeWord: false,
        rawText: 'ir atrás',
      },
      hapticFeedback: false,
    });
    assert.equal(historyBackCalls, 0);
  } finally {
    cleanupWebActionExecutor();
    g.window = prevWindow;
    g.CustomEvent = prevCustomEvent;
  }
});
