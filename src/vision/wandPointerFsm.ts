import { type NormalizedPoint, WandPointerMode } from '../model/gestureModels';
import { OneEuroFilter } from './oneEuroFilter';

export type WandDragPhase = 'start' | 'move' | 'end' | 'cancel';

export interface WandDragEvent {
  phase: WandDragPhase;
  position: NormalizedPoint;
  deltaX?: number;
  deltaY?: number;
}

export interface WandPointerInput {
  indexTipX: number;
  indexTipY: number;
  indexMcpX: number;
  indexMcpY: number;
  middleMcpX?: number;
  middleMcpY?: number;
  indexStraightnessCos: number;
  indexReachRatio: number;
  isOnlyIndexExtended: boolean;
  isThumbExtended?: boolean;
  isTwoFingerWand?: boolean;
  isTwoFingerSympathetic?: boolean;
  twoFingerSpreadCos?: number;
  twoFingerSpreadRatio?: number;
  isOpenPalmNeutral: boolean;
  palmVelocity: number;
  indexTipVelocity?: number;
  frameAspectRatio?: number;
  viewportAspectRatio?: number;
  inferenceAgeMs?: number;
}

export interface WandPointerOutput {
  isActive: boolean;
  isCursorVisible: boolean;
  cursorPosition: NormalizedPoint | null;
  isClickLocked: boolean;
  isDragging: boolean;
  clickTriggeredAt: NormalizedPoint | null;
  dragEvent: WandDragEvent | null;
  entryProgress: number;
  exitProgress: number;
  actionProgress: number;
  justExited: boolean;
}

export enum WandPointerState {
  INACTIVE = 'INACTIVE',
  AIMING_ARMED = 'AIMING_ARMED',
  TWO_FINGER_PENDING = 'TWO_FINGER_PENDING',
  DRAGGING = 'DRAGGING',
}

export interface AdaptiveRoiBounds {
  minX: number;
  maxX: number;
  minY: number;
  maxY: number;
}

export const ENTRY_HOLD_MS = 280;
const ENTRY_ALWAYS_ON_SETTLE_MS = 90;
const ENTRY_MAX_PALM_VEL = 0.9;
const ENTRY_DRIFT_RADIUS = 0.13;

export const WAND_INACTIVITY_EXIT_MS = 1000;
const HAND_MISSING_EXIT_MS = 600;

const ROI_CENTER_X = 0.5;
const ROI_CENTER_Y = 0.48;
const BASE_ROI_SPAN = 0.58;
const CURSOR_DEADZONE_NORM = 0.00008;

export const TWO_FINGER_CLICK_DWELL_MS = 115;
export const OPEN_PALM_DRAG_CONFIRM_MS = 45;
const PENDING_LOST_POSE_ABORT_MS = 90;
const PENDING_STALL_TIMEOUT_MS = 260;
const MIN_CLICK_COOLDOWN_MS = 220;
const POST_CLICK_FREEZE_MS = 220;
const STALE_FRAME_TRIGGER_BLOCK_MS = 200;

const DRAG_SINGLE_INDEX_RELEASE_MS = 50;
const DRAG_TWO_FINGER_RELEASE_MS = 110;
const DRAG_LOST_POSE_GRACE_MS = 220;

const AIM_LOST_POSE_GRACE_MS = 190;
const AIM_RETAIN_COS_FLOOR = 0.20;
const AIM_RETAIN_REACH_FLOOR = 0.68;
const DELAYED_ANCHOR_REFRESH_MS = 26;
const DELAYED_ANCHOR_MAX_AGE_MS = 65;
const DELAYED_ANCHOR_MAX_DIST_NORM = 0.045;
const FAST_SWEEP_VEL_THRESHOLD = 1.35;
const FAST_SWEEP_TWO_FINGER_DEBOUNCE_MS = 28;

function clamp(v: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, v));
}

export function computeProgressiveDragDelta(rawDeltaNorm: number): number {
  const absDelta = Math.abs(rawDeltaNorm);
  if (absDelta <= 1e-6) return 0;
  const accelFactor = 1 + clamp((absDelta - 0.03) * 1.85, 0, 1.05);
  return rawDeltaNorm * accelFactor;
}

/**
 * Computes an orientation-aware normalized ROI inside the camera frame so physical
 * wrist movement stays balanced in both portrait and landscape orientations.
 */
