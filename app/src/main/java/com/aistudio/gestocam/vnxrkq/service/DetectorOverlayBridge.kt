package com.aistudio.gestocam.vnxrkq.service

import android.content.Context
import android.os.SystemClock
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.NormalizedPoint
import com.aistudio.gestocam.vnxrkq.model.PipelineStage
import com.aistudio.gestocam.vnxrkq.vision.RawGestureDetection
import com.aistudio.gestocam.vnxrkq.vision.WandCursorUpdate
import com.aistudio.gestocam.vnxrkq.vision.WandDragEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal object DetectorOverlayBridge {
  private val _inAppCursorState = MutableStateFlow(WandCursorUpdate())
  val inAppCursorState: StateFlow<WandCursorUpdate> = _inAppCursorState.asStateFlow()

  fun hideWandOverlay() {
    _inAppCursorState.value = WandCursorUpdate()
    GestureControlAccessibilityService.instance?.updateWandCursor(
      visible = false,
      normX = 0.5f,
      normY = 0.5f,
      isClickLocked = false,
      actionProgress = 0f,
      isDragging = false,
    )
  }

  fun syncWandOverlayDirect(
    cursor: WandCursorUpdate,
    isDetectorActive: Boolean,
    sessionState: DetectorSessionState,
  ) {
    val showCursor =
      cursor.visible &&
        isDetectorActive &&
        sessionState is DetectorSessionState.Active
    _inAppCursorState.value =
      if (showCursor) cursor else cursor.copy(visible = false)
    GestureControlAccessibilityService.instance?.updateWandCursor(
      visible = showCursor,
      normX = cursor.normX,
      normY = cursor.normY,
      isClickLocked = cursor.isClickLocked,
      actionProgress = cursor.actionProgress,
      isDragging = cursor.isDragging,
      sourceTimestampMs = cursor.sourceTimestampMs,
    )
  }

  fun syncWandOverlayWithTelemetry(
    telemetry: DetectorTelemetry,
    isDetectorActive: Boolean,
    sessionState: DetectorSessionState,
  ) {
    val pos = telemetry.pointerPosition
    val showCursor =
      pos != null &&
        isDetectorActive &&
        !telemetry.isUserSoftPaused &&
        telemetry.pipelineStage != PipelineStage.SLEEP_SCREEN_OFF &&
        sessionState is DetectorSessionState.Active
    val sourceTs =
      telemetry.lastHandSeenElapsedMs.takeIf { it > 0L } ?: SystemClock.elapsedRealtime()
    _inAppCursorState.value =
      WandCursorUpdate(
        visible = showCursor,
        normX = pos?.x ?: 0.5f,
        normY = pos?.y ?: 0.5f,
        isClickLocked = telemetry.isWandClickLocked,
        isDragging = telemetry.isPointerDragging,
        actionProgress = telemetry.wandActionProgress,
        sourceTimestampMs = sourceTs,
      )
    GestureControlAccessibilityService.instance?.updateWandCursor(
      visible = showCursor,
      normX = pos?.x ?: 0.5f,
      normY = pos?.y ?: 0.5f,
      isClickLocked = telemetry.isWandClickLocked,
      actionProgress = telemetry.wandActionProgress,
      isDragging = telemetry.isPointerDragging,
      sourceTimestampMs = sourceTs,
    )
  }

  fun handleWandClick(context: Context, point: NormalizedPoint, hapticEnabled: Boolean) {
    DeviceActionExecutor.executeWandTap(
      context = context,
      normX = point.x,
      normY = point.y,
      hapticEnabled = hapticEnabled,
    )
  }

  fun handleWandDrag(context: Context, drag: WandDragEvent, hapticEnabled: Boolean) {
    DeviceActionExecutor.executeWandDrag(
      context = context,
      phase = drag.phase,
      normX = drag.position.x,
      normY = drag.position.y,
      hapticEnabled = hapticEnabled,
      deltaX = drag.deltaX,
      deltaY = drag.deltaY,
    )
  }

  fun handleGestureDetection(
    context: Context,
    detection: RawGestureDetection,
    action: DeviceAction,
    hapticEnabled: Boolean,
  ) {
    if (action == DeviceAction.NONE) return
    DeviceActionExecutor.execute(
      context = context,
      gesture = detection.gesture,
      gestureLabel = action.displayName,
      action = action,
      source = detection.source,
      confidence = detection.confidence,
      hapticEnabled = hapticEnabled,
    )
  }
}
