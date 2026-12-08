import {
  DeviceAction,
  GestureType,
  WandPointerMode,
} from '../model/gestureModels';
import {
  resolveWebVoiceLaunchTarget,
  type VoiceActionTarget,
  type VoiceCommandIntent,
  type VoiceTabId,
} from '../voice/voiceCommandParser';

/**
 * Pure helper ensuring camera skeleton X aligns identically with <video> CSS mirroring.
 * WebHandLandmarker already transforms lm.x by `mirrorHorizontal ? 1 - lm.x : lm.x`,
 * so HUD rendering must map nx directly without a second inversion.
 */
export function mapNormalizedXToCanvas(
  normalizedX: number,
  offsetX: number,
  drawnWidth: number,
): number {
  return offsetX + normalizedX * drawnWidth;
}

interface AndroidGestoCamBridge {
  executeAction?: (actionName: string, gestureName: string) => boolean;
  launchApp?: (appQuery: string) => boolean;
}

let sharedAudioCtx: AudioContext | null = null;
let sharedBroadcast: BroadcastChannel | null = null;
let audioUnlockHandler: (() => void) | null = null;
let lastWebActionExecutedMs = 0;

export function getLastWebActionExecutedMs(): number {
  return lastWebActionExecutedMs;
}

function getAudioContextConstructor(): typeof AudioContext | undefined {
  if (typeof window === 'undefined') return undefined;
  return (
    window.AudioContext ||
    (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext
  );
}

export function getActionFeedbackFreq(action: DeviceAction): number {
  switch (action) {
    case DeviceAction.MEDIA_PLAY_PAUSE:
      return 520;
    case DeviceAction.GLOBAL_HOME:
      return 660;
    case DeviceAction.GLOBAL_RECENTS:
      return 580;
    case DeviceAction.GLOBAL_BACK:
      return 420;
    case DeviceAction.TOUCH_SWIPE_LEFT:
      return 740;
    case DeviceAction.TOUCH_SWIPE_RIGHT:
      return 700;
    case DeviceAction.TOUCH_CENTER_TAP:
      return 810;
    case DeviceAction.MEDIA_NEXT:
      return 640;
    case DeviceAction.MEDIA_PREVIOUS:
      return 480;
    case DeviceAction.VOLUME_UP:
      return 760;
    case DeviceAction.VOLUME_DOWN:
      return 440;
    case DeviceAction.VOLUME_MUTE:
      return 390;
    default:
      return 620;
  }
}

export function unlockActionFeedbackAudio(): void {
  const AudioCtx = getAudioContextConstructor();
  if (!AudioCtx) return;
  try {
    if (!sharedAudioCtx) {
      sharedAudioCtx = new AudioCtx();
    }
    if (sharedAudioCtx.state === 'suspended') {
      void sharedAudioCtx.resume().catch(() => {});
    }
  } catch {
    // Ignore AudioContext restriction errors
  }
}

function ensureAudioUnlockListeners(): void {
  if (typeof window === 'undefined' || audioUnlockHandler) return;
  const handler = () => {
    audioUnlockHandler = null;
    window.removeEventListener('pointerdown', handler);
    window.removeEventListener('keydown', handler);
    unlockActionFeedbackAudio();
  };
  audioUnlockHandler = handler;
  window.addEventListener('pointerdown', handler, { once: true, passive: true });
  window.addEventListener('keydown', handler, { once: true, passive: true });
}

if (typeof window !== 'undefined') {
  ensureAudioUnlockListeners();
}

function emitFeedbackOscillator(ctx: AudioContext, freq: number): void {
  const now = ctx.currentTime;
  const osc = ctx.createOscillator();
  const gain = ctx.createGain();
  osc.type = 'sine';
  osc.frequency.setValueAtTime(freq, now);
  osc.frequency.exponentialRampToValueAtTime(freq * 1.18, now + 0.06);
  gain.gain.setValueAtTime(0.05, now);
  gain.gain.exponentialRampToValueAtTime(0.001, now + 0.08);
  osc.connect(gain);
  gain.connect(ctx.destination);
  osc.start(now);
  osc.stop(now + 0.085);
}

function getBroadcastChannel(): BroadcastChannel | null {
  if (typeof BroadcastChannel === 'undefined') return null;
  if (!sharedBroadcast) {
    try {
      sharedBroadcast = new BroadcastChannel('gestocam-actions');
    } catch {
      return null;
    }
  }
  return sharedBroadcast;
}

export function playActionFeedbackTone(action: DeviceAction): void {
  const AudioCtx = getAudioContextConstructor();
  if (!AudioCtx) return;

  try {
    ensureAudioUnlockListeners();
    if (!sharedAudioCtx) {
      sharedAudioCtx = new AudioCtx();
    }
    const freq = getActionFeedbackFreq(action);
    if (sharedAudioCtx.state === 'running') {
      emitFeedbackOscillator(sharedAudioCtx, freq);
      return;
    }
    if (sharedAudioCtx.state === 'suspended') {
      const requestedAt = Date.now();
      const ctx = sharedAudioCtx;
      void ctx
        .resume()
        .then(() => {
          if (ctx.state === 'running' && Date.now() - requestedAt < 250) {
            emitFeedbackOscillator(ctx, freq);
          }
        })
        .catch(() => {});
    }
  } catch {
    // Ignore Web Audio restriction errors
  }
}

export function toggleHtmlMediaPlayback(): void {
  if (typeof document === 'undefined') return;
  const mediaEls = document.querySelectorAll<HTMLMediaElement>(
    'video[data-gestocam-media="true"], audio',
  );
  let anyPlayingAfterToggle: boolean | null = null;
  mediaEls.forEach((el) => {
    try {
      if (el.paused) {
        void el.play().catch(() => {});
        anyPlayingAfterToggle = true;
      } else {
        el.pause();
        if (anyPlayingAfterToggle === null) {
          anyPlayingAfterToggle = false;
        }
      }
    } catch {
      // Ignore media playback restrictions
    }
  });

  if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
    try {
      const current = navigator.mediaSession.playbackState;
      navigator.mediaSession.playbackState =
        anyPlayingAfterToggle !== null
          ? anyPlayingAfterToggle
            ? 'playing'
            : 'paused'
          : current === 'playing'
            ? 'paused'
            : 'playing';
    } catch {
      // MediaSession optional
    }
  }
}

