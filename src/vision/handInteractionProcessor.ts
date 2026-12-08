import {
  type CalibrationSettings,
  createInitialTelemetry,
  DetectionSource,
  type DetectorTelemetry,
  DeviceAction,
  GestureType,
  type NormalizedPoint,
  type NormalizedRect,
  PipelineStage,
  WandPointerMode,
} from '../model/gestureModels';
import { GestureKinematicsFsm, FsmState } from './gestureKinematicsFsm';
import { LatencyMetricsTracker } from './latencyMetrics';
import { OneEuroFilter } from './oneEuroFilter';
import {
  type WandDragEvent,
  WandPointerFsm,
  type WandPointerOutput,
  WandPointerState,
} from './wandPointerFsm';

export interface RawGestureDetection {
  gesture: GestureType;
  source: DetectionSource;
  confidence: number;
}

export interface NormalizedHandFrame {
  source: DetectionSource;
  smoothX: number;
  smoothY: number;
  avgZ?: number;
  palmSpan?: number;
  wristAngleDeg?: number;
  wristAngleRad?: number;
  fingerCount: number;
  pinchRatio: number;
  isPinched: boolean;
  isOpenPinch: boolean;
  pinchDistanceCm: number | null;
  hasPinchDistance?: boolean;
  enforcePalmHoldFingerGate?: boolean;
  staticPose?: GestureType | null;
  airPushDetected: boolean;
  pinchConfidence?: number;
  speed?: number;
  indexTipX?: number;
  indexTipY?: number;
  indexMcpX?: number;
  indexMcpY?: number;
  middleMcpX?: number;
  middleMcpY?: number;
  rawIndexTipX?: number;
  rawIndexTipY?: number;
  rawIndexMcpX?: number;
  rawIndexMcpY?: number;
  rawMiddleMcpX?: number;
  rawMiddleMcpY?: number;
  indexStraightnessCos?: number;
  indexReachRatio?: number;
  isOnlyIndexExtended?: boolean;
  isThumbExtended?: boolean;
  isTwoFingerWand?: boolean;
  isTwoFingerSympathetic?: boolean;
  isTwoFingersTogether?: boolean;
  twoFingerCenterX?: number;
  twoFingerCenterY?: number;
  isFourFingersNoThumb?: boolean;
  fourFingerCenterX?: number;
  fourFingerCenterY?: number;
  inferenceAgeMs?: number;
  twoFingerSpreadCos?: number;
  twoFingerSpreadRatio?: number;
  isOpenPalmNeutral?: boolean;
}

const HAND_MISSING_FILTER_GRACE_MS = 160;
const ENTRY_SETTLE_MS = 220;
const POSE_TRANSITION_SWIPE_GUARD_MS = 180;
const FOUR_FINGERS_SWIPE_ENTRY_SETTLE_MS = 0;
const FOUR_FINGERS_BLUR_GRACE_MS = 190;
const STALE_FRAME_TRIGGER_BLOCK_MS = 200;
const SHAPE_FOUR_FINGERS = 'FOUR_FINGERS';
const POSE_MAX_PALM_VELOCITY = 0.45;
const POSE_ANCHOR_RADIUS = 0.085;
const PINCH_TAP_MIN_DWELL_MS = 120;
const PINCH_TAP_MAX_DWELL_MS = 600;

export function computeEffectiveBodyScale(
  palmSpan: number,
  frameWidth: number,
  frameHeight: number,
): number {
  const frameAspect =
    frameWidth > 0 && frameHeight > 0
      ? Math.min(1.8, Math.max(0.6, frameWidth / frameHeight))
      : 1;
  const aspectSwipeComp =
    frameAspect > 1.05
      ? Math.min(1.0, Math.max(0.75, 1 / Math.sqrt(frameAspect)))
      : 1;
  return Math.min(0.43, Math.max(0.20, (palmSpan / 0.18) * 0.35 * aspectSwipeComp));
}

export class HandInteractionProcessor {
  private readonly handXFilter = new OneEuroFilter(1.4, 3.5);
  private readonly handYFilter = new OneEuroFilter(1.4, 3.5);
  private readonly swipeXFilter = new OneEuroFilter(1.8, 7.5, 2.5);
  private readonly swipeYFilter = new OneEuroFilter(1.8, 7.5, 2.5);
  private readonly kinematicsFsm = new GestureKinematicsFsm();
  private readonly wandFsm = new WandPointerFsm();

  private lastAnalyzedAtMs = 0;
  private latestAcceptedFrameMs = Number.NEGATIVE_INFINITY;
  private fpsWindowStartMs = 0;
  private fpsFrameCount = 0;
  private currentFps = 0;

  private currentStage: PipelineStage;
  private lastTriggerAtMs = -1_000_000;
  private readonly perGestureLastTriggerMs = new Map<GestureType, number>();
  private _isUserSoftPaused: boolean;

  private handPresentSinceMs = 0;
  private handMissingSinceMs = 0;
  private lastHandSeenAtMs = 0;
  private lastShapeKey: string | null = null;
  private swipeBlockedUntilMs = 0;
  private wandExitSwipeBlockedUntilMs = 0;