export function computeAdaptiveRoi(
  frameAspectRatio = 4 / 3,
  viewportAspectRatio = frameAspectRatio,
): AdaptiveRoiBounds {
  const safeFrameA = clamp(
    Number.isFinite(frameAspectRatio) && frameAspectRatio > 0 ? frameAspectRatio : 4 / 3,
    0.55,
    1.85,
  );
  const safeViewA = clamp(
    Number.isFinite(viewportAspectRatio) && viewportAspectRatio > 0 ? viewportAspectRatio : safeFrameA,
    0.45,
    2.25,
  );
  const viewBoost = Math.pow(clamp(safeViewA / safeFrameA, 0.72, 1.38), 0.14);
  const sqrtFrame = Math.sqrt(safeFrameA);

  const spanX = clamp((BASE_ROI_SPAN / sqrtFrame) / viewBoost, 0.42, 0.68);
  const spanY = clamp(BASE_ROI_SPAN * sqrtFrame, 0.44, 0.68);

  const minX = clamp(ROI_CENTER_X - spanX * 0.5, 0.08, 0.45);
  const maxX = clamp(ROI_CENTER_X + spanX * 0.5, 0.55, 0.92);
  const minY = clamp(ROI_CENTER_Y - spanY * 0.5, 0.08, 0.45);
  const maxY = clamp(ROI_CENTER_Y + spanY * 0.5, 0.55, 0.92);

  return { minX, maxX, minY, maxY };
}

export function mapCameraPointToScreen(
  rawX: number,
  rawY: number,
  frameAspectRatio = 4 / 3,
  viewportAspectRatio = frameAspectRatio,
): NormalizedPoint {
  const roi = computeAdaptiveRoi(frameAspectRatio, viewportAspectRatio);
  const nx = clamp((rawX - roi.minX) / Math.max(0.1, roi.maxX - roi.minX), 0, 1);
  const ny = clamp((rawY - roi.minY) / Math.max(0.1, roi.maxY - roi.minY), 0, 1);
  return {
    x: clamp(0.015 + nx * 0.97, 0.01, 0.99),
    y: clamp(0.015 + ny * 0.97, 0.01, 0.99),
  };
}

function emptyOutput(justExited = false, dragEvent: WandDragEvent | null = null): WandPointerOutput {
  return {
    isActive: false,
    isCursorVisible: false,
    cursorPosition: null,
    isClickLocked: false,
    isDragging: false,
    clickTriggeredAt: null,
    dragEvent,
    entryProgress: 0,
    exitProgress: 0,
    actionProgress: 0,
    justExited,
  };
}

export class WandPointerFsm {
  private readonly cursorXFilter = new OneEuroFilter(1.65, 9.5, 3.8);
  private readonly cursorYFilter = new OneEuroFilter(1.65, 9.5, 3.8);
  private readonly dragMcpXFilter = new OneEuroFilter(1.7, 5.2, 1.8);
  private readonly dragMcpYFilter = new OneEuroFilter(1.7, 5.2, 1.8);

  private _state: WandPointerState = WandPointerState.INACTIVE;
  private handSeenSinceMs = 0;
  private handMissingSinceMs = 0;
  private nonWandSinceMs = 0;

  private entryHoldStartMs = 0;
  private entryAnchorX = 0;
  private entryAnchorY = 0;

  private aimLostPoseSinceMs = 0;
  private fastTwoFingerBlurSinceMs = 0;
  private twoFingerDownAtMs = 0;
  private dragPoseSinceMs = 0;
  private dragPoseFrames = 0;
  private seenDragPoseInPending = false;
  private pendingLostPoseSinceMs = 0;

  private dragSingleIndexReleaseSinceMs = 0;
  private dragTwoFingerReleaseSinceMs = 0;
  private dragLostPoseSinceMs = 0;
  private lastClickAtMs = -1_000_000;

  private hasCursor = false;
  private currentCursorX = 0.5;
  private currentCursorY = 0.5;
  private lockedCursorX = 0.5;
  private lockedCursorY = 0.5;
  private delayedAnchorX = 0.5;
  private delayedAnchorY = 0.5;
  private delayedAnchorAtMs = 0;
  private dragMcpOriginX = 0.5;
  private dragMcpOriginY = 0.5;
  private lastAnchorDeltaX = 0;
  private lastAnchorDeltaY = 0;
  private armedForNextClick = false;
  private lastProcessedNowMs = Number.NEGATIVE_INFINITY;

  get state(): WandPointerState {
    return this._state;
  }

  reset(): void {
    this._state = WandPointerState.INACTIVE;
    this.handSeenSinceMs = 0;
    this.handMissingSinceMs = 0;
    this.nonWandSinceMs = 0;
    this.entryHoldStartMs = 0;
    this.aimLostPoseSinceMs = 0;
    this.fastTwoFingerBlurSinceMs = 0;
    this.twoFingerDownAtMs = 0;
    this.dragPoseSinceMs = 0;
    this.dragPoseFrames = 0;
    this.seenDragPoseInPending = false;
    this.pendingLostPoseSinceMs = 0;
    this.dragSingleIndexReleaseSinceMs = 0;
    this.dragTwoFingerReleaseSinceMs = 0;
    this.dragLostPoseSinceMs = 0;
    this.delayedAnchorAtMs = 0;
    this.lastAnchorDeltaX = 0;
    this.lastAnchorDeltaY = 0;
    this.hasCursor = false;
    this.armedForNextClick = false;
    this.lastProcessedNowMs = Number.NEGATIVE_INFINITY;
    this.cursorXFilter.reset();
    this.cursorYFilter.reset();
    this.dragMcpXFilter.reset();
    this.dragMcpYFilter.reset();
  }

