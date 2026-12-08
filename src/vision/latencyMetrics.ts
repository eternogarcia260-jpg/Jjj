export interface LatencyPercentilesSnapshot {
  sampleCount: number;
  p50Ms: number;
  p95Ms: number;
  p99Ms: number;
}

export interface SessionHealthSnapshot {
  totalSampleCount: number;
  sessionDurationMs: number;
  meanLatencyMs: number;
  maxLatencyMs: number;
  baselineP95Ms: number;
  latencyDriftRatio: number;
  isPerformanceDegraded: boolean;
}

const roundTenth = (value: number): number => Math.round(value * 10) / 10;
const roundHundredth = (value: number): number => Math.round(value * 100) / 100;

const defaultMonotonicMs = (): number =>
  typeof performance !== 'undefined' && typeof performance.now === 'function'
    ? performance.now()
    : Date.now();

/**
 * Fixed-capacity ring buffer that computes exact p50 / p95 / p99 inference latency
 * percentiles and O(1) prolonged-session health / drift telemetry without unbounded heap growth.
 */
export class LatencyMetricsTracker {
  private readonly samples: Float64Array;
  private readonly baselineWarmupSamples: number;
  private readonly degradationMinSamples: number;
  private writeIndex = 0;
  private filled = 0;
  private totalSamples = 0;
  private totalLatencySum = 0;
  private maxLatency = 0;
  private baselineP95 = 0;
  private baselineCaptured = false;
  private sessionStartMs: number | null = null;
  private lastSampleMs: number | null = null;

  constructor(private readonly capacity = 120) {
    if (!Number.isInteger(capacity) || capacity <= 0) {
      throw new RangeError('LatencyMetricsTracker capacity must be a positive integer');
    }
    this.samples = new Float64Array(capacity);
    this.baselineWarmupSamples = Math.min(capacity, 60);
    this.degradationMinSamples = Math.max(this.baselineWarmupSamples * 3, 120);
  }

  record(latencyMs: number, nowMs: number = defaultMonotonicMs()): void {
    if (!Number.isFinite(latencyMs) || latencyMs < 0) return;
    this.samples[this.writeIndex] = latencyMs;
    this.writeIndex = (this.writeIndex + 1) % this.capacity;
    if (this.filled < this.capacity) {
      this.filled += 1;
    }

    this.totalSamples += 1;
    this.totalLatencySum += latencyMs;
    if (latencyMs > this.maxLatency) {
      this.maxLatency = latencyMs;
    }

    if (Number.isFinite(nowMs)) {
      if (this.sessionStartMs === null) {
        this.sessionStartMs = nowMs;
        this.lastSampleMs = nowMs;
      } else if (this.lastSampleMs === null || nowMs > this.lastSampleMs) {
        this.lastSampleMs = nowMs;
      }
    }

    if (!this.baselineCaptured && this.totalSamples >= this.baselineWarmupSamples) {
      this.baselineP95 = this.getSnapshot().p95Ms;
      this.baselineCaptured = true;
    }
  }

  getSnapshot(): LatencyPercentilesSnapshot {
    if (this.filled === 0) {
      return {
        sampleCount: 0,
        p50Ms: 0,
        p95Ms: 0,
        p99Ms: 0,
      };
    }

    const sorted = Array.from(this.samples.subarray(0, this.filled)).sort((a, b) => a - b);
    const pick = (quantile: number): number => {
      const rank = Math.ceil(quantile * sorted.length) - 1;
      const clampedIndex = Math.min(sorted.length - 1, Math.max(0, rank));
      return roundTenth(sorted[clampedIndex]);
    };

    return {
      sampleCount: this.filled,
      p50Ms: pick(0.5),
      p95Ms: pick(0.95),
      p99Ms: pick(0.99),
    };
  }

  getSessionHealth(nowMs?: number): SessionHealthSnapshot {
    if (this.totalSamples === 0) {
      return {
        totalSampleCount: 0,
        sessionDurationMs: 0,
        meanLatencyMs: 0,
        maxLatencyMs: 0,
        baselineP95Ms: 0,
        latencyDriftRatio: 1,
        isPerformanceDegraded: false,
      };
    }

    const snap = this.getSnapshot();
    const effectiveEndMs =
      nowMs !== undefined && Number.isFinite(nowMs) && this.lastSampleMs !== null
        ? Math.max(this.lastSampleMs, nowMs)
        : (this.lastSampleMs ?? this.sessionStartMs ?? 0);
    const durationMs =
      this.sessionStartMs !== null ? Math.max(0, Math.round(effectiveEndMs - this.sessionStartMs)) : 0;

    const baselineP95 = this.baselineCaptured ? this.baselineP95 : snap.p95Ms;
    const driftRatio =
      this.baselineCaptured && baselineP95 > 0
        ? roundHundredth(snap.p95Ms / Math.max(1, baselineP95))
        : 1;
    const isDegraded =
      this.totalSamples >= this.degradationMinSamples &&
      ((baselineP95 > 0 && snap.p95Ms >= Math.max(baselineP95 * 1.75, 35)) || snap.p95Ms >= 80);

    return {
      totalSampleCount: this.totalSamples,
      sessionDurationMs: durationMs,
      meanLatencyMs: roundTenth(this.totalLatencySum / this.totalSamples),
      maxLatencyMs: roundTenth(this.maxLatency),
      baselineP95Ms: roundTenth(baselineP95),
      latencyDriftRatio: driftRatio,
      isPerformanceDegraded: isDegraded,
    };
  }

  reset(): void {
    this.writeIndex = 0;
    this.filled = 0;
    this.totalSamples = 0;
    this.totalLatencySum = 0;
    this.maxLatency = 0;
    this.baselineP95 = 0;
    this.baselineCaptured = false;
    this.sessionStartMs = null;
    this.lastSampleMs = null;
  }
}
