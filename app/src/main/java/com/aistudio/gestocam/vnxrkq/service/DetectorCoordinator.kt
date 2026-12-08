package com.aistudio.gestocam.vnxrkq.service

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.camera.core.Camera
import androidx.camera.core.CameraState
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.CalibrationSettings
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.PipelineStage
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HybridGestureAnalyzer
import com.aistudio.gestocam.vnxrkq.vision.LowLightController
import com.aistudio.gestocam.vnxrkq.vision.SensorFusionMonitor
import com.aistudio.gestocam.vnxrkq.voice.VoiceCommandEngine
import com.aistudio.gestocam.vnxrkq.voice.VoiceEngineTelemetry
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelManager
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object DetectorCoordinator {
  private const val TAG = "DetectorCoordinator"
  private const val MAX_RECOVERY_ATTEMPTS = 3

  private val scopeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
    Log.e(TAG, "Uncaught exception in DetectorCoordinator task", throwable)
  }

  private val scope =
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + scopeExceptionHandler)

  private val _sessionState = MutableStateFlow<DetectorSessionState>(DetectorSessionState.Idle)
  val sessionState: StateFlow<DetectorSessionState> = _sessionState.asStateFlow()

  private val _isDetectorActive = MutableStateFlow(false)
  val isDetectorActive: StateFlow<Boolean> = _isDetectorActive.asStateFlow()

  private val _isBackgroundServiceRunning = MutableStateFlow(false)
  val isBackgroundServiceRunning: StateFlow<Boolean> = _isBackgroundServiceRunning.asStateFlow()

  private val _backgroundServiceDesired = MutableStateFlow(false)
  val backgroundServiceDesired: StateFlow<Boolean> = _backgroundServiceDesired.asStateFlow()

  private val _isCameraYielded = MutableStateFlow(false)
  val isCameraYielded: StateFlow<Boolean> = _isCameraYielded.asStateFlow()

  private val _isCameraTransitioning = MutableStateFlow(false)
  val isCameraTransitioning: StateFlow<Boolean> = _isCameraTransitioning.asStateFlow()

  private val _userStoppedDetector = MutableStateFlow(false)
  val userStoppedDetector: StateFlow<Boolean> = _userStoppedDetector.asStateFlow()

  private val _telemetry = MutableStateFlow(DetectorTelemetry())
  val telemetry: StateFlow<DetectorTelemetry> = _telemetry.asStateFlow()

  private val _cameraError = MutableStateFlow<String?>(null)
  val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

  private val _wandPointerMode = MutableStateFlow(WandPointerMode.AUTO_WAND)
  val wandPointerMode: StateFlow<WandPointerMode> = _wandPointerMode.asStateFlow()

  private val _wifiOnlyModelDownload = MutableStateFlow(false)
  val wifiOnlyModelDownload: StateFlow<Boolean> = _wifiOnlyModelDownload.asStateFlow()

  private val _voiceControlEnabled = MutableStateFlow(false)
  val voiceControlEnabled: StateFlow<Boolean> = _voiceControlEnabled.asStateFlow()

  private val _voiceProtectionMode = MutableStateFlow(VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD)
  val voiceProtectionMode: StateFlow<VoiceProtectionMode> = _voiceProtectionMode.asStateFlow()

  private val _isPreferencesHydrated = MutableStateFlow(false)
  val isPreferencesHydrated: StateFlow<Boolean> = _isPreferencesHydrated.asStateFlow()

  @Volatile private var preferencesRepo: GesturePreferencesRepository? = null
  @Volatile private var currentSettings = CalibrationSettings.minimalistDefaults()

  private val initialized = AtomicBoolean(false)
  private val initLock = Any()
  private val stateLock = Any()
  private val voiceLock = Any()
  private val wandModeVersion = AtomicLong(0L)
  private val wifiOnlyVersion = AtomicLong(0L)
  private val voiceEnabledVersion = AtomicLong(0L)
  private val voiceModeVersion = AtomicLong(0L)
  private val userStoppedVersion = AtomicLong(0L)
  private val bgDesiredVersion = AtomicLong(0L)
  private val pendingWandWrites = AtomicInteger(0)
  private val pendingWifiWrites = AtomicInteger(0)
  private val pendingVoiceEnabledWrites = AtomicInteger(0)
  private val pendingVoiceModeWrites = AtomicInteger(0)
  private var cameraExecutor: ExecutorService? = null
  @Volatile private var analyzer: HybridGestureAnalyzer? = null
  @Volatile private var voiceEngine: VoiceCommandEngine? = null
  private var voiceTelemetryJob: Job? = null
  @Volatile private var lastVoiceTelemetry = VoiceEngineTelemetry()
  private var sensorFusion: SensorFusionMonitor? = null
  private val lowLightController = LowLightController()
  @Volatile private var boundCamera: Camera? = null
  @Volatile private var boundCameraId: String? = null
  private var observedCameraState: LiveData<CameraState>? = null
  private var cameraStateObserver: Observer<CameraState>? = null
  private var previewUseCase: Preview? = null
  private var imageAnalysisUseCase: ImageAnalysis? = null
  private var surfaceProvider: Preview.SurfaceProvider? = null
  @Volatile private var activeLifecycleOwner: LifecycleOwner? = null
  @Volatile private var includePreviewOnRebind = true

  private val mainHandler = Handler(Looper.getMainLooper())
  private var cameraRetryRunnable: Runnable? = null
  private var deferredClosedYieldRunnable: Runnable? = null
  @Volatile private var previewDetachGraceUntilMs: Long = 0L
  private var cameraRecoveryAttempts: Int = 0

  private val availabilityMonitor =
    CameraAvailabilityMonitor(mainHandler) { cameraId ->
      handleCameraHardwareAvailable(cameraId)
    }

  @Volatile private var cachedAppContext: Context? = null
  @Volatile private var bindGeneration: Long = 0L
  @Volatile private var bindInProgress: Boolean = false
  @Volatile private var pendingPreviewAttachAfterBind: Boolean = false
  @Volatile private var softPausedState: Boolean = false
  @Volatile private var suppressForegroundRebind: Boolean = false
  @Volatile private var isFrontCameraActive: Boolean = true
  private var foregroundObserver: LifecycleEventObserver? = null
  private var observedForegroundOwner: LifecycleOwner? = null
  private val displayViewportHelper =
    DetectorDisplayViewportHelper(
      mainHandler = mainHandler,
      onDisplayChanged = { ctx -> syncDisplayRotationAndViewport(ctx) },
      appContextProvider = { cachedAppContext },
    )
  private var memoryTrimCallbacks: ComponentCallbacks2? = null
  private var registeredTrimContext: Context? = null

  internal fun currentBindGeneration(): Long = synchronized(stateLock) { bindGeneration }

  fun launchBackgroundTask(block: suspend CoroutineScope.() -> Unit): Job =
    scope.launch(Dispatchers.IO, block = block)

  private fun transitionSessionState(newState: DetectorSessionState) {
    _sessionState.value = newState
    when (newState) {
      is DetectorSessionState.Idle -> {
        _isCameraYielded.value = false
        _cameraError.value = null
        if (!_isBackgroundServiceRunning.value) {
          _isDetectorActive.value = false
        }
      }
      is DetectorSessionState.Binding -> {
        _isCameraYielded.value = false
        _cameraError.value = null
      }
      is DetectorSessionState.Active -> {
        _isCameraYielded.value = false
        _cameraError.value = null
        _isDetectorActive.value = true
      }
      is DetectorSessionState.Yielded -> {
        _isCameraYielded.value = true
        _cameraError.value = newState.reason
      }
      is DetectorSessionState.ScreenSleep -> {
        _isCameraYielded.value = false
        _cameraError.value = null
      }
      is DetectorSessionState.Error -> {
        _isCameraYielded.value = false
        _cameraError.value = newState.message
        _isDetectorActive.value = false
      }
    }
    cachedAppContext?.let { syncVoiceEngineLifecycle(it) }
  }

  fun isBoundOrBindingTo(lifecycleOwner: LifecycleOwner, includePreview: Boolean): Boolean =
    synchronized(stateLock) {
      val camStateType = boundCamera?.cameraInfo?.cameraState?.value?.type
      (bindInProgress || analyzer != null) &&
        activeLifecycleOwner === lifecycleOwner &&
        includePreviewOnRebind == includePreview &&
        !_isCameraYielded.value &&
        _cameraError.value == null &&
        camStateType != CameraState.Type.CLOSED &&
        camStateType != CameraState.Type.CLOSING
    }

  private fun applyCalibrationSnapshot(
    appContext: Context,
    cal: CalibrationSettings,
    applyWandMode: Boolean = true,
    applyWifiOnly: Boolean = true,
    applyVoiceEnabled: Boolean = true,
    applyVoiceMode: Boolean = true,
  ) {
    val resolvedWandMode = if (applyWandMode) cal.wandPointerMode else _wandPointerMode.value
    val resolvedWifiOnly = if (applyWifiOnly) cal.wifiOnlyModelDownload else _wifiOnlyModelDownload.value
    val resolvedVoiceEnabled = if (applyVoiceEnabled) cal.enableVoiceControl else _voiceControlEnabled.value
    val resolvedVoiceMode = if (applyVoiceMode) cal.voiceProtectionMode else _voiceProtectionMode.value
    val merged =
      cal.copy(
        wandPointerMode = resolvedWandMode,
        wifiOnlyModelDownload = resolvedWifiOnly,
        enableVoiceControl = resolvedVoiceEnabled,
        voiceProtectionMode = resolvedVoiceMode,
      )
    if (applyWandMode) {
      _wandPointerMode.value = resolvedWandMode
      analyzer?.updateWandMode(resolvedWandMode)
      if (resolvedWandMode == WandPointerMode.OFF) {
        DetectorOverlayBridge.hideWandOverlay()
      }
    }
    if (applyWifiOnly) {
      _wifiOnlyModelDownload.value = resolvedWifiOnly
      HandModelManager.setWifiOnlyPolicy(appContext, resolvedWifiOnly)
      VoiceModelManager.setWifiOnlyPolicy(appContext, resolvedWifiOnly)
    }
    if (applyVoiceEnabled) {
      _voiceControlEnabled.value = resolvedVoiceEnabled
    }
    if (applyVoiceMode) {
      _voiceProtectionMode.value = resolvedVoiceMode
    }
    currentSettings = merged
    syncVoiceEngineLifecycle(appContext)
  }

  private fun registerTrimCallbacks(appContext: Context) {
    if (memoryTrimCallbacks != null) return
    val callbacks =
      object : ComponentCallbacks2 {
        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() {
          analyzer?.trimMemory(releaseAllIdle = true)
        }

        override fun onTrimMemory(level: Int) {
          if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            analyzer?.trimMemory(releaseAllIdle = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
          }
        }
      }
    runCatching {
      appContext.registerComponentCallbacks(callbacks)
      memoryTrimCallbacks = callbacks
      registeredTrimContext = appContext
    }
  }

  private fun unregisterTrimCallbacks() {
    val cb = memoryTrimCallbacks ?: return
    val ctx = registeredTrimContext
    memoryTrimCallbacks = null
    registeredTrimContext = null
    if (ctx != null) {
      runCatching { ctx.unregisterComponentCallbacks(cb) }
    }
  }

  fun ensureInitialized(context: Context) {
    if (initialized.get()) return
    synchronized(initLock) {
      if (initialized.get()) return
      val appContext = context.applicationContext
      cachedAppContext = appContext
      val repo =
        preferencesRepo
          ?: GesturePreferencesRepository(appContext).also { preferencesRepo = it }
      val syncSnapshot = repo.readSyncStartupSnapshotOrNull()
      if (syncSnapshot != null) {
        _wandPointerMode.value = syncSnapshot.calibration.wandPointerMode
        _wifiOnlyModelDownload.value = syncSnapshot.calibration.wifiOnlyModelDownload
        _voiceControlEnabled.value = syncSnapshot.calibration.enableVoiceControl
        _voiceProtectionMode.value = syncSnapshot.calibration.voiceProtectionMode
        _userStoppedDetector.value = syncSnapshot.userStoppedDetector
        _backgroundServiceDesired.value = syncSnapshot.backgroundServiceDesired
        HandModelManager.wifiOnlyDownloadEnabled = syncSnapshot.calibration.wifiOnlyModelDownload
        VoiceModelManager.setWifiOnlyPolicy(appContext, syncSnapshot.calibration.wifiOnlyModelDownload)
        currentSettings = syncSnapshot.calibration
        _isPreferencesHydrated.value = true
      } else {
        currentSettings = CalibrationSettings.minimalistDefaults().copy(wandPointerMode = _wandPointerMode.value)
        _isPreferencesHydrated.value = false
      }
      VoiceModelManager.refreshState(appContext)
      sensorFusion = SensorFusionMonitor(appContext)
      availabilityMonitor.register(appContext)
      displayViewportHelper.register(appContext)
      registerTrimCallbacks(appContext)
      initialized.set(true)
      val startWandVer = wandModeVersion.get()
      val startWifiVer = wifiOnlyVersion.get()
      val startVoiceEnabledVer = voiceEnabledVersion.get()
      val startVoiceModeVer = voiceModeVersion.get()
      val startStoppedVer = userStoppedVersion.get()
      val startBgVer = bgDesiredVersion.get()
      scope.launch {
        var wasConnected = GestureControlAccessibilityService.isConnected.value
        GestureControlAccessibilityService.isConnected.collect { connected ->
          if (wasConnected && !connected) {
            analyzer?.cancelActiveDrag()
            DeviceActionExecutor.cancelWandDrag()
            DetectorOverlayBridge.hideWandOverlay()
          }
          wasConnected = connected
        }
      }
      scope.launch {
        VoiceModelManager.state.collect { vmState ->
          if (vmState is VoiceModelState.Ready) {
            syncVoiceEngineLifecycle(appContext)
          }
        }
      }
      scope.launch {
        runCatching {
          val initial = repo.readInitialSnapshot()
          if (syncSnapshot == null) {
            if (userStoppedVersion.get() == startStoppedVer) {
              _userStoppedDetector.value = initial.userStoppedDetector
            }
            if (bgDesiredVersion.get() == startBgVer) {
              _backgroundServiceDesired.value = initial.backgroundServiceDesired
            }
          }
          applyCalibrationSnapshot(
            appContext = appContext,
            cal = initial.calibration,
            applyWandMode = pendingWandWrites.get() == 0 && wandModeVersion.get() == startWandVer,
            applyWifiOnly = pendingWifiWrites.get() == 0 && wifiOnlyVersion.get() == startWifiVer,
            applyVoiceEnabled =
              pendingVoiceEnabledWrites.get() == 0 &&
                voiceEnabledVersion.get() == startVoiceEnabledVer,
            applyVoiceMode =
              pendingVoiceModeWrites.get() == 0 && voiceModeVersion.get() == startVoiceModeVer,
          )
          _isPreferencesHydrated.value = true
          HandModelManager.ensureAutoDownloadStarted(appContext)
          VoiceModelManager.ensureAutoDownloadStarted(appContext)
          repo.calibrationFlow.collect { cal ->
            applyCalibrationSnapshot(
              appContext = appContext,
              cal = cal,
              applyWandMode = pendingWandWrites.get() == 0,
              applyWifiOnly = pendingWifiWrites.get() == 0,
              applyVoiceEnabled = pendingVoiceEnabledWrites.get() == 0,
              applyVoiceMode = pendingVoiceModeWrites.get() == 0,
            )
          }
        }.onFailure {
          _isPreferencesHydrated.value = true
          HandModelManager.ensureAutoDownloadStarted(appContext)
          VoiceModelManager.ensureAutoDownloadStarted(appContext)
        }
      }
    }
  }

  fun setWandPointerMode(context: Context, mode: WandPointerMode) {
    ensureInitialized(context)
    val appContext = context.applicationContext
    wandModeVersion.incrementAndGet()
    _wandPointerMode.value = mode
    currentSettings = currentSettings.copy(wandPointerMode = mode)
    analyzer?.updateWandMode(mode)
    _telemetry.value =
      mergeVoiceTelemetry(
        if (mode == WandPointerMode.OFF) {
          _telemetry.value.copy(
            wandMode = mode,
            isWandActive = false,
            pointerPosition = null,
            isWandClickLocked = false,
            isPointerDragging = false,
            wandEntryProgress = 0f,
            wandActionProgress = 0f,
            isOnlyIndexPose = false,
          )
        } else {
          _telemetry.value.copy(wandMode = mode)
        }
      )
    if (mode == WandPointerMode.OFF) {
      DeviceActionExecutor.cancelWandDrag()
      DetectorOverlayBridge.hideWandOverlay()
    }
    val repo =
      preferencesRepo
        ?: GesturePreferencesRepository(appContext).also { preferencesRepo = it }
    val writeTicket = repo.cacheWandPointerModeFast(mode)
    pendingWandWrites.incrementAndGet()
    scope.launch {
      try {
        runCatching { repo.setWandPointerMode(mode, writeTicket) }
      } finally {
        pendingWandWrites.decrementAndGet()
      }
    }
  }

  fun cycleWandPointerMode(context: Context): WandPointerMode {
    val next =
      when (_wandPointerMode.value) {
        WandPointerMode.AUTO_WAND -> WandPointerMode.ALWAYS_ON
        WandPointerMode.ALWAYS_ON -> WandPointerMode.OFF
        WandPointerMode.OFF -> WandPointerMode.AUTO_WAND
      }
    setWandPointerMode(context, next)
    return next
  }

  fun setUserStoppedDetector(stopped: Boolean) {
    userStoppedVersion.incrementAndGet()
    _userStoppedDetector.value = stopped
    if (stopped) {
      cancelPendingCameraRecovery()
      softPausedState = false
      analyzer?.cancelActiveDrag()
      DeviceActionExecutor.cancelWandDrag()
      DetectorOverlayBridge.hideWandOverlay()
      stopVoiceEngine()
    }
    val repo = preferencesRepo
    if (repo != null) {
      val writeTicket = repo.cacheUserStoppedDetectorFast(stopped)
      scope.launch { runCatching { repo.setUserStoppedDetector(stopped, writeTicket) } }
    }
  }

  fun setSuppressForegroundRebind(suppress: Boolean) {
    suppressForegroundRebind = suppress
  }

  fun setBackgroundServiceRunning(running: Boolean) {
    _isBackgroundServiceRunning.value = running
    if (running) {
      userStoppedVersion.incrementAndGet()
      _userStoppedDetector.value = false
      _isDetectorActive.value = true
    }
    setBackgroundServiceDesired(running)
    cachedAppContext?.let { syncVoiceEngineLifecycle(it) }
  }

  fun setBackgroundServiceDesired(desired: Boolean) {
    bgDesiredVersion.incrementAndGet()
    _backgroundServiceDesired.value = desired
    val repo = preferencesRepo
    if (repo != null) {
      val writeTicket = repo.cacheBackgroundServiceDesiredFast(desired)
      scope.launch { runCatching { repo.setBackgroundServiceDesired(desired, writeTicket) } }
    }
  }

  fun onBackgroundServiceDestroyed() {
    _isBackgroundServiceRunning.value = false
  }

  fun hasAttachedPreviewSurface(): Boolean = surfaceProvider != null

  fun setWifiOnlyModelDownload(context: Context, enabled: Boolean) {
    ensureInitialized(context)
    val appContext = context.applicationContext
    wifiOnlyVersion.incrementAndGet()
    _wifiOnlyModelDownload.value = enabled
    currentSettings = currentSettings.copy(wifiOnlyModelDownload = enabled)
    HandModelManager.setWifiOnlyPolicy(appContext, enabled)
    VoiceModelManager.setWifiOnlyPolicy(appContext, enabled)
    val repo =
      preferencesRepo
        ?: GesturePreferencesRepository(appContext).also { preferencesRepo = it }
    val writeTicket = repo.cacheWifiOnlyModelDownloadFast(enabled)
    pendingWifiWrites.incrementAndGet()
    scope.launch {
      try {
        runCatching { repo.setWifiOnlyModelDownload(enabled, writeTicket) }
      } finally {
        pendingWifiWrites.decrementAndGet()
      }
    }
  }

  fun setVoiceControlEnabled(context: Context, enabled: Boolean) {
    ensureInitialized(context)
    val appContext = context.applicationContext
    voiceEnabledVersion.incrementAndGet()
    _voiceControlEnabled.value = enabled
    currentSettings = currentSettings.copy(enableVoiceControl = enabled)
    if (enabled && !VoiceModelManager.hasUsableModel(appContext)) {
      VoiceModelManager.ensureAutoDownloadStarted(appContext)
    }
    syncVoiceEngineLifecycle(appContext)
    val repo =
      preferencesRepo
        ?: GesturePreferencesRepository(appContext).also { preferencesRepo = it }
    val writeTicket = repo.cacheVoiceControlEnabledFast(enabled)
    pendingVoiceEnabledWrites.incrementAndGet()
    scope.launch {
      try {
        runCatching { repo.setVoiceControlEnabled(enabled, writeTicket) }
      } finally {
        pendingVoiceEnabledWrites.decrementAndGet()
      }
    }
  }

  fun setVoiceProtectionMode(context: Context, mode: VoiceProtectionMode) {
    ensureInitialized(context)
    val appContext = context.applicationContext
    voiceModeVersion.incrementAndGet()
    _voiceProtectionMode.value = mode
    currentSettings = currentSettings.copy(voiceProtectionMode = mode)
    val repo =
      preferencesRepo
        ?: GesturePreferencesRepository(appContext).also { preferencesRepo = it }
    val writeTicket = repo.cacheVoiceProtectionModeFast(mode)
    pendingVoiceModeWrites.incrementAndGet()
    scope.launch {
      try {
        runCatching { repo.setVoiceProtectionMode(mode, writeTicket) }
      } finally {
        pendingVoiceModeWrites.decrementAndGet()
      }
    }
  }

  fun downloadVoiceModel(context: Context, bypassWifiOnly: Boolean = false) {
    val appContext = context.applicationContext
    launchBackgroundTask {
      VoiceModelManager.downloadOfficialModel(
        context = appContext,
        forceRestart = true,
        bypassWifiOnly = bypassWifiOnly,
      )
    }
  }

  fun cancelVoiceModelDownload(context: Context) {
    VoiceModelManager.cancelDownload(context.applicationContext)
  }

  fun onMicrophonePermissionChanged(context: Context) {
    ensureInitialized(context)
    syncVoiceEngineLifecycle(context.applicationContext)
  }

  fun downloadHandModel(context: Context, bypassWifiOnly: Boolean = false) {
    val appContext = context.applicationContext
    launchBackgroundTask {
      HandModelManager.downloadOfficialModel(
        context = appContext,
        forceRestart = true,
        bypassWifiOnly = bypassWifiOnly,
      )
    }
  }

  fun cancelHandModelDownload(context: Context) {
    HandModelManager.cancelDownload(context.applicationContext)
  }

  fun toggleUserSoftPause(): Boolean {
    val paused =
      analyzer?.toggleUserSoftPause()
        ?: run {
          val next = !softPausedState
          softPausedState = next
          _telemetry.value =
            mergeVoiceTelemetry(
              _telemetry.value.copy(
                isUserSoftPaused = next,
                pipelineStage =
                  if (next) PipelineStage.SLEEP_USER_PAUSED else PipelineStage.ACTIVE_TRACKING,
              )
            )
          next
        }
    softPausedState = paused
    syncActiveSoftPauseState(paused)
    return paused
  }

  fun setUserSoftPaused(paused: Boolean) {
    softPausedState = paused
    val activeAnalyzer = analyzer
    if (activeAnalyzer != null) {
      activeAnalyzer.setUserSoftPaused(paused)
    } else {
      _telemetry.value =
        mergeVoiceTelemetry(
          _telemetry.value.copy(
            isUserSoftPaused = paused,
            pipelineStage =
              if (paused) PipelineStage.SLEEP_USER_PAUSED else PipelineStage.ACTIVE_TRACKING,
          )
        )
    }
    syncActiveSoftPauseState(paused)
  }

  private fun syncActiveSoftPauseState(paused: Boolean) {
    if (paused) {
      DeviceActionExecutor.cancelWandDrag()
      DetectorOverlayBridge.hideWandOverlay()
    }
    val cur = _sessionState.value
    if (cur is DetectorSessionState.Active) {
      _sessionState.value = cur.copy(isSoftPaused = paused)
    }
  }

  private fun hasCameraPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
      PackageManager.PERMISSION_GRANTED

  fun attachPreviewSurface(provider: Preview.SurfaceProvider?) {
    surfaceProvider = provider
    if (provider != null) {
      includePreviewOnRebind = true
      val existingPreview = previewUseCase
      if (existingPreview != null) {
        pendingPreviewAttachAfterBind = false
        existingPreview.surfaceProvider = provider
        val cur = _sessionState.value
        if (cur is DetectorSessionState.Active && !cur.includePreview) {
          _sessionState.value = cur.copy(includePreview = true)
        }
        return
      }

      pendingPreviewAttachAfterBind = true
      val owner = activeLifecycleOwner
      val ctx = cachedAppContext
      val existingAnalysis = imageAnalysisUseCase
      if (
        owner != null &&
          ctx != null &&
          _isDetectorActive.value &&
          !_isCameraYielded.value &&
          !bindInProgress &&
          owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
      ) {
        if (existingAnalysis != null && analyzer != null) {
          pendingPreviewAttachAfterBind = false
          attachPreviewIncrementally(ctx, owner, existingAnalysis, provider)
        } else {
          pendingPreviewAttachAfterBind = false
          bindCamera(ctx, owner, includePreview = true)
        }
      }
      return
    }

    pendingPreviewAttachAfterBind = false
    includePreviewOnRebind = false
    val prevPreview = previewUseCase
    prevPreview?.surfaceProvider = null
    if (prevPreview != null) {
      previewUseCase = null
      val ctx = cachedAppContext
      val genAtDetach = bindGeneration
      if (ctx != null) {
        if (_isBackgroundServiceRunning.value) {
          previewDetachGraceUntilMs = SystemClock.elapsedRealtime() + 1400L
        }
        val providerFuture = ProcessCameraProvider.getInstance(ctx)
        providerFuture.addListener(
          {
            if (bindGeneration == genAtDetach) {
              val provider = runCatching { providerFuture.get() }.getOrNull()
              val unboundOk =
                provider != null && runCatching { provider.unbind(prevPreview) }.isSuccess
              val owner = activeLifecycleOwner
              val currentAnalysis = imageAnalysisUseCase
              val camType = boundCamera?.cameraInfo?.cameraState?.value?.type
              if (
                owner is GestureDetectorService &&
                  !_userStoppedDetector.value &&
                  _isBackgroundServiceRunning.value &&
                  owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                  (!unboundOk ||
                    provider == null ||
                    currentAnalysis == null ||
                    !provider.isBound(currentAnalysis) ||
                    camType == CameraState.Type.CLOSED ||
                    camType == CameraState.Type.CLOSING)
              ) {
                bindCameraInternal(
                  context = ctx,
                  lifecycleOwner = owner,
                  includePreview = false,
                  isRecovery = true,
                )
              }
            }
          },
          ContextCompat.getMainExecutor(ctx),
        )
      }
      val cur = _sessionState.value
      if (cur is DetectorSessionState.Active) {
        _sessionState.value = cur.copy(includePreview = false)
      }
    }
  }

  private fun attachPreviewIncrementally(
    appContext: Context,
    owner: LifecycleOwner,
    expectedAnalysis: ImageAnalysis,
    provider: Preview.SurfaceProvider,
  ) {
    val genAtStart = bindGeneration
    val providerFuture = ProcessCameraProvider.getInstance(appContext)
    providerFuture.addListener(
      {
        if (
          bindGeneration != genAtStart ||
            activeLifecycleOwner !== owner ||
            surfaceProvider !== provider ||
            imageAnalysisUseCase !== expectedAnalysis ||
            analyzer == null ||
            bindInProgress ||
            !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
          return@addListener
        }
        val existingPreview = previewUseCase
        if (existingPreview != null) {
          existingPreview.surfaceProvider = provider
          return@addListener
        }
        val cameraProvider =
          runCatching { providerFuture.get() }.getOrNull() ?: return@addListener
        if (!cameraProvider.isBound(expectedAnalysis)) {
          bindCamera(appContext, owner, includePreview = true)
          return@addListener
        }

        val targetRot = displayViewportHelper.resolveCurrentDisplayRotation(appContext)
        val newPreview = CameraBindingHelper.buildPreviewUseCase(targetRot, provider)
        try {
          val (hasFrontCamera, selector) = CameraBindingHelper.resolveCameraSelector(cameraProvider)
          isFrontCameraActive = hasFrontCamera
          analyzer?.updateCameraFacing(hasFrontCamera)
          previewUseCase = newPreview
          val updatedCamera = cameraProvider.bindToLifecycle(owner, selector, newPreview)
          boundCamera = updatedCamera
          boundCameraId =
            CameraBindingHelper.extractCameraId(updatedCamera)
              ?: boundCameraId
              ?: availabilityMonitor.watchedCameraId
          lowLightController.attachCamera(
            camera = updatedCamera,
            lifecycleOwner = owner,
            enabled = currentSettings.adaptiveLowLightEnabled,
          )
          detachCameraStateObserver()
          val (camStateLiveData, camStateObs) =
            CameraBindingHelper.observeCameraState(owner, updatedCamera) { camState ->
              handleCameraStateChanged(appContext, owner, camState, genAtStart)
            }
          observedCameraState = camStateLiveData
          cameraStateObserver = camStateObs
          val cur = _sessionState.value
          if (cur is DetectorSessionState.Active && cur.generation == genAtStart) {
            _sessionState.value = cur.copy(includePreview = true)
          }
        } catch (t: Throwable) {
          Log.w(TAG, "Incremental preview attach unsupported, falling back to full rebind", t)
          previewUseCase = null
          runCatching { cameraProvider.unbind(newPreview) }
          bindCamera(appContext, owner, includePreview = true)
        }
      },
      ContextCompat.getMainExecutor(appContext),
    )
  }

  private fun detachForegroundLifecycle(onlyForOwner: LifecycleOwner? = null) {
    val existingOwner = observedForegroundOwner
    val existingObserver = foregroundObserver
    if (
      existingOwner != null &&
        existingObserver != null &&
        (onlyForOwner == null || onlyForOwner === existingOwner)
    ) {
      foregroundObserver = null
      observedForegroundOwner = null
      if (Looper.myLooper() == Looper.getMainLooper()) {
        runCatching { existingOwner.lifecycle.removeObserver(existingObserver) }
      } else {
        mainHandler.post { runCatching { existingOwner.lifecycle.removeObserver(existingObserver) } }
      }
    }
  }

  private fun attachForegroundLifecycle(appContext: Context, lifecycleOwner: LifecycleOwner) {
    if (lifecycleOwner is GestureDetectorService) {
      detachForegroundLifecycle()
      return
    }
    if (observedForegroundOwner === lifecycleOwner && foregroundObserver != null) {
      return
    }
    detachForegroundLifecycle()
    val observer = LifecycleEventObserver { source, event ->
      when (event) {
        Lifecycle.Event.ON_START -> {
          if (activeLifecycleOwner === source && _isDetectorActive.value) {
            sensorFusion?.start()
            syncVoiceEngineLifecycle(appContext)
            if (
              !suppressForegroundRebind &&
                !_userStoppedDetector.value &&
                !bindInProgress &&
                (_isCameraYielded.value || analyzer == null)
            ) {
              bindCameraInternal(
                context = appContext,
                lifecycleOwner = source,
                includePreview = includePreviewOnRebind || surfaceProvider != null,
                isRecovery = _isCameraYielded.value,
              )
            } else if (
              !suppressForegroundRebind &&
                !_userStoppedDetector.value &&
                !bindInProgress &&
                !_isCameraYielded.value &&
                pendingPreviewAttachAfterBind &&
                previewUseCase == null
            ) {
              val sp = surfaceProvider
              val analysis = imageAnalysisUseCase
              if (sp != null && analysis != null && analyzer != null) {
                pendingPreviewAttachAfterBind = false
                attachPreviewIncrementally(appContext, source, analysis, sp)
              }
            }
          }
        }
        Lifecycle.Event.ON_STOP -> {
          if (!_isBackgroundServiceRunning.value && activeLifecycleOwner === source) {
            bindInProgress = false
            pendingPreviewAttachAfterBind = false
            if (_sessionState.value is DetectorSessionState.Binding) {
              transitionSessionState(DetectorSessionState.Idle)
            }
            cancelPendingCameraRecovery()
            stopVoiceEngine()
            sensorFusion?.stop()
            DeviceActionExecutor.cancelWandDrag()
            analyzer?.resetTransientStateOnStop()
            DetectorOverlayBridge.hideWandOverlay()
          }
        }
        Lifecycle.Event.ON_DESTROY -> {
          detachForegroundLifecycle(source)
          if (!_isBackgroundServiceRunning.value && activeLifecycleOwner === source) {
            unbindCamera(appContext, source)
          }
        }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    foregroundObserver = observer
    observedForegroundOwner = lifecycleOwner
  }

  fun bindCamera(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
  ) {
    cameraRecoveryAttempts = 0
    cancelPendingCameraRecovery()
    bindCameraInternal(context, lifecycleOwner, includePreview, isRecovery = false)
  }

  private fun bindCameraInternal(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
    isRecovery: Boolean,
  ) {
    ensureInitialized(context)
    val appContext = context.applicationContext
    if (!hasCameraPermission(appContext)) {
      cancelPendingCameraRecovery()
      bindInProgress = false
      transitionSessionState(DetectorSessionState.Error("Permiso de cámara requerido o revocado"))
      return
    }
    if (!availabilityMonitor.isRegistered()) {
      availabilityMonitor.register(appContext)
    }
    val effectiveIncludePreview =
      includePreview && (!(lifecycleOwner is GestureDetectorService) || surfaceProvider != null)
    val wasYielded: Boolean
    val generation: Long
    synchronized(stateLock) {
      wasYielded = _isCameraYielded.value
      generation = ++bindGeneration
      bindInProgress = true
      _isCameraTransitioning.value = false
      _userStoppedDetector.value = false
      activeLifecycleOwner = lifecycleOwner
      includePreviewOnRebind = effectiveIncludePreview
      if (!wasYielded) {
        transitionSessionState(
          DetectorSessionState.Binding(lifecycleOwner, effectiveIncludePreview, generation)
        )
      }
    }
    val repo = preferencesRepo
    if (repo != null) {
      val writeTicket = repo.cacheUserStoppedDetectorFast(false)
      scope.launch { runCatching { repo.setUserStoppedDetector(false, writeTicket) } }
    }
    attachForegroundLifecycle(appContext, lifecycleOwner)
    sensorFusion?.start()

    val providerFuture = ProcessCameraProvider.getInstance(appContext)
    providerFuture.addListener(
      {
        try {
          if (bindGeneration != generation || activeLifecycleOwner !== lifecycleOwner) {
            return@addListener
          }
          if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            bindInProgress = false
            if (_sessionState.value is DetectorSessionState.Binding) {
              transitionSessionState(DetectorSessionState.Idle)
            }
            if (!_isBackgroundServiceRunning.value) {
              sensorFusion?.stop()
            }
            return@addListener
          }

          val cameraProvider = providerFuture.get()
          val (hasFrontCamera, cameraSelector) =
            CameraBindingHelper.resolveCameraSelector(cameraProvider)
          isFrontCameraActive = hasFrontCamera
          val executor =
            cameraExecutor?.takeIf { !it.isShutdown && !it.isTerminated }
              ?: Executors.newSingleThreadExecutor { runnable ->
                Thread(
                  {
                    runCatching {
                      android.os.Process.setThreadPriority(
                        android.os.Process.THREAD_PRIORITY_DISPLAY
                      )
                    }
                    runnable.run()
                  },
                  "GestoCam-Vision",
                )
              }.also { cameraExecutor = it }

          detachCameraStateObserver()
          imageAnalysisUseCase?.clearAnalyzer()
          imageAnalysisUseCase = null
          DeviceActionExecutor.cancelWandDrag()
          analyzer?.resetTransientStateOnStop()
          analyzer?.close()
          analyzer = null
          val previousCamera = boundCamera
          boundCamera = null
          lowLightController.reset(previousCamera)
          val fusion =
            sensorFusion
              ?: SensorFusionMonitor(appContext).also {
                sensorFusion = it
                it.start()
              }

          var createdAnalyzer: HybridGestureAnalyzer? = null
          fun isCurrentAnalyzer(): Boolean =
            createdAnalyzer != null && analyzer === createdAnalyzer && bindGeneration == generation

          val hybridAnalyzer =
            HybridGestureAnalyzer(
              context = appContext,
              sensorFusion = fusion,
              lowLightController = lowLightController,
              settingsProvider = {
                if (isFrontCameraActive) currentSettings else currentSettings.copy(mirrorHorizontal = false)
              },
              actionForGestureProvider = { gesture -> resolveActionForGesture(gesture) },
              onTelemetry = { telemetry ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                _telemetry.value = mergeVoiceTelemetry(telemetry)
                if (!telemetry.isWandActive) {
                  DetectorOverlayBridge.syncWandOverlayWithTelemetry(
                    telemetry = telemetry,
                    isDetectorActive = _isDetectorActive.value,
                    sessionState = _sessionState.value,
                  )
                }
              },
              onGestureDetected = { detection ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                DetectorOverlayBridge.handleGestureDetection(
                  context = appContext,
                  detection = detection,
                  action = resolveActionForGesture(detection.gesture),
                  hapticEnabled = currentSettings.hapticFeedback,
                )
              },
              onLuminanceSampled = { luma ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                lowLightController.updateLuminance(
                  camera = boundCamera,
                  meanLuma = luma,
                  enabled = currentSettings.adaptiveLowLightEnabled,
                )
              },
              initialSoftPaused = softPausedState,
              onSoftPauseChanged = { paused ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                softPausedState = paused
                syncActiveSoftPauseState(paused)
              },
              onWandClick = { point ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                DetectorOverlayBridge.handleWandClick(
                  context = appContext,
                  point = point,
                  hapticEnabled = currentSettings.hapticFeedback,
                )
              },
              onWandDrag = { drag ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                DetectorOverlayBridge.handleWandDrag(
                  context = appContext,
                  drag = drag,
                  hapticEnabled = currentSettings.hapticFeedback,
                )
              },
              onWandCursorUpdate = { cursor ->
                if (!isCurrentAnalyzer()) return@HybridGestureAnalyzer
                DetectorOverlayBridge.syncWandOverlayDirect(
                  cursor = cursor,
                  isDetectorActive = _isDetectorActive.value,
                  sessionState = _sessionState.value,
                )
              },
            )
          hybridAnalyzer.updateCameraFacing(hasFrontCamera)
          createdAnalyzer = hybridAnalyzer
          analyzer = hybridAnalyzer
          syncDisplayRotationAndViewport(appContext)

          val initialTargetRot = displayViewportHelper.resolveCurrentDisplayRotation(appContext)
          val imageAnalysis =
            CameraBindingHelper.buildImageAnalysisUseCase(
              context = appContext,
              targetRotation = initialTargetRot,
              hasFrontCamera = hasFrontCamera,
              adaptiveLowLightEnabled = currentSettings.adaptiveLowLightEnabled,
              lowLightController = lowLightController,
              executor = executor,
              analyzer = hybridAnalyzer,
              preferredCameraId = boundCameraId ?: availabilityMonitor.watchedCameraId,
            )
          imageAnalysisUseCase = imageAnalysis

          val attachPreviewNow =
            if (lifecycleOwner is GestureDetectorService) {
              surfaceProvider != null &&
                (effectiveIncludePreview || pendingPreviewAttachAfterBind || includePreviewOnRebind)
            } else {
              includePreviewOnRebind || pendingPreviewAttachAfterBind || surfaceProvider != null
            }
          includePreviewOnRebind = attachPreviewNow
          pendingPreviewAttachAfterBind = false

          cameraProvider.unbindAll()

          val camera =
            if (attachPreviewNow) {
              val preview = CameraBindingHelper.buildPreviewUseCase(initialTargetRot, surfaceProvider)
              previewUseCase = preview
              cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, preview, imageAnalysis)
            } else {
              previewUseCase = null
              cameraProvider.bindToLifecycle(lifecycleOwner, cameraSelector, imageAnalysis)
            }

          boundCamera = camera
          boundCameraId =
            CameraBindingHelper.extractCameraId(camera)
              ?: availabilityMonitor.watchedCameraId
          lowLightController.attachCamera(
            camera = camera,
            lifecycleOwner = lifecycleOwner,
            enabled = currentSettings.adaptiveLowLightEnabled,
          )

          val (camStateLiveData, camStateObs) =
            CameraBindingHelper.observeCameraState(lifecycleOwner, camera) { camState ->
              handleCameraStateChanged(appContext, lifecycleOwner, camState, generation)
            }
          observedCameraState = camStateLiveData
          cameraStateObserver = camStateObs

          cameraRecoveryAttempts = 0
          if (bindGeneration == generation) bindInProgress = false
          transitionSessionState(
            DetectorSessionState.Active(
              owner = lifecycleOwner,
              includePreview = attachPreviewNow,
              generation = generation,
              isSoftPaused = softPausedState,
            )
          )
          val deferredProvider = surfaceProvider
          if (
            pendingPreviewAttachAfterBind &&
              previewUseCase == null &&
              deferredProvider != null &&
              ownerIsStarted(lifecycleOwner)
          ) {
            pendingPreviewAttachAfterBind = false
            attachPreviewIncrementally(appContext, lifecycleOwner, imageAnalysis, deferredProvider)
          }
        } catch (e: Exception) {
          Log.e(TAG, "Failed to bind camera", e)
          handleBindFailure(
            appContext = appContext,
            lifecycleOwner = lifecycleOwner,
            includePreview = includePreview,
            generation = generation,
            error = e,
            isRecovery = isRecovery,
            wasYielded = wasYielded,
            providerFuture = providerFuture,
          )
        }
      },
      ContextCompat.getMainExecutor(appContext),
    )
  }

  private fun handleBindFailure(
    appContext: Context,
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
    generation: Long,
    error: Exception,
    isRecovery: Boolean,
    wasYielded: Boolean,
    providerFuture: com.google.common.util.concurrent.ListenableFuture<ProcessCameraProvider>?,
  ) {
    val failedAnalyzer: HybridGestureAnalyzer?
    val failedCamera: Camera?
    synchronized(stateLock) {
      if (bindGeneration != generation) return
      bindInProgress = false
      pendingPreviewAttachAfterBind = false
      detachCameraStateObserver()
      imageAnalysisUseCase?.clearAnalyzer()
      imageAnalysisUseCase = null
      failedAnalyzer = analyzer
      analyzer = null
      failedCamera = boundCamera
      boundCamera = null
      boundCameraId = null
      previewUseCase = null
    }
    DeviceActionExecutor.cancelWandDrag()
    failedAnalyzer?.resetTransientStateOnStop()
    failedAnalyzer?.close()
    lowLightController.reset(failedCamera)
    sensorFusion?.stop()
    DetectorOverlayBridge.hideWandOverlay()
    if (providerFuture != null) {
      runCatching { providerFuture.get().unbindAll() }
    }
    if (error is SecurityException || !hasCameraPermission(appContext)) {
      cancelPendingCameraRecovery()
      transitionSessionState(DetectorSessionState.Error("Permiso de cámara requerido o revocado"))
      return
    }
    val canRetryInitialTransient = !isRecovery && !wasYielded && cameraRecoveryAttempts < 1
    if (
      (canRetryInitialTransient ||
        ((isRecovery || wasYielded) && cameraRecoveryAttempts < MAX_RECOVERY_ATTEMPTS)) &&
        !_userStoppedDetector.value &&
        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    ) {
      val attempt = ++cameraRecoveryAttempts
      _isDetectorActive.value = _isBackgroundServiceRunning.value
      transitionSessionState(
        DetectorSessionState.Yielded(
          owner = lifecycleOwner,
          reason = "Esperando disponibilidad de cámara...",
          retryAttempt = attempt,
        )
      )
      scheduleCameraRecoveryBind(
        appContext = appContext,
        lifecycleOwner = lifecycleOwner,
        includePreview = effectiveIncludePreviewForRecovery(lifecycleOwner, includePreview),
        delayMs = 500L * attempt,
        expectedGeneration = generation,
      )
    } else {
      cancelPendingCameraRecovery()
      transitionSessionState(
        DetectorSessionState.Error(error.localizedMessage ?: "Error al iniciar la cámara frontal")
      )
    }
  }

  private fun buildCameraResolutionSelector(
    targetSize: android.util.Size? = null,
  ): ResolutionSelector = DetectorCameraStatePolicy.buildCameraResolutionSelector(targetSize)

  private fun effectiveIncludePreviewForRecovery(
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
  ): Boolean =
    DetectorCameraStatePolicy.effectiveIncludePreview(
      lifecycleOwner = lifecycleOwner,
      includePreview = includePreview,
      hasSurfaceProvider = surfaceProvider != null,
    )

  private fun handleCameraStateChanged(
    appContext: Context,
    lifecycleOwner: LifecycleOwner,
    camState: CameraState,
    generation: Long,
  ) {
    val remainingGraceMs = previewDetachGraceUntilMs - SystemClock.elapsedRealtime()
    val decision: CameraStateDecision? =
      synchronized(stateLock) {
        if (bindGeneration != generation) return
        DetectorCameraStatePolicy.evaluateCameraState(
          camState = camState,
          hasCameraPermission = hasCameraPermission(appContext),
          bindInProgress = bindInProgress,
          userStoppedDetector = _userStoppedDetector.value,
          isBackgroundServiceRunning = _isBackgroundServiceRunning.value,
          ownerIsStarted = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
          cameraRecoveryAttempts = cameraRecoveryAttempts,
          remainingPreviewDetachGraceMs = remainingGraceMs,
        )
      }
    when (decision) {
      null,
      CameraStateDecision.NoOp -> Unit
      CameraStateDecision.Opened -> {
        synchronized(stateLock) {
          if (bindGeneration != generation) return
          previewDetachGraceUntilMs = 0L
          cancelDeferredClosedYield()
          cancelPendingCameraRecovery()
          cameraRecoveryAttempts = 0
        }
        transitionSessionState(
          DetectorSessionState.Active(
            owner = lifecycleOwner,
            includePreview = includePreviewOnRebind,
            generation = generation,
            isSoftPaused = softPausedState,
          )
        )
      }
      CameraStateDecision.Opening -> cancelDeferredClosedYield()
      is CameraStateDecision.YieldedRecoverable -> {
        val attempt = synchronized(stateLock) {
          if (bindGeneration != generation) return
          cameraRecoveryAttempts
        }
        transitionSessionState(
          DetectorSessionState.Yielded(
            owner = lifecycleOwner,
            reason = decision.reason,
            retryAttempt = attempt,
          )
        )
        scheduleBackgroundRecoveryFallbackIfNeeded(appContext, lifecycleOwner, generation)
      }
      is CameraStateDecision.RetryImmediateRebind -> {
        synchronized(stateLock) {
          if (bindGeneration != generation) return
          cameraRecoveryAttempts = decision.attempt
        }
        transitionSessionState(
          DetectorSessionState.Yielded(
            owner = lifecycleOwner,
            reason = decision.reason,
            retryAttempt = decision.attempt,
          )
        )
        scheduleCameraRecoveryBind(
          appContext = appContext,
          lifecycleOwner = lifecycleOwner,
          includePreview = effectiveIncludePreviewForRecovery(lifecycleOwner, includePreviewOnRebind),
          delayMs = decision.delayMs,
          expectedGeneration = generation,
        )
      }
      is CameraStateDecision.FatalError -> {
        synchronized(stateLock) {
          if (bindGeneration != generation) return
          cancelPendingCameraRecovery()
        }
        transitionSessionState(DetectorSessionState.Error(decision.message))
      }
      is CameraStateDecision.ScheduleDeferredClosedCheck -> {
        synchronized(stateLock) {
          if (bindGeneration != generation) return
          cancelDeferredClosedYield()
          val closedCheck = Runnable {
            val shouldYieldNow =
              synchronized(stateLock) {
                deferredClosedYieldRunnable = null
                bindGeneration == generation &&
                  !bindInProgress &&
                  !_userStoppedDetector.value &&
                  _isBackgroundServiceRunning.value &&
                  lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                  boundCamera?.cameraInfo?.cameraState?.value?.type.let { curType ->
                    curType == CameraState.Type.CLOSED || curType == CameraState.Type.CLOSING
                  }
              }
            if (shouldYieldNow) {
              val attempt = synchronized(stateLock) { cameraRecoveryAttempts }
              transitionSessionState(
                DetectorSessionState.Yielded(
                  owner = lifecycleOwner,
                  reason = "Cámara pausada por el sistema; reintentando...",
                  retryAttempt = attempt,
                )
              )
              scheduleBackgroundRecoveryFallbackIfNeeded(appContext, lifecycleOwner, generation)
            }
          }
          deferredClosedYieldRunnable = closedCheck
          mainHandler.postDelayed(closedCheck, decision.delayMs)
        }
      }
    }
  }

  private fun scheduleBackgroundRecoveryFallbackIfNeeded(
    appContext: Context,
    lifecycleOwner: LifecycleOwner,
    expectedGeneration: Long = synchronized(stateLock) { bindGeneration },
  ) {
    val recoveryDelayMs: Long? =
      synchronized(stateLock) {
        if (
          bindGeneration == expectedGeneration &&
            _isBackgroundServiceRunning.value &&
            !_userStoppedDetector.value &&
            !bindInProgress &&
            cameraRetryRunnable == null &&
            cameraRecoveryAttempts < MAX_RECOVERY_ATTEMPTS &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
          val attempt = ++cameraRecoveryAttempts
          1800L * attempt
        } else {
          null
        }
      }
    if (recoveryDelayMs != null) {
      scheduleCameraRecoveryBind(
        appContext = appContext,
        lifecycleOwner = lifecycleOwner,
        includePreview = effectiveIncludePreviewForRecovery(lifecycleOwner, includePreviewOnRebind),
        delayMs = recoveryDelayMs,
        expectedGeneration = expectedGeneration,
      )
    }
  }

  private fun handleCameraHardwareAvailable(cameraId: String) {
    val appContext = cachedAppContext ?: return
    val expectedId = boundCameraId ?: availabilityMonitor.watchedCameraId
    val owner: LifecycleOwner?
    val camType: CameraState.Type?
    val currentGen: Long
    synchronized(stateLock) {
      if (
        cameraId != expectedId ||
          !_isCameraYielded.value ||
          _userStoppedDetector.value ||
          bindInProgress
      ) {
        return
      }
      owner = activeLifecycleOwner
      camType = boundCamera?.cameraInfo?.cameraState?.value?.type
      currentGen = bindGeneration
    }
    if (!hasCameraPermission(appContext)) {
      cancelPendingCameraRecovery()
      transitionSessionState(
        DetectorSessionState.Error("Permiso de cámara requerido o revocado")
      )
      return
    }
    if (owner != null && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
      when (camType) {
        CameraState.Type.OPEN,
        CameraState.Type.OPENING -> {
          synchronized(stateLock) {
            if (bindGeneration != currentGen) return
            cancelPendingCameraRecovery()
            cameraRecoveryAttempts = 0
          }
          transitionSessionState(
            DetectorSessionState.Active(
              owner = owner,
              includePreview = includePreviewOnRebind,
              generation = currentGen,
              isSoftPaused = softPausedState,
            )
          )
        }
        else -> {
          val delayMs = CameraAvailabilityMonitor.recoveryDelayForState(camType)
          scheduleCameraRecoveryBind(
            appContext = appContext,
            lifecycleOwner = owner,
            includePreview = effectiveIncludePreviewForRecovery(owner, includePreviewOnRebind),
            delayMs = delayMs,
            expectedGeneration = currentGen,
          )
        }
      }
    }
  }

  private fun scheduleCameraRecoveryBind(
    appContext: Context,
    lifecycleOwner: LifecycleOwner,
    includePreview: Boolean,
    delayMs: Long,
    expectedGeneration: Long = synchronized(stateLock) { bindGeneration },
  ) {
    if (!hasCameraPermission(appContext)) {
      cancelPendingCameraRecovery()
      transitionSessionState(DetectorSessionState.Error("Permiso de cámara requerido o revocado"))
      return
    }
    synchronized(stateLock) {
      cancelPendingCameraRecovery()
      if (bindGeneration != expectedGeneration) return
      val runnable = Runnable {
        val shouldMarkActive: Boolean
        val shouldBindRecovery: Boolean
        synchronized(stateLock) {
          cameraRetryRunnable = null
          if (bindGeneration != expectedGeneration) return@Runnable
          val owner = activeLifecycleOwner ?: return@Runnable
          if (
            owner !== lifecycleOwner ||
              _userStoppedDetector.value ||
              bindInProgress ||
              !_isCameraYielded.value ||
              !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
          ) {
            return@Runnable
          }
          if (!hasCameraPermission(appContext)) {
            shouldMarkActive = false
            shouldBindRecovery = false
          } else {
            val curType = boundCamera?.cameraInfo?.cameraState?.value?.type
            if (curType == CameraState.Type.OPEN || curType == CameraState.Type.OPENING) {
              cameraRecoveryAttempts = 0
              shouldMarkActive = true
              shouldBindRecovery = false
            } else {
              shouldMarkActive = false
              shouldBindRecovery = true
            }
          }
        }
        if (!hasCameraPermission(appContext)) {
          transitionSessionState(
            DetectorSessionState.Error("Permiso de cámara requerido o revocado")
          )
        } else if (shouldMarkActive) {
          transitionSessionState(
            DetectorSessionState.Active(
              owner = lifecycleOwner,
              includePreview = includePreviewOnRebind,
              generation = expectedGeneration,
              isSoftPaused = softPausedState,
            )
          )
        } else if (shouldBindRecovery) {
          val resolvedPreview = effectiveIncludePreviewForRecovery(lifecycleOwner, includePreview)
          bindCameraInternal(appContext, lifecycleOwner, resolvedPreview, isRecovery = true)
        }
      }
      cameraRetryRunnable = runnable
      mainHandler.postDelayed(runnable, delayMs)
    }
  }

  private fun cancelPendingCameraRecovery() {
    synchronized(stateLock) {
      cancelDeferredClosedYield()
      cameraRetryRunnable?.let { mainHandler.removeCallbacks(it) }
      cameraRetryRunnable = null
    }
  }

  private fun cancelDeferredClosedYield() {
    synchronized(stateLock) {
      deferredClosedYieldRunnable?.let { mainHandler.removeCallbacks(it) }
      deferredClosedYieldRunnable = null
    }
  }

  fun onScreenOffHardwareSleep(context: Context, lifecycleOwner: LifecycleOwner) {
    val appContext = context.applicationContext
    val preservedSoftPause = softPausedState
    stopVoiceEngine()
    unbindCameraInternal(
      context = appContext,
      lifecycleOwner = lifecycleOwner,
      enteringScreenSleep = true,
      onAfterUnbind = null,
    )
    softPausedState = preservedSoftPause
    DetectorOverlayBridge.hideWandOverlay()
    transitionSessionState(DetectorSessionState.ScreenSleep(preservedSoftPause))
    _telemetry.value =
      mergeVoiceTelemetry(
        DetectorTelemetry(
          pipelineStage = PipelineStage.SLEEP_SCREEN_OFF,
          isUserSoftPaused = preservedSoftPause,
          wandMode = _wandPointerMode.value,
        )
      )
  }

  fun unbindCamera(
    context: Context,
    lifecycleOwner: LifecycleOwner? = null,
    onAfterUnbind: (() -> Unit)? = null,
  ) {
    unbindCameraInternal(
      context = context,
      lifecycleOwner = lifecycleOwner,
      enteringScreenSleep = false,
      onAfterUnbind = onAfterUnbind,
    )
  }

  private fun unbindCameraInternal(
    context: Context,
    lifecycleOwner: LifecycleOwner?,
    enteringScreenSleep: Boolean,
    onAfterUnbind: (() -> Unit)?,
  ) {
    val unbindGen: Long
    val oldCamera: Camera?
    val oldAnalyzer: HybridGestureAnalyzer?
    val appContext = context.applicationContext
    synchronized(stateLock) {
      val isStoppingFromScreenSleep =
        !enteringScreenSleep &&
          activeLifecycleOwner == null &&
          _sessionState.value is DetectorSessionState.ScreenSleep &&
          !_isBackgroundServiceRunning.value
      if (
        lifecycleOwner != null &&
          activeLifecycleOwner !== lifecycleOwner &&
          !isStoppingFromScreenSleep
      ) {
        oldAnalyzer = null
        oldCamera = null
        unbindGen = -1L
      } else {
        unbindGen = ++bindGeneration
        bindInProgress = false
        pendingPreviewAttachAfterBind = false
        cancelPendingCameraRecovery()
        cameraRecoveryAttempts = 0
        detachCameraStateObserver()
        detachForegroundLifecycle(lifecycleOwner)
        activeLifecycleOwner = null
        oldCamera = boundCamera
        boundCamera = null
        boundCameraId = null
        previewUseCase = null
        imageAnalysisUseCase?.clearAnalyzer()
        imageAnalysisUseCase = null
        oldAnalyzer = analyzer
        analyzer = null
      }
    }
    if (unbindGen == -1L) {
      onAfterUnbind?.invoke()
      return
    }
    DeviceActionExecutor.cancelWandDrag()
    oldAnalyzer?.resetTransientStateOnStop()
    oldAnalyzer?.close()
    lowLightController.reset(oldCamera)
    sensorFusion?.stop()
    DetectorOverlayBridge.hideWandOverlay()
    transitionSessionState(DetectorSessionState.Idle)
    if (!_isBackgroundServiceRunning.value) {
      stopVoiceEngine()
      _isDetectorActive.value = false
      softPausedState = false
      _telemetry.value = mergeVoiceTelemetry(DetectorTelemetry(wandMode = _wandPointerMode.value))
      availabilityMonitor.unregister(appContext)
    } else if (_userStoppedDetector.value) {
      stopVoiceEngine()
      softPausedState = false
    }
    val providerFuture = ProcessCameraProvider.getInstance(appContext)
    _isCameraTransitioning.value = true
    providerFuture.addListener(
      {
        try {
          if (bindGeneration == unbindGen) {
            runCatching { providerFuture.get().unbindAll() }
          }
        } finally {
          if (bindGeneration == unbindGen) {
            _isCameraTransitioning.value = false
          }
          onAfterUnbind?.invoke()
        }
      },
      ContextCompat.getMainExecutor(appContext),
    )
  }

  fun reportCameraError(message: String?) {
    _cameraError.value = message
    if (message != null && _isCameraYielded.value) {
      val currentYielded = _sessionState.value as? DetectorSessionState.Yielded
      _sessionState.value =
        currentYielded?.copy(reason = message)
          ?: DetectorSessionState.Yielded(
            owner = activeLifecycleOwner,
            reason = message,
            retryAttempt = cameraRecoveryAttempts,
          )
    } else if (message != null && !_isCameraYielded.value) {
      _sessionState.value = DetectorSessionState.Error(message)
    } else if (message == null && _sessionState.value is DetectorSessionState.Error) {
      _sessionState.value = DetectorSessionState.Idle
    }
  }

  fun shutdownIfNoServiceRunning(context: Context) {
    if (!_isBackgroundServiceRunning.value) {
      shutdown(context)
    }
  }

  fun shutdownIfNoUiAttached(context: Context) {
    if (!_isBackgroundServiceRunning.value && observedForegroundOwner == null && activeLifecycleOwner == null) {
      shutdown(context)
    }
  }

  fun shutdown(context: Context) {
    val appContext = context.applicationContext
    stopVoiceEngine()
    synchronized(initLock) {
      initialized.set(false)
      _isPreferencesHydrated.value = false
      preferencesRepo = null
    }
    scope.coroutineContext[Job]?.cancelChildren()
    _isBackgroundServiceRunning.value = false
    suppressForegroundRebind = false
    softPausedState = false
    val executorToShutdown = cameraExecutor
    cameraExecutor = null
    unbindCamera(appContext) {
      executorToShutdown?.shutdown()
    }
    HandModelManager.releaseNetworkCallbacks()
    VoiceModelManager.releaseNetworkCallbacks()
    availabilityMonitor.unregister(appContext)
    displayViewportHelper.unregister()
    unregisterTrimCallbacks()
    sensorFusion = null
    cachedAppContext = null
  }

  private fun mergeVoiceTelemetry(
    base: DetectorTelemetry,
    voice: VoiceEngineTelemetry = lastVoiceTelemetry,
  ): DetectorTelemetry =
    base.copy(
      isVoiceEnabled = _voiceControlEnabled.value,
      isVoiceListening = voice.isListening,
      isVoicePlaybackGuarded = voice.isPlaybackGuarded,
      isVoiceSpeechActive = voice.isSpeechActive,
      lastVoiceCommandLabel = voice.lastCommandLabel,
      lastVoiceCommandTimestamp = voice.lastCommandTimestamp,
      lastVoiceCommandElapsedMs = voice.lastCommandElapsedMs,
      voiceInferenceLatencyMs = voice.inferenceLatencyMs,
    )

  private fun hasMicrophonePermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
      PackageManager.PERMISSION_GRANTED

  private fun syncVoiceEngineLifecycle(context: Context) {
    val appContext = context.applicationContext
    val ownerStartedOrBg =
      _isBackgroundServiceRunning.value ||
        activeLifecycleOwner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
    val sessionAllowsVoice =
      (_isDetectorActive.value || _isBackgroundServiceRunning.value) &&
        _sessionState.value !is DetectorSessionState.ScreenSleep &&
        !_userStoppedDetector.value &&
        ownerStartedOrBg
    val shouldRun =
      _voiceControlEnabled.value &&
        sessionAllowsVoice &&
        hasMicrophonePermission(appContext) &&
        VoiceModelManager.hasUsableModel(appContext)

    if (shouldRun) {
      startVoiceEngine(appContext)
    } else {
      stopVoiceEngine()
    }
  }

  private fun startVoiceEngine(appContext: Context) {
    synchronized(voiceLock) {
      val existing = voiceEngine
      if (existing != null) {
        existing.start()
        return
      }
      val engine =
        VoiceCommandEngine(
          context = appContext,
          protectionModeProvider = { _voiceProtectionMode.value },
          hapticEnabledProvider = { currentSettings.hapticFeedback },
          isSystemConstrainedProvider = {
            _telemetry.value.isPerformanceDegraded || _telemetry.value.thermalThrottled
          },
          onCommandExecuted = { _, _ -> Unit },
          onSetWandMode = { mode ->
            mainHandler.post {
              cachedAppContext?.let { ctx -> setWandPointerMode(ctx, mode) }
            }
          },
          onToggleDetectorPause = {
            mainHandler.post { toggleUserSoftPause() }
          },
        )
      voiceEngine = engine
      voiceTelemetryJob?.cancel()
      voiceTelemetryJob =
        scope.launch {
          engine.telemetry.collect { vt ->
            lastVoiceTelemetry = vt
            _telemetry.value = mergeVoiceTelemetry(_telemetry.value, vt)
          }
        }
      engine.start()
    }
  }

  private fun stopVoiceEngine() {
    synchronized(voiceLock) {
      voiceTelemetryJob?.cancel()
      voiceTelemetryJob = null
      voiceEngine?.stop()
      voiceEngine = null
      lastVoiceTelemetry = VoiceEngineTelemetry()
      _telemetry.value = mergeVoiceTelemetry(_telemetry.value, VoiceEngineTelemetry())
    }
  }

  @VisibleForTesting
  internal fun handleCameraStateForTest(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    camState: CameraState,
  ) {
    activeLifecycleOwner = lifecycleOwner
    handleCameraStateChanged(context.applicationContext, lifecycleOwner, camState, bindGeneration)
  }

  @VisibleForTesting
  internal fun handleBindFailureForTest(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    error: Exception,
    isRecovery: Boolean,
    wasYielded: Boolean,
  ) {
    activeLifecycleOwner = lifecycleOwner
    handleBindFailure(
      appContext = context.applicationContext,
      lifecycleOwner = lifecycleOwner,
      includePreview = includePreviewOnRebind,
      generation = bindGeneration,
      error = error,
      isRecovery = isRecovery,
      wasYielded = wasYielded,
      providerFuture = null,
    )
  }

  private fun ownerIsStarted(lifecycleOwner: LifecycleOwner): Boolean =
    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

  @VisibleForTesting
  internal fun simulateBindInProgressForTest(
    owner: LifecycleOwner?,
    active: Boolean,
    inProgress: Boolean,
  ) {
    activeLifecycleOwner = owner
    _isDetectorActive.value = active
    bindInProgress = inProgress
    previewUseCase = null
  }

  @VisibleForTesting
  internal fun pendingPreviewAttachAfterBindForTest(): Boolean = pendingPreviewAttachAfterBind

  @VisibleForTesting
  internal fun hasPendingCameraRecoveryForTest(): Boolean = cameraRetryRunnable != null

  @VisibleForTesting
  internal fun simulateYieldedStateForTest(owner: LifecycleOwner?, reason: String) {
    activeLifecycleOwner = owner
    _isDetectorActive.value = true
    bindInProgress = false
    previewUseCase = null
    transitionSessionState(DetectorSessionState.Yielded(owner, reason, cameraRecoveryAttempts))
  }

  @VisibleForTesting
  internal fun simulateActiveSessionForTest(
    owner: LifecycleOwner,
    includePreview: Boolean = true,
  ) {
    activeLifecycleOwner = owner
    bindInProgress = false
    transitionSessionState(
      DetectorSessionState.Active(
        owner = owner,
        includePreview = includePreview,
        generation = bindGeneration,
        isSoftPaused = softPausedState,
      )
    )
  }

  @VisibleForTesting
  internal fun resolveActionForGesture(gesture: GestureType): DeviceAction =
    GesturePreferencesRepository.defaultActionFor(gesture)

  @VisibleForTesting
  internal fun scheduleCameraRecoveryForTest(
    context: Context,
    lifecycleOwner: LifecycleOwner,
    delayMs: Long,
    expectedGeneration: Long,
  ) {
    scheduleCameraRecoveryBind(
      appContext = context.applicationContext,
      lifecycleOwner = lifecycleOwner,
      includePreview = false,
      delayMs = delayMs,
      expectedGeneration = expectedGeneration,
    )
  }

  private fun syncDisplayRotationAndViewport(context: Context) {
    val rot = displayViewportHelper.resolveCurrentDisplayRotation(context)
    runCatching { imageAnalysisUseCase?.targetRotation = rot }
    runCatching { previewUseCase?.targetRotation = rot }
    val (vw, vh) = displayViewportHelper.resolveViewportSize(context)
    if (vw > 0 && vh > 0) {
      analyzer?.updateViewportMetrics(vw, vh)
    }
  }

  private fun detachCameraStateObserver() {
    val liveData = observedCameraState ?: return
    val observer = cameraStateObserver ?: return
    observedCameraState = null
    cameraStateObserver = null
    if (Looper.myLooper() == Looper.getMainLooper()) {
      runCatching { liveData.removeObserver(observer) }
    } else {
      mainHandler.post { runCatching { liveData.removeObserver(observer) } }
    }
  }
}