  private currentSteadyOutput(mode: WandPointerMode, refNowMs: number): WandPointerOutput {
    if (this._state === WandPointerState.INACTIVE || !this.hasCursor) {
      return emptyOutput(false);
    }
    return {
      isActive: true,
      isCursorVisible: true,
      cursorPosition: { x: this.currentCursorX, y: this.currentCursorY },
      isClickLocked: this._state === WandPointerState.TWO_FINGER_PENDING,
      isDragging: this._state === WandPointerState.DRAGGING,
      clickTriggeredAt: null,
      dragEvent: null,
      entryProgress: 1,
      exitProgress:
        mode === WandPointerMode.AUTO_WAND && this.nonWandSinceMs > 0
          ? clamp((refNowMs - this.nonWandSinceMs) / WAND_INACTIVITY_EXIT_MS, 0, 1)
          : 0,
      actionProgress: this._state === WandPointerState.DRAGGING ? 1 : 0,
      justExited: false,
    };
  }

  cancelActiveDrag(): WandDragEvent | null {
    const cancelEvent =
      this._state === WandPointerState.DRAGGING
        ? {
            phase: 'cancel' as const,
            position: { x: this.lockedCursorX, y: this.lockedCursorY },
            deltaX: this.lastAnchorDeltaX,
            deltaY: this.lastAnchorDeltaY,
          }
        : null;
    this.reset();
    return cancelEvent;
  }

  onHandMissed(mode: WandPointerMode, nowMs: number): WandPointerOutput {
    if (mode === WandPointerMode.OFF) {
      const wasActive = this._state !== WandPointerState.INACTIVE;
      const pendingDragCancel = this.cancelActiveDrag();
      return emptyOutput(wasActive, pendingDragCancel);
    }
    if (
      !Number.isFinite(nowMs) ||
      (Number.isFinite(this.lastProcessedNowMs) && nowMs < this.lastProcessedNowMs - 50)
    ) {
      return this.currentSteadyOutput(mode, this.lastProcessedNowMs);
    }
    this.lastProcessedNowMs = Number.isFinite(this.lastProcessedNowMs)
      ? Math.max(this.lastProcessedNowMs, nowMs)
      : nowMs;

    if (this.handMissingSinceMs === 0) {
      this.handMissingSinceMs = nowMs;
    }
    const missingMs = Math.max(0, nowMs - this.handMissingSinceMs);
    const inactivityExpired =
      mode === WandPointerMode.AUTO_WAND &&
      this._state !== WandPointerState.INACTIVE &&
      this.nonWandSinceMs > 0 &&
      nowMs - this.nonWandSinceMs >= WAND_INACTIVITY_EXIT_MS;

    this.entryHoldStartMs = 0;

    if (missingMs >= HAND_MISSING_EXIT_MS || inactivityExpired) {
      const wasActive = this._state !== WandPointerState.INACTIVE;
      const pendingDragEnd =
        this._state === WandPointerState.DRAGGING
          ? {
              phase: 'end' as const,
              position: { x: this.lockedCursorX, y: this.lockedCursorY },
              deltaX: this.lastAnchorDeltaX,
              deltaY: this.lastAnchorDeltaY,
            }
          : null;
      this.reset();
      return emptyOutput(wasActive, pendingDragEnd);
    }

    if (this._state !== WandPointerState.INACTIVE && this.hasCursor) {
      return {
        isActive: true,
        isCursorVisible: true,
        cursorPosition: { x: this.currentCursorX, y: this.currentCursorY },
        isClickLocked: this._state === WandPointerState.TWO_FINGER_PENDING,
        isDragging: this._state === WandPointerState.DRAGGING,
        clickTriggeredAt: null,
        dragEvent: null,
        entryProgress: 1,
        exitProgress:
          mode === WandPointerMode.AUTO_WAND && this.nonWandSinceMs > 0
            ? clamp((nowMs - this.nonWandSinceMs) / WAND_INACTIVITY_EXIT_MS, 0, 1)
            : 0,
        actionProgress: this._state === WandPointerState.DRAGGING ? 1 : 0,
        justExited: false,
      };
    }

    return emptyOutput(false);
  }

