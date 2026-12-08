package com.aistudio.gestocam.vnxrkq.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.aistudio.gestocam.vnxrkq.model.ActionDispatchOutcome
import com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.vision.WandDragPhase
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.hypot

internal class AccessibilityGestureDispatcher(
  private val mainHandler: Handler,
  private val isConnectedHost: () -> Boolean,
  private val isInteractiveHost: () -> Boolean,
  private val screenBoundsProvider: () -> Rect,
  private val safeInteractiveBoundsProvider: (Rect) -> Rect,
  private val performGlobalActionDelegate: (Int) -> Boolean,
  private val dispatchGestureDelegate:
    (GestureDescription, AccessibilityService.GestureResultCallback, Handler) -> Boolean,
  private val onTriggerClickRipple: (Float, Float) -> Unit,
  private val onDispatchErrorChanged: (String?) -> Unit,
) {
  companion object {
    private const val TAG = "GestoCamA11yDispatch"
    private const val TAP_MAX_QUEUE_AGE_MS = 180L
    private const val MIN_TAP_INTERVAL_MS = 140L
    private const val ACTION_MAX_QUEUE_AGE_MS = 280L
  }

  private enum class SwipeDirection {
    UP_TO_SCROLL_DOWN,
    DOWN_TO_SCROLL_UP,
    RIGHT_TO_LEFT,
    LEFT_TO_RIGHT,
  }

  private val correlationCounter = AtomicLong(1L)
  @Volatile private var lastErrorCorrelationId: Long = 0L
  @Volatile private var activeDragCorrelationId: Long = 0L
  private val dragCancelSequence = AtomicLong(0L)

  private fun nextCorrelationId(): Long = correlationCounter.getAndIncrement()

  private fun reportErrorForCorrelation(correlationId: Long, message: String) {
    lastErrorCorrelationId = correlationId
    onDispatchErrorChanged(message)
  }

  private fun clearErrorIfOwnedOrCompleted(correlationId: Long, forceClear: Boolean = false) {
    if (forceClear || lastErrorCorrelationId == correlationId) {
      lastErrorCorrelationId = 0L
      onDispatchErrorChanged(null)
    }
  }

  private var dragGeneration = 0L
  private var anchorSessionActive = false
  private var anchorDispatchedScrollY = 0f
  private var anchorSwipeInFlight = false
  private var horizontalSwitchFired = false

  private var tapInFlight = false
  private var lastTapDispatchedElapsedMs = Long.MIN_VALUE / 4

  fun clearActiveDragStateOnMain() {
    dragGeneration += 1L
    activeDragCorrelationId = 0L
    anchorSessionActive = false
    anchorDispatchedScrollY = 0f
    anchorSwipeInFlight = false
    horizontalSwitchFired = false
  }

  fun cancelWandDrag() {
    dragCancelSequence.incrementAndGet()
    if (Looper.myLooper() == Looper.getMainLooper()) {
      cancelAnchorSessionOnMain(correlationId = 0L, onOutcome = null)
    } else {
      mainHandler.post { cancelAnchorSessionOnMain(correlationId = 0L, onOutcome = null) }
    }
  }

  private fun cancelAnchorSessionOnMain(
    correlationId: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)?,
  ): Boolean {
    val wasActive = anchorSessionActive
    val activeCorr =
      activeDragCorrelationId.takeIf { it > 0L }
        ?: if (correlationId > 0L) correlationId else nextCorrelationId()
    clearActiveDragStateOnMain()
    if (!wasActive) {
      return false
    }
    clearErrorIfOwnedOrCompleted(activeCorr, forceClear = true)
    onOutcome?.invoke(
      ActionDispatchOutcome(
        action = DeviceAction.TOUCH_SWIPE_LEFT,
        state = ActionLifecycleState.CANCELLED,
        errorMessage = "Anclaje cancelado",
        correlationId = activeCorr,
      )
    )
    return true
  }

  fun dispatchWandTap(
    normX: Float,
    normY: Float,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean {
    val correlationId = nextCorrelationId()
    val enqueuedElapsedMs = SystemClock.elapsedRealtime()
    if (Looper.myLooper() == Looper.getMainLooper()) {
      return dispatchWandTapOnMain(normX, normY, correlationId, enqueuedElapsedMs, onOutcome)
    }
    onOutcome?.invoke(
      ActionDispatchOutcome(
        action = DeviceAction.TOUCH_CENTER_TAP,
        state = ActionLifecycleState.QUEUED,
        correlationId = correlationId,
      )
    )
    val posted =
      mainHandler.post {
        runCatching {
            dispatchWandTapOnMain(normX, normY, correlationId, enqueuedElapsedMs, onOutcome)
          }
          .onFailure { err ->
            Log.w(TAG, "Failed dispatching wand tap", err)
            val msg = "Error al enviar toque con puntero"
            reportErrorForCorrelation(correlationId, msg)
            onOutcome?.invoke(
              ActionDispatchOutcome(
                action = DeviceAction.TOUCH_CENTER_TAP,
                state = ActionLifecycleState.REJECTED,
                errorMessage = msg,
                correlationId = correlationId,
              )
            )
          }
      }
    if (!posted) {
      val msg = "No se pudo encolar el toque con puntero"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_CENTER_TAP,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return posted
  }

  private fun dispatchWandTapOnMain(
    normX: Float,
    normY: Float,
    correlationId: Long,
    enqueuedElapsedMs: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)?,
  ): Boolean {
    val nowElapsedMs = SystemClock.elapsedRealtime()
    if (nowElapsedMs - enqueuedElapsedMs > TAP_MAX_QUEUE_AGE_MS) {
      val msg = "Toque descartado por retraso en cola"
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_CENTER_TAP,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
      return false
    }
    if (tapInFlight || (nowElapsedMs - lastTapDispatchedElapsedMs) < MIN_TAP_INTERVAL_MS) {
      val msg = "Toque omitido para evitar ráfaga"
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_CENTER_TAP,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
      return false
    }

    val bounds = screenBoundsProvider()
    val safeBounds = safeInteractiveBoundsProvider(bounds)
    val width = bounds.width().toFloat().coerceAtLeast(320f)
    val height = bounds.height().toFloat().coerceAtLeast(480f)
    val (px, py) = DisplayBoundsCalculator.resolveClampedScreenPoint(normX, normY, bounds, safeBounds)
    val clampedX = ((px - bounds.left) / width).coerceIn(0f, 1f)
    val clampedY = ((py - bounds.top) / height).coerceIn(0f, 1f)

    tapInFlight = true
    lastTapDispatchedElapsedMs = nowElapsedMs

    val path = Path().apply { moveTo(px, py) }
    val stroke = GestureDescription.StrokeDescription(path, 0L, 55L)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    val accepted =
      runCatching {
          dispatchGestureDelegate(
            gesture,
            buildGestureCallback(
              action = DeviceAction.TOUCH_CENTER_TAP,
              correlationId = correlationId,
              isWandTap = true,
              onOutcome = onOutcome,
            ),
            mainHandler,
          )
        }
        .getOrDefault(false)

    if (accepted) {
      clearErrorIfOwnedOrCompleted(correlationId)
      onTriggerClickRipple(clampedX, clampedY)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_CENTER_TAP,
          state = ActionLifecycleState.ACCEPTED,
          correlationId = correlationId,
        )
      )
    } else {
      tapInFlight = false
      val msg = "Toque rechazado por el sistema"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_CENTER_TAP,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return accepted
  }

  fun dispatchWandDrag(
    phase: WandDragPhase,
    normX: Float,
    normY: Float,
    deltaX: Float = 0f,
    deltaY: Float = 0f,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean {
    val correlationId =
      when (phase) {
        WandDragPhase.START -> nextCorrelationId()
        WandDragPhase.MOVE,
        WandDragPhase.END,
        WandDragPhase.CANCEL -> activeDragCorrelationId.takeIf { it > 0L } ?: nextCorrelationId()
      }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_SWIPE_LEFT,
          state = ActionLifecycleState.REJECTED,
          errorMessage = "Navegación táctil requiere Android 8.0+",
          correlationId = correlationId,
        )
      )
      return false
    }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      return dispatchWandDragOnMain(phase, normX, normY, deltaX, deltaY, correlationId, onOutcome)
    }
    val enqueueCancelSeq = dragCancelSequence.get()
    if (phase == WandDragPhase.START || phase == WandDragPhase.END) {
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_SWIPE_LEFT,
          state = ActionLifecycleState.QUEUED,
          correlationId = correlationId,
        )
      )
    }
    val posted =
      mainHandler.post {
        if (phase != WandDragPhase.CANCEL && enqueueCancelSeq != dragCancelSequence.get()) {
          clearActiveDragStateOnMain()
          if (phase == WandDragPhase.START || phase == WandDragPhase.END) {
            onOutcome?.invoke(
              ActionDispatchOutcome(
                action = DeviceAction.TOUCH_SWIPE_LEFT,
                state = ActionLifecycleState.CANCELLED,
                errorMessage = "Anclaje cancelado",
                correlationId = correlationId,
              )
            )
          }
          return@post
        }
        runCatching {
            dispatchWandDragOnMain(phase, normX, normY, deltaX, deltaY, correlationId, onOutcome)
          }
          .onFailure { err ->
            Log.w(TAG, "Failed dispatching wand anchor navigation", err)
            if (phase == WandDragPhase.START || phase == WandDragPhase.END) {
              val msg = "Error al navegar con cursor anclado"
              reportErrorForCorrelation(correlationId, msg)
              onOutcome?.invoke(
                ActionDispatchOutcome(
                  action = DeviceAction.TOUCH_SWIPE_LEFT,
                  state = ActionLifecycleState.REJECTED,
                  errorMessage = msg,
                  correlationId = correlationId,
                )
              )
            }
          }
      }
    if (!posted && (phase == WandDragPhase.START || phase == WandDragPhase.END)) {
      val msg = "No se pudo encolar navegación con cursor"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = DeviceAction.TOUCH_SWIPE_LEFT,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return posted
  }

  fun executeAction(
    action: DeviceAction,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean {
    val correlationId = nextCorrelationId()
    val enqueuedElapsedMs = SystemClock.elapsedRealtime()
    if (Looper.myLooper() == Looper.getMainLooper()) {
      return executeActionOnMain(action, correlationId, enqueuedElapsedMs, onOutcome)
    }
    onOutcome?.invoke(
      ActionDispatchOutcome(
        action = action,
        state = ActionLifecycleState.QUEUED,
        correlationId = correlationId,
      )
    )
    val posted =
      mainHandler.post {
        runCatching { executeActionOnMain(action, correlationId, enqueuedElapsedMs, onOutcome) }
          .onFailure { err ->
            Log.w(TAG, "Failed executing accessibility action $action", err)
            val msg = "Error al ejecutar acción del sistema"
            reportErrorForCorrelation(correlationId, msg)
            onOutcome?.invoke(
              ActionDispatchOutcome(
                action = action,
                state = ActionLifecycleState.REJECTED,
                errorMessage = msg,
                correlationId = correlationId,
              )
            )
          }
      }
    if (!posted) {
      val msg = "No se pudo encolar la acción del sistema"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return posted
  }

  private fun executeActionOnMain(
    action: DeviceAction,
    correlationId: Long,
    enqueuedElapsedMs: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)?,
  ): Boolean {
    if (SystemClock.elapsedRealtime() - enqueuedElapsedMs > ACTION_MAX_QUEUE_AGE_MS) {
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.REJECTED,
          errorMessage = "Acción descartada por retraso en cola",
          correlationId = correlationId,
        )
      )
      return false
    }
    return when (action) {
      DeviceAction.GLOBAL_BACK ->
        dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_BACK, correlationId, onOutcome)
      DeviceAction.GLOBAL_HOME ->
        dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_HOME, correlationId, onOutcome)
      DeviceAction.GLOBAL_RECENTS ->
        dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_RECENTS, correlationId, onOutcome)
      DeviceAction.GLOBAL_NOTIFICATIONS ->
        dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, correlationId, onOutcome)
      DeviceAction.GLOBAL_QUICK_SETTINGS ->
        dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS, correlationId, onOutcome)
      DeviceAction.GLOBAL_LOCK_SCREEN ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, correlationId, onOutcome)
        } else {
          rejectAction(action, "Bloquear pantalla requiere Android 9+", correlationId, onOutcome)
        }
      DeviceAction.GLOBAL_SCREENSHOT ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
          dispatchGlobalAction(action, AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, correlationId, onOutcome)
        } else {
          rejectAction(action, "Captura de pantalla requiere Android 9+", correlationId, onOutcome)
        }
      DeviceAction.TOUCH_SWIPE_LEFT ->
        dispatchSwipe(SwipeDirection.RIGHT_TO_LEFT, action = action, correlationId = correlationId, onOutcome = onOutcome)
      DeviceAction.TOUCH_SWIPE_RIGHT ->
        dispatchSwipe(SwipeDirection.LEFT_TO_RIGHT, action = action, correlationId = correlationId, onOutcome = onOutcome)
      DeviceAction.TOUCH_SCROLL_DOWN ->
        dispatchSwipe(SwipeDirection.UP_TO_SCROLL_DOWN, action = action, correlationId = correlationId, onOutcome = onOutcome)
      DeviceAction.TOUCH_SCROLL_UP ->
        dispatchSwipe(SwipeDirection.DOWN_TO_SCROLL_UP, action = action, correlationId = correlationId, onOutcome = onOutcome)
      DeviceAction.TOUCH_CENTER_TAP -> dispatchCenterTap(action, correlationId, onOutcome)
      else -> rejectAction(action, "Acción no soportada por accesibilidad", correlationId, onOutcome)
    }
  }

  private fun dispatchGlobalAction(
    action: DeviceAction,
    globalActionId: Int,
    correlationId: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)?,
  ): Boolean {
    val ok = runCatching { performGlobalActionDelegate(globalActionId) }.getOrDefault(false)
    if (ok) {
      clearErrorIfOwnedOrCompleted(correlationId, forceClear = true)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.ACCEPTED,
          correlationId = correlationId,
        )
      )
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.COMPLETED,
          correlationId = correlationId,
        )
      )
    } else {
      val msg = "Acción rechazada por el sistema"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return ok
  }

  private fun rejectAction(
    action: DeviceAction,
    message: String,
    correlationId: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)?,
  ): Boolean {
    reportErrorForCorrelation(correlationId, message)
    onOutcome?.invoke(
      ActionDispatchOutcome(
        action = action,
        state = ActionLifecycleState.REJECTED,
        errorMessage = message,
        correlationId = correlationId,
      )
    )
    return false
  }

  private fun dispatchWandDragOnMain(
    phase: WandDragPhase,
    @Suppress("UNUSED_PARAMETER") normX: Float,
    @Suppress("UNUSED_PARAMETER") normY: Float,
    deltaX: Float,
    deltaY: Float,
    correlationId: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)?,
  ): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    if (phase == WandDragPhase.CANCEL) {
      return cancelAnchorSessionOnMain(correlationId = correlationId, onOutcome = onOutcome)
    }
    val interactive = runCatching { isInteractiveHost() }.getOrDefault(true)
    if (!isConnectedHost() || !interactive) {
      val activeCorr = activeDragCorrelationId.takeIf { it > 0L } ?: correlationId
      clearActiveDragStateOnMain()
      if (phase == WandDragPhase.START || phase == WandDragPhase.END) {
        onOutcome?.invoke(
          ActionDispatchOutcome(
            action = DeviceAction.TOUCH_SWIPE_LEFT,
            state = ActionLifecycleState.CANCELLED,
            errorMessage = "Control de accesibilidad no disponible",
            correlationId = activeCorr,
          )
        )
      }
      return false
    }

    when (phase) {
      WandDragPhase.CANCEL -> return cancelAnchorSessionOnMain(correlationId, onOutcome)
      WandDragPhase.START -> {
        clearActiveDragStateOnMain()
        activeDragCorrelationId = correlationId
        anchorSessionActive = true
        clearErrorIfOwnedOrCompleted(correlationId)
        onOutcome?.invoke(
          ActionDispatchOutcome(
            action = DeviceAction.TOUCH_SWIPE_LEFT,
            state = ActionLifecycleState.ACCEPTED,
            correlationId = correlationId,
          )
        )
        return true
      }

      WandDragPhase.MOVE -> {
        if (!anchorSessionActive) return false
        if (horizontalSwitchFired || anchorSwipeInFlight) {
          return true
        }
        val step =
          WandDragPhysics.planAnchorNavigation(
            deltaX = deltaX,
            deltaY = deltaY,
            dispatchedScrollY = anchorDispatchedScrollY,
            horizontalSwitchFired = horizontalSwitchFired,
          )
        when (step.kind) {
          WandDragPhysics.AnchorNavigationKind.NONE -> return true
          WandDragPhysics.AnchorNavigationKind.SWITCH_NEXT_RIGHT_TO_LEFT -> {
            horizontalSwitchFired = true
            return dispatchAnchorHorizontalSwipeOnMain(SwipeDirection.RIGHT_TO_LEFT)
          }
          WandDragPhysics.AnchorNavigationKind.SWITCH_PREV_LEFT_TO_RIGHT -> {
            horizontalSwitchFired = true
            return dispatchAnchorHorizontalSwipeOnMain(SwipeDirection.LEFT_TO_RIGHT)
          }
          WandDragPhysics.AnchorNavigationKind.SCROLL_STEP -> {
            val dispatched = dispatchAnchorScrollStepOnMain(step.strokeShiftNormY)
            if (dispatched) {
              anchorDispatchedScrollY += step.consumedDeltaY
            }
            return dispatched
          }
        }
      }

      WandDragPhase.END -> {
        if (!anchorSessionActive) {
          clearActiveDragStateOnMain()
          val msg = "Anclaje finalizado sin sesión activa"
          reportErrorForCorrelation(correlationId, msg)
          onOutcome?.invoke(
            ActionDispatchOutcome(
              action = DeviceAction.TOUCH_SWIPE_LEFT,
              state = ActionLifecycleState.REJECTED,
              errorMessage = msg,
              correlationId = correlationId,
            )
          )
          return false
        }
        val activeCorr = activeDragCorrelationId.takeIf { it > 0L } ?: correlationId
        clearActiveDragStateOnMain()
        clearErrorIfOwnedOrCompleted(activeCorr, forceClear = true)
        onOutcome?.invoke(
          ActionDispatchOutcome(
            action = DeviceAction.TOUCH_SWIPE_LEFT,
            state = ActionLifecycleState.COMPLETED,
            correlationId = activeCorr,
          )
        )
        return true
      }
    }
  }

  private fun dispatchAnchorHorizontalSwipeOnMain(direction: SwipeDirection): Boolean {
    val generation = dragGeneration
    val bounds = screenBoundsProvider()
    val safeBounds = safeInteractiveBoundsProvider(bounds)
    val safeW = safeBounds.width().toFloat().coerceAtLeast(240f)
    val safeH = safeBounds.height().toFloat().coerceAtLeast(240f)
    val cy = safeBounds.top + safeH * 0.5f
    val path = Path()
    when (direction) {
      SwipeDirection.RIGHT_TO_LEFT -> {
        path.moveTo(safeBounds.left + safeW * 0.80f, cy)
        path.lineTo(safeBounds.left + safeW * 0.20f, cy)
      }
      SwipeDirection.LEFT_TO_RIGHT -> {
        path.moveTo(safeBounds.left + safeW * 0.20f, cy)
        path.lineTo(safeBounds.left + safeW * 0.80f, cy)
      }
      else -> return false
    }
    anchorSwipeInFlight = true
    val stroke =
      GestureDescription.StrokeDescription(path, 0L, WandDragPhysics.ANCHOR_SWITCH_SWIPE_DURATION_MS)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    val accepted =
      runCatching {
          dispatchGestureDelegate(
            gesture,
            buildAnchorStrokeCallback(generation),
            mainHandler,
          )
        }
        .getOrDefault(false)
    if (!accepted) {
      anchorSwipeInFlight = false
    }
    return accepted
  }

  private fun dispatchAnchorScrollStepOnMain(strokeShiftNormY: Float): Boolean {
    val generation = dragGeneration
    val bounds = screenBoundsProvider()
    val safeBounds = safeInteractiveBoundsProvider(bounds)
    val safeW = safeBounds.width().toFloat().coerceAtLeast(240f)
    val safeH = safeBounds.height().toFloat().coerceAtLeast(240f)
    val bandX = safeBounds.left + safeW * 0.52f
    val halfTravel =
      (safeH * abs(strokeShiftNormY) * 0.5f).coerceIn(safeH * 0.04f, safeH * 0.24f)
    val dirSign = if (strokeShiftNormY >= 0f) 1f else -1f
    val centerY = safeBounds.top + safeH * 0.5f
    val minSafeY = safeBounds.top + safeH * 0.14f
    val maxSafeY = safeBounds.bottom - safeH * 0.14f
    val startY = (centerY - dirSign * halfTravel).coerceIn(minSafeY, maxSafeY)
    val endY = (centerY + dirSign * halfTravel).coerceIn(minSafeY, maxSafeY)
    if (abs(endY - startY) < 4f) return false

    val path =
      Path().apply {
        moveTo(bandX, startY)
        lineTo(bandX, endY)
      }
    anchorSwipeInFlight = true
    val stroke =
      GestureDescription.StrokeDescription(path, 0L, WandDragPhysics.ANCHOR_SCROLL_STROKE_DURATION_MS)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    val accepted =
      runCatching {
          dispatchGestureDelegate(
            gesture,
            buildAnchorStrokeCallback(generation),
            mainHandler,
          )
        }
        .getOrDefault(false)
    if (!accepted) {
      anchorSwipeInFlight = false
    }
    return accepted
  }

  private fun buildAnchorStrokeCallback(
    generation: Long,
  ): AccessibilityService.GestureResultCallback =
    object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        if (generation == dragGeneration) {
          anchorSwipeInFlight = false
        }
      }

      override fun onCancelled(gestureDescription: GestureDescription?) {
        if (generation == dragGeneration) {
          anchorSwipeInFlight = false
        }
      }
    }

  private fun buildGestureCallback(
    action: DeviceAction,
    correlationId: Long,
    isWandTap: Boolean = false,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): AccessibilityService.GestureResultCallback =
    object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        if (isWandTap) {
          tapInFlight = false
        }
        clearErrorIfOwnedOrCompleted(correlationId, forceClear = true)
        onOutcome?.invoke(
          ActionDispatchOutcome(
            action = action,
            state = ActionLifecycleState.COMPLETED,
            correlationId = correlationId,
          )
        )
      }

      override fun onCancelled(gestureDescription: GestureDescription?) {
        if (isWandTap) {
          tapInFlight = false
        }
        val msg = "Gesto táctil cancelado por el sistema o pantalla bloqueada"
        reportErrorForCorrelation(correlationId, msg)
        Log.w(TAG, "dispatchGesture cancelled by system for $action")
        onOutcome?.invoke(
          ActionDispatchOutcome(
            action = action,
            state = ActionLifecycleState.CANCELLED,
            errorMessage = msg,
            correlationId = correlationId,
          )
        )
      }
    }

  private fun dispatchSwipe(
    direction: SwipeDirection,
    durationMs: Long = 280L,
    targetPy: Float? = null,
    action: DeviceAction = DeviceAction.TOUCH_SWIPE_LEFT,
    correlationId: Long = nextCorrelationId(),
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean {
    val bounds = screenBoundsProvider()
    val safeBounds = safeInteractiveBoundsProvider(bounds)
    val safeW = safeBounds.width().toFloat().coerceAtLeast(240f)
    val safeH = safeBounds.height().toFloat().coerceAtLeast(240f)
    val cx = safeBounds.left + safeW * 0.5f
    val cy =
      if (targetPy != null && targetPy.isFinite()) {
        targetPy.coerceIn(safeBounds.top + safeH * 0.08f, safeBounds.bottom - safeH * 0.08f)
      } else {
        safeBounds.top + safeH * 0.5f
      }

    val path = Path()
    when (direction) {
      SwipeDirection.UP_TO_SCROLL_DOWN -> {
        path.moveTo(cx, safeBounds.top + safeH * 0.74f)
        path.lineTo(cx, safeBounds.top + safeH * 0.26f)
      }
      SwipeDirection.DOWN_TO_SCROLL_UP -> {
        path.moveTo(cx, safeBounds.top + safeH * 0.28f)
        path.lineTo(cx, safeBounds.top + safeH * 0.76f)
      }
      SwipeDirection.RIGHT_TO_LEFT -> {
        path.moveTo(safeBounds.left + safeW * 0.80f, cy)
        path.lineTo(safeBounds.left + safeW * 0.20f, cy)
      }
      SwipeDirection.LEFT_TO_RIGHT -> {
        path.moveTo(safeBounds.left + safeW * 0.20f, cy)
        path.lineTo(safeBounds.left + safeW * 0.80f, cy)
      }
    }

    val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    val accepted =
      runCatching {
          dispatchGestureDelegate(
            gesture,
            buildGestureCallback(action = action, correlationId = correlationId, onOutcome = onOutcome),
            mainHandler,
          )
        }
        .getOrDefault(false)
    if (accepted) {
      clearErrorIfOwnedOrCompleted(correlationId)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.ACCEPTED,
          correlationId = correlationId,
        )
      )
    } else {
      val msg = "Gesto táctil rechazado por el sistema"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return accepted
  }

  private fun dispatchCenterTap(
    action: DeviceAction,
    correlationId: Long,
    onOutcome: ((ActionDispatchOutcome) -> Unit)? = null,
  ): Boolean {
    val bounds = screenBoundsProvider()
    val cx = bounds.left + bounds.width().toFloat().coerceAtLeast(320f) * 0.5f
    val cy = bounds.top + bounds.height().toFloat().coerceAtLeast(480f) * 0.5f
    val path = Path().apply { moveTo(cx, cy) }
    val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
    val gesture = GestureDescription.Builder().addStroke(stroke).build()
    val accepted =
      runCatching {
          dispatchGestureDelegate(
            gesture,
            buildGestureCallback(action = action, correlationId = correlationId, onOutcome = onOutcome),
            mainHandler,
          )
        }
        .getOrDefault(false)
    if (accepted) {
      clearErrorIfOwnedOrCompleted(correlationId)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.ACCEPTED,
          correlationId = correlationId,
        )
      )
    } else {
      val msg = "Toque central rechazado por el sistema"
      reportErrorForCorrelation(correlationId, msg)
      onOutcome?.invoke(
        ActionDispatchOutcome(
          action = action,
          state = ActionLifecycleState.REJECTED,
          errorMessage = msg,
          correlationId = correlationId,
        )
      )
    }
    return accepted
  }
}