export function applyHtmlMediaControl(action: DeviceAction): void {
  if (typeof document === 'undefined') return;
  const mediaEls = document.querySelectorAll<HTMLMediaElement>(
    'video[data-gestocam-media="true"], audio',
  );
  mediaEls.forEach((el) => {
    try {
      if (action === DeviceAction.MEDIA_NEXT) {
        if (Number.isFinite(el.duration) && el.duration > 0) {
          el.currentTime = Math.min(el.duration, el.currentTime + 15);
        }
      } else if (action === DeviceAction.MEDIA_PREVIOUS) {
        el.currentTime = Math.max(0, el.currentTime - 15);
      } else if (action === DeviceAction.VOLUME_UP) {
        el.muted = false;
        el.volume = Math.min(1, Number((el.volume + 0.15).toFixed(2)));
      } else if (action === DeviceAction.VOLUME_DOWN) {
        el.volume = Math.max(0, Number((el.volume - 0.15).toFixed(2)));
      } else if (action === DeviceAction.VOLUME_MUTE) {
        el.muted = !el.muted;
      }
    } catch {
      // Ignore media property restrictions
    }
  });
}

export function executeBrowserAndBridgeEffects(params: {
  action: DeviceAction;
  gesture: GestureType | null;
  hapticFeedback: boolean;
  skipFeedbackSound?: boolean;
}): { handledByNativeBridge: boolean } {
  const { action, gesture, hapticFeedback, skipFeedbackSound = false } = params;
  lastWebActionExecutedMs = Date.now();

  if (hapticFeedback && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
    try {
      navigator.vibrate(45);
    } catch {
      // Desktop browsers ignore vibration
    }
  }

  if (!skipFeedbackSound) {
    playActionFeedbackTone(action);
  }

  // Native Android bridge if running inside Android WebView / wrapper
  let handledByNativeBridge = false;
  if (typeof window !== 'undefined') {
    const bridge = (window as unknown as { AndroidGestoCam?: AndroidGestoCamBridge })
      .AndroidGestoCam;
    if (bridge?.executeAction) {
      try {
        handledByNativeBridge = bridge.executeAction(action, gesture ?? '');
      } catch {
        handledByNativeBridge = false;
      }
    }
  }

  // Real browser DOM / Media / Scroll / Broadcast effects
  if (action === DeviceAction.MEDIA_PLAY_PAUSE) {
    toggleHtmlMediaPlayback();
  } else if (
    action === DeviceAction.MEDIA_NEXT ||
    action === DeviceAction.MEDIA_PREVIOUS ||
    action === DeviceAction.VOLUME_UP ||
    action === DeviceAction.VOLUME_DOWN ||
    action === DeviceAction.VOLUME_MUTE
  ) {
    applyHtmlMediaControl(action);
  } else if (action === DeviceAction.GLOBAL_HOME && typeof window !== 'undefined') {
    try {
      window.scrollTo({ top: 0, behavior: 'smooth' });
    } catch {
      window.scrollTo(0, 0);
    }
  } else if (action === DeviceAction.TOUCH_SCROLL_DOWN && typeof window !== 'undefined') {
    window.scrollBy({ top: 280, behavior: 'smooth' });
  } else if (action === DeviceAction.TOUCH_SCROLL_UP && typeof window !== 'undefined') {
    window.scrollBy({ top: -280, behavior: 'smooth' });
  }

  if (typeof window !== 'undefined') {
    window.dispatchEvent(
      new CustomEvent('gestocam:action', {
        detail: {
          action,
          gesture,
          timestamp: Date.now(),
        },
      }),
    );
  }

  const bc = getBroadcastChannel();
  if (bc) {
    try {
      bc.postMessage({
        type: 'gestocam_action',
        action,
        gesture,
        timestamp: Date.now(),
      });
    } catch {
      // Ignore closed channel
    }
  }

  return { handledByNativeBridge };
}

