package com.aistudio.gestocam.vnxrkq.service

import android.content.Context
import android.content.res.Resources
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.roundToInt

internal object DisplayBoundsCalculator {

  fun resolveScreenBoundsPx(
    context: Context,
    windowManager: WindowManager?,
    displayManager: DisplayManager?,
  ): Rect {
    if (windowManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val metricsBounds = runCatching { windowManager.maximumWindowMetrics.bounds }.getOrNull()
      if (metricsBounds != null && metricsBounds.width() > 0 && metricsBounds.height() > 0) {
        return metricsBounds
      }
    }
    val defaultDisplay = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
    if (defaultDisplay != null) {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val displayBounds =
          runCatching {
              context
                .createDisplayContext(defaultDisplay)
                .getSystemService(WindowManager::class.java)
                ?.maximumWindowMetrics
                ?.bounds
            }
            .getOrNull()
        if (displayBounds != null && displayBounds.width() > 0 && displayBounds.height() > 0) {
          return displayBounds
        }
      }
      val dm = DisplayMetrics()
      @Suppress("DEPRECATION")
      runCatching { defaultDisplay.getRealMetrics(dm) }
      if (dm.widthPixels > 0 && dm.heightPixels > 0) {
        return Rect(0, 0, dm.widthPixels, dm.heightPixels)
      }
    }
    val resDm = context.resources.displayMetrics
    if (resDm.widthPixels > 0 && resDm.heightPixels > 0) {
      return Rect(0, 0, resDm.widthPixels, resDm.heightPixels)
    }
    val sysDm = Resources.getSystem().displayMetrics
    return Rect(0, 0, sysDm.widthPixels.coerceAtLeast(1080), sysDm.heightPixels.coerceAtLeast(1920))
  }

  fun resolveSafeInteractiveBoundsPx(
    context: Context,
    windowManager: WindowManager?,
    rawBounds: Rect,
  ): Rect {
    val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
    var navRect = Rect()
    var gestureRect = Rect()
    var cutoutRect = Rect()
    if (windowManager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val insets = runCatching { windowManager.maximumWindowMetrics.windowInsets }.getOrNull()
      if (insets != null) {
        val nav = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars())
        navRect = Rect(nav.left, nav.top, nav.right, nav.bottom)
        val sysGest = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemGestures())
        gestureRect = Rect(sysGest.left, sysGest.top, sysGest.right, sysGest.bottom)
        val cutout = insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout())
        cutoutRect = Rect(cutout.left, cutout.top, cutout.right, cutout.bottom)
      }
    }
    return computeSafeInteractiveBounds(
      rawBounds = rawBounds,
      navInsets = navRect,
      gestureInsets = gestureRect,
      cutoutInsets = cutoutRect,
      density = density,
    )
  }

  fun computeSafeInteractiveBounds(
    rawBounds: Rect,
    navInsets: Rect,
    gestureInsets: Rect,
    cutoutInsets: Rect,
    density: Float,
  ): Rect {
    val safeDensity = density.coerceAtLeast(1f)
    val minSideMarginPx = (20f * safeDensity).roundToInt()
    val minBottomMarginPx = (28f * safeDensity).roundToInt()
    val minTopMarginPx = (6f * safeDensity).roundToInt()

    val leftInset = maxOf(minSideMarginPx, navInsets.left, gestureInsets.left, cutoutInsets.left)
    val rightInset = maxOf(minSideMarginPx, navInsets.right, gestureInsets.right, cutoutInsets.right)
    val bottomInset = maxOf(minBottomMarginPx, navInsets.bottom, gestureInsets.bottom)
    val topInset = maxOf(minTopMarginPx, cutoutInsets.top / 2, navInsets.top / 2)

    val minWidthPx = (96f * safeDensity).roundToInt()
    val minHeightPx = (96f * safeDensity).roundToInt()

    var left = rawBounds.left + leftInset
    var right = rawBounds.right - rightInset
    if (right - left < minWidthPx) {
      val fallbackSide = (rawBounds.width() * 0.04f).roundToInt().coerceAtLeast(1)
      left = rawBounds.left + fallbackSide
      right = (rawBounds.right - fallbackSide).coerceAtLeast(left + 2)
    }

    var top = rawBounds.top + topInset
    var bottom = rawBounds.bottom - bottomInset
    if (bottom - top < minHeightPx) {
      val fallbackVert = (rawBounds.height() * 0.05f).roundToInt().coerceAtLeast(1)
      top = rawBounds.top + fallbackVert
      bottom = (rawBounds.bottom - fallbackVert).coerceAtLeast(top + 2)
    }

    return Rect(left, top, right, bottom)
  }

  fun resolveClampedScreenPoint(
    normX: Float,
    normY: Float,
    rawBounds: Rect,
    safeBounds: Rect,
  ): Pair<Float, Float> {
    val width = rawBounds.width().toFloat().coerceAtLeast(320f)
    val height = rawBounds.height().toFloat().coerceAtLeast(480f)
    val safeLeft = safeBounds.left.toFloat().coerceAtLeast(rawBounds.left + 1f)
    val safeRight =
      safeBounds.right.toFloat().coerceAtMost(rawBounds.right - 1f).coerceAtLeast(safeLeft + 1f)
    val safeTop = safeBounds.top.toFloat().coerceAtLeast(rawBounds.top + 1f)
    val safeBottom =
      safeBounds.bottom.toFloat().coerceAtMost(rawBounds.bottom - 1f).coerceAtLeast(safeTop + 1f)

    val px = (rawBounds.left + normX.coerceIn(0f, 1f) * width).coerceIn(safeLeft, safeRight)
    val py = (rawBounds.top + normY.coerceIn(0f, 1f) * height).coerceIn(safeTop, safeBottom)
    return px to py
  }
}
