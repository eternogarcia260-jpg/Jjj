package com.aistudio.gestocam.vnxrkq.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min

internal class WandCursorOverlayView(
  context: Context,
  private val screenBoundsProvider: () -> Rect,
  private val safeBoundsProvider: (Rect) -> Rect,
) : View(context) {
  private val density = resources.displayMetrics.density
  private var isVisibleCursor = false
  private var targetNormX = 0.5f
  private var targetNormY = 0.5f
  private var sampleVx = 0f
  private var sampleVy = 0f
  private var sampleUpdatedMs = 0L
  private var sampleSourceMs = 0L
  private var renderNormX = 0.5f
  private var renderNormY = 0.5f
  private var hasRenderPos = false
  private var lastDrawMs = 0L
  private var isClickLocked = false
  private var isDragging = false
  private var actionProgress = 0f

  private var rippleStartMs = 0L
  private var rippleNormX = 0.5f
  private var rippleNormY = 0.5f
  private val rippleDurationMs = 280L
  private val locationOnScreen = IntArray(2)
  private val arcRect = RectF()

  private val haloPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.FILL
    }

  private val shadowRingPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = 5f * density
      color = Color.argb(155, 0, 0, 0)
    }

  private val ringPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = 2.6f * density
    }

  private val anchorRingPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = 2.2f * density
      color = Color.argb(220, 255, 179, 64)
      pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }

  private val actionArcPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeCap = Paint.Cap.ROUND
      strokeWidth = 3.6f * density
      color = Color.rgb(48, 209, 88)
    }

  private val dotPaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.FILL
    }

  private val ripplePaint =
    Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = 3f * density
    }

  fun setCursorState(
    visible: Boolean,
    normX: Float,
    normY: Float,
    isClickLocked: Boolean,
    actionProgress: Float,
    isDragging: Boolean,
    sourceTimestampMs: Long = 0L,
  ) {
    val now = SystemClock.uptimeMillis()
    val effectiveSourceMs =
      if (sourceTimestampMs > 0L) sourceTimestampMs else SystemClock.elapsedRealtime()
    if (!visible) {
      hasRenderPos = false
      lastDrawMs = 0L
      sampleVx = 0f
      sampleVy = 0f
      sampleUpdatedMs = 0L
      sampleSourceMs = 0L
    } else if (!hasRenderPos) {
      renderNormX = normX
      renderNormY = normY
      hasRenderPos = true
      sampleVx = 0f
      sampleVy = 0f
      sampleUpdatedMs = now
      sampleSourceMs = effectiveSourceMs
    } else if (isClickLocked || isDragging) {
      sampleVx = 0f
      sampleVy = 0f
      sampleUpdatedMs = now
      sampleSourceMs = effectiveSourceMs
    } else {
      val dtSampleSec =
        if (sampleSourceMs > 0L && effectiveSourceMs > sampleSourceMs) {
          (effectiveSourceMs - sampleSourceMs) / 1000f
        } else {
          (now - sampleUpdatedMs) / 1000f
        }
      if (sampleUpdatedMs > 0L && dtSampleSec in 0.004f..0.16f) {
        val clampedVx = ((normX - targetNormX) / dtSampleSec).coerceIn(-6.5f, 6.5f)
        val clampedVy = ((normY - targetNormY) / dtSampleSec).coerceIn(-6.5f, 6.5f)
        val blend = (dtSampleSec / 0.020f).coerceIn(0.45f, 0.88f)
        sampleVx = sampleVx * (1f - blend) + clampedVx * blend
        sampleVy = sampleVy * (1f - blend) + clampedVy * blend
        sampleUpdatedMs = now
        sampleSourceMs = effectiveSourceMs
      } else if (sampleUpdatedMs > 0L && dtSampleSec > 0.16f && dtSampleSec <= 0.35f) {
        val decay = exp(-(dtSampleSec - 0.16f) * 14f)
        sampleVx *= decay
        sampleVy *= decay
        sampleUpdatedMs = now
        sampleSourceMs = effectiveSourceMs
      } else if (sampleUpdatedMs > 0L && dtSampleSec < 0.004f) {
        if (effectiveSourceMs > sampleSourceMs || normX != targetNormX || normY != targetNormY) {
          sampleUpdatedMs = now
          sampleSourceMs = maxOf(sampleSourceMs, effectiveSourceMs)
        }
      } else {
        sampleVx = 0f
        sampleVy = 0f
        sampleUpdatedMs = now
        sampleSourceMs = effectiveSourceMs
      }
    }
    this.isVisibleCursor = visible
    this.targetNormX = normX
    this.targetNormY = normY
    this.isClickLocked = isClickLocked
    this.isDragging = isDragging
    this.actionProgress = actionProgress
    postInvalidateOnAnimation()
  }

  fun triggerClickRipple(normX: Float, normY: Float) {
    this.rippleNormX = normX
    this.rippleNormY = normY
    this.rippleStartMs = SystemClock.uptimeMillis()
    postInvalidateOnAnimation()
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    val bounds = screenBoundsProvider()
    val fullW = bounds.width().toFloat().coerceAtLeast(width.toFloat().coerceAtLeast(320f))
    val fullH = bounds.height().toFloat().coerceAtLeast(height.toFloat().coerceAtLeast(480f))
    getLocationOnScreen(locationOnScreen)
    val offsetX = bounds.left - locationOnScreen[0].toFloat()
    val offsetY = bounds.top - locationOnScreen[1].toFloat()

    val nowUptime = SystemClock.uptimeMillis()
    val rippleElapsed = nowUptime - rippleStartMs
    if (rippleStartMs > 0L && rippleElapsed in 0L..rippleDurationMs) {
      val t = rippleElapsed / rippleDurationMs.toFloat()
      val rx = offsetX + rippleNormX * fullW
      val ry = offsetY + rippleNormY * fullH
      val rRadius = (16f + 34f * t) * density
      ripplePaint.color = Color.argb(((1f - t) * 235f).toInt().coerceIn(0, 255), 48, 209, 88)
      canvas.drawCircle(rx, ry, rRadius, ripplePaint)
      postInvalidateOnAnimation()
    }

    if (!isVisibleCursor) return

    val dtSec =
      if (lastDrawMs > 0L) ((nowUptime - lastDrawMs) / 1000f).coerceIn(0.001f, 0.05f)
      else 0.016f
    lastDrawMs = nowUptime

    val sinceSampleSec =
      if (sampleUpdatedMs > 0L) ((nowUptime - sampleUpdatedMs) / 1000f).coerceAtLeast(0f) else 1f
    val speed = hypot(sampleVx, sampleVy)
    val leadSec =
      if (!isClickLocked && !isDragging && sinceSampleSec < 0.115f && speed > 0.04f) {
        val speedScale = ((speed - 0.04f) / 0.10f).coerceIn(0f, 1f)
        val baseLead =
          if (sinceSampleSec <= 0.043f) {
            min(0.018f, sinceSampleSec * 0.42f)
          } else if (sinceSampleSec <= 0.072f) {
            0.018f
          } else {
            0.018f * (1f - (sinceSampleSec - 0.072f) / (0.115f - 0.072f))
          }
        baseLead.coerceAtLeast(0f) * speedScale
      } else {
        0f
      }
    val safeBounds = safeBoundsProvider(bounds)
    val minNormX = ((safeBounds.left - bounds.left) / fullW).coerceIn(0.005f, 0.25f)
    val maxNormX = ((safeBounds.right - bounds.left) / fullW).coerceIn(0.75f, 0.995f)
    val minNormY = ((safeBounds.top - bounds.top) / fullH).coerceIn(0.005f, 0.25f)
    val maxNormY = ((safeBounds.bottom - bounds.top) / fullH).coerceIn(0.75f, 0.995f)
    val tx = (targetNormX + sampleVx * leadSec).coerceIn(minNormX, maxNormX)
    val ty = (targetNormY + sampleVy * leadSec).coerceIn(minNormY, maxNormY)

    val alpha = 1f - exp(-dtSec * 75f)
    val dx = tx - renderNormX
    val dy = ty - renderNormY
    val dist = hypot(dx, dy)
    if (dist > 0.00012f || leadSec > 0f) {
      renderNormX += dx * alpha
      renderNormY += dy * alpha
      postInvalidateOnAnimation()
    } else {
      renderNormX = tx
      renderNormY = ty
    }

    val cx = offsetX + renderNormX * fullW
    val cy = offsetY + renderNormY * fullH
    val outerRadius =
      (if (isDragging) 14.5f else if (isClickLocked) 15.5f else 17.5f) * density
    val accentColor =
      when {
        isDragging -> Color.rgb(255, 179, 64)
        isClickLocked -> Color.rgb(48, 209, 88)
        else -> Color.rgb(245, 245, 247)
      }

    haloPaint.color =
      when {
        isDragging -> Color.argb(74, 255, 179, 64)
        isClickLocked -> Color.argb(68, 48, 209, 88)
        else -> Color.argb(44, 245, 245, 247)
      }
    canvas.drawCircle(cx, cy, outerRadius + (if (isDragging) 7f else 5f) * density, haloPaint)
    canvas.drawCircle(cx, cy, outerRadius, shadowRingPaint)

    ringPaint.color =
      Color.argb(238, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
    canvas.drawCircle(cx, cy, outerRadius, ringPaint)

    if (isDragging) {
      canvas.drawCircle(cx, cy, outerRadius + 5.5f * density, anchorRingPaint)
    }

    if (actionProgress > 0.04f && !isDragging) {
      val arcR = outerRadius + 4.5f * density
      arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
      canvas.drawArc(arcRect, -90f, 360f * actionProgress.coerceIn(0f, 1f), false, actionArcPaint)
    }

    dotPaint.color =
      when {
        isDragging -> Color.rgb(255, 179, 64)
        isClickLocked -> Color.rgb(48, 209, 88)
        else -> Color.rgb(245, 245, 247)
      }
    canvas.drawCircle(
      cx,
      cy,
      (if (isDragging) 5.2f else if (isClickLocked) 4.8f else 3.8f) * density,
      dotPaint,
    )
  }
}