export interface WebVoiceActionExecutionResult {
  executed: boolean;
  displayLabel: string;
}

export function executeWebVoiceAction(params: {
  intent: VoiceCommandIntent;
  hapticFeedback: boolean;
  onNavigateTab?: (tab: VoiceTabId) => void;
  onSetWandMode?: (mode: WandPointerMode) => void;
  onToggleDetectorPause?: () => void;
  onGoBack?: () => boolean;
}): WebVoiceActionExecutionResult {
  const { intent, hapticFeedback, onNavigateTab, onSetWandMode, onToggleDetectorPause, onGoBack } =
    params;
  const target: VoiceActionTarget = intent.target;
  lastWebActionExecutedMs = Date.now();

  if (target.kind === 'navigate_tab') {
    if (hapticFeedback && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      try {
        navigator.vibrate(30);
      } catch {
        // Ignore unsupported vibrate
      }
    }
    playActionFeedbackTone(DeviceAction.GLOBAL_HOME);
    onNavigateTab?.(target.tab);
    if (typeof window !== 'undefined' && typeof CustomEvent !== 'undefined') {
      window.dispatchEvent(
        new CustomEvent('gestocam:voicenav', {
          detail: { tab: target.tab, label: intent.displayLabel, timestamp: Date.now() },
        }),
      );
    }
    return { executed: true, displayLabel: intent.displayLabel };
  }

  if (target.kind === 'set_wand_mode') {
    if (hapticFeedback && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      try {
        navigator.vibrate(35);
      } catch {
        // Ignore unsupported vibrate
      }
    }
    playActionFeedbackTone(DeviceAction.TOUCH_CENTER_TAP);
    onSetWandMode?.(target.mode);
    return { executed: true, displayLabel: intent.displayLabel };
  }

  if (target.kind === 'launch_app_query') {
    const resolved = resolveWebVoiceLaunchTarget(target.appQuery);
    if (resolved?.kind === 'panel' && resolved.tab) {
      onNavigateTab?.(resolved.tab);
      playActionFeedbackTone(DeviceAction.GLOBAL_HOME);
      return { executed: true, displayLabel: `Abrir ${resolved.displayLabel}` };
    }

    let launched = false;
    if (typeof window !== 'undefined') {
      const bridge = (window as unknown as { AndroidGestoCam?: AndroidGestoCamBridge })
        .AndroidGestoCam;
      if (bridge?.launchApp) {
        try {
          launched = bridge.launchApp(target.appQuery);
        } catch {
          launched = false;
        }
      }
      if (typeof CustomEvent !== 'undefined') {
        window.dispatchEvent(
          new CustomEvent('gestocam:voicelaunch', {
            detail: {
              query: target.appQuery,
              resolvedId: resolved?.id ?? null,
              displayLabel: resolved?.displayLabel ?? target.appQuery,
              url: resolved?.url ?? null,
              handledByNativeBridge: launched,
              timestamp: Date.now(),
            },
          }),
        );
      }
    }

    if (launched) {
      playActionFeedbackTone(DeviceAction.GLOBAL_RECENTS);
      return {
        executed: true,
        displayLabel: `Abrir ${resolved?.displayLabel ?? target.appQuery}`,
      };
    }

    if (resolved?.url) {
      playActionFeedbackTone(DeviceAction.GLOBAL_RECENTS);
      return {
        executed: true,
        displayLabel: `${resolved.displayLabel} (usa app Android para abrir fuera)`,
      };
    }

    return {
      executed: false,
      displayLabel: `App «${target.appQuery}» no disponible en navegador`,
    };
  }

  // System action
  if (target.action === DeviceAction.TOGGLE_DETECTOR_PAUSE) {
    playActionFeedbackTone(DeviceAction.TOGGLE_DETECTOR_PAUSE);
    onToggleDetectorPause?.();
    return { executed: true, displayLabel: intent.displayLabel };
  }

  if (target.action === DeviceAction.GLOBAL_BACK) {
    let handledSheetBack = onGoBack?.() ?? false;
    if (!handledSheetBack && typeof window !== 'undefined' && typeof CustomEvent !== 'undefined') {
      const backEv = new CustomEvent('gestocam:voicenav', {
        cancelable: true,
        detail: { direction: 'back', label: intent.displayLabel, timestamp: Date.now() },
      });
      const notCancelled = window.dispatchEvent(backEv);
      if (!notCancelled) {
        handledSheetBack = true;
      }
    }
    const bridgeRes = executeBrowserAndBridgeEffects({
      action: DeviceAction.GLOBAL_BACK,
      gesture: null,
      hapticFeedback,
    });
    if (
      !handledSheetBack &&
      !bridgeRes.handledByNativeBridge &&
      typeof window !== 'undefined' &&
      window.history &&
      window.history.length > 1
    ) {
      try {
        window.history.back();
      } catch {
        // Ignore history restrictions
      }
    }
    return { executed: true, displayLabel: intent.displayLabel };
  }

  if (target.action === DeviceAction.GLOBAL_HOME) {
    onNavigateTab?.('camera');
  } else if (target.action === DeviceAction.GLOBAL_NOTIFICATIONS) {
    onNavigateTab?.('auth');
  } else if (target.action === DeviceAction.GLOBAL_QUICK_SETTINGS) {
    onNavigateTab?.('controls');
  }

  executeBrowserAndBridgeEffects({
    action: target.action,
    gesture: null,
    hapticFeedback,
  });
  return { executed: true, displayLabel: intent.displayLabel };
}