  private prevFilteredX = 0;
  private prevFilteredY = 0;
  private prevFilteredAtMs = 0;
  private prevTipX = 0;
  private prevTipY = 0;
  private prevTipAtMs = 0;
  private lastFourFingersMs = -1_000_000;
  private lastFourFingersPalmX = 0.5;
  private lastFourFingersPalmY = 0.5;
  private lastFourFingersSwipeX = 0.5;
  private lastFourFingersSwipeY = 0.5;

  private activePoseCandidate: GestureType | null = null;
  private poseHoldAnchorX = 0;
  private poseHoldAnchorY = 0;
  private poseHoldStartMs = 0;
  private poseFiredForCurrentHold = false;

  private pinchWasOpen = false;
  private pinchClosedStartMs = 0;
  private pinchFired = false;

  private latestHandPoints: NormalizedPoint[] = [];
  private latestPrimaryHandSide: string | null = null;
  private latestHandConnections: ReadonlyArray<readonly [number, number]> = [];
  private latestIsMediaPipeActive = false;
  private latestPredictedRoi: NormalizedRect | null = null;
  private latestStaticPoseLabel: string | null = null;
  private latestFingerCount: number | null = null;
  private latestWristAngleDeg = 0;
  private latestHandDepthZ = 0;
  private latestHoldProgress = 0;
  private latestPinchRatio = 1;
  private latestPinchDistanceCm: number | null = null;
  private latestPeakVelocity = 0;
  private latestEgoSuppressed = false;
  private lastDetectedGesture: GestureType | null = null;
  private lastDetectedTimestamp = 0;
  private lastDetectedElapsedMs = 0;
  private latestFrameWidth = 0;
  private latestFrameHeight = 0;
  private latestMirrorHorizontal = true;
  private latestViewportWidth = 0;
  private latestViewportHeight = 0;

  private latestWandMode: WandPointerMode = WandPointerMode.AUTO_WAND;
  private latestOnlyIndexPose = false;
  private lastWandClickTimestamp = 0;
  private latestInferenceLatencyMs = 0;
  private readonly latencyMetrics = new LatencyMetricsTracker();
  private latestPipelineBackend: 'worker' | 'main' | 'none' = 'none';
  private latestActiveDelegate: 'GPU' | 'CPU' | null = null;
  private droppedFramesTotal = 0;
  private workerStallsTotal = 0;
  private latestWandOutput: WandPointerOutput = {
    isActive: false,
    isCursorVisible: false,
    cursorPosition: null,
    isClickLocked: false,
    isDragging: false,
    clickTriggeredAt: null,
    dragEvent: null,
    entryProgress: 0,
    exitProgress: 0,
    actionProgress: 0,
    justExited: false,
  };

  private readonly actionForGestureProvider: (gesture: GestureType) => DeviceAction;
  private readonly onGestureDetected: (detection: RawGestureDetection) => void;
  private readonly onWandClick: (point: NormalizedPoint) => void;
  private readonly onWandDrag: (event: WandDragEvent) => void;
  private readonly onSoftPauseChanged: (paused: boolean) => void;

  constructor(params: {
    actionForGestureProvider: (gesture: GestureType) => DeviceAction;
    onGestureDetected: (detection: RawGestureDetection) => void;
    onWandClick?: (point: NormalizedPoint) => void;
    onWandDrag?: (event: WandDragEvent) => void;
    initialSoftPaused?: boolean;
    onSoftPauseChanged?: (paused: boolean) => void;
  }) {
    this.actionForGestureProvider = params.actionForGestureProvider;
    this.onGestureDetected = params.onGestureDetected;
    this.onWandClick = params.onWandClick ?? (() => {});
    this.onWandDrag = params.onWandDrag ?? (() => {});
    this._isUserSoftPaused = params.initialSoftPaused ?? false;
    this.onSoftPauseChanged = params.onSoftPauseChanged ?? (() => {});
    this.currentStage = this._isUserSoftPaused
      ? PipelineStage.SLEEP_USER_PAUSED
      : PipelineStage.ACTIVE_TRACKING;
  }

  isWandCursorActive(): boolean {
    return !this._isUserSoftPaused && this.wandFsm.state !== WandPointerState.INACTIVE;
  }

  isWandTrackingSoon(): boolean {
    return (
      !this._isUserSoftPaused &&
      (this.wandFsm.state !== WandPointerState.INACTIVE ||
        this.latestOnlyIndexPose ||
        this.latestWandOutput.entryProgress > 0)
    );
  }

  hasRecentHandPresence(nowMs: number, windowMs = 500): boolean {
    if (this._isUserSoftPaused) return false;
    return (
      this.lastHandSeenAtMs > 0 &&
      nowMs >= this.lastHandSeenAtMs &&
      nowMs - this.lastHandSeenAtMs <= windowMs
    );
  }

  cancelActiveDrag(): boolean {
    const wasDragging =
      this.latestWandOutput.isDragging || this.wandFsm.state === WandPointerState.DRAGGING;
    if (!wasDragging) {
      return false;
    }
    const cancelEvent = this.wandFsm.cancelActiveDrag();
    this.latestOnlyIndexPose = false;
    this.latestWandOutput = {
      isActive: false,
      isCursorVisible: false,
      cursorPosition: null,
      isClickLocked: false,
      isDragging: false,
      clickTriggeredAt: null,
      dragEvent: null,
      entryProgress: 0,
      exitProgress: 0,
      actionProgress: 0,
      justExited: false,
    };
    if (cancelEvent) {
      this.onWandDrag(cancelEvent);
      return true;
    }
    return false;
  }

