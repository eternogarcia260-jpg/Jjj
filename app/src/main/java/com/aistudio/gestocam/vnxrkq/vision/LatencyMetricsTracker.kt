package com.aistudio.gestocam.vnxrkq.vision

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

data class LatencyPercentiles(
  val sampleCount: Int = 0,
  val p50Ms: Float = 0f,
  val p95Ms: Float = 0f,
  val p99Ms: Float = 0f,
)

data class LatencySessionHealth(
  val totalSampleCount: Long = 0L,
  val sessionDurationMs: Long = 0L,
  val meanLatencyMs: Float = 0f,
  val maxLatencyMs: Float = 0f,
  val baselineP95Ms: Float = 0f,
  val latencyDriftRatio: Float = 1f,
  val isPerformanceDegraded: Boolean = false,
)

/**
 * Fixed-capacity thread-safe rolling latency tracker computing nearest-rank
 * p50 / p95 / p99 percentiles and O(1) prolonged-session health / drift telemetry.
 */
class LatencyMetricsTracker(capacity: Int = DEFAULT_CAPACITY) {
  companion object {
    const val DEFAULT_CAPACITY = 120
  }

  private val maxSamples = capacity.coerceAtLeast(1)
  private val samples = FloatArray(maxSamples)
  private val baselineWarmupSamples = minOf(maxSamples, 60)
  private val degradationMinSamples = maxOf(baselineWarmupSamples * 3, 120)
  private var count = 0
  private var writeIdx = 0
  private var totalSamples = 0L
  private var totalLatencySum = 0.0
  private var maxLatency = 0f
  private var baselineP95 = 0f
  private var baselineCaptured = false
  private var sessionStartMs = -1L
  private var lastSampleMs = -1L

  private fun quantile(sorted: FloatArray, q: Float): Float {
    val n = sorted.size
    if (n == 0) return 0f
    val rank = ceil(q * n.toDouble()).toInt() - 1
    val idx = rank.coerceIn(0, n - 1)
    return (sorted[idx] * 10f).roundToInt() / 10f
  }

  private fun roundTenth(value: Double): Float = ((value * 10.0).roundToInt() / 10f)

  private fun roundHundredth(value: Float): Float = ((value * 100f).roundToInt() / 100f)

  @Synchronized
  fun record(latencyMs: Float, nowMs: Long = System.nanoTime() / 1_000_000L) {
    if (!latencyMs.isFinite() || latencyMs < 0f) return
    samples[writeIdx] = latencyMs
    writeIdx = (writeIdx + 1) % maxSamples
    if (count < maxSamples) {
      count++
    }

    totalSamples++
    totalLatencySum += latencyMs.toDouble()
    if (latencyMs > maxLatency) {
      maxLatency = latencyMs
    }

    if (nowMs >= 0L) {
      if (sessionStartMs < 0L) {
        sessionStartMs = nowMs
        lastSampleMs = nowMs
      } else if (nowMs > lastSampleMs) {
        lastSampleMs = nowMs
      }
    }

    if (!baselineCaptured && totalSamples >= baselineWarmupSamples) {
      baselineP95 = snapshot().p95Ms
      baselineCaptured = true
    }
  }

  @Synchronized
  fun snapshot(): LatencyPercentiles {
    if (count == 0) return LatencyPercentiles()
    val sorted = FloatArray(count)
    System.arraycopy(samples, 0, sorted, 0, count)
    sorted.sort()
    return LatencyPercentiles(
      sampleCount = count,
      p50Ms = quantile(sorted, 0.50f),
      p95Ms = quantile(sorted, 0.95f),
      p99Ms = quantile(sorted, 0.99f),
    )
  }

  @Synchronized
  fun sessionHealth(nowMs: Long = -1L): LatencySessionHealth {
    if (totalSamples == 0L) return LatencySessionHealth()
    val snap = snapshot()
    val effectiveEndMs =
      if (nowMs >= 0L && lastSampleMs >= 0L) maxOf(lastSampleMs, nowMs)
      else maxOf(lastSampleMs, sessionStartMs)
    val durationMs = if (sessionStartMs >= 0L) (effectiveEndMs - sessionStartMs).coerceAtLeast(0L) else 0L

    val effectiveBaseline = if (baselineCaptured) baselineP95 else snap.p95Ms
    val driftRatio =
      if (baselineCaptured && effectiveBaseline > 0f) {
        roundHundredth(snap.p95Ms / max(1f, effectiveBaseline))
      } else {
        1f
      }
    val degraded =
      totalSamples >= degradationMinSamples &&
        ((effectiveBaseline > 0f && snap.p95Ms >= max(effectiveBaseline * 1.75f, 35f)) ||
          snap.p95Ms >= 80f)

    return LatencySessionHealth(
      totalSampleCount = totalSamples,
      sessionDurationMs = durationMs,
      meanLatencyMs = roundTenth(totalLatencySum / totalSamples.toDouble()),
      maxLatencyMs = roundTenth(maxLatency.toDouble()),
      baselineP95Ms = roundTenth(effectiveBaseline.toDouble()),
      latencyDriftRatio = driftRatio,
      isPerformanceDegraded = degraded,
    )
  }

  @Synchronized
  fun reset() {
    count = 0
    writeIdx = 0
    totalSamples = 0L
    totalLatencySum = 0.0
    maxLatency = 0f
    baselineP95 = 0f
    baselineCaptured = false
    sessionStartMs = -1L
    lastSampleMs = -1L
  }
}
