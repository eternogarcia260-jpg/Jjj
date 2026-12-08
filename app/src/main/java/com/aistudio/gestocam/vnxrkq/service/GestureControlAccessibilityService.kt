package com.aistudio.gestocam.vnxrkq.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.VisibleForTesting
import com.aistudio.gestocam.vnxrkq.model.ActionDispatchOutcome
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.vision.WandDragPhase
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class GestureControlAccessibilityService : AccessibilityService() {

  companion object {
    private const val TAG = "GestoCamA11yService"
    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _lastDispatchError = MutableStateFlow<String?>(null)
    val lastDispatchError: StateFlow<String?> = _lastDispatchError.asStateFlow()

    private val _lastActionOutcome = MutableStateFlow<ActionDispatchOutcome?>(null)
    val lastActionOutcome: StateFlow<ActionDispatchOutcome?> = _lastActionOutcome.asStateFlow()

    @Volatile
    var instance: GestureControlAccessibilityService? = null
      private set

    fun clearDispatchError() {
      _lastDispatchError.value = null
    }

    fun isServiceEnabledInSettings(context: Context): Boolean {
      val expectedComponent =
        ComponentName(context, GestureControlAccessibilityService::class.java).flattenToString()
      val enabledServices =
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
      val splitter = TextUtils.SimpleStringSplitter(':')
      splitter.setString(enabledServices)
      while (splitter.hasNext()) {
        val service = splitter.next()
        if (service.equals(expectedComponent, ignoreCase = true)) {
          return true
        }
      }
      return false
    }
  }

  private val mainHandler = Handler(Looper.getMainLooper())
  @Volatile private var windowManager: WindowManager? = null
  @Volatile private var displayManager: DisplayManager? = null
  @Volatile private var cachedScreenBoundsPx: Rect? = null
  @Volatile private var cachedSafeInteractiveBoundsPx: Rect? = null
  private var wandOverlayView: WandCursorOverlayView? = null
  private var wandOverlayAttached = false

  private data class PendingCursorUpdate(
    val seq: Long,
    val visible: Boolean,
    val normX: Float,
    val normY: Float,
    val isClickLocked: Boolean,
    val actionProgress: Float,
    val isDragging: Boolean,
    val sourceTimestampMs: Long,
  )

  private val cursorUpdateSeq = AtomicLong(0L)
  @Volatile private var lastAppliedCursorSeq = 0L
  @Volatile private var pendingCursorUpdate: PendingCursorUpdate? = null
  private val cursorSyncScheduled = AtomicBoolean(false)
  private val cursorSyncRunnable = Runnable {
    cursorSyncScheduled.set(false)
    val next = pendingCursorUpdate ?: return@Runnable
    if (next.seq <= lastAppliedCursorSeq) return@Runnable
    lastAppliedCursorSeq = next.seq
    applyWandCursorOnMain(
      visible = next.visible,
      normX = next.normX,
      normY = next.normY,
      isClickLocked = next.isClickLocked,
      actionProgress = next.actionProgress,
      isDragging = next.isDragging,
      sourceTimestampMs = next.sourceTimestampMs,
    )
  }

  @VisibleForTesting
  internal var testDispatchOverride:
    ((GestureDescription, GestureResultCallback, Handler) -> Boolean)? = null

  private val gestureDispatcher =
    AccessibilityGestureDispatcher(
      mainHandler = mainHandler,
      isConnectedHost = { instance === this@GestureControlAccessibilityService },
      isInteractiveHost = {
        runCatching { getSystemService(PowerManager::class.java)?.isInteractive != false }
          .getOrDefault(true)
      },
      screenBoundsProvider = { getScreenBoundsPx() },
      safeInteractiveBoundsProvider = { rawBounds -> getSafeInteractiveBoundsPx(rawBounds) },
      performGlobalActionDelegate = { actionId -> performGlobalAction(actionId) },
      dispatchGestureDelegate = { gesture, callback, handler ->
        testDispatchOverride?.invoke(gesture, callback, handler)
          ?: dispatchGesture(gesture, callback, handler)
      },
      onTriggerClickRipple = { clampedX, clampedY ->
        wandOverlayView?.triggerClickRipple(clampedX, clampedY)
      },
      onDispatchErrorChanged = { error -> _lastDispatchError.value = error },
    )

  private val displayListener =
    object : DisplayManager.DisplayListener {
      override fun onDisplayAdded(displayId: Int) = Unit

      override fun onDisplayRemoved(displayId: Int) = Unit

      override fun onDisplayChanged(displayId: Int) {
        if (displayId == Display.DEFAULT_DISPLAY) {
          cachedScreenBoundsPx = null
          cachedSafeInteractiveBoundsPx = null
          wandOverlayView?.postInvalidateOnAnimation()
        }
      }
    }
  private var isDisplayListenerRegistered = false

  override fun onServiceConnected() {
    super.onServiceConnected()
    windowManager = getSystemService(WindowManager::class.java)
    displayManager = getSystemService(DisplayManager::class.java)
    if (!isDisplayListenerRegistered) {
      displayManager?.registerDisplayListener(displayListener, mainHandler)
      isDisplayListenerRegistered = true
    }
    cachedSafeInteractiveBoundsPx = null
    cachedScreenBoundsPx = getScreenBoundsPx()
    _lastDispatchError.value = null
    _lastActionOutcome.value = null
    instance = this
    _isConnected.value = true
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    cachedScreenBoundsPx = null
    cachedSafeInteractiveBoundsPx = null
    cachedScreenBoundsPx = getScreenBoundsPx()
    wandOverlayView?.postInvalidateOnAnimation()
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

  override fun onInterrupt() = Unit

  override fun onUnbind(intent: Intent?): Boolean {
    cleanupOnTeardown()
    return super.onUnbind(intent)
  }

  override fun onDestroy() {
    cleanupOnTeardown()
    super.onDestroy()
  }

  private fun cleanupOnTeardown() {
    instance = null
    _isConnected.value = false
    if (isDisplayListenerRegistered) {
      runCatching { displayManager?.unregisterDisplayListener(displayListener) }
      isDisplayListenerRegistered = false
    }
    cachedScreenBoundsPx = null
    cachedSafeInteractiveBoundsPx = null
    pendingCursorUpdate = null
    cursorSyncScheduled.set(false)
    gestureDispatcher.clearActiveDragStateOnMain()
    removeWandOverlayOnMain()
    mainHandler.removeCallbacksAndMessages(null)
  }

  fun updateWandCursor(
    visible: Boolean,
    normX: Float,
    normY: Float,
    isClickLocked: Boolean,
    actionProgress: Float,
    isDragging: Boolean = false,
    sourceTimestampMs: Long = 0L,
  ) {
    val seq = cursorUpdateSeq.incrementAndGet()
    if (Looper.myLooper() == Looper.getMainLooper()) {
      pendingCursorUpdate = null
      lastAppliedCursorSeq = seq
      applyWandCursorOnMain(
        visible = visible,
        normX = normX,
        normY = normY,
        isClickLocked = isClickLocked,
        actionProgress = actionProgress,
        isDragging = isDragging,
        sourceTimestampMs = sourceTimestampMs,
      )
      return
    }
    pendingCursorUpdate =
      PendingCursorUpdate(
        seq = seq,
        visible = visible,
        normX = normX,
        normY = normY,
        isClickLocked = isClickLocked,
        actionProgress = actionProgress,
        isDragging = isDragging,
        sourceTimestampMs = sourceTimestampMs,
      )
    if (cursorSyncScheduled.compareAndSet(false, true)) {
      if (!mainHandler.post(cursorSyncRunnable)) {
        cursorSyncScheduled.set(false)
      }
    }
  }

  private fun applyWandCursorOnMain(
    visible: Boolean,
    normX: Float,
    normY: Float,
    isClickLocked: Boolean,
    actionProgress: Float,
    isDragging: Boolean,
    sourceTimestampMs: Long,
  ) {
    if (!visible) {
      if (wandOverlayAttached) {
        wandOverlayView?.setCursorState(
          visible = false,
          normX = normX,
          normY = normY,
          isClickLocked = false,
          actionProgress = 0f,
          isDragging = false,
          sourceTimestampMs = sourceTimestampMs,
        )
        wandOverlayView?.visibility = View.GONE
      }
    } else {
      val view = ensureWandOverlayAttachedOnMain()
      if (view != null) {
        if (view.visibility != View.VISIBLE) {
          view.visibility = View.VISIBLE
        }
        view.setCursorState(
          visible = true,
          normX = normX.coerceIn(0f, 1f),
          normY = normY.coerceIn(0f, 1f),
          isClickLocked = isClickLocked,
          actionProgress = actionProgress.coerceIn(0f, 1f),
          isDragging = isDragging,
          sourceTimestampMs = sourceTimestampMs,
        )
      }
    }
  }

  private fun ensureWandOverlayAttachedOnMain(): WandCursorOverlayView? {
    val wm =
      windowManager ?: (getSystemService(WindowManager::class.java).also { windowManager = it })
        ?: return null
    wandOverlayView?.let { existing ->
      if (wandOverlayAttached) return existing
    }
    val view =
      wandOverlayView
        ?: WandCursorOverlayView(this, ::getScreenBoundsPx, ::getSafeInteractiveBoundsPx).also {
          wandOverlayView = it
        }
    val params =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
          WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
      }
    val added =
      runCatching {
          wm.addView(view, params)
          wandOverlayAttached = true
          true
        }
        .getOrElse { err ->
          Log.w(TAG, "Unable to attach TYPE_ACCESSIBILITY_OVERLAY wand cursor", err)
          wandOverlayAttached = false
          false
        }
    return if (added) view else null
  }

  private fun removeWandOverlayOnMain() {
    val view = wandOverlayView
    if (view != null && wandOverlayAttached) {
      runCatching { windowManager?.removeViewImmediate(view) }
        .onFailure { runCatching { windowManager?.removeView(view) } }
    }
    wandOverlayAttached = false
    wandOverlayView = null
  }

  fun dispatchWandTap(
    normX: Float,
    normY: Float,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean =
    gestureDispatcher.dispatchWandTap(normX, normY) { outcome ->
      _lastActionOutcome.value = outcome
      onOutcome?.invoke(outcome)
    }

  fun dispatchWandDrag(
    phase: WandDragPhase,
    normX: Float,
    normY: Float,
    deltaX: Float = 0f,
    deltaY: Float = 0f,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean =
    gestureDispatcher.dispatchWandDrag(phase, normX, normY, deltaX, deltaY) { outcome ->
      _lastActionOutcome.value = outcome
      onOutcome?.invoke(outcome)
    }

  fun cancelWandDrag() {
    gestureDispatcher.cancelWandDrag()
  }

  fun executeAction(
    action: DeviceAction,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean =
    gestureDispatcher.executeAction(action) { outcome ->
      _lastActionOutcome.value = outcome
      onOutcome?.invoke(outcome)
    }

  fun launchAppIntent(intent: Intent): Boolean {
    if (instance !== this) return false
    val safeIntent =
      Intent(intent).apply {
        addFlags(
          Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
      }
    return runCatching {
        startActivity(safeIntent)
        true
      }
      .onFailure { err ->
        Log.w(TAG, "Accessibility startActivity launch failed", err)
      }
      .getOrDefault(false)
  }

  @VisibleForTesting
  internal fun onServiceConnectedForTest() = onServiceConnected()

  private fun getScreenBoundsPx(): Rect {
    cachedScreenBoundsPx?.let { return it }
    val wm = windowManager ?: (getSystemService(WindowManager::class.java).also { windowManager = it })
    val dmService =
      displayManager ?: (getSystemService(DisplayManager::class.java).also { displayManager = it })
    return DisplayBoundsCalculator.resolveScreenBoundsPx(this, wm, dmService).also {
      if (it.width() > 0 && it.height() > 0) {
        cachedScreenBoundsPx = it
      }
    }
  }

  private fun getSafeInteractiveBoundsPx(rawBounds: Rect = getScreenBoundsPx()): Rect {
    cachedSafeInteractiveBoundsPx?.let { return it }
    val wm = windowManager ?: (getSystemService(WindowManager::class.java).also { windowManager = it })
    return DisplayBoundsCalculator.resolveSafeInteractiveBoundsPx(this, wm, rawBounds).also {
      cachedSafeInteractiveBoundsPx = it
    }
  }

  @VisibleForTesting
  internal fun computeSafeInteractiveBounds(
    rawBounds: Rect,
    navInsets: Rect,
    gestureInsets: Rect,
    cutoutInsets: Rect,
    density: Float,
  ): Rect =
    DisplayBoundsCalculator.computeSafeInteractiveBounds(
      rawBounds = rawBounds,
      navInsets = navInsets,
      gestureInsets = gestureInsets,
      cutoutInsets = cutoutInsets,
      density = density,
    )
}
