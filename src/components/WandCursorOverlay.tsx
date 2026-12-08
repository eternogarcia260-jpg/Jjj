import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { NormalizedPoint } from '../model/gestureModels';
import { stepCursorInterpolation, updateSampleVelocity } from './wandCursorSmoothing';

export interface WandCursorFrame {
  visible: boolean;
  x: number;
  y: number;
  isClickLocked: boolean;
  isDragging: boolean;
  actionProgress: number;
  lastClickTimestamp: number;
  frameTimeMs?: number;
}

type WandCursorListener = (frame: WandCursorFrame) => void;

class WandCursorBus {
  private readonly listeners = new Set<WandCursorListener>();
  private latest: WandCursorFrame = {
    visible: false,
    x: 0.5,
    y: 0.5,
    isClickLocked: false,
    isDragging: false,
    actionProgress: 0,
    lastClickTimestamp: 0,
    frameTimeMs: 0,
  };

  publish(frame: WandCursorFrame): void {
    this.latest = frame;
    for (const listener of this.listeners) {
      listener(frame);
    }
  }

  subscribe(listener: WandCursorListener): () => void {
    this.listeners.add(listener);
    return () => {
      this.listeners.delete(listener);
    };
  }

  getLatest(): WandCursorFrame {
    return this.latest;
  }
}

export const wandCursorBus = new WandCursorBus();

interface WandCursorOverlayProps {
  visible: boolean;
  cursorPosition: NormalizedPoint | null;
  isClickLocked: boolean;
  isDragging?: boolean;
  actionProgress: number;
  lastClickTimestamp: number;
}

const RADIUS = 17;
const CIRCUMFERENCE = 2 * Math.PI * RADIUS;