export async function tryEnterPictureInPicture(
  videoEl: HTMLVideoElement | null,
): Promise<boolean> {
  if (!videoEl || typeof document === 'undefined') return false;
  try {
    if (
      'pictureInPictureEnabled' in document &&
      document.pictureInPictureEnabled &&
      !document.pictureInPictureElement &&
      typeof videoEl.requestPictureInPicture === 'function' &&
      videoEl.readyState >= 1
    ) {
      await videoEl.requestPictureInPicture();
      return true;
    }
  } catch {
    // PiP requires user gesture or supported codec in some browsers
  }
  return false;
}

export async function tryExitPictureInPicture(): Promise<void> {
  if (typeof document === 'undefined') return;
  try {
    if (document.pictureInPictureElement && typeof document.exitPictureInPicture === 'function') {
      await document.exitPictureInPicture();
    }
  } catch {
    // Ignore exit errors
  }
}

const WAND_CLICK_MAX_FRAME_AGE_MS = 180;
const MIN_WAND_CLICK_INTERVAL_MS = 140;
let lastWebWandClickAtMs = 0;

export function dispatchWebWandClickAt(
  normX: number,
  normY: number,
  hapticFeedback: boolean,
  frameAgeMs = 0,
): { clickedLabel: string | null } {
  const nowMs = Date.now();
  if (
    frameAgeMs > WAND_CLICK_MAX_FRAME_AGE_MS ||
    nowMs - lastWebWandClickAtMs < MIN_WAND_CLICK_INTERVAL_MS
  ) {
    return { clickedLabel: null };
  }
  lastWebWandClickAtMs = nowMs;

  if (hapticFeedback && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
    try {
      navigator.vibrate(35);
    } catch {
      // Desktop browsers ignore vibration
    }
  }

  playActionFeedbackTone(DeviceAction.TOUCH_CENTER_TAP);

  if (typeof window === 'undefined' || typeof document === 'undefined') {
    return { clickedLabel: null };
  }

  const clientX = Math.min(window.innerWidth - 1, Math.max(0, normX * window.innerWidth));
  const clientY = Math.min(window.innerHeight - 1, Math.max(0, normY * window.innerHeight));

  const hitEl = document.elementFromPoint(clientX, clientY);
  const interactiveEl =
    (hitEl?.closest(
      'button, a[href], [role="button"], [role="switch"], [role="slider"], input, select, [tabindex]',
    ) as HTMLElement | null) ?? (hitEl as HTMLElement | null);

  const isDisabled =
    !interactiveEl ||
    interactiveEl.hasAttribute('disabled') ||
    interactiveEl.getAttribute('aria-disabled') === 'true' ||
    (typeof interactiveEl.matches === 'function' && interactiveEl.matches(':disabled'));

  let clickedLabel: string | null = null;
  if (interactiveEl && !isDisabled) {
    clickedLabel =
      interactiveEl.getAttribute('aria-label')?.trim() ||
      interactiveEl.textContent?.trim()?.slice(0, 40) ||
      null;
    try {
      interactiveEl.focus({ preventScroll: true });
    } catch {
      // Ignore unfocusable nodes
    }
    if (interactiveEl.getAttribute('role') === 'slider') {
      interactiveEl.dispatchEvent(
        new MouseEvent('click', {
          bubbles: true,
          cancelable: true,
          composed: true,
          clientX,
          clientY,
        }),
      );
    } else {
      interactiveEl.click();
    }
  }

  window.dispatchEvent(
    new CustomEvent('gestocam:wandclick', {
      detail: {
        x: normX,
        y: normY,
        clientX,
        clientY,
        clickedLabel,
        timestamp: Date.now(),
      },
    }),
  );

  return { clickedLabel };
}

