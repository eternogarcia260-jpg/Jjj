package com.aistudio.gestocam.vnxrkq.control

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import androidx.annotation.VisibleForTesting
import com.aistudio.gestocam.vnxrkq.model.ActionDispatchOutcome
import com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState
import com.aistudio.gestocam.vnxrkq.model.AppProfile
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureEvent
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService
import com.aistudio.gestocam.vnxrkq.vision.WandDragPhase
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

object DeviceActionExecutor {
  private val eventIdCounter = AtomicLong(1L)
  private val lastActionElapsedMs = AtomicLong(0L)
  private const val MAX_HEADLESS_EVENT_BUFFER = 16
  private val bufferedEventsLock = Any()
  private val bufferedHeadlessEvents = ArrayDeque<GestureEvent>(MAX_HEADLESS_EVENT_BUFFER)

  fun lastActionExecutedElapsedMs(): Long = lastActionElapsedMs.get()

  private fun markActionTimestamp() {
    lastActionElapsedMs.set(SystemClock.elapsedRealtime())
  }

  private val _events =
    MutableSharedFlow<GestureEvent>(
      extraBufferCapacity = 64,
      onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
  val events: SharedFlow<GestureEvent> = _events.asSharedFlow()

  private fun emitEvent(event: GestureEvent) {
    synchronized(bufferedEventsLock) {
      if (_events.subscriptionCount.value == 0) {
        while (bufferedHeadlessEvents.size >= MAX_HEADLESS_EVENT_BUFFER) {
          bufferedHeadlessEvents.removeFirst()
        }
        bufferedHeadlessEvents.addLast(event)
      }
      _events.tryEmit(event)
    }
  }

  fun drainBufferedEvents(): List<GestureEvent> =
    synchronized(bufferedEventsLock) {
      if (bufferedHeadlessEvents.isEmpty()) {
        emptyList()
      } else {
        bufferedHeadlessEvents.toList().also { bufferedHeadlessEvents.clear() }
      }
    }

  @VisibleForTesting
  internal fun clearBufferedEventsForTest() {
    synchronized(bufferedEventsLock) {
      bufferedHeadlessEvents.clear()
    }
  }

  fun execute(
    context: Context,
    gesture: GestureType?,
    gestureLabel: String = gesture?.displayName ?: "Gesto",
    action: DeviceAction,
    source: DetectionSource,
    confidence: Float,
    hapticEnabled: Boolean,
  ): GestureEvent {
    if (action.requiresAccessibility &&
      action != DeviceAction.NONE &&
      action != DeviceAction.TOGGLE_DETECTOR_PAUSE
    ) {
      val service = GestureControlAccessibilityService.instance
      if (service == null) {
        val event =
          GestureEvent(
            id = eventIdCounter.getAndIncrement(),
            gestureLabel = gestureLabel,
            gestureType = gesture,
            action = action,
            source = source,
            confidence = confidence,
            timestampMs = System.currentTimeMillis(),
            executedGlobally = false,
            statusMessage = "Activa el permiso para controlar otras apps",
            activeProfile = AppProfile.GENERAL,
            lifecycleState = ActionLifecycleState.REJECTED,
          )
        emitEvent(event)
        return event
      }

      val appContext = context.applicationContext
      val acceptedOnce = AtomicBoolean(false)
      val hapticOnce = AtomicBoolean(false)
      val terminalOnce = AtomicBoolean(false)
      val syncResolvedEvent = AtomicReference<GestureEvent?>(null)
      val observedCorrelationId = AtomicLong(0L)
      val isCallerMain = Looper.myLooper() == Looper.getMainLooper()

      val dispatchedOrQueued =
        service.executeAction(action) { outcome: ActionDispatchOutcome ->
          if (outcome.correlationId > 0L) {
            observedCorrelationId.compareAndSet(0L, outcome.correlationId)
          }
          val corrId = outcome.correlationId.takeIf { it > 0L } ?: observedCorrelationId.get()
          when (outcome.state) {
            ActionLifecycleState.QUEUED -> Unit
            ActionLifecycleState.ACCEPTED -> {
              if (acceptedOnce.compareAndSet(false, true)) {
                markActionTimestamp()
                if (hapticEnabled && hapticOnce.compareAndSet(false, true)) {
                  triggerHaptic(appContext)
                }
                val acceptedEvent =
                  GestureEvent(
                    id = eventIdCounter.getAndIncrement(),
                    gestureLabel = gestureLabel,
                    gestureType = gesture,
                    action = action,
                    source = source,
                    confidence = confidence,
                    timestampMs = System.currentTimeMillis(),
                    executedGlobally = false,
                    statusMessage = action.displayName,
                    activeProfile = AppProfile.GENERAL,
                    lifecycleState = ActionLifecycleState.ACCEPTED,
                    correlationId = corrId,
                  )
                if (isCallerMain) {
                  syncResolvedEvent.compareAndSet(null, acceptedEvent)
                }
                emitEvent(acceptedEvent)
              }
            }
            ActionLifecycleState.COMPLETED -> {
              if (terminalOnce.compareAndSet(false, true)) {
                if (hapticEnabled && hapticOnce.compareAndSet(false, true)) {
                  triggerHaptic(appContext)
                }
                val completedEvent =
                  GestureEvent(
                    id = eventIdCounter.getAndIncrement(),
                    gestureLabel = gestureLabel,
                    gestureType = gesture,
                    action = action,
                    source = source,
                    confidence = confidence,
                    timestampMs = System.currentTimeMillis(),
                    executedGlobally = true,
                    statusMessage = action.displayName,
                    activeProfile = AppProfile.GENERAL,
                    lifecycleState = ActionLifecycleState.COMPLETED,
                    correlationId = corrId,
                  )
                if (isCallerMain) {
                  syncResolvedEvent.set(completedEvent)
                }
                emitEvent(completedEvent)
              }
            }
            ActionLifecycleState.REJECTED,
            ActionLifecycleState.CANCELLED -> {
              if (terminalOnce.compareAndSet(false, true)) {
                val failedEvent =
                  GestureEvent(
                    id = eventIdCounter.getAndIncrement(),
                    gestureLabel = gestureLabel,
                    gestureType = gesture,
                    action = action,
                    source = source,
                    confidence = confidence,
                    timestampMs = System.currentTimeMillis(),
                    executedGlobally = false,
                    statusMessage = outcome.errorMessage ?: "Acción rechazada por el sistema",
                    activeProfile = AppProfile.GENERAL,
                    lifecycleState = outcome.state,
                    correlationId = corrId,
                  )
                if (isCallerMain) {
                  syncResolvedEvent.set(failedEvent)
                }
                emitEvent(failedEvent)
              }
            }
          }
        }

      syncResolvedEvent.get()?.let { return it }
      return GestureEvent(
        id = eventIdCounter.getAndIncrement(),
        gestureLabel = gestureLabel,
        gestureType = gesture,
        action = action,
        source = source,
        confidence = confidence,
        timestampMs = System.currentTimeMillis(),
        executedGlobally = false,
        statusMessage =
          if (dispatchedOrQueued) {
            "Encolado: ${action.displayName}"
          } else {
            "No se pudo encolar la acción"
          },
        activeProfile = AppProfile.GENERAL,
        lifecycleState =
          if (dispatchedOrQueued) {
            ActionLifecycleState.QUEUED
          } else {
            ActionLifecycleState.REJECTED
          },
        correlationId = observedCorrelationId.get(),
      )
    }

    val (executedGlobally, statusMsg) =
      when (action) {
        DeviceAction.NONE -> false to "Sin acción asignada"
        DeviceAction.MEDIA_PLAY_PAUSE -> {
          val ok = dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
          ok to if (ok) "Vídeo pausado o reanudado" else "No se pudo enviar evento multimedia"
        }
        DeviceAction.MEDIA_NEXT -> {
          val ok = dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_NEXT)
          ok to if (ok) "Multimedia: Siguiente" else "No se pudo enviar evento multimedia"
        }
        DeviceAction.MEDIA_PREVIOUS -> {
          val ok = dispatchMediaKey(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
          ok to if (ok) "Multimedia: Anterior" else "No se pudo enviar evento multimedia"
        }
        DeviceAction.VOLUME_UP -> {
          val ok = adjustVolume(context, AudioManager.ADJUST_RAISE)
          ok to if (ok) "Volumen +1" else "No se pudo ajustar el volumen"
        }
        DeviceAction.VOLUME_DOWN -> {
          val ok = adjustVolume(context, AudioManager.ADJUST_LOWER)
          ok to if (ok) "Volumen -1" else "No se pudo ajustar el volumen"
        }
        DeviceAction.VOLUME_MUTE -> {
          val ok = adjustVolume(context, AudioManager.ADJUST_TOGGLE_MUTE)
          ok to if (ok) "Audio silenciado / restaurado" else "No se pudo silenciar el volumen"
        }
        DeviceAction.TOGGLE_DETECTOR_PAUSE -> true to "Estado de pausa alternado"
        else -> false to "Acción no soportada"
      }

    if (executedGlobally) {
      markActionTimestamp()
    }
    if (hapticEnabled && executedGlobally) {
      triggerHaptic(context)
    }

    val eventId = eventIdCounter.getAndIncrement()
    val event =
      GestureEvent(
        id = eventId,
        gestureLabel = gestureLabel,
        gestureType = gesture,
        action = action,
        source = source,
        confidence = confidence,
        timestampMs = System.currentTimeMillis(),
        executedGlobally = executedGlobally,
        statusMessage = statusMsg,
        activeProfile = AppProfile.GENERAL,
        lifecycleState =
          if (executedGlobally) ActionLifecycleState.COMPLETED else ActionLifecycleState.REJECTED,
        correlationId = eventId,
      )
    emitEvent(event)
    return event
  }

  fun executeLaunchApp(
    context: Context,
    appLabel: String,
    launchIntent: Intent,
    confidence: Float,
    hapticEnabled: Boolean,
    gestureLabel: String = "Abrir $appLabel",
  ): GestureEvent {
    val appContext = context.applicationContext
    val a11yService = GestureControlAccessibilityService.instance
    val launched =
      if (a11yService != null && a11yService.launchAppIntent(launchIntent)) {
        true
      } else {
        val fallbackIntent =
          Intent(launchIntent).apply {
            addFlags(
              Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            )
          }
        runCatching {
          appContext.startActivity(fallbackIntent)
          true
        }.getOrDefault(false)
      }

    if (launched) {
      markActionTimestamp()
      if (hapticEnabled) {
        triggerHaptic(appContext)
      }
    }

    val eventId = eventIdCounter.getAndIncrement()
    val event =
      GestureEvent(
        id = eventId,
        gestureLabel = gestureLabel,
        gestureType = null,
        action = DeviceAction.LAUNCH_APP,
        source = DetectionSource.VOSK_VOICE,
        confidence = confidence,
        timestampMs = System.currentTimeMillis(),
        executedGlobally = launched,
        statusMessage =
          if (launched) {
            "Abriendo $appLabel"
          } else {
            "Activa Accesibilidad para abrir apps desde segundo plano"
          },
        activeProfile = AppProfile.GENERAL,
        countsTowardSandboxNav = false,
        lifecycleState =
          if (launched) ActionLifecycleState.COMPLETED else ActionLifecycleState.REJECTED,
        correlationId = eventId,
      )
    emitEvent(event)
    return event
  }

  fun executeWandTap(
    context: Context,
    normX: Float,
    normY: Float,
    hapticEnabled: Boolean,
  ): GestureEvent {
    val service = GestureControlAccessibilityService.instance
    if (service == null) {
      val event =
        GestureEvent(
          id = eventIdCounter.getAndIncrement(),
          gestureLabel = "Clic con puntero",
          gestureType = null,
          action = DeviceAction.TOUCH_CENTER_TAP,
          source = DetectionSource.MEDIAPIPE_21,
          confidence = 0.98f,
          timestampMs = System.currentTimeMillis(),
          executedGlobally = false,
          statusMessage = "Activa el permiso para controlar otras apps",
          activeProfile = AppProfile.GENERAL,
          countsTowardSandboxNav = false,
          lifecycleState = ActionLifecycleState.REJECTED,
        )
      emitEvent(event)
      return event
    }

    val appContext = context.applicationContext
    val acceptedOnce = AtomicBoolean(false)
    val hapticOnce = AtomicBoolean(false)
    val terminalOnce = AtomicBoolean(false)
    val syncResolvedEvent = AtomicReference<GestureEvent?>(null)
    val observedCorrelationId = AtomicLong(0L)
    val isCallerMain = Looper.myLooper() == Looper.getMainLooper()

    val dispatchedOrQueued =
      service.dispatchWandTap(normX, normY) { outcome ->
        if (outcome.correlationId > 0L) {
          observedCorrelationId.compareAndSet(0L, outcome.correlationId)
        }
        val corrId = outcome.correlationId.takeIf { it > 0L } ?: observedCorrelationId.get()
        when (outcome.state) {
          ActionLifecycleState.QUEUED -> Unit
          ActionLifecycleState.ACCEPTED -> {
            if (acceptedOnce.compareAndSet(false, true)) {
              if (hapticEnabled && hapticOnce.compareAndSet(false, true)) {
                triggerHaptic(appContext)
              }
              val acceptedEvent =
                GestureEvent(
                  id = eventIdCounter.getAndIncrement(),
                  gestureLabel = "Clic con puntero",
                  gestureType = null,
                  action = DeviceAction.TOUCH_CENTER_TAP,
                  source = DetectionSource.MEDIAPIPE_21,
                  confidence = 0.98f,
                  timestampMs = System.currentTimeMillis(),
                  executedGlobally = false,
                  statusMessage = "Clic con puntero",
                  activeProfile = AppProfile.GENERAL,
                  countsTowardSandboxNav = false,
                  lifecycleState = ActionLifecycleState.ACCEPTED,
                  correlationId = corrId,
                )
              if (isCallerMain) {
                syncResolvedEvent.compareAndSet(null, acceptedEvent)
              }
              emitEvent(acceptedEvent)
            }
          }
          ActionLifecycleState.COMPLETED -> {
            if (terminalOnce.compareAndSet(false, true)) {
              if (hapticEnabled && hapticOnce.compareAndSet(false, true)) {
                triggerHaptic(appContext)
              }
              val completedEvent =
                GestureEvent(
                  id = eventIdCounter.getAndIncrement(),
                  gestureLabel = "Clic con puntero",
                  gestureType = null,
                  action = DeviceAction.TOUCH_CENTER_TAP,
                  source = DetectionSource.MEDIAPIPE_21,
                  confidence = 0.98f,
                  timestampMs = System.currentTimeMillis(),
                  executedGlobally = true,
                  statusMessage = "Clic con puntero",
                  activeProfile = AppProfile.GENERAL,
                  countsTowardSandboxNav = false,
                  lifecycleState = ActionLifecycleState.COMPLETED,
                  correlationId = corrId,
                )
              if (isCallerMain) {
                syncResolvedEvent.set(completedEvent)
              }
              emitEvent(completedEvent)
            }
          }
          ActionLifecycleState.REJECTED,
          ActionLifecycleState.CANCELLED -> {
            if (terminalOnce.compareAndSet(false, true)) {
              val failedEvent =
                GestureEvent(
                  id = eventIdCounter.getAndIncrement(),
                  gestureLabel = "Clic con puntero",
                  gestureType = null,
                  action = DeviceAction.TOUCH_CENTER_TAP,
                  source = DetectionSource.MEDIAPIPE_21,
                  confidence = 0.98f,
                  timestampMs = System.currentTimeMillis(),
                  executedGlobally = false,
                  statusMessage = outcome.errorMessage ?: "Toque rechazado por el sistema",
                  activeProfile = AppProfile.GENERAL,
                  countsTowardSandboxNav = false,
                  lifecycleState = outcome.state,
                  correlationId = corrId,
                )
              if (isCallerMain) {
                syncResolvedEvent.set(failedEvent)
              }
              emitEvent(failedEvent)
            }
          }
        }
      }

    syncResolvedEvent.get()?.let { return it }
    return GestureEvent(
      id = eventIdCounter.getAndIncrement(),
      gestureLabel = "Clic con puntero",
      gestureType = null,
      action = DeviceAction.TOUCH_CENTER_TAP,
      source = DetectionSource.MEDIAPIPE_21,
      confidence = 0.98f,
      timestampMs = System.currentTimeMillis(),
      executedGlobally = false,
      statusMessage =
        if (dispatchedOrQueued) "Encolado: Clic con puntero" else "Toque rechazado por el sistema",
      activeProfile = AppProfile.GENERAL,
      countsTowardSandboxNav = false,
      lifecycleState =
        if (dispatchedOrQueued) ActionLifecycleState.QUEUED else ActionLifecycleState.REJECTED,
      correlationId = observedCorrelationId.get(),
    )
  }

  fun cancelWandDrag() {
    GestureControlAccessibilityService.instance?.cancelWandDrag()
  }

  fun executeWandDrag(
    context: Context,
    phase: WandDragPhase,
    normX: Float,
    normY: Float,
    hapticEnabled: Boolean,
    deltaX: Float = 0f,
    deltaY: Float = 0f,
  ): Boolean {
    val service = GestureControlAccessibilityService.instance ?: return false
    val appContext = context.applicationContext
    val acceptedOnce = AtomicBoolean(false)
    val hapticOnce = AtomicBoolean(false)
    val terminalOnce = AtomicBoolean(false)
    return service.dispatchWandDrag(phase, normX, normY, deltaX, deltaY) { outcome ->
      when (outcome.state) {
        ActionLifecycleState.QUEUED -> Unit
        ActionLifecycleState.ACCEPTED -> {
          if (phase == WandDragPhase.START && acceptedOnce.compareAndSet(false, true)) {
            if (hapticEnabled && hapticOnce.compareAndSet(false, true)) {
              triggerHaptic(appContext)
            }
            emitEvent(
              GestureEvent(
                id = eventIdCounter.getAndIncrement(),
                gestureLabel = "Anclaje de cursor",
                gestureType = null,
                action = DeviceAction.TOUCH_SWIPE_LEFT,
                source = DetectionSource.MEDIAPIPE_21,
                confidence = 0.95f,
                timestampMs = System.currentTimeMillis(),
                executedGlobally = false,
                statusMessage = "Cursor anclado",
                activeProfile = AppProfile.GENERAL,
                countsTowardSandboxNav = false,
                lifecycleState = ActionLifecycleState.ACCEPTED,
                correlationId = outcome.correlationId,
              )
            )
          }
        }
        ActionLifecycleState.COMPLETED -> {
          if (phase == WandDragPhase.END && terminalOnce.compareAndSet(false, true)) {
            if (hapticEnabled && hapticOnce.compareAndSet(false, true)) {
              triggerHaptic(appContext)
            }
            emitEvent(
              GestureEvent(
                id = eventIdCounter.getAndIncrement(),
                gestureLabel = "Anclaje de cursor",
                gestureType = null,
                action = DeviceAction.TOUCH_SWIPE_LEFT,
                source = DetectionSource.MEDIAPIPE_21,
                confidence = 0.95f,
                timestampMs = System.currentTimeMillis(),
                executedGlobally = true,
                statusMessage = "Navegación completada",
                activeProfile = AppProfile.GENERAL,
                countsTowardSandboxNav = false,
                lifecycleState = ActionLifecycleState.COMPLETED,
                correlationId = outcome.correlationId,
              )
            )
          }
        }
        ActionLifecycleState.REJECTED,
        ActionLifecycleState.CANCELLED -> {
          if (terminalOnce.compareAndSet(false, true)) {
            emitEvent(
              GestureEvent(
                id = eventIdCounter.getAndIncrement(),
                gestureLabel = "Anclaje de cursor",
                gestureType = null,
                action = DeviceAction.TOUCH_SWIPE_LEFT,
                source = DetectionSource.MEDIAPIPE_21,
                confidence = 0.95f,
                timestampMs = System.currentTimeMillis(),
                executedGlobally = false,
                statusMessage = outcome.errorMessage ?: "Anclaje rechazado por el sistema",
                activeProfile = AppProfile.GENERAL,
                countsTowardSandboxNav = false,
                lifecycleState = outcome.state,
                correlationId = outcome.correlationId,
              )
            )
          }
        }
      }
    }
  }

  private fun dispatchMediaKey(context: Context, keyCode: Int): Boolean {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
    val downTime = SystemClock.uptimeMillis()
    val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0)
    val upTime = SystemClock.uptimeMillis().coerceAtLeast(downTime)
    val upEvent = KeyEvent(downTime, upTime, KeyEvent.ACTION_UP, keyCode, 0)
    return runCatching {
        audioManager.dispatchMediaKeyEvent(downEvent)
        audioManager.dispatchMediaKeyEvent(upEvent)
        true
      }
      .getOrDefault(false)
  }

  private fun adjustVolume(context: Context, direction: Int): Boolean {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
    return runCatching {
        audioManager.adjustStreamVolume(
          AudioManager.STREAM_MUSIC,
          direction,
          AudioManager.FLAG_SHOW_UI,
        )
        true
      }
      .getOrDefault(false)
  }

  private fun triggerHaptic(context: Context) {
    val vibrator: Vibrator? =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val manager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
        manager?.defaultVibrator
      } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
      }
    if (vibrator?.hasVibrator() == true) {
      runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
          vibrator.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
          @Suppress("DEPRECATION")
          vibrator.vibrate(45L)
        }
      }
    }
  }
}
