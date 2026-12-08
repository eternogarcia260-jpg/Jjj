package com.aistudio.gestocam.vnxrkq.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.service.GestureControlAccessibilityService
import com.aistudio.gestocam.vnxrkq.service.GestureDetectorService
import com.aistudio.gestocam.vnxrkq.vision.HandModelManager
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelManager
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class MainUiState(
  val telemetry: DetectorTelemetry = DetectorTelemetry(),
  val isDetectorActive: Boolean = false,
  val isBackgroundRunning: Boolean = false,
  val isCameraYielded: Boolean = false,
  val isCameraTransitioning: Boolean = false,
  val userStoppedDetector: Boolean = false,
  val isAccessibilityEnabled: Boolean = false,
  val cameraError: String? = null,
  val handModelState: HandModelState = HandModelState.NotInstalled,
  val isStateHydrated: Boolean = false,
  val isAccessibilityConnected: Boolean = false,
  val isAccessibilitySettingEnabled: Boolean = false,
  val wandPointerMode: WandPointerMode = WandPointerMode.AUTO_WAND,
  val wifiOnlyModelDownload: Boolean = false,
  val voiceModelState: VoiceModelState = VoiceModelState.NotInstalled,
  val voiceControlEnabled: Boolean = false,
  val voiceProtectionMode: VoiceProtectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
)