export type WandHorizontalNavDirection = 'back' | 'forward';

export const WAND_MIN_HORIZONTAL_NAV_NORM_DX = 0.16;
export const WAND_HORIZONTAL_DOMINANCE_RATIO = 1.2;
export const WAND_VERTICAL_SCROLL_STEP = 0.045;

export function resolveWandHorizontalNavigation(
  startNormX: number,
  startNormY: number,
  endNormX: number,
  endNormY: number,
): WandHorizontalNavDirection | null {
  const dx = endNormX - startNormX;
  const dy = endNormY - startNormY;
  const absDx = Math.abs(dx);
  const absDy = Math.abs(dy);
  if (absDx < WAND_MIN_HORIZONTAL_NAV_NORM_DX || absDx <= absDy * WAND_HORIZONTAL_DOMINANCE_RATIO) {
    return null;
  }
  return dx < 0 ? 'back' : 'forward';
}

interface ActiveWebDragState {
  targetEl: Element | null;
  scrollEl: HTMLElement | null;
  isRangeTarget: boolean;
  startNormX: number;
  startNormY: number;
  anchorClientX: number;
  anchorClientY: number;
  dispatchedScrollY: number;
  scrollRemainderY: number;
  horizontalNavLatched: boolean;
  lastDeltaX: number;
  lastDeltaY: number;
}

let activeWebDrag: ActiveWebDragState | null = null;

function findScrollableAncestor(startEl: Element | null): HTMLElement | null {
  if (typeof window === 'undefined' || typeof document === 'undefined') return null;
  let el: HTMLElement | null =
    typeof HTMLElement !== 'undefined' && startEl instanceof HTMLElement ? startEl : null;
  while (el && el !== document.body && el !== document.documentElement) {
    const style = window.getComputedStyle(el);
    const overflowY = style.overflowY;
    const overflowX = style.overflowX;
    const canScrollY =
      (overflowY === 'auto' || overflowY === 'scroll') && el.scrollHeight > el.clientHeight + 2;
    const canScrollX =
      (overflowX === 'auto' || overflowX === 'scroll') && el.scrollWidth > el.clientWidth + 2;
    if (canScrollY || canScrollX) {
      return el;
    }
    el = el.parentElement;
  }
  return null;
}

