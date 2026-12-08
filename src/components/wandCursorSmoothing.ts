export interface CursorVelocityState {
  vx: number;
  vy: number;
}

const MIN_SAMPLE_DT_SEC = 0.004;
const MAX_ACTIVE_SAMPLE_DT_SEC = 0.16;
const MAX_DECAY_SAMPLE_DT_SEC = 0.35;
const MAX_SPEED_NORM_PER_SEC = 6.5;

function clamp(value: number, min: number, max: number): number {
  return Math.min(max, Math.max(min, value));
}

/**
 * Updates smoothed normalized cursor velocity across camera sample intervals.
 * Supports 60/120Hz cameras (dt >= 4ms) down to ~6 FPS (160ms) without zeroing velocity,
 * and applies smooth exponential decay across brief skipped-frame gaps before zeroing.
 */
export function updateSampleVelocity(
  prevVx: number,
  prevVy: number,
  dx: number,
  dy: number,
  dtSampleSec: number,
): CursorVelocityState {
  if (!Number.isFinite(dtSampleSec) || dtSampleSec < MIN_SAMPLE_DT_SEC) {
    return { vx: prevVx, vy: prevVy };
  }

  if (dtSampleSec <= MAX_ACTIVE_SAMPLE_DT_SEC) {
    const clampedVx = clamp(dx / dtSampleSec, -MAX_SPEED_NORM_PER_SEC, MAX_SPEED_NORM_PER_SEC);
    const clampedVy = clamp(dy / dtSampleSec, -MAX_SPEED_NORM_PER_SEC, MAX_SPEED_NORM_PER_SEC);
    const blend = clamp(dtSampleSec / 0.02, 0.45, 0.88);
    return {
      vx: prevVx * (1 - blend) + clampedVx * blend,
      vy: prevVy * (1 - blend) + clampedVy * blend,
    };
  }

  if (dtSampleSec > MAX_ACTIVE_SAMPLE_DT_SEC && dtSampleSec <= MAX_DECAY_SAMPLE_DT_SEC) {
    const decay = Math.exp(-(dtSampleSec - MAX_ACTIVE_SAMPLE_DT_SEC) * 14);
    return {
      vx: prevVx * decay,
      vy: prevVy * decay,
    };
  }

  return { vx: 0, vy: 0 };
}

/**
 * Computes a continuous C0 velocity-lead horizon (seconds) without sudden cliffs.
 * Ramps at 0.42 up to 18ms, holds a flat plateau across 43ms..72ms so 15-24fps camera jitter
 * never backtracks mid-interval, and tapers linearly to 0 between 72ms and 115ms.
 */
export function computeVelocityLeadSec(
  sinceSampleSec: number,
  speedNormPerSec: number,
  isClickLocked: boolean,
  isDragging = false,
): number {
  if (
    isClickLocked ||
    isDragging ||
    !Number.isFinite(sinceSampleSec) ||
    !Number.isFinite(speedNormPerSec) ||
    sinceSampleSec < 0 ||
    sinceSampleSec >= 0.115 ||
    speedNormPerSec <= 0.04
  ) {
    return 0;
  }

  const speedScale = clamp((speedNormPerSec - 0.04) / 0.1, 0, 1);
  const baseLead =
    sinceSampleSec <= 0.043
      ? Math.min(0.018, sinceSampleSec * 0.42)
      : sinceSampleSec <= 0.072
        ? 0.018
        : 0.018 * (1 - (sinceSampleSec - 0.072) / (0.115 - 0.072));

  return Math.max(0, baseLead) * speedScale;
}

/**
 * Advances rendered normalized cursor coordinates toward predicted target for one VSync tick.
 */
export function stepCursorInterpolation(params: {
  renderX: number;
  renderY: number;
  sampleX: number;
  sampleY: number;
  vx: number;
  vy: number;
  sinceSampleSec: number;
  dtSec: number;
  isClickLocked: boolean;
  isDragging?: boolean;
}): { x: number; y: number; settled: boolean } {
  const {
    renderX,
    renderY,
    sampleX,
    sampleY,
    vx,
    vy,
    sinceSampleSec,
    dtSec,
    isClickLocked,
    isDragging = false,
  } = params;
  const speed = Math.hypot(vx, vy);
  const leadSec = computeVelocityLeadSec(sinceSampleSec, speed, isClickLocked, isDragging);
  const tx = clamp(sampleX + vx * leadSec, 0.01, 0.99);
  const ty = clamp(sampleY + vy * leadSec, 0.01, 0.99);

  const safeDt = clamp(dtSec, 0.001, 0.05);
  const alpha = 1 - Math.exp(-safeDt * 75);
  const dx = tx - renderX;
  const dy = ty - renderY;

  if (Math.hypot(dx, dy) < 0.00012 && leadSec === 0) {
    return { x: tx, y: ty, settled: true };
  }

  return {
    x: renderX + dx * alpha,
    y: renderY + dy * alpha,
    settled: false,
  };
}
