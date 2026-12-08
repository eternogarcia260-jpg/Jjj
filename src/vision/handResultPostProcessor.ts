import type { HandLandmarkerResult } from '@mediapipe/tasks-vision';
import type { NormalizedPoint } from '../model/gestureModels';
import {
  classify21Landmarks,
  type HandPoseAnalysis,
  type Landmark3D,
  mapHandednessLabel,
} from './handClassifier';
import { HandSkeletonSmoother } from './oneEuroFilter';

const MP_MISS_GRACE_MS = 160;

export interface WebMediaPipeFrameOutput {
  analysis: HandPoseAnalysis;
  primaryHandSide: string | null;
  airPushDetected: boolean;
}

export type ProcessedHandFrameOutput = WebMediaPipeFrameOutput & {
  pointerSpeed: number;
};

interface DepthSample {
  timeMs: number;
  palmSpan: number;
  avgZ: number;
  cx: number;
  cy: number;
}

/**
 * Shared MediaPipe HandLandmarker post-processing pipeline (mirroring, 21-point
 * classification, One-Euro skeleton smoothing, air-push depth history, and speed).
 * Used identically by both the Web Worker and main-thread fallback engine.
 */
export class HandResultPostProcessor {
  private readonly leftSmoother = new HandSkeletonSmoother();
  private readonly rightSmoother = new HandSkeletonSmoother();
  private readonly fallbackSmoother = new HandSkeletonSmoother();
  private readonly depthHistory: DepthSample[] = [];
  private lastAirPushMs = -1_000_000;
  private mpMissSinceMs = 0;
  private lastTipX: number | null = null;
  private lastTipY: number | null = null;
  private lastTipMs = 0;
  private lastFrameWidth = 0;
  private lastFrameHeight = 0;
  private lastProcessedNowMs = Number.NEGATIVE_INFINITY;

  syncFrameDimensions(frameWidth: number, frameHeight: number): void {
    if (
      (this.lastFrameWidth > 0 && this.lastFrameWidth !== frameWidth) ||
      (this.lastFrameHeight > 0 && this.lastFrameHeight !== frameHeight)
    ) {
      this.resetTransientStates();
    }
    this.lastFrameWidth = frameWidth;
    this.lastFrameHeight = frameHeight;
  }

