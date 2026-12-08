import type { NormalizedPoint } from '../model/gestureModels';

/**
 * Adaptive 1€ (One-Euro) low-pass filter for real-time vision landmarks.
 * Smooths high-frequency jitter when the hand is steady while preserving
 * near-zero lag during fast intentional swipe gestures.
 */
export class OneEuroFilter {
  private readonly minCutoff: number;
  private readonly beta: number;
  private readonly dCutoff: number;
  private initialized = false;
  private lastTimeSec = 0;
  private prevRaw = 0;
  private prevFiltered = 0;
  private prevDeriv = 0;

  constructor(minCutoff = 1.4, beta = 3.5, dCutoff = 1.0) {
    this.minCutoff = Number.isFinite(minCutoff) && minCutoff > 0 ? minCutoff : 1.4;
    this.beta = Number.isFinite(beta) && beta >= 0 ? beta : 3.5;
    this.dCutoff = Number.isFinite(dCutoff) && dCutoff > 0 ? dCutoff : 1.0;
  }

  filter(value: number, timestampMs: number): number {
    if (!Number.isFinite(value) || !Number.isFinite(timestampMs)) {
      return this.initialized ? this.prevFiltered : 0;
    }
    const timeSec = timestampMs / 1000.0;
    if (!this.initialized) {
      this.initialized = true;
      this.lastTimeSec = timeSec;
      this.prevRaw = value;
      this.prevFiltered = value;
      this.prevDeriv = 0;
      return value;
    }

    const rawDt = timeSec - this.lastTimeSec;
    // Discard truly old async/stale timestamps (> 50ms older than newest sample) without mutating filter state;
    // small duplicate/jitter intervals still advance with a nominal 60Hz interval.
    if (rawDt < -0.05) {
      return this.prevFiltered;
    }
    const dt = rawDt > 0 ? Math.min(0.25, Math.max(0.004, rawDt)) : 0.016;
    this.lastTimeSec = Math.max(this.lastTimeSec, timeSec);

    const rawDeriv = (value - this.prevRaw) / dt;
    if (!Number.isFinite(rawDeriv)) {
      return this.prevFiltered;
    }
    this.prevRaw = value;

    const alphaD = this.smoothingFactor(dt, this.dCutoff);
    const filteredDeriv = this.exponentialSmooth(alphaD, rawDeriv, this.prevDeriv);
    if (!Number.isFinite(filteredDeriv)) {
      return this.prevFiltered;
    }
    this.prevDeriv = filteredDeriv;

    const cutoff = this.minCutoff + this.beta * Math.abs(filteredDeriv);
    const alpha = this.smoothingFactor(dt, cutoff);
    const filtered = this.exponentialSmooth(alpha, value, this.prevFiltered);
    if (!Number.isFinite(filtered)) {
      return this.prevFiltered;
    }
    this.prevFiltered = filtered;
    return filtered;
  }

  reset(): void {
    this.initialized = false;
    this.lastTimeSec = 0;
    this.prevRaw = 0;
    this.prevFiltered = 0;
    this.prevDeriv = 0;
  }

  private smoothingFactor(dt: number, cutoff: number): number {
    const r = 2.0 * Math.PI * cutoff * dt;
    return r / (r + 1);
  }

  private exponentialSmooth(alpha: number, current: number, previous: number): number {
    return alpha * current + (1 - alpha) * previous;
  }
}

export class HandSkeletonSmoother {
  private readonly xFilters: OneEuroFilter[];
  private readonly yFilters: OneEuroFilter[];

  constructor(minCutoff = 2.2, beta = 6.5) {
    this.xFilters = Array.from({ length: 21 }, () => new OneEuroFilter(minCutoff, beta));
    this.yFilters = Array.from({ length: 21 }, () => new OneEuroFilter(minCutoff, beta));
  }

  smooth(points: NormalizedPoint[], nowMs: number): NormalizedPoint[] {
    if (points.length !== 21) return points;
    return points.map((p, i) => ({
      x: Math.min(1, Math.max(0, this.xFilters[i].filter(p.x, nowMs))),
      y: Math.min(1, Math.max(0, this.yFilters[i].filter(p.y, nowMs))),
    }));
  }

  reset(): void {
    for (let i = 0; i < 21; i++) {
      this.xFilters[i].reset();
      this.yFilters[i].reset();
    }
  }
}
