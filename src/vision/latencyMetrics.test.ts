import test from 'node:test';
import assert from 'node:assert/strict';
import { LatencyMetricsTracker } from './latencyMetrics';

test('LatencyMetricsTracker returns zeros when empty and ignores non-finite/negative samples', () => {
  const tracker = new LatencyMetricsTracker(10);
  assert.deepEqual(tracker.getSnapshot(), {
    sampleCount: 0,
    p50Ms: 0,
    p95Ms: 0,
    p99Ms: 0,
  });

  tracker.record(-5);
  tracker.record(Number.NaN);
  tracker.record(Number.POSITIVE_INFINITY);
  assert.equal(tracker.getSnapshot().sampleCount, 0);
});

test('LatencyMetricsTracker computes accurate p50/p95/p99 over bounded rolling window', () => {
  const tracker = new LatencyMetricsTracker(100);
  for (let i = 1; i <= 100; i += 1) {
    tracker.record(i);
  }
  assert.deepEqual(tracker.getSnapshot(), {
    sampleCount: 100,
    p50Ms: 50,
    p95Ms: 95,
    p99Ms: 99,
  });

  // Ring buffer eviction: push 100 fast 2ms frames, evicting all 1..100 values
  for (let i = 0; i < 100; i += 1) {
    tracker.record(2.34);
  }
  assert.deepEqual(tracker.getSnapshot(), {
    sampleCount: 100,
    p50Ms: 2.3,
    p95Ms: 2.3,
    p99Ms: 2.3,
  });

  tracker.reset();
  assert.equal(tracker.getSnapshot().sampleCount, 0);
  assert.equal(tracker.getSessionHealth().totalSampleCount, 0);
});

test('LatencyMetricsTracker measures 6000-frame prolonged sessions and detects latency degradation & recovery', () => {
  const tracker = new LatencyMetricsTracker(120);
  let tMs = 10_000;

  // 3,000 steady frames (~100 seconds at 30 FPS) around 12ms baseline
  for (let i = 0; i < 3000; i += 1) {
    tracker.record(11 + (i % 4), tMs);
    tMs += 33;
  }

  const healthy = tracker.getSessionHealth(tMs);
  assert.equal(healthy.totalSampleCount, 3000);
  assert.ok(healthy.sessionDurationMs >= 98_000);
  assert.equal(healthy.baselineP95Ms, 14);
  assert.equal(healthy.maxLatencyMs, 14);
  assert.equal(healthy.isPerformanceDegraded, false);
  assert.ok(healthy.latencyDriftRatio <= 1.1);

  // Inject thermal/memory pressure drift (45ms..56ms over next 150 frames)
  for (let i = 0; i < 150; i += 1) {
    tracker.record(45 + (i % 12), tMs);
    tMs += 50;
  }

  const degraded = tracker.getSessionHealth(tMs);
  assert.equal(degraded.totalSampleCount, 3150);
  assert.equal(degraded.maxLatencyMs, 56);
  assert.ok(degraded.latencyDriftRatio >= 3.5);
  assert.equal(degraded.isPerformanceDegraded, true);

  // Recovery back to 12ms over 2,850 frames -> total 6,000 frames (~200+ seconds)
  for (let i = 0; i < 2850; i += 1) {
    tracker.record(11 + (i % 3), tMs);
    tMs += 33;
  }

  const recovered = tracker.getSessionHealth(tMs);
  assert.equal(recovered.totalSampleCount, 6000);
  assert.ok(recovered.sessionDurationMs >= 195_000);
  assert.equal(recovered.maxLatencyMs, 56);
  assert.equal(recovered.isPerformanceDegraded, false);
});