  updateWandMode(mode: WandPointerMode): void {
    this.latestWandMode = mode;
    if (mode === WandPointerMode.OFF) {
      const cancelEvent = this.wandFsm.cancelActiveDrag();
      this.latestOnlyIndexPose = false;
      this.latestWandOutput = {
        isActive: false,
        isCursorVisible: false,
        cursorPosition: null,
        isClickLocked: false,
        isDragging: false,
        clickTriggeredAt: null,
        dragEvent: null,
        entryProgress: 0,
        exitProgress: 0,
        actionProgress: 0,
        justExited: false,
      };
      if (cancelEvent) {
        this.onWandDrag(cancelEvent);
      }
    }
  }

  get isUserSoftPaused(): boolean {
    return this._isUserSoftPaused;
  }

  lastAnalyzedTimeMs(): number {
    return this.lastAnalyzedAtMs;
  }

  updateFrameMetrics(width: number, height: number, egoSuppressed = false): void {
    this.latestFrameWidth = width;
    this.latestFrameHeight = height;
    this.latestEgoSuppressed = egoSuppressed;
  }

  updateMirrorHorizontal(mirrorHorizontal: boolean): void {
    this.latestMirrorHorizontal = mirrorHorizontal;
  }

  updateViewportMetrics(width: number, height: number): void {
    this.latestViewportWidth = width;
    this.latestViewportHeight = height;
  }

  setMediaPipeActive(active: boolean): void {
    this.latestIsMediaPipeActive = active;
  }

  updatePredictedRoi(roi: NormalizedRect | null): void {
    this.latestPredictedRoi = roi;
  }

  onMediaPipeTransientMiss(): void {
    this.latestPredictedRoi = null;
    this.latestStaticPoseLabel = null;
  }

  updateMediaPipeTelemetry(params: {
    points21: NormalizedPoint[];
    handSide: string | null;
    connections: ReadonlyArray<readonly [number, number]>;
    staticPoseLabel: string | null;
    fingerCount: number;
    wristAngleDeg: number;
    avgZ: number;
    pinchRatio: number;
    pinchDistanceCm: number | null;
    speed: number;
  }): void {
    this.latestHandPoints = params.points21;
    this.latestPrimaryHandSide = params.handSide;
    this.latestHandConnections = params.connections;
    this.latestStaticPoseLabel = params.staticPoseLabel;
    this.latestFingerCount = params.fingerCount;
    this.latestWristAngleDeg = params.wristAngleDeg;
    this.latestHandDepthZ = params.avgZ;
    this.latestPinchRatio = params.pinchRatio;
    this.latestPinchDistanceCm = params.pinchDistanceCm;
    this.latestPeakVelocity = Math.max(this.latestPeakVelocity * 0.6, params.speed);
  }

  updatePipelineDiagnostics(params: {
    inferenceLatencyMs?: number;
    recordLatencySample?: boolean;
    nowMs?: number;
    pipelineBackend?: 'worker' | 'main' | 'none';
    activeDelegate?: 'GPU' | 'CPU' | null;
    droppedFramesCount?: number;
    workerStallCount?: number;
  }): void {
    if (params.inferenceLatencyMs !== undefined && Number.isFinite(params.inferenceLatencyMs)) {
      const clamped = Math.max(0, Math.round(params.inferenceLatencyMs * 10) / 10);
      this.latestInferenceLatencyMs = clamped;
      if (params.recordLatencySample) {
        this.latencyMetrics.record(params.inferenceLatencyMs, params.nowMs);
      }
    }
    if (params.pipelineBackend !== undefined) {
      this.latestPipelineBackend = params.pipelineBackend;
    }
    if (params.activeDelegate !== undefined) {
      this.latestActiveDelegate = params.activeDelegate;
    }
    if (params.droppedFramesCount !== undefined && params.droppedFramesCount >= 0) {
      this.droppedFramesTotal = params.droppedFramesCount;
    }
    if (params.workerStallCount !== undefined && params.workerStallCount >= 0) {
      this.workerStallsTotal = params.workerStallCount;
    }
  }

  private clearPoseDwell(): void {
    this.activePoseCandidate = null;
    this.poseHoldStartMs = 0;
    this.poseFiredForCurrentHold = false;
    this.latestHoldProgress = 0;
  }

  private clearTransientPoseAndEntry(): void {
    this.handPresentSinceMs = 0;
    this.lastShapeKey = null;
    this.swipeBlockedUntilMs = 0;
    this.wandExitSwipeBlockedUntilMs = 0;
    this.prevFilteredAtMs = 0;
    this.prevTipAtMs = 0;
    this.lastFourFingersMs = -1_000_000;
    this.swipeXFilter.reset();
    this.swipeYFilter.reset();
    this.clearPoseDwell();
    this.pinchClosedStartMs = 0;
    this.pinchFired = false;
    this.pinchWasOpen = false;
  }