export function computeTouchDragScrollDelta(dx: number, dy: number): { scrollX: number; scrollY: number } {
  return {
    scrollX: -dx,
    scrollY: -dy,
  };
}

export function accumulateDragScrollStep(
  dx: number,
  dy: number,
  remainderX: number,
  remainderY: number,
): {
  scrollStepX: number;
  scrollStepY: number;
  nextRemainderX: number;
  nextRemainderY: number;
} {
  const raw = computeTouchDragScrollDelta(dx, dy);
  const totalX = remainderX + raw.scrollX;
  const totalY = remainderY + raw.scrollY;
  const scrollStepX = Math.trunc(totalX);
  const scrollStepY = Math.trunc(totalY);
  return {
    scrollStepX,
    scrollStepY,
    nextRemainderX: totalX - scrollStepX,
    nextRemainderY: totalY - scrollStepY,
  };
}

function isInteractiveRangeTarget(el: Element | null): boolean {
  return Boolean(el?.closest?.('[role="slider"], input[type="range"]'));
}

function emitHorizontalNavigation(
  navDirection: WandHorizontalNavDirection,
  dx: number,
  hapticFeedback: boolean,
): void {
  const navAction =
    navDirection === 'back' ? DeviceAction.GLOBAL_BACK : DeviceAction.TOUCH_SWIPE_LEFT;
  if (hapticFeedback && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
    try {
      navigator.vibrate(35);
    } catch {
      // Ignore unsupported vibrate
    }
  }
  playActionFeedbackTone(navAction);

  const bridge = (window as unknown as { AndroidGestoCam?: AndroidGestoCamBridge }).AndroidGestoCam;
  if (bridge?.executeAction) {
    try {
      bridge.executeAction(navAction, '');
    } catch {
      // Ignore bridge error
    }
  }

  window.dispatchEvent(
    new CustomEvent('gestocam:wandnav', {
      detail: {
        direction: navDirection,
        dx,
        timestamp: Date.now(),
      },
    }),
  );

  const bc = getBroadcastChannel();
  if (bc) {
    try {
      bc.postMessage({
        type: 'gestocam_wand_nav',
        direction: navDirection,
        timestamp: Date.now(),
      });
    } catch {
      // Ignore closed channel
    }
  }
}