  update(input: WandPointerInput, mode: WandPointerMode, nowMs: number): WandPointerOutput {
    if (mode === WandPointerMode.OFF) {
      const wasActive = this._state !== WandPointerState.INACTIVE;
      const pendingDragCancel = this.cancelActiveDrag();
      return emptyOutput(wasActive, pendingDragCancel);
    }
    if (
      !Number.isFinite(nowMs) ||
      (Number.isFinite(this.lastProcessedNowMs) && nowMs < this.lastProcessedNowMs - 50)
    ) {
      return this.currentSteadyOutput(mode, this.lastProcessedNowMs);
    }
    this.lastProcessedNowMs = Number.isFinite(this.lastProcessedNowMs)
      ? Math.max(this.lastProcessedNowMs, nowMs)
      : nowMs;

    const frameAspect = input.frameAspectRatio ?? 4 / 3;
    const viewAspect = input.viewportAspectRatio ?? frameAspect;

    this.handMissingSinceMs = 0;
    if (this.handSeenSinceMs === 0) {
      this.handSeenSinceMs = nowMs;
    }

    if (this._state === WandPointerState.INACTIVE) {
      this.nonWandSinceMs = 0;
      if (mode === WandPointerMode.ALWAYS_ON) {
        if (nowMs - this.handSeenSinceMs >= ENTRY_ALWAYS_ON_SETTLE_MS) {
          this.enterActiveMode(
            input,
            nowMs,
            input.isOnlyIndexExtended,
            frameAspect,
            viewAspect,
          );
        } else {
          return emptyOutput(false);
        }
      } else {
        if (input.isOnlyIndexExtended && input.palmVelocity < ENTRY_MAX_PALM_VEL) {
          if (this.entryHoldStartMs === 0) {
            this.entryHoldStartMs = nowMs;
            this.entryAnchorX = input.indexMcpX;
            this.entryAnchorY = input.indexMcpY;
            return { ...emptyOutput(false), entryProgress: 0.02 };
          }
          const drift = Math.hypot(
            input.indexMcpX - this.entryAnchorX,
            input.indexMcpY - this.entryAnchorY,
          );
          if (drift > ENTRY_DRIFT_RADIUS) {
            this.entryHoldStartMs = nowMs;
            this.entryAnchorX = input.indexMcpX;
            this.entryAnchorY = input.indexMcpY;
            return { ...emptyOutput(false), entryProgress: 0.02 };
          }
          const heldMs = nowMs - this.entryHoldStartMs;
          const progress = clamp(heldMs / ENTRY_HOLD_MS, 0, 1);
          if (heldMs < ENTRY_HOLD_MS) {
            return { ...emptyOutput(false), entryProgress: progress };
          }
          this.enterActiveMode(input, nowMs, true, frameAspect, viewAspect);
        } else {
          this.entryHoldStartMs = 0;
          return emptyOutput(false);
        }
      }
    }

    const twoFinger = Boolean(input.isTwoFingerWand);
    const twoFingerSymp = Boolean(input.isTwoFingerSympathetic);
    const thumbExtended = Boolean(input.isThumbExtended);

    // Open palm = drag / scroll / horizontal screen navigation.
    const isOpenPalmDragPose = input.isOpenPalmNeutral;

    // 2 fingers raised (index + middle, thumb folded) = click.
    const isTwoFingerClickPose = !isOpenPalmDragPose && twoFinger && !thumbExtended;
    // Folding back to 2 fingers (thumb folded) exits open-palm drag cleanly.
    const isTwoFingerReleasePose = isTwoFingerClickPose;

    // Active state: in AUTO_WAND, exit after 1s without Wand finger/open-palm posture
    let exitProgress = 0;
    if (mode === WandPointerMode.AUTO_WAND) {
      const isWandPosturePresent =
        input.isOnlyIndexExtended ||
        twoFinger ||
        isOpenPalmDragPose ||
        (this._state === WandPointerState.DRAGGING && twoFingerSymp);

      if (isWandPosturePresent) {
        this.nonWandSinceMs = 0;
      } else {
        if (this.nonWandSinceMs === 0) {
          this.nonWandSinceMs = nowMs;
        }
        const inactiveMs = Math.max(0, nowMs - this.nonWandSinceMs);
        exitProgress = clamp(inactiveMs / WAND_INACTIVITY_EXIT_MS, 0, 1);
        if (inactiveMs >= WAND_INACTIVITY_EXIT_MS) {
          const pendingDragEnd =
            this._state === WandPointerState.DRAGGING
              ? {
                  phase: 'end' as const,
                  position: { x: this.lockedCursorX, y: this.lockedCursorY },
                  deltaX: this.lastAnchorDeltaX,
                  deltaY: this.lastAnchorDeltaY,
                }
              : null;
          this.reset();
          return emptyOutput(true, pendingDragEnd);
        }
      }
    } else {
      this.nonWandSinceMs = 0;
    }

    const isStaleFrame = (input.inferenceAgeMs ?? 0) > STALE_FRAME_TRIGGER_BLOCK_MS;

    const mapped = mapCameraPointToScreen(
      input.indexTipX,
      input.indexTipY,
      frameAspect,
      viewAspect,
    );
    const smoothX = clamp(this.cursorXFilter.filter(mapped.x, nowMs), 0.01, 0.99);
    const smoothY = clamp(this.cursorYFilter.filter(mapped.y, nowMs), 0.01, 0.99);

    const anchorX = (input.indexMcpX + (input.middleMcpX ?? input.indexMcpX)) * 0.5;
    const anchorY = (input.indexMcpY + (input.middleMcpY ?? input.indexMcpY)) * 0.5;

    let clickedPoint: NormalizedPoint | null = null;
    let dragEvent: WandDragEvent | null = null;
    let actionProgress = 0;

    switch (this._state) {
      case WandPointerState.AIMING_ARMED: {
        if (
          !this.armedForNextClick &&
          input.isOnlyIndexExtended &&
          nowMs - this.lastClickAtMs >= MIN_CLICK_COOLDOWN_MS
        ) {
          this.armedForNextClick = true;
        }

        if (isOpenPalmDragPose) {
          this.aimLostPoseSinceMs = 0;
          this.fastTwoFingerBlurSinceMs = 0;
          if (this.dragPoseSinceMs === 0) {
            const canUseDelayedAnchor =
              this.delayedAnchorAtMs > 0 &&
              nowMs - this.delayedAnchorAtMs <= DELAYED_ANCHOR_MAX_AGE_MS &&
              Math.hypot(
                this.currentCursorX - this.delayedAnchorX,
                this.currentCursorY - this.delayedAnchorY,
              ) <= DELAYED_ANCHOR_MAX_DIST_NORM;
            if (canUseDelayedAnchor) {
              this.lockedCursorX = this.delayedAnchorX;
              this.lockedCursorY = this.delayedAnchorY;
            } else {
              this.lockedCursorX = this.currentCursorX;
              this.lockedCursorY = this.currentCursorY;
            }
            this.dragPoseSinceMs = nowMs;
            this.dragPoseFrames = 1;
          } else {
            this.dragPoseFrames += 1;
          }
          this.currentCursorX = this.lockedCursorX;
          this.currentCursorY = this.lockedCursorY;

          if (nowMs - this.dragPoseSinceMs >= OPEN_PALM_DRAG_CONFIRM_MS) {
            this.startDragAtLockedCursor(anchorX, anchorY, nowMs);
            dragEvent = {
              phase: 'start',
              position: { x: this.lockedCursorX, y: this.lockedCursorY },
              deltaX: 0,
              deltaY: 0,
            };
            actionProgress = 1;
          } else {
            actionProgress = clamp(
              (nowMs - this.dragPoseSinceMs) / OPEN_PALM_DRAG_CONFIRM_MS,
              0.25,
              0.98,
            );
          }
        } else {
          this.dragPoseSinceMs = 0;
          this.dragPoseFrames = 0;

          const canEnterPendingClick =
            !isStaleFrame &&
            this.armedForNextClick &&
            twoFinger &&
            nowMs - this.lastClickAtMs >= MIN_CLICK_COOLDOWN_MS;
          let lockPendingNow = false;
          if (canEnterPendingClick) {
            const sweepSpeed = Math.max(input.palmVelocity, input.indexTipVelocity ?? 0);
            if (sweepSpeed >= FAST_SWEEP_VEL_THRESHOLD) {
              if (this.fastTwoFingerBlurSinceMs === 0) {
                this.fastTwoFingerBlurSinceMs = nowMs;
              } else if (nowMs - this.fastTwoFingerBlurSinceMs >= FAST_SWEEP_TWO_FINGER_DEBOUNCE_MS) {
                lockPendingNow = true;
              }
            } else {
              lockPendingNow = true;
            }
          } else {
            this.fastTwoFingerBlurSinceMs = 0;
          }

          if (lockPendingNow) {
            this.aimLostPoseSinceMs = 0;
            this.fastTwoFingerBlurSinceMs = 0;
            const canUseDelayedAnchor =
              this.delayedAnchorAtMs > 0 &&
              nowMs - this.delayedAnchorAtMs <= DELAYED_ANCHOR_MAX_AGE_MS &&
              Math.hypot(
                this.currentCursorX - this.delayedAnchorX,
                this.currentCursorY - this.delayedAnchorY,
              ) <= DELAYED_ANCHOR_MAX_DIST_NORM;
            if (canUseDelayedAnchor) {
              this.lockedCursorX = this.delayedAnchorX;
              this.lockedCursorY = this.delayedAnchorY;
            } else {
              this.lockedCursorX = this.currentCursorX;
              this.lockedCursorY = this.currentCursorY;
            }
            this.currentCursorX = this.lockedCursorX;
            this.currentCursorY = this.lockedCursorY;
            this.twoFingerDownAtMs = nowMs;
            this.seenDragPoseInPending = false;
            this.pendingLostPoseSinceMs = 0;
            this._state = WandPointerState.TWO_FINGER_PENDING;
            actionProgress = 0.05;
          } else if (input.isOnlyIndexExtended) {
            this.aimLostPoseSinceMs = 0;
            this.updateCursorSmoothly(smoothX, smoothY);
            this.lockedCursorX = this.currentCursorX;
            this.lockedCursorY = this.currentCursorY;
            if (
              this.delayedAnchorAtMs === 0 ||
              nowMs - this.delayedAnchorAtMs >= DELAYED_ANCHOR_REFRESH_MS
            ) {
              this.delayedAnchorX = this.currentCursorX;
              this.delayedAnchorY = this.currentCursorY;
              this.delayedAnchorAtMs = nowMs;
            }
          } else if (
            !this.armedForNextClick &&
            twoFinger &&
            nowMs - this.lastClickAtMs <= POST_CLICK_FREEZE_MS
          ) {
            this.aimLostPoseSinceMs = 0;
            // Keep cursor rock-steady briefly after click while lowering the middle finger
            this.currentCursorX = this.lockedCursorX;
            this.currentCursorY = this.lockedCursorY;
          } else {
            // Aiming pose flicker & sympathetic-finger bridge: prevent motion-blur cursor micro-cuts
            if (this.aimLostPoseSinceMs === 0) {
              this.aimLostPoseSinceMs = nowMs;
            }
            const withinAimGrace = nowMs - this.aimLostPoseSinceMs <= AIM_LOST_POSE_GRACE_MS;
            const postClickSettling =
              !this.armedForNextClick && nowMs - this.lastClickAtMs <= POST_CLICK_FREEZE_MS;
            const retainedIndexShape =
              input.indexStraightnessCos >= AIM_RETAIN_COS_FLOOR &&
              input.indexReachRatio >= AIM_RETAIN_REACH_FLOOR;
            if (!postClickSettling && withinAimGrace && retainedIndexShape) {
              this.updateCursorSmoothly(smoothX, smoothY);
              this.lockedCursorX = this.currentCursorX;
              this.lockedCursorY = this.currentCursorY;
              if (
                this.delayedAnchorAtMs === 0 ||
                nowMs - this.delayedAnchorAtMs >= DELAYED_ANCHOR_REFRESH_MS
              ) {
                this.delayedAnchorX = this.currentCursorX;
                this.delayedAnchorY = this.currentCursorY;
                this.delayedAnchorAtMs = nowMs;
              }
            }
          }
        }
        break;
      }

      case WandPointerState.TWO_FINGER_PENDING: {
        this.currentCursorX = this.lockedCursorX;
        this.currentCursorY = this.lockedCursorY;
        const heldMs = Math.max(0, nowMs - this.twoFingerDownAtMs);

        if (isOpenPalmDragPose) {
          if (this.dragPoseSinceMs === 0) {
            this.dragPoseSinceMs = nowMs;
          }
          this.dragPoseFrames += 1;
          this.seenDragPoseInPending = true;
          this.pendingLostPoseSinceMs = 0;
        } else {
          this.dragPoseSinceMs = 0;
          this.dragPoseFrames = 0;
          if (twoFingerSymp && !twoFinger && !input.isOnlyIndexExtended) {
            // Ring finger raising while opening hand into palm drag -> suppress click
            this.seenDragPoseInPending = true;
          }
        }

        if (twoFinger || twoFingerSymp || input.isOnlyIndexExtended || isOpenPalmDragPose) {
          this.pendingLostPoseSinceMs = 0;
        }

        if (isStaleFrame) {
          this.dragPoseSinceMs = 0;
          this.dragPoseFrames = 0;
          this.armedForNextClick = false;
          this._state = WandPointerState.AIMING_ARMED;
          this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
        } else if (
          isOpenPalmDragPose &&
          this.dragPoseSinceMs > 0 &&
          nowMs - this.dragPoseSinceMs >= OPEN_PALM_DRAG_CONFIRM_MS
        ) {
          // Opened palm -> Anchor cursor, scroll & left/right screen navigation
          this.startDragAtLockedCursor(anchorX, anchorY, nowMs);
          dragEvent = {
            phase: 'start',
            position: { x: this.lockedCursorX, y: this.lockedCursorY },
            deltaX: 0,
            deltaY: 0,
          };
          actionProgress = 1;
        } else if (!twoFinger && input.isOnlyIndexExtended && !this.seenDragPoseInPending) {
          // Quick 2-finger tap + drop right back to single index -> Fast Click!
          clickedPoint = { x: this.lockedCursorX, y: this.lockedCursorY };
          this.lastClickAtMs = nowMs;
          this.armedForNextClick = true;
          this._state = WandPointerState.AIMING_ARMED;
          this.delayedAnchorX = this.lockedCursorX;
          this.delayedAnchorY = this.lockedCursorY;
          this.delayedAnchorAtMs = nowMs;
          this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
        } else if (
          !isOpenPalmDragPose &&
          isTwoFingerClickPose &&
          !this.seenDragPoseInPending &&
          heldMs >= TWO_FINGER_CLICK_DWELL_MS
        ) {
          // Sustained 2-finger click (thumb folded) -> Fast Click (latched so no repeat click)!
          clickedPoint = { x: this.lockedCursorX, y: this.lockedCursorY };
          this.lastClickAtMs = nowMs;
          this.armedForNextClick = false;
          this._state = WandPointerState.AIMING_ARMED;
          this.delayedAnchorX = this.lockedCursorX;
          this.delayedAnchorY = this.lockedCursorY;
          this.delayedAnchorAtMs = nowMs;
          this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
        } else if (input.isOnlyIndexExtended && this.seenDragPoseInPending) {
          // Aborted palm opening back to 1 finger before drag confirmed -> resume aiming cleanly
          this.armedForNextClick = true;
          this._state = WandPointerState.AIMING_ARMED;
          this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
        } else if (!twoFinger && !twoFingerSymp && !input.isOnlyIndexExtended && !isOpenPalmDragPose) {
          if (this.pendingLostPoseSinceMs === 0) {
            this.pendingLostPoseSinceMs = nowMs;
          } else if (nowMs - this.pendingLostPoseSinceMs >= PENDING_LOST_POSE_ABORT_MS) {
            this.armedForNextClick = false;
            this._state = WandPointerState.AIMING_ARMED;
            this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
          }
        } else if (!isOpenPalmDragPose && heldMs >= PENDING_STALL_TIMEOUT_MS) {
          this.armedForNextClick = false;
          this._state = WandPointerState.AIMING_ARMED;
          this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
        } else {
          actionProgress =
            isOpenPalmDragPose && this.dragPoseSinceMs > 0
              ? clamp((nowMs - this.dragPoseSinceMs) / OPEN_PALM_DRAG_CONFIRM_MS, 0.25, 0.98)
              : clamp(heldMs / TWO_FINGER_CLICK_DWELL_MS, 0.08, 0.98);
        }
        break;
      }

      case WandPointerState.DRAGGING: {
        actionProgress = 1;
        // Keep cursor visually anchored at lockedCursor while palm controls scroll/screen-switch
        this.currentCursorX = this.lockedCursorX;
        this.currentCursorY = this.lockedCursorY;
        let shouldEndDrag = false;

        if (input.isOnlyIndexExtended) {
          if (this.dragSingleIndexReleaseSinceMs === 0) {
            this.dragSingleIndexReleaseSinceMs = nowMs;
          } else if (nowMs - this.dragSingleIndexReleaseSinceMs >= DRAG_SINGLE_INDEX_RELEASE_MS) {
            shouldEndDrag = true;
          }
        } else {
          this.dragSingleIndexReleaseSinceMs = 0;
        }

        if (isTwoFingerReleasePose) {
          if (this.dragTwoFingerReleaseSinceMs === 0) {
            this.dragTwoFingerReleaseSinceMs = nowMs;
          } else if (nowMs - this.dragTwoFingerReleaseSinceMs >= DRAG_TWO_FINGER_RELEASE_MS) {
            shouldEndDrag = true;
          }
        } else {
          this.dragTwoFingerReleaseSinceMs = 0;
        }

        if (!isOpenPalmDragPose && !input.isOnlyIndexExtended && !isTwoFingerReleasePose) {
          if (this.dragLostPoseSinceMs === 0) {
            this.dragLostPoseSinceMs = nowMs;
          } else if (nowMs - this.dragLostPoseSinceMs >= DRAG_LOST_POSE_GRACE_MS) {
            shouldEndDrag = true;
          }
        } else {
          this.dragLostPoseSinceMs = 0;
        }

        if (shouldEndDrag) {
          dragEvent = {
            phase: 'end',
            position: { x: this.lockedCursorX, y: this.lockedCursorY },
            deltaX: this.lastAnchorDeltaX,
            deltaY: this.lastAnchorDeltaY,
          };
          this.dragSingleIndexReleaseSinceMs = 0;
          this.dragTwoFingerReleaseSinceMs = 0;
          this.dragPoseSinceMs = 0;
          this.dragPoseFrames = 0;
          this.dragLostPoseSinceMs = 0;
          this.lastAnchorDeltaX = 0;
          this.lastAnchorDeltaY = 0;
          this.lastClickAtMs = nowMs;
          this.armedForNextClick = false;
          this.delayedAnchorX = this.lockedCursorX;
          this.delayedAnchorY = this.lockedCursorY;
          this.delayedAnchorAtMs = nowMs;
          this._state = WandPointerState.AIMING_ARMED;
          this.resetFiltersTo(this.lockedCursorX, this.lockedCursorY, nowMs);
        } else {
          const isReleaseConfirming =
            this.dragSingleIndexReleaseSinceMs > 0 ||
            this.dragTwoFingerReleaseSinceMs > 0 ||
            this.dragLostPoseSinceMs > 0;
          if (!isReleaseConfirming) {
            const smoothAnchorX = this.dragMcpXFilter.filter(anchorX, nowMs);
            const smoothAnchorY = this.dragMcpYFilter.filter(anchorY, nowMs);
            const delta = this.computeAnchoredPalmDelta(
              smoothAnchorX,
              smoothAnchorY,
              frameAspect,
              viewAspect,
            );
            this.lastAnchorDeltaX = delta.x;
            this.lastAnchorDeltaY = delta.y;
          }
          dragEvent = {
            phase: 'move',
            position: { x: this.lockedCursorX, y: this.lockedCursorY },
            deltaX: this.lastAnchorDeltaX,
            deltaY: this.lastAnchorDeltaY,
          };
        }
        break;
      }

      case WandPointerState.INACTIVE:
        break;
    }

    return {
      isActive: true,
      isCursorVisible: this.hasCursor,
      cursorPosition: { x: this.currentCursorX, y: this.currentCursorY },
      isClickLocked: this._state === WandPointerState.TWO_FINGER_PENDING,
      isDragging: this._state === WandPointerState.DRAGGING,
      clickTriggeredAt: clickedPoint,
      dragEvent,
      entryProgress: 1,
      exitProgress,
      actionProgress,
      justExited: false,
    };
  }