  setUserSoftPaused(paused: boolean): boolean {
    let pendingCancel: WandDragEvent | null = null;
    this._isUserSoftPaused = paused;
    if (paused) {
      this.clearPoseDwell();
      this.lastHandSeenAtMs = 0;
      this.pinchClosedStartMs = 0;
      this.pinchFired = false;
      this.kinematicsFsm.clearHoldOnly();
      pendingCancel = this.wandFsm.cancelActiveDrag();
      this.latestOnlyIndexPose = false;
      this.latestWandOutput = {
        isActive: false,
        isCursorVisible: false,
        cursorPosition: null,
        isClickLocked: false,
        isDragging: false,
        clickTriggeredAt: null,
        dragEvent: null,
        entryProgress: 0,
        exitProgress: 0,
        actionProgress: 0,
        justExited: false,
      };
      this.currentStage = PipelineStage.SLEEP_USER_PAUSED;
    } else {
      this.currentStage = PipelineStage.ACTIVE_TRACKING;
    }
    if (pendingCancel) {
      this.onWandDrag(pendingCancel);
    }
    this.onSoftPauseChanged(paused);
    return paused;
  }

  toggleUserSoftPause(): boolean {
    return this.setUserSoftPaused(!this._isUserSoftPaused);
  }

  resetTransientTrackingOnStop(nowMs: number): void {
    const pendingCancel = this.wandFsm.cancelActiveDrag();
    this.clearTransientPoseAndEntry();
    this.kinematicsFsm.reset();
    this.handXFilter.reset();
    this.handYFilter.reset();
    this.handMissingSinceMs = 0;
    this.lastHandSeenAtMs = 0;
    this.latestInferenceLatencyMs = 0;
    this.latencyMetrics.reset();
    this.latestHandPoints = [];
    this.latestPrimaryHandSide = null;
    this.latestHandConnections = [];
    this.latestPredictedRoi = null;
    this.latestStaticPoseLabel = null;
    this.latestFingerCount = null;
    this.latestPeakVelocity = 0;
    this.latestPinchRatio = 1;
    this.latestPinchDistanceCm = null;
    this.latestOnlyIndexPose = false;
    this.latestWandOutput = {
      isActive: false,
      isCursorVisible: false,
      cursorPosition: null,
      isClickLocked: false,
      isDragging: false,
      clickTriggeredAt: null,
      dragEvent: null,
      entryProgress: 0,
      exitProgress: 0,
      actionProgress: 0,
      justExited: false,
    };
    if (!this._isUserSoftPaused) {
      this.currentStage = PipelineStage.ACTIVE_TRACKING;
    }
    this.lastAnalyzedAtMs = nowMs;
    this.latestAcceptedFrameMs = Number.NEGATIVE_INFINITY;
    if (pendingCancel) {
      this.onWandDrag(pendingCancel);
    }
  }

  resetHandTrackingOutputs(nowMs: number, wandMode: WandPointerMode = this.latestWandMode): void {
    if (
      !Number.isFinite(nowMs) ||
      (Number.isFinite(this.latestAcceptedFrameMs) && nowMs < this.latestAcceptedFrameMs - 50)
    ) {
      return;
    }
    this.latestAcceptedFrameMs = Number.isFinite(this.latestAcceptedFrameMs)
      ? Math.max(this.latestAcceptedFrameMs, nowMs)
      : nowMs;
    this.latestWandMode = wandMode;
    if (this.handMissingSinceMs === 0) {
      this.handMissingSinceMs = nowMs;
    }
    const missingDurationMs = Math.max(0, nowMs - this.handMissingSinceMs);
    this.latestPredictedRoi = null;
    this.latestStaticPoseLabel = null;
    this.latestOnlyIndexPose = false;
    const wandOut = this.wandFsm.onHandMissed(wandMode, nowMs);
    this.latestWandOutput = wandOut;
    if (wandOut.dragEvent !== null) {
      this.onWandDrag(wandOut.dragEvent);
    }
    if (wandOut.justExited) {
      this.wandExitSwipeBlockedUntilMs = nowMs + POSE_TRANSITION_SWIPE_GUARD_MS;
      this.swipeBlockedUntilMs = this.wandExitSwipeBlockedUntilMs;
      this.swipeXFilter.reset();
      this.swipeYFilter.reset();
      this.lastFourFingersMs = -1_000_000;
      this.prevFilteredAtMs = 0;
    }
    if (missingDurationMs >= HAND_MISSING_FILTER_GRACE_MS) {
      this.handXFilter.reset();
      this.handYFilter.reset();
      this.latestHandPoints = [];
      this.latestPrimaryHandSide = null;
      this.latestHandConnections = [];
      this.latestPinchDistanceCm = null;
      this.latestFingerCount = null;
      this.kinematicsFsm.reset();
      this.clearTransientPoseAndEntry();
      this.latestPeakVelocity = 0;
      this.latestPinchRatio = 1;
      if (!this._isUserSoftPaused && this.currentStage === PipelineStage.REFRACTORY) {
        this.currentStage = PipelineStage.ACTIVE_TRACKING;
      }
    }
  }

  private resolveShapeKey(frame: NormalizedHandFrame): string {
    if (frame.isFourFingersNoThumb === true) {
      return SHAPE_FOUR_FINGERS;
    }
    const pose = frame.staticPose;
    if (
      pose === GestureType.FIST_GRAB ||
      pose === GestureType.PEACE_V ||
      pose === GestureType.THREE_FINGERS
    ) {
      return pose;
    }
    if (frame.isOpenPalmNeutral === true || frame.fingerCount >= 5) return 'OPEN_PALM';
    if (frame.fingerCount <= 1) return 'CURLED';
    return `TRANSITION_${frame.fingerCount}`;
  }