  process(
    result: HandLandmarkerResult,
    nowMs: number,
    mirrorHorizontal: boolean,
    enableAirPush = false,
  ): ProcessedHandFrameOutput | null {
    if (
      !Number.isFinite(nowMs) ||
      (Number.isFinite(this.lastProcessedNowMs) && nowMs < this.lastProcessedNowMs - 50)
    ) {
      return null;
    }
    this.lastProcessedNowMs = Number.isFinite(this.lastProcessedNowMs)
      ? Math.max(this.lastProcessedNowMs, nowMs)
      : nowMs;

    const firstHand = result.landmarks?.[0];
    if (!firstHand || firstHand.length < 21) {
      if (this.mpMissSinceMs === 0) {
        this.mpMissSinceMs = nowMs;
      }
      if (nowMs - this.mpMissSinceMs >= MP_MISS_GRACE_MS) {
        this.resetTransientStates();
      }
      return null;
    }
    this.mpMissSinceMs = 0;

    const rawHandedness = result.handedness?.[0]?.[0]?.categoryName;
    const resolvedSide = mapHandednessLabel(rawHandedness, mirrorHorizontal);

    const mapped3d: Landmark3D[] = firstHand.map((lm) => ({
      x: mirrorHorizontal ? 1 - Math.min(1, Math.max(0, lm.x)) : Math.min(1, Math.max(0, lm.x)),
      y: Math.min(1, Math.max(0, lm.y)),
      z: lm.z,
    }));

    const rawWorld = result.worldLandmarks?.[0];
    const worldFirst: Landmark3D[] | null =
      rawWorld && rawWorld.length >= 21
        ? rawWorld.map((lm) => ({ x: lm.x, y: lm.y, z: lm.z }))
        : null;

    const rawAnalysis = classify21Landmarks(mapped3d, worldFirst, resolvedSide);
    const smoother =
      resolvedSide === 'Izq.'
        ? this.leftSmoother
        : resolvedSide === 'Der.'
          ? this.rightSmoother
          : this.fallbackSmoother;

    const smoothedPts: NormalizedPoint[] = smoother.smooth(rawAnalysis.points21, nowMs);
    const smoothedWrist = smoothedPts[0] ?? rawAnalysis.palmCenter;
    const smoothedIndexMcp = smoothedPts[5] ?? rawAnalysis.indexMcp;
    const smoothedIndexTip = smoothedPts[8] ?? rawAnalysis.primaryIndexTip;
    const smoothedMiddleMcp = smoothedPts[9] ?? rawAnalysis.palmCenter;
    const smoothedMiddleTip = smoothedPts[12] ?? rawAnalysis.twoFingerCenter;
    const smoothedPalmCenter: NormalizedPoint = {
      x: (smoothedWrist.x + smoothedMiddleMcp.x) * 0.5,
      y: (smoothedWrist.y + smoothedMiddleMcp.y) * 0.5,
    };
    const smoothedTwoFingerCenter: NormalizedPoint = {
      x: Math.min(
        1,
        Math.max(
          0,
          ((smoothedIndexTip.x + smoothedMiddleTip.x) * 0.5) * 0.75 +
            ((smoothedIndexMcp.x + smoothedMiddleMcp.x) * 0.5) * 0.25,
        ),
      ),
      y: Math.min(
        1,
        Math.max(
          0,
          ((smoothedIndexTip.y + smoothedMiddleTip.y) * 0.5) * 0.75 +
            ((smoothedIndexMcp.y + smoothedMiddleMcp.y) * 0.5) * 0.25,
        ),
      ),
    };
    const smoothedIndexPip = smoothedPts[6] ?? rawAnalysis.fourFingerCenter;
    const smoothedMiddlePip = smoothedPts[10] ?? rawAnalysis.fourFingerCenter;
    const smoothedRingMcp = smoothedPts[13] ?? rawAnalysis.fourFingerCenter;
    const smoothedRingPip = smoothedPts[14] ?? rawAnalysis.fourFingerCenter;
    const smoothedPinkyMcp = smoothedPts[17] ?? rawAnalysis.fourFingerCenter;
    const smoothedPinkyPip = smoothedPts[18] ?? rawAnalysis.fourFingerCenter;
    const smoothedFourFingerCenter: NormalizedPoint = {
      x: Math.min(
        1,
        Math.max(
          0,
          ((smoothedIndexPip.x + smoothedMiddlePip.x + smoothedRingPip.x + smoothedPinkyPip.x) *
            0.25) *
            0.6 +
            ((smoothedIndexMcp.x + smoothedMiddleMcp.x + smoothedRingMcp.x + smoothedPinkyMcp.x) *
              0.25) *
              0.4,
        ),
      ),
      y: Math.min(
        1,
        Math.max(
          0,
          ((smoothedIndexPip.y + smoothedMiddlePip.y + smoothedRingPip.y + smoothedPinkyPip.y) *
            0.25) *
            0.6 +
            ((smoothedIndexMcp.y + smoothedMiddleMcp.y + smoothedRingMcp.y + smoothedPinkyMcp.y) *
              0.25) *
              0.4,
        ),
      ),
    };
    const analysis: HandPoseAnalysis = {
      ...rawAnalysis,
      points21: smoothedPts,
      primaryIndexTip: smoothedIndexTip,
      indexMcp: smoothedIndexMcp,
      middleMcp: smoothedMiddleMcp,
      rawIndexTip: rawAnalysis.primaryIndexTip,
      rawIndexMcp: rawAnalysis.indexMcp,
      rawMiddleMcp: rawAnalysis.middleMcp,
      palmCenter: smoothedPalmCenter,
      twoFingerCenter: smoothedTwoFingerCenter,
      fourFingerCenter: smoothedFourFingerCenter,
    };

    let airPush = false;
    if (enableAirPush) {
      const palmCx = (mapped3d[0].x + mapped3d[9].x) * 0.5;
      const palmCy = (mapped3d[0].y + mapped3d[9].y) * 0.5;
      this.depthHistory.push({
        timeMs: nowMs,
        palmSpan: analysis.palmSpan,
        avgZ: analysis.avgZ,
        cx: palmCx,
        cy: palmCy,
      });
      while (this.depthHistory.length > 0 && nowMs - this.depthHistory[0].timeMs > 320) {
        this.depthHistory.shift();
      }
      if (
        this.depthHistory.length >= 4 &&
        analysis.fingerCount >= 4 &&
        !analysis.isPinched &&
        nowMs - this.lastAirPushMs > 950
      ) {
        const oldest = this.depthHistory[0];
        const lateralShift = Math.hypot(palmCx - oldest.cx, palmCy - oldest.cy);
        if (oldest.palmSpan >= 0.055 && lateralShift < 0.14) {
          const spanGrowth = analysis.palmSpan / Math.max(0.03, oldest.palmSpan);
          const zDelta = analysis.avgZ - oldest.avgZ;
          if ((spanGrowth > 1.42 && zDelta < -0.02) || spanGrowth > 1.56) {
            airPush = true;
            this.lastAirPushMs = nowMs;
            this.depthHistory.length = 0;
          }
        }
      }
    } else if (this.depthHistory.length > 0) {
      this.depthHistory.length = 0;
    }

    const palm = analysis.palmCenter;
    let pointerSpeed = 0;
    if (this.lastTipX !== null && this.lastTipY !== null && nowMs > this.lastTipMs) {
      const dtSec = Math.max(0.016, (nowMs - this.lastTipMs) / 1000);
      pointerSpeed = Math.hypot(palm.x - this.lastTipX, palm.y - this.lastTipY) / dtSec;
    }
    this.lastTipX = palm.x;
    this.lastTipY = palm.y;
    this.lastTipMs = nowMs;

    return {
      analysis,
      primaryHandSide: resolvedSide,
      airPushDetected: airPush,
      pointerSpeed,
    };
  }

  resetTransientStates(): void {
    this.mpMissSinceMs = 0;
    this.lastProcessedNowMs = Number.NEGATIVE_INFINITY;
    this.depthHistory.length = 0;
    this.lastTipX = null;
    this.lastTipY = null;
    this.lastTipMs = 0;
    this.leftSmoother.reset();
    this.rightSmoother.reset();
    this.fallbackSmoother.reset();
  }
}