  private startDragAtLockedCursor(anchorX: number, anchorY: number, nowMs: number): void {
    this._state = WandPointerState.DRAGGING;
    this.armedForNextClick = false;
    this.dragPoseSinceMs = 0;
    this.dragPoseFrames = 0;
    this.seenDragPoseInPending = false;
    this.dragSingleIndexReleaseSinceMs = 0;
    this.dragTwoFingerReleaseSinceMs = 0;
    this.dragLostPoseSinceMs = 0;
    this.dragMcpOriginX = anchorX;
    this.dragMcpOriginY = anchorY;
    this.lastAnchorDeltaX = 0;
    this.lastAnchorDeltaY = 0;
    this.dragMcpXFilter.reset();
    this.dragMcpYFilter.reset();
    this.dragMcpXFilter.filter(anchorX, nowMs);
    this.dragMcpYFilter.filter(anchorY, nowMs);
    this.currentCursorX = this.lockedCursorX;
    this.currentCursorY = this.lockedCursorY;
  }

  private computeAnchoredPalmDelta(
    smoothAnchorX: number,
    smoothAnchorY: number,
    frameAspect: number,
    viewAspect: number,
  ): NormalizedPoint {
    const roi = computeAdaptiveRoi(frameAspect, viewAspect);
    const scaleX = 0.97 / Math.max(0.1, roi.maxX - roi.minX);
    const scaleY = 0.97 / Math.max(0.1, roi.maxY - roi.minY);
    const dx = computeProgressiveDragDelta((smoothAnchorX - this.dragMcpOriginX) * scaleX);
    const dy = computeProgressiveDragDelta((smoothAnchorY - this.dragMcpOriginY) * scaleY);
    return {
      x: clamp(dx, -0.98, 0.98),
      y: clamp(dy, -0.98, 0.98),
    };
  }