  processHandFrame(
    frame: NormalizedHandFrame,
    settings: CalibrationSettings,
    nowMs: number,
  ): void {
    if (this._isUserSoftPaused) {
      this.handMissingSinceMs = 0;
      this.clearPoseDwell();
      this.pinchClosedStartMs = 0;
      this.pinchFired = false;
      this.kinematicsFsm.clearHoldOnly();
      return;
    }

    if (
      !Number.isFinite(nowMs) ||
      (Number.isFinite(this.latestAcceptedFrameMs) && nowMs < this.latestAcceptedFrameMs - 50)
    ) {
      return;
    }
    this.latestAcceptedFrameMs = Number.isFinite(this.latestAcceptedFrameMs)
      ? Math.max(this.latestAcceptedFrameMs, nowMs)
      : nowMs;
    this.handMissingSinceMs = 0;
    this.lastHandSeenAtMs = nowMs;

    if (this.handPresentSinceMs === 0) {
      this.handPresentSinceMs = nowMs;
    }

    const filteredX = Math.min(1, Math.max(0, this.handXFilter.filter(frame.smoothX, nowMs)));
    const filteredY = Math.min(1, Math.max(0, this.handYFilter.filter(frame.smoothY, nowMs)));

    let palmSpeed = 0;
    if (this.prevFilteredAtMs > 0 && nowMs > this.prevFilteredAtMs) {
      const dtSec = Math.max(0.016, (nowMs - this.prevFilteredAtMs) / 1000);
      palmSpeed = Math.hypot(filteredX - this.prevFilteredX, filteredY - this.prevFilteredY) / dtSec;
    }
    this.prevFilteredX = filteredX;
    this.prevFilteredY = filteredY;
    this.prevFilteredAtMs = nowMs;

    const frameAspect =
      this.latestFrameWidth > 0 && this.latestFrameHeight > 0
        ? this.latestFrameWidth / this.latestFrameHeight
        : 4 / 3;
    const viewportAspect =
      this.latestViewportWidth > 0 && this.latestViewportHeight > 0
        ? this.latestViewportWidth / this.latestViewportHeight
        : frameAspect;

    const rawTipX = frame.rawIndexTipX ?? frame.indexTipX ?? frame.smoothX;
    const rawTipY = frame.rawIndexTipY ?? frame.indexTipY ?? frame.smoothY;
    let tipSpeed = 0;
    if (this.prevTipAtMs > 0 && nowMs > this.prevTipAtMs) {
      const tipDtSec = Math.max(0.012, (nowMs - this.prevTipAtMs) / 1000);
      tipSpeed = Math.hypot(rawTipX - this.prevTipX, rawTipY - this.prevTipY) / tipDtSec;
    }
    this.prevTipX = rawTipX;
    this.prevTipY = rawTipY;
    this.prevTipAtMs = nowMs;

    this.latestWandMode = settings.wandPointerMode;
    this.latestOnlyIndexPose = frame.isOnlyIndexExtended ?? false;
    const isStaleFrame = (frame.inferenceAgeMs ?? 0) > STALE_FRAME_TRIGGER_BLOCK_MS;
    const wandOut = this.wandFsm.update(
      {
        indexTipX: rawTipX,
        indexTipY: rawTipY,
        indexMcpX: frame.rawIndexMcpX ?? frame.indexMcpX ?? frame.smoothX,
        indexMcpY: frame.rawIndexMcpY ?? frame.indexMcpY ?? frame.smoothY,
        middleMcpX: frame.rawMiddleMcpX ?? frame.middleMcpX ?? frame.rawIndexMcpX ?? frame.indexMcpX ?? frame.smoothX,
        middleMcpY: frame.rawMiddleMcpY ?? frame.middleMcpY ?? frame.rawIndexMcpY ?? frame.indexMcpY ?? frame.smoothY,
        indexStraightnessCos: frame.indexStraightnessCos ?? 1,
        indexReachRatio: frame.indexReachRatio ?? 1.2,
        isOnlyIndexExtended: frame.isOnlyIndexExtended ?? false,
        isThumbExtended: frame.isThumbExtended ?? false,
        isTwoFingerWand: frame.isTwoFingerWand ?? false,
        isTwoFingerSympathetic: frame.isTwoFingerSympathetic ?? false,
        twoFingerSpreadCos: frame.twoFingerSpreadCos ?? 1,
        twoFingerSpreadRatio: frame.twoFingerSpreadRatio ?? 1,
        isOpenPalmNeutral: frame.isOpenPalmNeutral ?? (frame.fingerCount >= 4 && !frame.isPinched),
        palmVelocity: frame.speed ?? 0,
        indexTipVelocity: tipSpeed,
        frameAspectRatio: frameAspect,
        viewportAspectRatio: viewportAspect,
        inferenceAgeMs: frame.inferenceAgeMs ?? 0,
      },
      settings.wandPointerMode,
      nowMs,
    );
    this.latestWandOutput = wandOut;

    if (wandOut.dragEvent !== null) {
      this.onWandDrag(wandOut.dragEvent);
    }
    if (wandOut.clickTriggeredAt !== null) {
      this.lastWandClickTimestamp = Date.now();
      this.onWandClick(wandOut.clickTriggeredAt);
    }

    if (wandOut.isActive) {
      this.clearPoseDwell();
      this.pinchClosedStartMs = 0;
      this.pinchFired = false;
      this.kinematicsFsm.clearSwipeHistory();
      this.swipeXFilter.reset();
      this.swipeYFilter.reset();
      this.lastFourFingersMs = -1_000_000;
      this.latestHoldProgress = wandOut.actionProgress;
      this.currentStage = PipelineStage.ACTIVE_TRACKING;
      return;
    }

    if (wandOut.justExited) {
      this.kinematicsFsm.reset();
      this.wandExitSwipeBlockedUntilMs = nowMs + 450;
      this.swipeBlockedUntilMs = this.wandExitSwipeBlockedUntilMs;
      this.swipeXFilter.reset();
      this.swipeYFilter.reset();
      this.lastFourFingersMs = -1_000_000;
      this.prevFilteredAtMs = 0;
    }

    const rawShape = this.resolveShapeKey(frame);
    const isDisqualifyingForSwipeBridge =
      (frame.isOpenPalmNeutral ?? false) ||
      frame.staticPose === GestureType.FIST_GRAB ||
      frame.staticPose === GestureType.PEACE_V;

    const inFourFingerBlurGrace =
      rawShape !== SHAPE_FOUR_FINGERS &&
      this.lastShapeKey === SHAPE_FOUR_FINGERS &&
      !isDisqualifyingForSwipeBridge &&
      nowMs - this.lastFourFingersMs <= FOUR_FINGERS_BLUR_GRACE_MS;

    const currentShape = inFourFingerBlurGrace ? SHAPE_FOUR_FINGERS : rawShape;

    if (this.lastShapeKey !== null && this.lastShapeKey !== currentShape) {
      if (currentShape === SHAPE_FOUR_FINGERS) {
        this.swipeBlockedUntilMs = Math.max(
          this.wandExitSwipeBlockedUntilMs,
          nowMs + FOUR_FINGERS_SWIPE_ENTRY_SETTLE_MS,
        );
      } else {
        this.swipeBlockedUntilMs = Math.max(
          this.wandExitSwipeBlockedUntilMs,
          nowMs + POSE_TRANSITION_SWIPE_GUARD_MS,
        );
        this.lastFourFingersMs = -1_000_000;
      }
      this.swipeXFilter.reset();
      this.swipeYFilter.reset();
      this.kinematicsFsm.clearSwipeHistory();
    }
    this.lastShapeKey = currentShape;

    let swipeSampleX = filteredX;
    let swipeSampleY = filteredY;
    if (currentShape === SHAPE_FOUR_FINGERS) {
      if (!inFourFingerBlurGrace) {
        const anchorX = Math.min(1, Math.max(0, frame.fourFingerCenterX ?? frame.smoothX));
        const anchorY = Math.min(1, Math.max(0, frame.fourFingerCenterY ?? frame.smoothY));
        swipeSampleX = Math.min(1, Math.max(0, this.swipeXFilter.filter(anchorX, nowMs)));
        swipeSampleY = Math.min(1, Math.max(0, this.swipeYFilter.filter(anchorY, nowMs)));
        this.lastFourFingersMs = nowMs;
        this.lastFourFingersPalmX = filteredX;
        this.lastFourFingersPalmY = filteredY;
        this.lastFourFingersSwipeX = swipeSampleX;
        this.lastFourFingersSwipeY = swipeSampleY;
      } else {
        const estX = Math.min(
          1,
          Math.max(0, this.lastFourFingersSwipeX + (filteredX - this.lastFourFingersPalmX)),
        );
        const estY = Math.min(
          1,
          Math.max(0, this.lastFourFingersSwipeY + (filteredY - this.lastFourFingersPalmY)),
        );
        swipeSampleX = Math.min(1, Math.max(0, this.swipeXFilter.filter(estX, nowMs)));
        swipeSampleY = Math.min(1, Math.max(0, this.swipeYFilter.filter(estY, nowMs)));
      }
    }

    const settlingEntry = nowMs - this.handPresentSinceMs < ENTRY_SETTLE_MS;
    if (settlingEntry || isStaleFrame) {
      this.kinematicsFsm.clearSwipeHistory();
    }
    const allowSwipesNow =
      !isStaleFrame &&
      currentShape === SHAPE_FOUR_FINGERS &&
      !settlingEntry &&
      nowMs >= this.swipeBlockedUntilMs;
    const effectiveScale = computeEffectiveBodyScale(
      frame.palmSpan ?? 0.18,
      this.latestFrameWidth,
      this.latestFrameHeight,
    );

    if (
      !isStaleFrame &&
      !settlingEntry &&
      frame.airPushDetected &&
      this.actionForGestureProvider(GestureType.AIR_PUSH) !== DeviceAction.NONE
    ) {
      const emitted = this.tryEmitGesture(
        {
          gesture: GestureType.AIR_PUSH,
          source: frame.source,
          confidence: 0.93,
        },
        settings,
        nowMs,
      );
      if (emitted) {
        this.kinematicsFsm.reset();
        this.clearPoseDwell();
        this.pinchClosedStartMs = 0;
        this.pinchFired = false;
        return;
      }
    }

    const fsmOutput = this.kinematicsFsm.update({
      x: swipeSampleX,
      y: swipeSampleY,
      shoulderY: 0.86,
      bodyScale: effectiveScale,
      sensitivity: settings.sensitivity,
      holdDurationMs: settings.holdDurationMs,
      nowMs,
      allowSwipes: allowSwipesNow,
      allowVerticalSwipes: false,
      allowHold: false,
    });

    const effectiveVelocity = Math.max(fsmOutput.peakVelocity, palmSpeed);
    this.latestPeakVelocity = effectiveVelocity;
    this.currentStage =
      fsmOutput.state === FsmState.REFRACTORY_RETURN
        ? PipelineStage.REFRACTORY
        : PipelineStage.ACTIVE_TRACKING;

    if (fsmOutput.detectedGesture !== null) {
      const emitted = this.tryEmitGesture(
        {
          gesture: fsmOutput.detectedGesture,
          source: frame.source,
          confidence: fsmOutput.confidence,
        },
        settings,
        nowMs,
      );
      if (emitted) {
        this.clearPoseDwell();
        this.pinchClosedStartMs = 0;
        this.pinchFired = false;
        return;
      }
    }

    // Velocity-gated pose dwell for orthogonal static poses (PEACE_V, THREE_FINGERS, FIST_GRAB)
    const poseCandidate =
      inFourFingerBlurGrace || isStaleFrame ? null : (frame.staticPose ?? null);
    const poseAction =
      poseCandidate !== null ? this.actionForGestureProvider(poseCandidate) : DeviceAction.NONE;

    if (
      poseCandidate === null ||
      poseAction === DeviceAction.NONE ||
      settlingEntry ||
      fsmOutput.state === FsmState.REFRACTORY_RETURN
    ) {
      this.clearPoseDwell();
    } else if (poseCandidate !== this.activePoseCandidate) {
      this.activePoseCandidate = poseCandidate;
      this.poseHoldAnchorX = filteredX;
      this.poseHoldAnchorY = filteredY;
      this.poseHoldStartMs = nowMs;
      this.poseFiredForCurrentHold = false;
      this.latestHoldProgress = 0;
    } else if (this.poseFiredForCurrentHold) {
      this.latestHoldProgress = 1;
    } else {
      const palmDrift = Math.hypot(
        filteredX - this.poseHoldAnchorX,
        filteredY - this.poseHoldAnchorY,
      );
      if (effectiveVelocity >= POSE_MAX_PALM_VELOCITY || palmDrift > POSE_ANCHOR_RADIUS) {
        this.poseHoldAnchorX = filteredX;
        this.poseHoldAnchorY = filteredY;
        this.poseHoldStartMs = nowMs;
        this.latestHoldProgress = 0;
      } else {
        const heldMs = nowMs - this.poseHoldStartMs;
        const targetMs = Math.max(180, settings.holdDurationMs);
        this.latestHoldProgress = Math.min(1, Math.max(0, heldMs / targetMs));
        if (heldMs >= settings.holdDurationMs) {
          const emitted = this.tryEmitGesture(
            {
              gesture: poseCandidate,
              source: frame.source,
              confidence: 0.95,
            },
            settings,
            nowMs,
          );
          if (emitted) {
            this.poseFiredForCurrentHold = true;
            this.latestHoldProgress = 1;
            this.kinematicsFsm.clearSwipeHistory();
            return;
          }
        }
      }
    }

    const hasPinchDistance = frame.hasPinchDistance ?? true;
    if (
      !isStaleFrame &&
      !settlingEntry &&
      hasPinchDistance &&
      effectiveVelocity < POSE_MAX_PALM_VELOCITY &&
      this.actionForGestureProvider(GestureType.PINCH_TAP) !== DeviceAction.NONE
    ) {
      let shouldEmitPinch = false;
      if (frame.isOpenPinch) {
        const dwell = nowMs - this.pinchClosedStartMs;
        const releasedQuickPinch =
          this.pinchWasOpen &&
          this.pinchClosedStartMs > 0 &&
          !this.pinchFired &&
          dwell >= PINCH_TAP_MIN_DWELL_MS &&
          dwell <= PINCH_TAP_MAX_DWELL_MS;
        this.pinchWasOpen = true;
        this.pinchClosedStartMs = 0;
        this.pinchFired = false;
        shouldEmitPinch = releasedQuickPinch;
      } else if (this.pinchWasOpen && frame.isPinched) {
        if (this.pinchClosedStartMs === 0) {
          this.pinchClosedStartMs = nowMs;
        } else if (nowMs - this.pinchClosedStartMs > PINCH_TAP_MAX_DWELL_MS) {
          this.pinchFired = true;
        }
      }

      if (shouldEmitPinch) {
        const emitted = this.tryEmitGesture(
          {
            gesture: GestureType.PINCH_TAP,
            source: frame.source,
            confidence: frame.pinchConfidence ?? 0.94,
          },
          settings,
          nowMs,
        );
        if (emitted) {
          this.kinematicsFsm.reset();
          this.clearPoseDwell();
        }
      }
    }
  }