export function dispatchWebWandDragPhase(
  phase: 'start' | 'move' | 'end' | 'cancel',
  normX: number,
  normY: number,
  hapticFeedback: boolean,
  deltaX?: number,
  deltaY?: number,
): void {
  if (typeof window === 'undefined' || typeof document === 'undefined') return;

  const clientX = Math.min(window.innerWidth - 1, Math.max(0, normX * window.innerWidth));
  const clientY = Math.min(window.innerHeight - 1, Math.max(0, normY * window.innerHeight));

  if (phase === 'start') {
    activeWebDrag = null;
    if (hapticFeedback && typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      try {
        navigator.vibrate(20);
      } catch {
        // Ignore unsupported vibrate
      }
    }
    const targetEl = document.elementFromPoint(clientX, clientY);
    const scrollEl = findScrollableAncestor(targetEl);
    const isRangeTarget = isInteractiveRangeTarget(targetEl);
    activeWebDrag = {
      targetEl,
      scrollEl,
      isRangeTarget,
      startNormX: normX,
      startNormY: normY,
      anchorClientX: clientX,
      anchorClientY: clientY,
      dispatchedScrollY: 0,
      scrollRemainderY: 0,
      horizontalNavLatched: false,
      lastDeltaX: 0,
      lastDeltaY: 0,
    };
  } else if (phase === 'move') {
    const prev = activeWebDrag;
    if (!prev) {
      return;
    }
    const dx = typeof deltaX === 'number' ? deltaX : normX - prev.startNormX;
    const dy = typeof deltaY === 'number' ? deltaY : normY - prev.startNormY;
    prev.lastDeltaX = dx;
    prev.lastDeltaY = dy;

    if (!prev.horizontalNavLatched && !prev.isRangeTarget) {
      const immediateNav = resolveWandHorizontalNavigation(0, 0, dx, dy);
      if (immediateNav !== null) {
        prev.horizontalNavLatched = true;
        emitHorizontalNavigation(immediateNav, dx, hapticFeedback);
      } else {
        const incrementalDy = dy - prev.dispatchedScrollY;
        if (Math.abs(incrementalDy) >= WAND_VERTICAL_SCROLL_STEP) {
          prev.dispatchedScrollY = dy;
          const viewportH = Math.max(320, window.innerHeight || 800);
          const scrollDyPx = incrementalDy * viewportH * 1.15;
          const accumulated = accumulateDragScrollStep(0, scrollDyPx, 0, prev.scrollRemainderY);
          prev.scrollRemainderY = accumulated.nextRemainderY;
          if (accumulated.scrollStepY !== 0) {
            if (prev.scrollEl && prev.scrollEl.isConnected) {
              prev.scrollEl.scrollBy({
                left: 0,
                top: accumulated.scrollStepY,
                behavior: 'auto',
              });
            } else {
              window.scrollBy({
                left: 0,
                top: accumulated.scrollStepY,
                behavior: 'auto',
              });
            }
          }
        }
      }
    }

    if (prev.scrollEl && !prev.scrollEl.isConnected) {
      const target = document.elementFromPoint(prev.anchorClientX, prev.anchorClientY);
      prev.scrollEl = findScrollableAncestor(target);
    }
  } else if (phase === 'cancel') {
    activeWebDrag = null;
  } else {
    const prev = activeWebDrag;
    activeWebDrag = null;

    if (prev && !prev.horizontalNavLatched && !prev.isRangeTarget) {
      const dx = typeof deltaX === 'number' ? deltaX : normX - prev.startNormX;
      const dy = typeof deltaY === 'number' ? deltaY : normY - prev.startNormY;
      const fallbackNav = resolveWandHorizontalNavigation(0, 0, dx, dy);
      if (fallbackNav !== null) {
        emitHorizontalNavigation(fallbackNav, dx, hapticFeedback);
      }
    }
  }

  window.dispatchEvent(
    new CustomEvent('gestocam:wanddrag', {
      detail: {
        phase,
        x: normX,
        y: normY,
        deltaX: deltaX ?? 0,
        deltaY: deltaY ?? 0,
        clientX,
        clientY,
        timestamp: Date.now(),
      },
    }),
  );
}

export function cancelActiveWebDrag(): void {
  if (!activeWebDrag) return;
  const cancelled = activeWebDrag;
  activeWebDrag = null;
  if (typeof window !== 'undefined' && typeof CustomEvent !== 'undefined') {
    const normX = window.innerWidth > 0 ? cancelled.anchorClientX / window.innerWidth : cancelled.startNormX;
    const normY = window.innerHeight > 0 ? cancelled.anchorClientY / window.innerHeight : cancelled.startNormY;
    window.dispatchEvent(
      new CustomEvent('gestocam:wanddrag', {
        detail: {
          phase: 'cancel',
          x: normX,
          y: normY,
          deltaX: cancelled.lastDeltaX,
          deltaY: cancelled.lastDeltaY,
          clientX: cancelled.anchorClientX,
          clientY: cancelled.anchorClientY,
          timestamp: Date.now(),
        },
      }),
    );
  }
}

export function cleanupWebActionExecutor(): void {
  cancelActiveWebDrag();

  if (typeof window !== 'undefined' && audioUnlockHandler) {
    window.removeEventListener('pointerdown', audioUnlockHandler);
    window.removeEventListener('keydown', audioUnlockHandler);
    audioUnlockHandler = null;
  }

  if (sharedBroadcast) {
    try {
      sharedBroadcast.close();
    } catch {
      // Ignore already closed BroadcastChannel
    }
    sharedBroadcast = null;
  }

  if (sharedAudioCtx) {
    const ctx = sharedAudioCtx;
    sharedAudioCtx = null;
    try {
      if (ctx.state !== 'closed' && typeof ctx.close === 'function') {
        void ctx.close().catch(() => {});
      }
    } catch {
      // Ignore AudioContext close error
    }
  }
}


