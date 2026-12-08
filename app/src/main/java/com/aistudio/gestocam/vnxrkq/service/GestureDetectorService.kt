package com.aistudio.gestocam.vnxrkq.service

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aistudio.gestocam.vnxrkq.MainActivity
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.model.ActionLifecycleState
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class GestureDetectorService : LifecycleService() {

  companion object {
    const val CHANNEL_ID = "gestocam_detector_channel"
    const val NOTIFICATION_ID = 1042
    const val ACTION_START = "com.aistudio.gestocam.vnxrkq.action.START_DETECTOR"
    const val ACTION_STOP = "com.aistudio.gestocam.vnxrkq.action.STOP_DETECTOR"
    const val ACTION_CYCLE_WAND_MODE = "com.aistudio.gestocam.vnxrkq.action.CYCLE_WAND_MODE"

    fun start(context: Context): Boolean {
      val intent = Intent(context, GestureDetectorService::class.java).apply { action = ACTION_START }
      return try {
        ContextCompat.startForegroundService(context, intent)
        true
      } catch (_: Throwable) {
        false
      }
    }

    fun stop(context: Context) {
      DetectorCoordinator.setBackgroundServiceRunning(false)
      val intent = Intent(context, GestureDetectorService::class.java)
      context.stopService(intent)
    }
  }

  private var screenStateReceiver: BroadcastReceiver? = null
  private var liveNotificationJob: Job? = null
  private var transientErrorClearJob: Job? = null
  private var isCameraSuspendedForScreenOff = false
  @Volatile private var lastNotificationText: String? = null
  @Volatile private var lastNotificationWandMode: WandPointerMode? = null
  @Volatile private var lastTransientErrorText: String? = null
  @Volatile private var lastForegroundServiceTypes: Int = -1

  override fun onCreate() {
    super.onCreate()
    createNotificationChannel()
    DetectorCoordinator.ensureInitialized(this)
    registerScreenStateReceiver()
    observeLiveNotificationState()
  }

  private fun observeLiveNotificationState() {
    if (liveNotificationJob?.isActive == true) return
    liveNotificationJob =
      lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
        launch {
          combine(
            GestureControlAccessibilityService.isConnected,
            DetectorCoordinator.sessionState,
            DetectorCoordinator.telemetry,
            GestureControlAccessibilityService.lastDispatchError,
            DetectorCoordinator.wandPointerMode,
          ) { a11yConnected, sessionState, telemetry, dispatchError, wandMode ->
            if (telemetry.isUserSoftPaused) {
              lastTransientErrorText = null
              transientErrorClearJob?.cancel()
              transientErrorClearJob = null
            }
            val text =
              resolveNotificationText(
                a11yConnected = a11yConnected,
                sessionState = sessionState,
                isSoftPaused = telemetry.isUserSoftPaused,
                isWandActive = telemetry.isWandActive,
                wandMode = wandMode,
                dispatchError = dispatchError,
                isVoiceListening = telemetry.isVoiceListening,
                isVoicePlaybackGuarded = telemetry.isVoicePlaybackGuarded,
              )
            text to wandMode
          }.collect { (desiredText, wandMode) ->
            if (DetectorCoordinator.isBackgroundServiceRunning.value) {
              updateNotificationIfChanged(desiredText, wandMode)
            }
          }
        }
        launch {
          combine(
            DetectorCoordinator.voiceControlEnabled,
            DetectorCoordinator.telemetry,
          ) { enabled, telemetry ->
            enabled to telemetry.isVoiceListening
          }.collect {
            if (DetectorCoordinator.isBackgroundServiceRunning.value) {
              syncForegroundServiceTypesIfNeeded()
            }
          }
        }
        launch {
          DeviceActionExecutor.events.collect { event ->
            val isTerminalFailure =
              event.lifecycleState == ActionLifecycleState.REJECTED ||
                event.lifecycleState == ActionLifecycleState.CANCELLED ||
                (event.lifecycleState == null && !event.executedGlobally)
            val isTerminalSuccess =
              event.lifecycleState == ActionLifecycleState.COMPLETED ||
                (event.lifecycleState == null && event.executedGlobally)
            if (DetectorCoordinator.isBackgroundServiceRunning.value && isTerminalFailure) {
              val errText = "${event.gestureLabel}: ${event.statusMessage}"
              lastTransientErrorText = errText
              updateNotificationIfChanged(errText, DetectorCoordinator.wandPointerMode.value)
              transientErrorClearJob?.cancel()
              transientErrorClearJob =
                launch {
                  delay(4500L)
                  if (lastTransientErrorText == errText) {
                    lastTransientErrorText = null
                    refreshNotificationFromCurrentState()
                  }
                }
            } else if (isTerminalSuccess) {
              transientErrorClearJob?.cancel()
              transientErrorClearJob = null
              lastTransientErrorText = null
              if (DetectorCoordinator.isBackgroundServiceRunning.value) {
                refreshNotificationFromCurrentState()
              }
            }
          }
        }
      }
      }
  }

  private fun refreshNotificationFromCurrentState() {
    if (!DetectorCoordinator.isBackgroundServiceRunning.value) return
    val curTelemetry = DetectorCoordinator.telemetry.value
    val curWandMode = DetectorCoordinator.wandPointerMode.value
    val desiredText =
      resolveNotificationText(
        a11yConnected = GestureControlAccessibilityService.isConnected.value,
        sessionState = DetectorCoordinator.sessionState.value,
        isSoftPaused = curTelemetry.isUserSoftPaused,
        isWandActive = curTelemetry.isWandActive,
        wandMode = curWandMode,
        dispatchError = GestureControlAccessibilityService.lastDispatchError.value,
        isVoiceListening = curTelemetry.isVoiceListening,
        isVoicePlaybackGuarded = curTelemetry.isVoicePlaybackGuarded,
      )
    updateNotificationIfChanged(desiredText, curWandMode)
  }

  private fun resolveNotificationText(
    a11yConnected: Boolean,
    sessionState: DetectorSessionState,
    isSoftPaused: Boolean,
    isWandActive: Boolean,
    wandMode: WandPointerMode,
    dispatchError: String?,
    isVoiceListening: Boolean = false,
    isVoicePlaybackGuarded: Boolean = false,
  ): String {
    if (!a11yConnected) {
      return getString(R.string.fgs_notification_no_accessibility)
    }
    if (!dispatchError.isNullOrBlank()) {
      return dispatchError
    }
    if (sessionState is DetectorSessionState.ScreenSleep) {
      return getString(R.string.fgs_notification_screen_sleep)
    }
    if (sessionState is DetectorSessionState.Yielded) {
      return getString(R.string.fgs_notification_camera_yielded)
    }
    if (sessionState is DetectorSessionState.Error) {
      return sessionState.message
    }
    if (isSoftPaused) {
      return getString(R.string.fgs_notification_paused)
    }
    lastTransientErrorText?.let { return it }
    val base =
      if (isWandActive) {
        getString(R.string.fgs_notification_wand_active)
      } else {
        when (wandMode) {
          WandPointerMode.AUTO_WAND -> getString(R.string.fgs_notification_wand_auto_ready)
          WandPointerMode.ALWAYS_ON -> getString(R.string.fgs_notification_wand_fixed_ready)
          WandPointerMode.OFF -> getString(R.string.fgs_notification_text)
        }
      }
    return if (isVoiceListening) {
      val suffix =
        if (isVoicePlaybackGuarded) {
          getString(R.string.fgs_notification_voice_guarded_suffix)
        } else {
          getString(R.string.fgs_notification_voice_suffix)
        }
      base + suffix
    } else {
      base
    }
  }

  private fun updateNotificationIfChanged(
    contentText: String,
    wandMode: WandPointerMode = DetectorCoordinator.wandPointerMode.value,
  ) {
    if (contentText == lastNotificationText && wandMode == lastNotificationWandMode) return
    lastNotificationText = contentText
    lastNotificationWandMode = wandMode
    runCatching {
      val manager = getSystemService(NotificationManager::class.java) ?: return
      manager.notify(NOTIFICATION_ID, buildNotification(contentText, wandMode))
    }
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    super.onStartCommand(intent, flags, startId)
    if (intent?.action == ACTION_STOP) {
      isCameraSuspendedForScreenOff = false
      lastNotificationText = null
      lastTransientErrorText = null
      transientErrorClearJob?.cancel()
      transientErrorClearJob = null
      liveNotificationJob?.cancel()
      liveNotificationJob = null
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.setBackgroundServiceRunning(false)
      DetectorCoordinator.unbindCamera(this, this)
      requestTileSync()
      stopForeground(STOP_FOREGROUND_REMOVE)
      stopSelf()
      return START_NOT_STICKY
    }

    if (intent?.action == ACTION_CYCLE_WAND_MODE) {
      transientErrorClearJob?.cancel()
      transientErrorClearJob = null
      lastTransientErrorText = null
      if (!DetectorCoordinator.isBackgroundServiceRunning.value) {
        val hasCamPerm =
          ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || hasCamPerm) {
          runCatching {
            val fgType =
              if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
              } else {
                0
              }
            ServiceCompat.startForeground(
              this,
              NOTIFICATION_ID,
              buildNotification(
                getString(R.string.fgs_notification_text),
                DetectorCoordinator.wandPointerMode.value,
              ),
              fgType,
            )
            stopForeground(STOP_FOREGROUND_REMOVE)
          }
        }
        runCatching {
          getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
        stopSelf()
        return START_NOT_STICKY
      }
      val nextMode = DetectorCoordinator.cycleWandPointerMode(this)
      val curTelemetry = DetectorCoordinator.telemetry.value
      val desiredText =
        resolveNotificationText(
          a11yConnected = GestureControlAccessibilityService.isConnected.value,
          sessionState = DetectorCoordinator.sessionState.value,
          isSoftPaused = curTelemetry.isUserSoftPaused,
          isWandActive = curTelemetry.isWandActive,
          wandMode = nextMode,
          dispatchError = GestureControlAccessibilityService.lastDispatchError.value,
          isVoiceListening = curTelemetry.isVoiceListening,
          isVoicePlaybackGuarded = curTelemetry.isVoicePlaybackGuarded,
        )
      updateNotificationIfChanged(desiredText, nextMode)
      return START_NOT_STICKY
    }

    val isSystemRedelivery =
      (flags and START_FLAG_REDELIVERY) != 0 || (flags and START_FLAG_RETRY) != 0
    if (
      isSystemRedelivery &&
        (DetectorCoordinator.userStoppedDetector.value ||
          !DetectorCoordinator.backgroundServiceDesired.value)
    ) {
      isCameraSuspendedForScreenOff = false
      DetectorCoordinator.setBackgroundServiceRunning(false)
      val hasCamPermOnRedelivery =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
          PackageManager.PERMISSION_GRANTED
      runCatching {
        val fgType =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && hasCamPermOnRedelivery) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
          } else {
            0
          }
        ServiceCompat.startForeground(
          this,
          NOTIFICATION_ID,
          buildNotification(
            getString(R.string.fgs_notification_text),
            DetectorCoordinator.wandPointerMode.value,
          ),
          fgType,
        )
        stopForeground(STOP_FOREGROUND_REMOVE)
      }
      stopSelf()
      return START_NOT_STICKY
    }

    if (
      ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
        PackageManager.PERMISSION_GRANTED
    ) {
      isCameraSuspendedForScreenOff = false
      lastTransientErrorText = null
      transientErrorClearJob?.cancel()
      transientErrorClearJob = null
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.setBackgroundServiceRunning(false)
      val missingPermMsg = getString(R.string.error_fgs_camera_permission)
      DetectorCoordinator.reportCameraError(missingPermMsg)
      requestTileSync()
      if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        runCatching {
          ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(missingPermMsg, DetectorCoordinator.wandPointerMode.value),
            0,
          )
          stopForeground(STOP_FOREGROUND_REMOVE)
        }
      }
      stopSelf()
      return START_NOT_STICKY
    }

    val curTelemetry = DetectorCoordinator.telemetry.value
    val curWandMode = DetectorCoordinator.wandPointerMode.value
    val initialText =
      resolveNotificationText(
        a11yConnected = GestureControlAccessibilityService.isConnected.value,
        sessionState = DetectorCoordinator.sessionState.value,
        isSoftPaused = curTelemetry.isUserSoftPaused,
        isWandActive = curTelemetry.isWandActive,
        wandMode = curWandMode,
        dispatchError = GestureControlAccessibilityService.lastDispatchError.value,
        isVoiceListening = curTelemetry.isVoiceListening,
        isVoicePlaybackGuarded = curTelemetry.isVoicePlaybackGuarded,
      )
    try {
      lastNotificationText = initialText
      lastNotificationWandMode = curWandMode
      val fgType = resolveForegroundServiceTypes()
      lastForegroundServiceTypes = fgType
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        buildNotification(initialText, curWandMode),
        fgType,
      )
    } catch (_: Throwable) {
      DetectorCoordinator.setUserStoppedDetector(true)
      DetectorCoordinator.setBackgroundServiceRunning(false)
      DetectorCoordinator.reportCameraError(getString(R.string.error_fgs_camera_start))
      requestTileSync()
      stopSelf()
      return START_NOT_STICKY
    }
    observeLiveNotificationState()
    isCameraSuspendedForScreenOff = false
    DetectorCoordinator.setBackgroundServiceRunning(true)
    requestTileSync()
    val powerManager = getSystemService(PowerManager::class.java)
    val keyguardManager = getSystemService(KeyguardManager::class.java)
    val canActivateCamera =
      powerManager?.isInteractive != false && keyguardManager?.isKeyguardLocked != true
    val includePreview = DetectorCoordinator.hasAttachedPreviewSurface()
    if (canActivateCamera) {
      if (!DetectorCoordinator.isBoundOrBindingTo(this, includePreview)) {
        DetectorCoordinator.bindCamera(
          context = this,
          lifecycleOwner = this,
          includePreview = includePreview,
        )
      }
    } else {
      isCameraSuspendedForScreenOff = true
      DetectorCoordinator.onScreenOffHardwareSleep(this, this)
    }
    return START_REDELIVER_INTENT
  }

  override fun onDestroy() {
    transientErrorClearJob?.cancel()
    transientErrorClearJob = null
    liveNotificationJob?.cancel()
    liveNotificationJob = null
    unregisterScreenStateReceiver()
    isCameraSuspendedForScreenOff = false
    lastNotificationText = null
    lastNotificationWandMode = null
    lastTransientErrorText = null
    lastForegroundServiceTypes = -1
    DetectorCoordinator.onBackgroundServiceDestroyed()
    DetectorCoordinator.unbindCamera(this, this)
    DetectorCoordinator.shutdownIfNoUiAttached(this)
    requestTileSync()
    super.onDestroy()
  }

  private fun resolveForegroundServiceTypes(): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
    var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
    if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        DetectorCoordinator.voiceControlEnabled.value &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
          PackageManager.PERMISSION_GRANTED
    ) {
      types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    }
    return types
  }

  private fun syncForegroundServiceTypesIfNeeded() {
    val desiredTypes = resolveForegroundServiceTypes()
    if (desiredTypes == lastForegroundServiceTypes) return
    val text = lastNotificationText ?: getString(R.string.fgs_notification_text)
    val wand = lastNotificationWandMode ?: DetectorCoordinator.wandPointerMode.value
    runCatching {
      ServiceCompat.startForeground(
        this,
        NOTIFICATION_ID,
        buildNotification(text, wand),
        desiredTypes,
      )
      lastForegroundServiceTypes = desiredTypes
    }
  }

  private fun requestTileSync() {
    runCatching {
      TileService.requestListeningState(this, ComponentName(this, GestureTileService::class.java))
    }
  }

  private fun registerScreenStateReceiver() {
    if (screenStateReceiver != null) return
    val receiver =
      object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
          when (intent?.action) {
            Intent.ACTION_SCREEN_OFF -> {
              if (DetectorCoordinator.isBackgroundServiceRunning.value) {
                isCameraSuspendedForScreenOff = true
                DetectorCoordinator.onScreenOffHardwareSleep(
                  this@GestureDetectorService,
                  this@GestureDetectorService,
                )
              }
            }
            Intent.ACTION_SCREEN_ON,
            Intent.ACTION_USER_PRESENT -> {
              val powerManager = getSystemService(PowerManager::class.java)
              val keyguardManager = getSystemService(KeyguardManager::class.java)
              val isUnlocked =
                intent.action == Intent.ACTION_USER_PRESENT ||
                  keyguardManager?.isKeyguardLocked != true
              if (
                DetectorCoordinator.isBackgroundServiceRunning.value &&
                  isCameraSuspendedForScreenOff &&
                  powerManager?.isInteractive != false &&
                  isUnlocked
              ) {
                isCameraSuspendedForScreenOff = false
                if (
                  ContextCompat.checkSelfPermission(
                    this@GestureDetectorService,
                    Manifest.permission.CAMERA,
                  ) != PackageManager.PERMISSION_GRANTED
                ) {
                  DetectorCoordinator.setUserStoppedDetector(true)
                  DetectorCoordinator.setBackgroundServiceRunning(false)
                  DetectorCoordinator.unbindCamera(
                    this@GestureDetectorService,
                    this@GestureDetectorService,
                  )
                  DetectorCoordinator.reportCameraError(getString(R.string.error_fgs_camera_revoked))
                  requestTileSync()
                  stopForeground(STOP_FOREGROUND_REMOVE)
                  stopSelf()
                  return
                }
                DetectorCoordinator.bindCamera(
                  context = this@GestureDetectorService,
                  lifecycleOwner = this@GestureDetectorService,
                  includePreview = DetectorCoordinator.hasAttachedPreviewSurface(),
                )
              }
            }
          }
        }
      }
    val filter =
      IntentFilter().apply {
        addAction(Intent.ACTION_SCREEN_OFF)
        addAction(Intent.ACTION_SCREEN_ON)
        addAction(Intent.ACTION_USER_PRESENT)
      }
    ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    screenStateReceiver = receiver
  }

  private fun unregisterScreenStateReceiver() {
    screenStateReceiver?.let { runCatching { unregisterReceiver(it) } }
    screenStateReceiver = null
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val manager = getSystemService(NotificationManager::class.java) ?: return
      val channel =
        NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fgs_channel_name),
            NotificationManager.IMPORTANCE_LOW,
          )
          .apply {
            description = getString(R.string.fgs_channel_desc)
            setShowBadge(false)
          }
      manager.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(
    contentText: String = getString(R.string.fgs_notification_text),
    wandMode: WandPointerMode = DetectorCoordinator.wandPointerMode.value,
  ): Notification {
    val openIntent =
      Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
    val openPendingIntent =
      PendingIntent.getActivity(
        this,
        0,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    val cycleWandIntent =
      Intent(this, GestureDetectorService::class.java).apply { action = ACTION_CYCLE_WAND_MODE }
    val cycleWandPendingIntent =
      PendingIntent.getService(
        this,
        2,
        cycleWandIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )
    val wandActionLabel =
      when (wandMode) {
        WandPointerMode.AUTO_WAND -> getString(R.string.fgs_action_wand_auto)
        WandPointerMode.ALWAYS_ON -> getString(R.string.fgs_action_wand_fixed)
        WandPointerMode.OFF -> getString(R.string.fgs_action_wand_off)
      }

    val stopIntent =
      Intent(this, GestureDetectorService::class.java).apply { action = ACTION_STOP }
    val stopPendingIntent =
      PendingIntent.getService(
        this,
        1,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
      )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(R.drawable.ic_stat_gestocam)
      .setContentTitle(getString(R.string.fgs_notification_title))
      .setContentText(contentText)
      .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
      .setOngoing(true)
      .setContentIntent(openPendingIntent)
      .addAction(0, wandActionLabel, cycleWandPendingIntent)
      .addAction(0, getString(R.string.fgs_action_stop), stopPendingIntent)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .build()
  }
}