export function WandCursorOverlay({
  visible,
  cursorPosition,
  isClickLocked,
  isDragging = false,
  actionProgress,
  lastClickTimestamp,
}: WandCursorOverlayProps) {
  const cursorRef = useRef<HTMLDivElement | null>(null);
  const actionArcRef = useRef<SVGCircleElement | null>(null);
  const actionProgressRef = useRef(actionProgress);
  const isDraggingRef = useRef(isDragging);
  const isClickLockedRef = useRef(isClickLocked);
  const hasBusFrameRef = useRef(false);
  const lastAppliedPxRef = useRef<{ x: number; y: number }>({ x: Number.NaN, y: Number.NaN });
  const viewportRef = useRef<{ width: number; height: number }>({
    width: typeof window !== 'undefined' ? window.innerWidth : 1000,
    height: typeof window !== 'undefined' ? window.innerHeight : 1000,
  });
  const sampleRef = useRef<{
    x: number;
    y: number;
    vx: number;
    vy: number;
    receivedMs: number;
    sourceMs: number;
  }>({
    x: cursorPosition?.x ?? 0.5,
    y: cursorPosition?.y ?? 0.5,
    vx: 0,
    vy: 0,
    receivedMs: 0,
    sourceMs: 0,
  });
  const renderRef = useRef<{ x: number; y: number; initialized: boolean }>({
    x: cursorPosition?.x ?? 0.5,
    y: cursorPosition?.y ?? 0.5,
    initialized: Boolean(cursorPosition),
  });

  const [liveState, setLiveState] = useState<{
    visible: boolean;
    isClickLocked: boolean;
    isDragging: boolean;
    lastClickTimestamp: number;
  }>({
    visible: visible && cursorPosition !== null,
    isClickLocked,
    isDragging,
    lastClickTimestamp,
  });

  const [rippleKey, setRippleKey] = useState(0);
  const [showRipple, setShowRipple] = useState(false);

  const syncActionArcDom = (nextProgress: number, nextDragging: boolean) => {
    const arcEl = actionArcRef.current;
    if (!arcEl) return;
    const clamped = Math.min(1, Math.max(0, nextProgress));
    const showArc = !nextDragging && clamped > 0.04;
    arcEl.style.opacity = showArc ? '1' : '0';
    if (showArc) {
      arcEl.setAttribute('stroke-dashoffset', (CIRCUMFERENCE * (1 - clamped)).toFixed(2));
    }
  };

  const applyDomTransform = (nx: number, ny: number, force = false) => {
    const el = cursorRef.current;
    if (!el) return;
    const px = nx * viewportRef.current.width;
    const py = ny * viewportRef.current.height;
    const prev = lastAppliedPxRef.current;
    if (
      !force &&
      Number.isFinite(prev.x) &&
      Math.abs(px - prev.x) < 0.02 &&
      Math.abs(py - prev.y) < 0.02
    ) {
      return;
    }
    prev.x = px;
    prev.y = py;
    el.style.transform = `translate3d(${px.toFixed(2)}px, ${py.toFixed(2)}px, 0) translate(-50%, -50%)`;
  };

  useEffect(() => {
    const updateViewport = () => {
      viewportRef.current.width = window.innerWidth;
      viewportRef.current.height = window.innerHeight;
      applyDomTransform(renderRef.current.x, renderRef.current.y, true);
    };
    updateViewport();
    window.addEventListener('resize', updateViewport, { passive: true });
    return () => window.removeEventListener('resize', updateViewport);
  }, []);

  // Only sync fallback props when parent toggles visibility off or before bus frames arrive
  useEffect(() => {
    if (!hasBusFrameRef.current && cursorPosition) {
      const now = performance.now();
      sampleRef.current.x = cursorPosition.x;
      sampleRef.current.y = cursorPosition.y;
      sampleRef.current.vx = 0;
      sampleRef.current.vy = 0;
      sampleRef.current.receivedMs = now;
      sampleRef.current.sourceMs = now;
      if (!renderRef.current.initialized) {
        renderRef.current.x = cursorPosition.x;
        renderRef.current.y = cursorPosition.y;
        renderRef.current.initialized = true;
      }
      actionProgressRef.current = actionProgress;
      isDraggingRef.current = isDragging;
      isClickLockedRef.current = isClickLocked;
      syncActionArcDom(actionProgress, isDragging);
    }

    if (!visible) {
      hasBusFrameRef.current = false;
      renderRef.current.initialized = false;
      lastAppliedPxRef.current.x = Number.NaN;
      lastAppliedPxRef.current.y = Number.NaN;
      sampleRef.current.vx = 0;
      sampleRef.current.vy = 0;
      sampleRef.current.receivedMs = 0;
      sampleRef.current.sourceMs = 0;
      setLiveState((prev) =>
        prev.visible ? { ...prev, visible: false, isClickLocked: false, isDragging: false } : prev,
      );
    } else if (!hasBusFrameRef.current) {
      setLiveState((prev) => {
        const nextVis = visible && cursorPosition !== null;
        if (
          prev.visible === nextVis &&
          prev.isClickLocked === isClickLocked &&
          prev.isDragging === isDragging &&
          prev.lastClickTimestamp === lastClickTimestamp
        ) {
          return prev;
        }
        return {
          visible: nextVis,
          isClickLocked,
          isDragging,
          lastClickTimestamp,
        };
      });
    }
  }, [visible, cursorPosition, isClickLocked, isDragging, actionProgress, lastClickTimestamp]);

  // High-frequency target subscription: updates coordinates & velocity without React re-renders
  useEffect(() => {
    const consumeFrame = (frame: WandCursorFrame) => {
      const arrivalNow = performance.now();
      const sourceNow =
        typeof frame.frameTimeMs === 'number' && frame.frameTimeMs > 0
          ? frame.frameTimeMs
          : arrivalNow;
      hasBusFrameRef.current = frame.visible;
      actionProgressRef.current = frame.actionProgress;
      isDraggingRef.current = frame.isDragging;
      isClickLockedRef.current = frame.isClickLocked;
      syncActionArcDom(frame.actionProgress, frame.isDragging);

      if (!frame.visible) {
        renderRef.current.initialized = false;
        lastAppliedPxRef.current.x = Number.NaN;
        lastAppliedPxRef.current.y = Number.NaN;
        sampleRef.current.vx = 0;
        sampleRef.current.vy = 0;
        sampleRef.current.receivedMs = 0;
        sampleRef.current.sourceMs = 0;
      } else if (!renderRef.current.initialized) {
        sampleRef.current = {
          x: frame.x,
          y: frame.y,
          vx: 0,
          vy: 0,
          receivedMs: arrivalNow,
          sourceMs: sourceNow,
        };
        renderRef.current = { x: frame.x, y: frame.y, initialized: true };
      } else if (frame.isClickLocked || frame.isDragging) {
        sampleRef.current = {
          x: frame.x,
          y: frame.y,
          vx: 0,
          vy: 0,
          receivedMs: arrivalNow,
          sourceMs: sourceNow,
        };
      } else {
        const dtSourceSec =
          sampleRef.current.sourceMs > 0 && sourceNow > sampleRef.current.sourceMs
            ? (sourceNow - sampleRef.current.sourceMs) / 1000
            : (arrivalNow - sampleRef.current.receivedMs) / 1000;
        const nextVel =
          sampleRef.current.receivedMs > 0
            ? updateSampleVelocity(
                sampleRef.current.vx,
                sampleRef.current.vy,
                frame.x - sampleRef.current.x,
                frame.y - sampleRef.current.y,
                dtSourceSec,
              )
            : { vx: 0, vy: 0 };
        sampleRef.current.vx = nextVel.vx;
        sampleRef.current.vy = nextVel.vy;
        sampleRef.current.x = frame.x;
        sampleRef.current.y = frame.y;
        sampleRef.current.receivedMs = arrivalNow;
        sampleRef.current.sourceMs = sourceNow;
      }

      setLiveState((prev) => {
        if (
          prev.visible === frame.visible &&
          prev.isClickLocked === frame.isClickLocked &&
          prev.isDragging === frame.isDragging &&
          prev.lastClickTimestamp === frame.lastClickTimestamp
        ) {
          return prev;
        }
        return {
          visible: frame.visible,
          isClickLocked: frame.isClickLocked,
          isDragging: frame.isDragging,
          lastClickTimestamp: frame.lastClickTimestamp,
        };
      });
    };

    const latest = wandCursorBus.getLatest();
    if (latest.visible) {
      consumeFrame(latest);
    }

    return wandCursorBus.subscribe(consumeFrame);
  }, []);

  // Ensure initial DOM transform is placed synchronously on mount without fighting React style diffs
  useLayoutEffect(() => {
    if (!liveState.visible) return;
    applyDomTransform(renderRef.current.x, renderRef.current.y, true);
    syncActionArcDom(actionProgressRef.current, isDraggingRef.current);
  }, [liveState.visible]);

  // Dedicated 60/120fps rAF compositor-layer interpolation loop with C0 velocity-lead taper
  useEffect(() => {
    if (!liveState.visible) return;

    let rafId = 0;
    let lastTs = performance.now();

    const tick = (now: number) => {
      const dtSec = Math.min(0.05, Math.max(0.001, (now - lastTs) / 1000));
      lastTs = now;

      const s = sampleRef.current;
      const sinceSampleSec = s.receivedMs > 0 ? Math.max(0, (now - s.receivedMs) / 1000) : 1;
      const next = stepCursorInterpolation({
        renderX: renderRef.current.x,
        renderY: renderRef.current.y,
        sampleX: s.x,
        sampleY: s.y,
        vx: s.vx,
        vy: s.vy,
        sinceSampleSec,
        dtSec,
        isClickLocked: isClickLockedRef.current,
        isDragging: isDraggingRef.current,
      });

      renderRef.current.x = next.x;
      renderRef.current.y = next.y;
      applyDomTransform(next.x, next.y);
      rafId = requestAnimationFrame(tick);
    };

    rafId = requestAnimationFrame(tick);
    return () => cancelAnimationFrame(rafId);
  }, [liveState.visible]);

  useEffect(() => {
    if (liveState.lastClickTimestamp <= 0) return;
    setRippleKey((k) => k + 1);
    setShowRipple(true);
    const timer = window.setTimeout(() => setShowRipple(false), 360);
    return () => window.clearTimeout(timer);
  }, [liveState.lastClickTimestamp]);

  if (!liveState.visible) {
    return null;
  }

  const dragging = liveState.isDragging;
  const lockedOrCurling = liveState.isClickLocked;
  const accentColor = dragging ? '#FFB340' : lockedOrCurling ? '#30D158' : '#F5F5F7';
  const initialAction = Math.min(1, Math.max(0, actionProgressRef.current));
  const initialShowAction = !dragging && initialAction > 0.04;
  const initialDashOffset = CIRCUMFERENCE * (1 - initialAction);

  return (
    <div
      data-testid="wand_cursor_overlay"
      data-dragging={dragging ? 'true' : 'false'}
      aria-hidden="true"
      className="fixed inset-0 pointer-events-none z-50 overflow-hidden"
    >
      <div
        ref={cursorRef}
        data-testid="wand_cursor_dot"
        className="absolute left-0 top-0 will-change-transform"
      >
        {showRipple && (
          <span
            key={rippleKey}
            className="absolute left-1/2 top-1/2 -translate-x-1/2 -translate-y-1/2 w-14 h-14 rounded-full border-2 border-[#30D158] animate-ping opacity-75"
          />
        )}

        <svg width="52" height="52" viewBox="0 0 52 52" className="drop-shadow-[0_2px_10px_rgba(0,0,0,0.75)]">
          {dragging && (
            <circle
              cx="26"
              cy="26"
              r={22}
              fill="rgba(255, 179, 64, 0.14)"
              stroke="#FFB340"
              strokeOpacity="0.68"
              strokeWidth="1.6"
              strokeDasharray="4 3"
            />
          )}
          {/* Outer contrast ring */}
          <circle
            cx="26"
            cy="26"
            r={RADIUS}
            fill={dragging ? 'rgba(255, 179, 64, 0.2)' : 'rgba(0, 0, 0, 0.36)'}
            stroke="rgba(0, 0, 0, 0.9)"
            strokeWidth="4.5"
          />
          {/* Base targeting ring */}
          <circle
            cx="26"
            cy="26"
            r={RADIUS}
            fill="none"
            stroke={accentColor}
            strokeOpacity={dragging || lockedOrCurling ? 0.65 : 0.92}
            strokeWidth={dragging ? 2.8 : 2.2}
          />
          {/* Live two-finger click/drag progress arc mutated directly at camera framerate without React commits */}
          <circle
            ref={actionArcRef}
            cx="26"
            cy="26"
            r={RADIUS}
            fill="none"
            stroke="#30D158"
            strokeWidth="3.4"
            strokeLinecap="round"
            strokeDasharray={CIRCUMFERENCE}
            strokeDashoffset={initialDashOffset}
            style={{ opacity: initialShowAction ? 1 : 0 }}
            transform="rotate(-90 26 26)"
          />
          {/* Center dot */}
          <circle cx="26" cy="26" r={dragging ? 6.4 : liveState.isClickLocked ? 5.2 : 4.2} fill="#000000" />
          <circle cx="26" cy="26" r={dragging ? 4.8 : liveState.isClickLocked ? 3.8 : 2.8} fill={accentColor} />
        </svg>
      </div>
    </div>
  );
}