  private tryEmitGesture(
    detection: RawGestureDetection,
    settings: CalibrationSettings,
    nowMs: number,
  ): boolean {
    const resolvedAction = this.actionForGestureProvider(detection.gesture);
    if (resolvedAction === DeviceAction.NONE || this._isUserSoftPaused) {
      return false;
    }

    const cooldownFloor = settings.cooldownMs;
    if (nowMs - this.lastTriggerAtMs < cooldownFloor) {
      return false;
    }
    const lastForGesture = this.perGestureLastTriggerMs.get(detection.gesture) ?? -1_000_000;
    if (nowMs - lastForGesture < cooldownFloor) {
      return false;
    }

    this.lastTriggerAtMs = nowMs;
    this.perGestureLastTriggerMs.set(detection.gesture, nowMs);
    this.lastDetectedGesture = detection.gesture;
    this.lastDetectedTimestamp = Date.now();
    this.lastDetectedElapsedMs = nowMs;

    this.onGestureDetected(detection);
    return true;
  }

  recordCommittedFrame(nowMs: number): void {
    if (!Number.isFinite(nowMs) || (this.lastAnalyzedAtMs > 0 && nowMs < this.lastAnalyzedAtMs - 50)) {
      return;
    }
    this.lastAnalyzedAtMs = Math.max(this.lastAnalyzedAtMs, nowMs);
    this.fpsFrameCount++;
    if (this.fpsWindowStartMs === 0) {
      this.fpsWindowStartMs = nowMs;
    }
    if (nowMs - this.fpsWindowStartMs >= 1000) {
      this.currentFps = this.fpsFrameCount;
      this.fpsFrameCount = 0;
      this.fpsWindowStartMs = nowMs;
    }
  }

