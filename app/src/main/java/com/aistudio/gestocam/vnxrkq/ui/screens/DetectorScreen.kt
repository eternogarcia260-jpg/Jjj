package com.aistudio.gestocam.vnxrkq.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.components.CameraHudView
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.FloatingLiquidGlassDock
import com.aistudio.gestocam.vnxrkq.ui.theme.LocalGestoColors
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState

@Composable
fun DetectorScreen(
  uiState: MainUiState,
  isWideLayout: Boolean,
  suppressAutoStart: Boolean = false,
  onStartDetector: (LifecycleOwner) -> Unit,
  onAutoStartDetector: (LifecycleOwner) -> Unit = onStartDetector,
  onStopDetector: (LifecycleOwner) -> Unit,
  onToggleSoftPause: () -> Unit,
  onToggleBackground: (Boolean) -> Unit,
  onDownloadHandModel: () -> Unit,
  onForceDownloadOverCellular: () -> Unit = onDownloadHandModel,
  onCancelDownloadHandModel: () -> Unit = {},
  onToggleWifiOnlyModelDownload: (Boolean) -> Unit = {},
  onChangeWandMode: (WandPointerMode) -> Unit = {},
  onToggleVoiceControl: (Boolean) -> Unit = {},
  onChangeVoiceProtectionMode: (VoiceProtectionMode) -> Unit = {},
  onDownloadVoiceModel: () -> Unit = {},
  onForceDownloadVoiceOverCellular: () -> Unit = onDownloadVoiceModel,
  onCancelDownloadVoiceModel: () -> Unit = {},
  onMicrophonePermissionChanged: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val activityLifecycleOwner = (context as? LifecycleOwner) ?: lifecycleOwner

  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    )
  }

  var hasNotificationPermission by remember {
    mutableStateOf(
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
          PackageManager.PERMISSION_GRANTED
      } else {
        true
      }
    )
  }

  var hasMicrophonePermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    )
  }

  var showAccessibilityDialog by rememberSaveable { mutableStateOf(false) }
  var accessibilityDialogFromBackground by rememberSaveable { mutableStateOf(false) }
  var pendingBackgroundAfterAccessibility by rememberSaveable { mutableStateOf(false) }
  var showNotificationDeniedDialog by rememberSaveable { mutableStateOf(false) }
  var notifDialogFromBackground by rememberSaveable { mutableStateOf(false) }
  var pendingBackgroundAfterCameraPerm by rememberSaveable { mutableStateOf(false) }
  var pendingNotificationFlow by rememberSaveable { mutableStateOf(false) }
  var pendingVoiceAfterMicPerm by rememberSaveable { mutableStateOf(false) }

  val microphoneLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasMicrophonePermission = granted
      val wantsVoice = pendingVoiceAfterMicPerm
      pendingVoiceAfterMicPerm = false
      onMicrophonePermissionChanged()
      if (granted && wantsVoice) {
        onToggleVoiceControl(true)
      }
    }

  val notificationLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      pendingNotificationFlow = false
      hasNotificationPermission = granted
      if (granted) {
        if (notifDialogFromBackground && hasCameraPermission) {
          onToggleBackground(true)
        }
      } else {
        showNotificationDeniedDialog = true
      }
    }

  val cameraLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasCameraPermission = granted
      val wantsBg = pendingBackgroundAfterCameraPerm
      pendingBackgroundAfterCameraPerm = false
      if (granted) {
        if (wantsBg) {
          if (!uiState.isAccessibilityEnabled) {
            accessibilityDialogFromBackground = true
            showAccessibilityDialog = true
          } else if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
              !hasNotificationPermission
          ) {
            notifDialogFromBackground = true
            pendingNotificationFlow = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
          } else {
            onToggleBackground(true)
          }
        } else {
          onStartDetector(activityLifecycleOwner)
        }
      }
    }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        hasCameraPermission =
          ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        hasNotificationPermission =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
              PackageManager.PERMISSION_GRANTED
          } else {
            true
          }
        val micGranted =
          ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasMicrophonePermission != micGranted) {
          hasMicrophonePermission = micGranted
          onMicrophonePermissionChanged()
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(
    uiState.isAccessibilityEnabled,
    pendingBackgroundAfterAccessibility,
    hasCameraPermission,
    hasNotificationPermission,
  ) {
    if (pendingBackgroundAfterAccessibility && uiState.isAccessibilityEnabled) {
      pendingBackgroundAfterAccessibility = false
      if (hasCameraPermission) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
          notifDialogFromBackground = true
          pendingNotificationFlow = true
          notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
          onToggleBackground(true)
        }
      }
    }
  }

  LaunchedEffect(
    hasCameraPermission,
    suppressAutoStart,
    pendingNotificationFlow,
    showNotificationDeniedDialog,
    uiState.isStateHydrated,
    uiState.isDetectorActive,
    uiState.isBackgroundRunning,
    uiState.isCameraTransitioning,
    uiState.isCameraYielded,
    uiState.cameraError,
    uiState.userStoppedDetector,
  ) {
    if (
      uiState.isStateHydrated &&
        hasCameraPermission &&
        !suppressAutoStart &&
        !pendingNotificationFlow &&
        !showNotificationDeniedDialog &&
        !uiState.isDetectorActive &&
        !uiState.isBackgroundRunning &&
        !uiState.isCameraTransitioning &&
        !uiState.isCameraYielded &&
        uiState.cameraError == null &&
        !uiState.userStoppedDetector
    ) {
      onAutoStartDetector(activityLifecycleOwner)
    }
  }

  if (showAccessibilityDialog) {
    val isDisconnectedInSystem =
      !uiState.isAccessibilityEnabled && uiState.isAccessibilitySettingEnabled
    AlertDialog(
      onDismissRequest = {
        showAccessibilityDialog = false
        accessibilityDialogFromBackground = false
      },
      containerColor = Color(0xFF0E0E10),
      titleContentColor = Color(0xFFF5F5F7),
      textContentColor = Color(0xFFA8A6A0),
      icon = {
        Icon(
          imageVector = Icons.Rounded.AccessibilityNew,
          contentDescription = null,
          tint = Color(0xFFF5F5F7),
        )
      },
      title = {
        Text(
          stringResource(
            if (isDisconnectedInSystem) R.string.accessibility_disconnected_title
            else R.string.dialog_accessibility_title
          )
        )
      },
      text = {
        Text(
          stringResource(
            if (isDisconnectedInSystem) R.string.dialog_accessibility_disconnected_body
            else R.string.dialog_accessibility_body
          )
        )
      },
      confirmButton = {
        Button(
          onClick = {
            if (accessibilityDialogFromBackground) {
              pendingBackgroundAfterAccessibility = true
            }
            showAccessibilityDialog = false
            accessibilityDialogFromBackground = false
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
          },
          shape = CircleShape,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = Color(0xFFF5F5F7),
              contentColor = Color(0xFF09090B),
            ),
          modifier = Modifier.testTag("open_accessibility_settings_button"),
        ) {
          Text(stringResource(R.string.action_go_to_settings))
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TextButton(
            onClick = {
              showAccessibilityDialog = false
              accessibilityDialogFromBackground = false
              pendingBackgroundAfterAccessibility = false
            },
            colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFA8A6A0)),
          ) {
            Text(stringResource(R.string.action_cancel))
          }
          if (accessibilityDialogFromBackground) {
            TextButton(
              onClick = {
                showAccessibilityDialog = false
                accessibilityDialogFromBackground = false
                pendingBackgroundAfterAccessibility = false
                if (
                  Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !hasNotificationPermission
                ) {
                  notifDialogFromBackground = true
                  pendingNotificationFlow = true
                  notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                  onToggleBackground(true)
                }
              },
              colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF5F5F7)),
              modifier = Modifier.testTag("continue_background_media_only_button"),
            ) {
              Text(stringResource(R.string.action_media_only_background))
            }
          } else {
            TextButton(
              onClick = {
                showAccessibilityDialog = false
                context.startActivity(
                  Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                  }
                )
              },
              colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF5F5F7)),
              modifier = Modifier.testTag("open_app_battery_settings_button"),
            ) {
              Text(stringResource(R.string.action_app_battery_settings))
            }
          }
        }
      },
    )
  }

  if (showNotificationDeniedDialog) {
    AlertDialog(
      onDismissRequest = { showNotificationDeniedDialog = false },
      containerColor = Color(0xFF0E0E10),
      titleContentColor = Color(0xFFF5F5F7),
      textContentColor = Color(0xFFA8A6A0),
      icon = {
        Icon(
          imageVector = Icons.Rounded.NotificationsActive,
          contentDescription = null,
          tint = LocalGestoColors.current.amberPulse,
        )
      },
      title = { Text(stringResource(R.string.dialog_notification_denied_title)) },
      text = { Text(stringResource(R.string.dialog_notification_denied_body)) },
      confirmButton = {
        Button(
          onClick = {
            showNotificationDeniedDialog = false
            context.startActivity(
              Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
              }
            )
          },
          shape = CircleShape,
          colors =
            ButtonDefaults.buttonColors(
              containerColor = Color(0xFFF5F5F7),
              contentColor = Color(0xFF09090B),
            ),
          modifier = Modifier.testTag("open_notification_settings_button"),
        ) {
          Text(stringResource(R.string.action_open_settings))
        }
      },
      dismissButton = {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          TextButton(
            onClick = { showNotificationDeniedDialog = false },
            colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFA8A6A0)),
            modifier = Modifier.testTag("cancel_background_notif_button"),
          ) {
            Text(
              if (notifDialogFromBackground) stringResource(R.string.action_cancel)
              else "Cerrar"
            )
          }
          if (notifDialogFromBackground) {
            TextButton(
              onClick = {
                showNotificationDeniedDialog = false
                if (hasCameraPermission) {
                  onToggleBackground(true)
                }
              },
              colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF5F5F7)),
              modifier = Modifier.testTag("continue_background_without_notif_button"),
            ) {
              Text(stringResource(R.string.action_continue_anyway))
            }
          }
        }
      },
    )
  }

  val toggleBackgroundHandler: (Boolean) -> Unit = { enable ->
    if (!enable) {
      pendingBackgroundAfterAccessibility = false
      onToggleBackground(false)
    } else if (!hasCameraPermission) {
      pendingBackgroundAfterCameraPerm = true
      cameraLauncher.launch(Manifest.permission.CAMERA)
    } else if (!uiState.isAccessibilityEnabled) {
      accessibilityDialogFromBackground = true
      showAccessibilityDialog = true
    } else if (
      Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !hasNotificationPermission
    ) {
      notifDialogFromBackground = true
      pendingNotificationFlow = true
      notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else {
      onToggleBackground(true)
    }
  }

  val toggleVoiceHandler: (Boolean) -> Unit = { enable ->
    if (!enable) {
      pendingVoiceAfterMicPerm = false
      onToggleVoiceControl(false)
    } else if (!hasMicrophonePermission) {
      pendingVoiceAfterMicPerm = true
      microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
    } else {
      onToggleVoiceControl(true)
    }
  }

  val needsSetup =
    !hasCameraPermission ||
      !uiState.isAccessibilityEnabled ||
      uiState.handModelState !is HandModelState.Ready ||
      (uiState.voiceControlEnabled &&
        (!hasMicrophonePermission || uiState.voiceModelState !is VoiceModelState.Ready))

  val startOrAllowAction = {
    if (!hasCameraPermission) {
      pendingBackgroundAfterCameraPerm = false
      cameraLauncher.launch(Manifest.permission.CAMERA)
    } else {
      onStartDetector(activityLifecycleOwner)
    }
  }

  var activeTab by rememberSaveable { mutableStateOf(GestoScreenTab.CAMERA) }
  val isSheetOpen = activeTab != GestoScreenTab.CAMERA
  val isPortraitFeed =
    uiState.telemetry.frameWidth > 0 &&
      uiState.telemetry.frameHeight > 0 &&
      uiState.telemetry.frameHeight > uiState.telemetry.frameWidth

  val latestUiState by rememberUpdatedState(uiState)
  val latestHasCameraPermission by rememberUpdatedState(hasCameraPermission)
  val latestSuppressAutoStart by rememberUpdatedState(suppressAutoStart)
  val movableCameraHud = remember {
    movableContentOf { hudModifier: Modifier ->
      CameraHudView(
        isDetectorActive = latestUiState.isDetectorActive,
        hasCameraPermission = latestHasCameraPermission,
        isBackgroundRunning = latestUiState.isBackgroundRunning,
        isCameraYielded = latestUiState.isCameraYielded,
        telemetry = latestUiState.telemetry,
        cameraError = latestUiState.cameraError,
        modifier = hudModifier,
        allowPreviewAttach = !latestSuppressAutoStart,
        mirrorHorizontal = latestUiState.telemetry.mirrorHorizontal,
        isFrontCamera = latestUiState.telemetry.isFrontCamera,
        voiceModelState = latestUiState.voiceModelState,
      )
    }
  }

  val cameraScale by
    animateFloatAsState(
      targetValue = if (isSheetOpen) 0.925f else 1f,
      animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
      label = "cameraScale",
    )
  val cameraAlpha by
    animateFloatAsState(
      targetValue = if (isSheetOpen) 0.34f else 1f,
      animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
      label = "cameraAlpha",
    )
  val cameraTranslationY by
    animateFloatAsState(
      targetValue = if (isSheetOpen) -22f else 0f,
      animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow),
      label = "cameraTranslationY",
    )

  Column(modifier = modifier.fillMaxSize().background(Color.Black)) {
    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
      val isCompactHeight = constraints.hasBoundedHeight && maxHeight < 520.dp
      val setupReserve = 82.dp
      val portraitMaxH = (maxHeight - setupReserve).coerceIn(136.dp, 460.dp)
      val landscapeHudMaxH = (maxHeight - 20.dp).coerceAtLeast(130.dp)

      val cameraHudModifier =
        if (isCompactHeight) {
          if (isPortraitFeed) {
            Modifier.heightIn(max = landscapeHudMaxH).aspectRatio(3f / 4f)
          } else {
            Modifier.heightIn(max = landscapeHudMaxH).aspectRatio(16f / 9f)
          }
        } else if (isPortraitFeed) {
          Modifier.heightIn(max = portraitMaxH)
            .widthIn(max = if (isWideLayout) 360.dp else 320.dp)
            .aspectRatio(3f / 4f)
        } else {
          Modifier.heightIn(max = portraitMaxH)
            .widthIn(max = if (isWideLayout) 780.dp else 560.dp)
            .aspectRatio(if (isWideLayout) 16f / 10f else 4f / 3f)
        }

      Box(
        contentAlignment = Alignment.Center,
        modifier =
          Modifier.fillMaxSize()
            .graphicsLayer {
              scaleX = cameraScale
              scaleY = cameraScale
              translationY = cameraTranslationY
              alpha = cameraAlpha
            },
      ) {
        if (isCompactHeight) {
          Row(
            modifier =
              Modifier.fillMaxSize()
                .widthIn(max = 860.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Box(modifier = Modifier.weight(1.1f), contentAlignment = Alignment.Center) {
              movableCameraHud(cameraHudModifier)
            }
            Column(
              modifier = Modifier.weight(0.9f),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              CameraActionButtonsRow(
                uiState = uiState,
                hasCameraPermission = hasCameraPermission,
                hasMicrophonePermission = hasMicrophonePermission,
                onStartOrAllow = startOrAllowAction,
                onStopDetector = { onStopDetector(activityLifecycleOwner) },
                onToggleSoftPause = onToggleSoftPause,
                onToggleVoiceControl = toggleVoiceHandler,
              )
            }
          }
        } else {
          Column(
            modifier =
              Modifier.fillMaxWidth()
                .widthIn(max = if (isWideLayout) 820.dp else 560.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
              movableCameraHud(cameraHudModifier)
            }

            Column(
              modifier = Modifier.fillMaxWidth().widthIn(max = 540.dp),
              verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              CameraActionButtonsRow(
                uiState = uiState,
                hasCameraPermission = hasCameraPermission,
                hasMicrophonePermission = hasMicrophonePermission,
                onStartOrAllow = startOrAllowAction,
                onStopDetector = { onStopDetector(activityLifecycleOwner) },
                onToggleSoftPause = onToggleSoftPause,
                onToggleVoiceControl = toggleVoiceHandler,
              )
            }
          }
        }
      }

      DetectorSheetOverlays(
        isSheetOpen = isSheetOpen,
        activeTab = activeTab,
        isWideLayout = isWideLayout,
        isCompactHeight = isCompactHeight,
        uiState = uiState,
        hasCameraPermission = hasCameraPermission,
        hasNotificationPermission = hasNotificationPermission,
        onDismissSheet = { activeTab = GestoScreenTab.CAMERA },
        onChangeWandMode = onChangeWandMode,
        onToggleBackground = toggleBackgroundHandler,
        onRequestCameraPermission = {
          pendingBackgroundAfterCameraPerm = false
          cameraLauncher.launch(Manifest.permission.CAMERA)
        },
        onOpenAccessibility = { showAccessibilityDialog = true },
        onRequestNotificationPermission = {
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notifDialogFromBackground = false
            pendingNotificationFlow = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
          }
        },
        onDownloadHandModel = onDownloadHandModel,
        onForceDownloadOverCellular = onForceDownloadOverCellular,
        onCancelDownloadHandModel = onCancelDownloadHandModel,
        onToggleWifiOnlyModelDownload = onToggleWifiOnlyModelDownload,
        hasMicrophonePermission = hasMicrophonePermission,
        onToggleVoiceControl = toggleVoiceHandler,
        onChangeVoiceProtectionMode = onChangeVoiceProtectionMode,
        onRequestMicrophonePermission = {
          pendingVoiceAfterMicPerm = false
          microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
        },
        onDownloadVoiceModel = onDownloadVoiceModel,
        onForceDownloadVoiceOverCellular = onForceDownloadVoiceOverCellular,
        onCancelDownloadVoiceModel = onCancelDownloadVoiceModel,
      )
    }

    FloatingLiquidGlassDock(
      activeTab = activeTab,
      isDetectorActive = uiState.isDetectorActive,
      isWandActive = uiState.telemetry.isWandActive,
      isVoiceListening = uiState.telemetry.isVoiceListening,
      needsSetup = needsSetup,
      onSelectTab = { activeTab = it },
    )
  }
}