  private resetFiltersTo(x: number, y: number, nowMs: number): void {
    this.cursorXFilter.reset();
    this.cursorYFilter.reset();
    this.cursorXFilter.filter(x, nowMs);
    this.cursorYFilter.filter(y, nowMs);
  }

  private enterActiveMode(
    input: WandPointerInput,
    nowMs: number,
    preArmed: boolean,
    frameAspect: number,
    viewAspect: number,
  ): void {
    this.nonWandSinceMs = 0;
    this.entryHoldStartMs = 0;
    this.aimLostPoseSinceMs = 0;
    this.fastTwoFingerBlurSinceMs = 0;
    this.twoFingerDownAtMs = 0;
    this.dragPoseSinceMs = 0;
    this.dragPoseFrames = 0;
    this.seenDragPoseInPending = false;
    this.pendingLostPoseSinceMs = 0;
    this.dragSingleIndexReleaseSinceMs = 0;
    this.dragTwoFingerReleaseSinceMs = 0;
    this.dragLostPoseSinceMs = 0;
    this.cursorXFilter.reset();
    this.cursorYFilter.reset();
    this.dragMcpXFilter.reset();
    this.dragMcpYFilter.reset();
    const mapped = mapCameraPointToScreen(
      input.indexTipX,
      input.indexTipY,
      frameAspect,
      viewAspect,
    );
    const fx = clamp(this.cursorXFilter.filter(mapped.x, nowMs), 0.01, 0.99);
    const fy = clamp(this.cursorYFilter.filter(mapped.y, nowMs), 0.01, 0.99);
    this.currentCursorX = fx;
    this.currentCursorY = fy;
    this.lockedCursorX = fx;
    this.lockedCursorY = fy;
    this.delayedAnchorX = fx;
    this.delayedAnchorY = fy;
    this.delayedAnchorAtMs = nowMs;
    this.lastAnchorDeltaX = 0;
    this.lastAnchorDeltaY = 0;
    this.hasCursor = true;
    this.armedForNextClick = preArmed;
    this._state = WandPointerState.AIMING_ARMED;
  }

  private updateCursorSmoothly(smoothX: number, smoothY: number): void {
    if (!this.hasCursor) {
      this.currentCursorX = smoothX;
      this.currentCursorY = smoothY;
      this.hasCursor = true;
      return;
    }
    if (
      Math.hypot(smoothX - this.currentCursorX, smoothY - this.currentCursorY) >=
      CURSOR_DEADZONE_NORM
    ) {
      this.currentCursorX = smoothX;
      this.currentCursorY = smoothY;
    }
  }
}