  buildTelemetrySnapshot(): DetectorTelemetry {
    const pointerPosition = this.latestWandOutput.isCursorVisible
      ? this.latestWandOutput.cursorPosition
      : null;
    const latencyPercentiles = this.latencyMetrics.getSnapshot();
    const sessionHealth = this.latencyMetrics.getSessionHealth();
    return {
      fps: this.currentFps,
      handPoints: this.latestHandPoints,
      handConnections: this.latestHandConnections,
      handPoints3dCount:
        this.latestIsMediaPipeActive && this.latestHandPoints.length === 21 ? 21 : 0,
      handsDetectedCount: this.latestHandPoints.length > 0 ? 1 : 0,
      primaryHandSide: this.latestPrimaryHandSide,
      isMediaPipeActive: this.latestIsMediaPipeActive,
      predictedRoi: this.latestPredictedRoi,
      activeStaticHandPose: this.latestStaticPoseLabel,
      fingerCount: this.latestFingerCount,
      wristAngleDeg: this.latestWristAngleDeg,
      handDepthZ: this.latestHandDepthZ,
      holdProgress: this.latestHoldProgress,
      pinchRatio: this.latestPinchRatio,
      pinchDistanceCm: this.latestPinchDistanceCm,
      peakVelocity: this.latestPeakVelocity,
      pipelineStage: this._isUserSoftPaused
        ? PipelineStage.SLEEP_USER_PAUSED
        : this.currentStage,
      egoMotionSuppressed: this.latestEgoSuppressed,
      isUserSoftPaused: this._isUserSoftPaused,
      lastDetectedGesture: this.lastDetectedGesture,
      lastCustomGestureName: null,
      lastDetectionTimestamp: this.lastDetectedTimestamp,
      lastDetectionElapsedMs: this.lastDetectedElapsedMs,
      frameWidth: this.latestFrameWidth,
      frameHeight: this.latestFrameHeight,
      mirrorHorizontal: this.latestMirrorHorizontal,
      pointerPosition,
      wandMode: this.latestWandMode,
      isWandActive: this.latestWandOutput.isActive,
      isWandClickLocked: this.latestWandOutput.isClickLocked,
      isWandDragging: this.latestWandOutput.isDragging,
      isOnlyIndexPose: this.latestOnlyIndexPose,
      wandEntryProgress: this.latestWandOutput.entryProgress,
      wandActionProgress: this.latestWandOutput.actionProgress,
      lastWandClickTimestamp: this.lastWandClickTimestamp,
      inferenceLatencyMs: this.latestInferenceLatencyMs,
      inferenceLatencyP50Ms: latencyPercentiles.p50Ms,
      inferenceLatencyP95Ms: latencyPercentiles.p95Ms,
      inferenceLatencyP99Ms: latencyPercentiles.p99Ms,
      sessionTotalFrames: sessionHealth.totalSampleCount,
      sessionDurationMs: sessionHealth.sessionDurationMs,
      maxInferenceLatencyMs: sessionHealth.maxLatencyMs,
      latencyDriftRatio: sessionHealth.latencyDriftRatio,
      isPerformanceDegraded: sessionHealth.isPerformanceDegraded,
      pipelineBackend: this.latestPipelineBackend,
      activeDelegate: this.latestActiveDelegate,
      droppedFramesCount: this.droppedFramesTotal,
      workerStallCount: this.workerStallsTotal,
      isVoiceEnabled: false,
      isVoiceListening: false,
      isVoiceSpeechActive: false,
      isVoicePlaybackGuarded: false,
      lastVoiceCommandLabel: null,
      lastVoiceCommandTimestamp: 0,
      lastVoiceCommandElapsedMs: 0,
      voiceInferenceLatencyMs: 0,
    };
  }
}
