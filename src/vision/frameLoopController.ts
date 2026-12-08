export type AnalysisFrameDecisionStatus =
  | 'new_frame'
  | 'duplicate_skip'
  | 'stalled'
  | 'not_ready';

export type AnalysisFrameRoute =
  | 'soft_paused'
  | 'waiting_reinit'
  | 'waiting_model'
  | 'skip'
  | 'worker_submit'
  | 'worker_stalled'
  | 'main_detect'
  | 'main_stalled';

export interface NormalizeAnalysisClockInput {
  rawNowMs: number;
  lastAnalysisMs: number;
  systemNowMs: number;
}

/**
 * Normalizes frame callback timestamps across Document Picture-in-Picture popup
 * windows (whose `requestAnimationFrame` clock starts near 0 on popup open) and
 * the main window's `performance.now()` timebase, ensuring strictly monotonic
 * millisecond progression without 1ms time-compression artifacts.
 */
export function normalizeAnalysisClockMs(input: NormalizeAnalysisClockInput): number {
  const safeSystemNow = Number.isFinite(input.systemNowMs)
    ? input.systemNowMs
    : Math.max(0, input.lastAnalysisMs + 1);
  const useSystemClock =
    !Number.isFinite(input.rawNowMs) ||
    input.rawNowMs <= 0 ||
    input.rawNowMs < input.lastAnalysisMs - 5 ||
    Math.abs(safeSystemNow - input.rawNowMs) > 1000;

  const baseNow = useSystemClock ? safeSystemNow : input.rawNowMs;
  return Math.max(input.lastAnalysisMs + 1, baseNow);
}

export interface DecideAnalysisFrameRouteInput {
  isUserSoftPaused: boolean;
  workerReady: boolean;
  engineReady: boolean;
  workerReinitializing: boolean;
  decisionStatus: AnalysisFrameDecisionStatus;
  fromVideoFrameCallback: boolean;
  trackLive: boolean;
  videoReadyState: number;
  videoWidth: number;
}

/**
 * Computes a mutually exclusive execution route for each frame tick so stalled
 * frames on the Worker path never fall through into main-thread detection or
 * inflate committed-FPS counters, and transient GPU->CPU Worker reinit preserves
 * short tracking continuity.
 */
export function decideAnalysisFrameRoute(
  input: DecideAnalysisFrameRouteInput,
): AnalysisFrameRoute {
  if (input.isUserSoftPaused) {
    return 'soft_paused';
  }

  if (!input.workerReady && !input.engineReady) {
    return input.workerReinitializing ? 'waiting_reinit' : 'waiting_model';
  }

  if (input.decisionStatus === 'duplicate_skip' && !input.fromVideoFrameCallback) {
    return 'skip';
  }

  const hasFreshFrame =
    input.decisionStatus === 'new_frame' ||
    (input.fromVideoFrameCallback &&
      input.trackLive &&
      input.videoReadyState >= 2 &&
      input.videoWidth > 0);

  if (input.workerReady) {
    return hasFreshFrame ? 'worker_submit' : 'worker_stalled';
  }

  return hasFreshFrame ? 'main_detect' : 'main_stalled';
}

export interface ShouldCountExternalDropInput {
  currentTime: number;
  lastDroppedVideoTime: number;
  fromVideoFrameCallback: boolean;
}

/**
 * Counts an external frame drop only when a genuinely new camera video frame
 * arrives (either via `requestVideoFrameCallback` or a distinct `video.currentTime`),
 * preventing 6ms `rAF` high-cadence polling of the same decoded frame from inflating
 * `droppedFramesCount`.
 */
export function shouldCountExternalDrop(input: ShouldCountExternalDropInput): boolean {
  if (input.fromVideoFrameCallback) return true;
  if (!Number.isFinite(input.currentTime) || input.currentTime < 0) return false;
  if (!Number.isFinite(input.lastDroppedVideoTime) || input.lastDroppedVideoTime < 0) {
    return true;
  }
  return Math.abs(input.currentTime - input.lastDroppedVideoTime) > 1e-4;
}

/**
 * Gates Web DOM/media action side-effects behind the user's "Control en pantalla"
 * toggle while keeping camera preview, skeleton overlay, and cursor preview active.
 */
export function shouldDispatchWebActions(isAccessibilityEnabled: boolean): boolean {
  return Boolean(isAccessibilityEnabled);
}