class MainViewModel(
  application: Application,
  private val savedStateHandle: SavedStateHandle,
) : AndroidViewModel(application) {

  @Suppress("unused")
  constructor(application: Application) : this(application, SavedStateHandle())

  private val appContext = application.applicationContext
  private val _accessibilitySettingsFlag =
    MutableStateFlow(savedStateHandle.get<Boolean>(KEY_A11Y_SETTING_ENABLED) == true)

  private val detectorStateFlow =
    combine(
      DetectorCoordinator.telemetry,
      DetectorCoordinator.isDetectorActive,
      DetectorCoordinator.isBackgroundServiceRunning,
      DetectorCoordinator.cameraError,
    ) { telemetry, active, bgRunning, cameraError ->
      DetectorSnapshot(telemetry, active, bgRunning, cameraError)
    }

  private val detectorFlagsFlow =
    combine(
      DetectorCoordinator.isCameraYielded,
      DetectorCoordinator.userStoppedDetector,
      DetectorCoordinator.isCameraTransitioning,
    ) { yielded, stopped, transitioning ->
      Triple(yielded, stopped, transitioning)
    }

  private val accessibilityFlow =
    combine(
      GestureControlAccessibilityService.isConnected,
      _accessibilitySettingsFlag,
    ) { connected, settingsEnabled ->
      connected to settingsEnabled
    }

  private val modelStatesFlow =
    combine(
      HandModelManager.state,
      VoiceModelManager.state,
    ) { handModel, voiceModel ->
      handModel to voiceModel
    }

  private val userPreferencesFlow =
    combine(
      DetectorCoordinator.wandPointerMode,
      DetectorCoordinator.wifiOnlyModelDownload,
      DetectorCoordinator.isPreferencesHydrated,
      DetectorCoordinator.voiceControlEnabled,
      DetectorCoordinator.voiceProtectionMode,
    ) { wandMode, wifiOnly, hydrated, voiceEnabled, voiceMode ->
      UserPrefsSnapshot(wandMode, wifiOnly, hydrated, voiceEnabled, voiceMode)
    }

  val uiState: StateFlow<MainUiState> =
    combine(
        detectorStateFlow,
        detectorFlagsFlow,
        accessibilityFlow,
        modelStatesFlow,
        userPreferencesFlow,
      ) { detector, flags, accessibilityStatus, models, prefs ->
        val (isCameraYielded, userStoppedDetector, isCameraTransitioning) = flags
        val (accessibilityConnected, accessibilitySettingEnabled) = accessibilityStatus
        val (handModelState, voiceModelState) = models
        savedStateHandle[KEY_USER_STOPPED_HINT] = userStoppedDetector
        MainUiState(
          telemetry = detector.telemetry,
          isDetectorActive = detector.isDetectorActive,
          isBackgroundRunning = detector.isBackgroundRunning,
          isCameraYielded = isCameraYielded,
          isCameraTransitioning = isCameraTransitioning,
          userStoppedDetector = userStoppedDetector,
          isAccessibilityEnabled = accessibilityConnected,
          cameraError = detector.cameraError,
          handModelState = handModelState,
          isStateHydrated = prefs.isHydrated,
          isAccessibilityConnected = accessibilityConnected,
          isAccessibilitySettingEnabled = accessibilitySettingEnabled,
          wandPointerMode = prefs.wandMode,
          wifiOnlyModelDownload = prefs.wifiOnlyModelDownload,
          voiceModelState = voiceModelState,
          voiceControlEnabled = prefs.voiceControlEnabled,
          voiceProtectionMode = prefs.voiceProtectionMode,
        )
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue =
          MainUiState(
            userStoppedDetector = savedStateHandle.get<Boolean>(KEY_USER_STOPPED_HINT) == true,
          ),
      )

  private data class DetectorSnapshot(
    val telemetry: DetectorTelemetry,
    val isDetectorActive: Boolean,
    val isBackgroundRunning: Boolean,
    val cameraError: String?,
  )

  private data class UserPrefsSnapshot(
    val wandMode: WandPointerMode,
    val wifiOnlyModelDownload: Boolean,
    val isHydrated: Boolean,
    val voiceControlEnabled: Boolean,
    val voiceProtectionMode: VoiceProtectionMode,
  )

  init {
    DetectorCoordinator.ensureInitialized(appContext)
    refreshAccessibilityStatus()
  }

  companion object {
    private const val KEY_A11Y_SETTING_ENABLED = "gestocam_a11y_setting_enabled"
    private const val KEY_USER_STOPPED_HINT = "gestocam_user_stopped_hint"
  }

  fun refreshAccessibilityStatus() {
    val enabled = GestureControlAccessibilityService.isServiceEnabledInSettings(appContext)
    savedStateHandle[KEY_A11Y_SETTING_ENABLED] = enabled
    _accessibilitySettingsFlag.value = enabled
  }

  fun startForegroundDetector(lifecycleOwner: LifecycleOwner, isAutoStart: Boolean = false) {
    if (DetectorCoordinator.isBackgroundServiceRunning.value) return
    if (isAutoStart && DetectorCoordinator.userStoppedDetector.value) return
    DetectorCoordinator.setUserStoppedDetector(false)
    if (
      isAutoStart &&
        DetectorCoordinator.backgroundServiceDesired.value &&
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.CAMERA) ==
          PackageManager.PERMISSION_GRANTED &&
        GestureDetectorService.start(appContext)
    ) {
      return
    }
    DetectorCoordinator.bindCamera(
      context = appContext,
      lifecycleOwner = lifecycleOwner,
      includePreview = true,
    )
  }

  fun stopForegroundDetector(lifecycleOwner: LifecycleOwner) {
    DetectorCoordinator.setUserStoppedDetector(true)
    if (DetectorCoordinator.isBackgroundServiceRunning.value || DetectorCoordinator.backgroundServiceDesired.value) {
      GestureDetectorService.stop(appContext)
    } else {
      DetectorCoordinator.unbindCamera(context = appContext, lifecycleOwner = lifecycleOwner)
    }
  }

  fun toggleBackgroundService(enable: Boolean) {
    if (enable) {
      DetectorCoordinator.setUserStoppedDetector(false)
      val started = GestureDetectorService.start(appContext)
      if (!started) {
        DetectorCoordinator.setBackgroundServiceRunning(false)
        DetectorCoordinator.reportCameraError(
          "No se pudo iniciar el servicio en segundo plano (verifica permisos)."
        )
      }
    } else {
      if (!DetectorCoordinator.isDetectorActive.value) {
        DetectorCoordinator.setUserStoppedDetector(true)
      }
      DetectorCoordinator.setBackgroundServiceDesired(false)
      GestureDetectorService.stop(appContext)
    }
  }

  fun toggleSoftPause() {
    DetectorCoordinator.toggleUserSoftPause()
  }

  @JvmOverloads
  fun downloadHandModel(bypassWifiOnly: Boolean = false) {
    DetectorCoordinator.downloadHandModel(appContext, bypassWifiOnly = bypassWifiOnly)
  }

  fun cancelHandModelDownload() {
    DetectorCoordinator.cancelHandModelDownload(appContext)
  }

  fun setWifiOnlyModelDownload(enabled: Boolean) {
    DetectorCoordinator.setWifiOnlyModelDownload(appContext, enabled)
  }

  fun setWandPointerMode(mode: WandPointerMode) {
    DetectorCoordinator.setWandPointerMode(appContext, mode)
  }

  fun setVoiceControlEnabled(enabled: Boolean) {
    DetectorCoordinator.setVoiceControlEnabled(appContext, enabled)
  }

  fun setVoiceProtectionMode(mode: VoiceProtectionMode) {
    DetectorCoordinator.setVoiceProtectionMode(appContext, mode)
  }

  @JvmOverloads
  fun downloadVoiceModel(bypassWifiOnly: Boolean = false) {
    DetectorCoordinator.downloadVoiceModel(appContext, bypassWifiOnly = bypassWifiOnly)
  }

  fun cancelVoiceModelDownload() {
    DetectorCoordinator.cancelVoiceModelDownload(appContext)
  }

  fun notifyMicrophonePermissionChanged() {
    DetectorCoordinator.onMicrophonePermissionChanged(appContext)
  }
}
