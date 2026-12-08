package com.aistudio.gestocam.vnxrkq.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.AuthorizationScreenContent
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.BackgroundControlCard
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.EngineDiagnosticsCard
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.GuideScreenContent
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.VoiceControlCard
import com.aistudio.gestocam.vnxrkq.ui.screens.sheets.WandPointerModeCard
import com.aistudio.gestocam.vnxrkq.ui.theme.LocalGestoColors
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState
import kotlin.math.roundToInt

@Composable
internal fun BoxScope.DetectorSheetOverlays(
  isSheetOpen: Boolean,
  activeTab: GestoScreenTab,
  isWideLayout: Boolean,
  isCompactHeight: Boolean,
  uiState: MainUiState,
  hasCameraPermission: Boolean,
  hasNotificationPermission: Boolean,
  onDismissSheet: () -> Unit,
  onChangeWandMode: (WandPointerMode) -> Unit,
  onToggleBackground: (Boolean) -> Unit,
  onRequestCameraPermission: () -> Unit,
  onOpenAccessibility: () -> Unit,
  onRequestNotificationPermission: () -> Unit,
  onDownloadHandModel: () -> Unit,
  onForceDownloadOverCellular: () -> Unit = onDownloadHandModel,
  onCancelDownloadHandModel: () -> Unit,
  onToggleWifiOnlyModelDownload: (Boolean) -> Unit = {},
  hasMicrophonePermission: Boolean = false,
  onToggleVoiceControl: (Boolean) -> Unit = {},
  onChangeVoiceProtectionMode: (VoiceProtectionMode) -> Unit = {},
  onRequestMicrophonePermission: () -> Unit = {},
  onDownloadVoiceModel: () -> Unit = {},
  onForceDownloadVoiceOverCellular: () -> Unit = onDownloadVoiceModel,
  onCancelDownloadVoiceModel: () -> Unit = {},
) {
  AnimatedVisibility(
    visible = isSheetOpen,
    enter = fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)),
    exit = fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMedium)),
  ) {
    Box(
      modifier =
        Modifier.fillMaxSize()
          .background(Color.Black.copy(alpha = 0.52f))
          .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onDismissSheet,
          )
    )
  }

  AnimatedVisibility(
    visible = isSheetOpen,
    enter =
      slideInVertically(
        initialOffsetY = { it / 4 },
        animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMedium),
      ) +
        scaleIn(
          initialScale = 0.94f,
          animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMedium),
        ) +
        fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMedium)),
    exit =
      slideOutVertically(
        targetOffsetY = { it / 5 },
        animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium),
      ) +
        scaleOut(
          targetScale = 0.95f,
          animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMedium),
        ) +
        fadeOut(animationSpec = spring(stiffness = Spring.StiffnessMedium)),
    modifier = Modifier.align(Alignment.BottomCenter),
  ) {
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val animatedDragOffset by
      animateFloatAsState(
        targetValue = dragOffsetY,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMedium),
        label = "sheetDrag",
      )

    Box(
      contentAlignment = Alignment.BottomCenter,
      modifier =
        Modifier.fillMaxSize()
          .padding(horizontal = 12.dp, vertical = 8.dp)
          .padding(top = if (isCompactHeight) 8.dp else 18.dp),
    ) {
      Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
          Modifier.fillMaxWidth()
            .widthIn(max = 820.dp)
            .offset { IntOffset(0, animatedDragOffset.roundToInt().coerceAtLeast(0)) },
      ) {
        Box(
          modifier =
            Modifier.fillMaxWidth(0.9f)
              .height(10.dp)
              .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
              .background(
                Brush.verticalGradient(
                  listOf(Color.White.copy(alpha = 0.09f), Color.White.copy(alpha = 0.02f))
                )
              )
              .border(
                BorderStroke(
                  1.dp,
                  Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.16f), Color.Transparent)
                  ),
                ),
                RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
              )
        )

        val sheetShape = RoundedCornerShape(28.dp)
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .clip(sheetShape)
              .background(
                Brush.verticalGradient(
                  listOf(
                    Color(0xFF161618).copy(alpha = 0.96f),
                    Color(0xFF0A0A0C).copy(alpha = 0.98f),
                    Color(0xFF040405),
                  )
                ),
                sheetShape,
              )
              .border(
                BorderStroke(
                  1.dp,
                  Brush.verticalGradient(
                    listOf(Color.White.copy(alpha = 0.24f), Color.White.copy(alpha = 0.07f))
                  ),
                ),
                sheetShape,
              )
        ) {
          Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier =
              Modifier.fillMaxWidth()
                .draggable(
                  orientation = Orientation.Vertical,
                  state =
                    rememberDraggableState { delta ->
                      dragOffsetY = (dragOffsetY + delta).coerceAtLeast(0f)
                    },
                  onDragStopped = { velocity ->
                    if (dragOffsetY > 140f || velocity > 900f) {
                      dragOffsetY = 0f
                      onDismissSheet()
                    } else {
                      dragOffsetY = 0f
                    }
                  },
                )
                .padding(top = 8.dp, bottom = 10.dp, start = 16.dp, end = 16.dp),
          ) {
            Box(
              modifier =
                Modifier.width(40.dp)
                  .height(4.dp)
                  .clip(CircleShape)
                  .background(Color.White.copy(alpha = 0.26f))
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Box(
                contentAlignment = Alignment.Center,
                modifier =
                  Modifier.size(34.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
              ) {
                Icon(
                  imageVector =
                    when (activeTab) {
                      GestoScreenTab.CONTROLS -> Icons.Rounded.Tune
                      GestoScreenTab.GUIDE -> Icons.Rounded.MenuBook
                      GestoScreenTab.AUTH -> Icons.Rounded.VerifiedUser
                      GestoScreenTab.CAMERA -> Icons.Rounded.Videocam
                    },
                  contentDescription = null,
                  tint = Color(0xFFF5F5F7),
                  modifier = Modifier.size(18.dp),
                )
              }
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = activeTab.sheetTitle,
                  style = MaterialTheme.typography.titleSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
                Text(
                  text = activeTab.sheetSubtitle,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
              LiquidGlassPillButton(
                onClick = onDismissSheet,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 36.dp).testTag("close_sheet_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = null,
                  modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                  text = "Cerrar",
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              }
            }
          }

          HorizontalDivider(color = Color.White.copy(alpha = 0.09f))

          Box(
            modifier =
              Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(14.dp)
          ) {
            AnimatedContent(
              targetState = activeTab,
              transitionSpec = {
                val forward = targetState.ordinal >= initialState.ordinal
                val slideSpec =
                  spring<IntOffset>(dampingRatio = 0.86f, stiffness = Spring.StiffnessMedium)
                val fadeSpec = spring<Float>(stiffness = Spring.StiffnessMedium)
                val scaleSpec =
                  spring<Float>(dampingRatio = 0.86f, stiffness = Spring.StiffnessMedium)
                val enter =
                  slideInHorizontally(animationSpec = slideSpec) { width ->
                    if (forward) width / 4 else -width / 4
                  } + scaleIn(initialScale = 0.97f, animationSpec = scaleSpec) + fadeIn(fadeSpec)
                val exit =
                  slideOutHorizontally(animationSpec = slideSpec) { width ->
                    if (forward) -width / 4 else width / 4
                  } + scaleOut(targetScale = 0.97f, animationSpec = scaleSpec) + fadeOut(fadeSpec)
                enter togetherWith exit
              },
              label = "sheetContentTransition",
            ) { tab ->
              when (tab) {
                GestoScreenTab.CONTROLS -> {
                  if (isWideLayout || isCompactHeight) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                      Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top,
                      ) {
                        Box(modifier = Modifier.weight(1.2f)) {
                          WandPointerModeCard(
                            selectedMode = uiState.wandPointerMode,
                            isWandActive = uiState.telemetry.isWandActive,
                            onSelectMode = onChangeWandMode,
                          )
                        }
                        Box(modifier = Modifier.weight(0.8f)) {
                          BackgroundControlCard(
                            uiState = uiState,
                            hasNotificationPermission = hasNotificationPermission,
                            onToggleBackground = onToggleBackground,
                          )
                        }
                      }
                      VoiceControlCard(
                        uiState = uiState,
                        hasMicrophonePermission = hasMicrophonePermission,
                        onToggleVoiceControl = onToggleVoiceControl,
                        onSelectProtectionMode = onChangeVoiceProtectionMode,
                        onDownloadVoiceModel = onDownloadVoiceModel,
                        onForceDownloadVoiceOverCellular = onForceDownloadVoiceOverCellular,
                      )
                      EngineDiagnosticsCard(telemetry = uiState.telemetry)
                    }
                  } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                      WandPointerModeCard(
                        selectedMode = uiState.wandPointerMode,
                        isWandActive = uiState.telemetry.isWandActive,
                        onSelectMode = onChangeWandMode,
                      )
                      BackgroundControlCard(
                        uiState = uiState,
                        hasNotificationPermission = hasNotificationPermission,
                        onToggleBackground = onToggleBackground,
                      )
                      VoiceControlCard(
                        uiState = uiState,
                        hasMicrophonePermission = hasMicrophonePermission,
                        onToggleVoiceControl = onToggleVoiceControl,
                        onSelectProtectionMode = onChangeVoiceProtectionMode,
                        onDownloadVoiceModel = onDownloadVoiceModel,
                        onForceDownloadVoiceOverCellular = onForceDownloadVoiceOverCellular,
                      )
                      EngineDiagnosticsCard(telemetry = uiState.telemetry)
                    }
                  }
                }

                GestoScreenTab.GUIDE -> {
                  GuideScreenContent(useTwoColumns = isWideLayout || isCompactHeight)
                }

                GestoScreenTab.AUTH -> {
                  AuthorizationScreenContent(
                    hasCameraPermission = hasCameraPermission,
                    hasNotificationPermission = hasNotificationPermission,
                    isAccessibilityEnabled = uiState.isAccessibilityEnabled,
                    isAccessibilityDisconnectedBySystem =
                      !uiState.isAccessibilityEnabled && uiState.isAccessibilitySettingEnabled,
                    handModelState = uiState.handModelState,
                    wifiOnlyModelDownload = uiState.wifiOnlyModelDownload,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onOpenAccessibility = onOpenAccessibility,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onDownloadHandModel = onDownloadHandModel,
                    onForceDownloadOverCellular = onForceDownloadOverCellular,
                    onCancelDownloadHandModel = onCancelDownloadHandModel,
                    onToggleWifiOnlyModelDownload = onToggleWifiOnlyModelDownload,
                    hasMicrophonePermission = hasMicrophonePermission,
                    voiceModelState = uiState.voiceModelState,
                    onRequestMicrophonePermission = onRequestMicrophonePermission,
                    onDownloadVoiceModel = onDownloadVoiceModel,
                    onForceDownloadVoiceOverCellular = onForceDownloadVoiceOverCellular,
                    onCancelDownloadVoiceModel = onCancelDownloadVoiceModel,
                  )
                }

                GestoScreenTab.CAMERA -> Unit
              }
            }
          }
        }
      }
    }
  }
}

@Composable
internal fun CameraActionButtonsRow(
  uiState: MainUiState,
  hasCameraPermission: Boolean,
  hasMicrophonePermission: Boolean = false,
  onStartOrAllow: () -> Unit,
  onStopDetector: () -> Unit,
  onToggleSoftPause: () -> Unit,
  onToggleVoiceControl: (Boolean) -> Unit = {},
) {
  val gestoColors = LocalGestoColors.current
  val voiceModelState = uiState.voiceModelState
  val voiceDownloading = voiceModelState is VoiceModelState.Downloading
  val voiceListening = uiState.telemetry.isVoiceListening
  val voiceNeedsWarning =
    uiState.voiceControlEnabled &&
      (!hasMicrophonePermission ||
        voiceModelState is VoiceModelState.Error ||
        voiceModelState is VoiceModelState.WaitingWifi ||
        uiState.telemetry.isVoicePlaybackGuarded)
  val voiceButtonTint: Color? =
    when {
      voiceNeedsWarning -> gestoColors.amberPulse
      uiState.voiceControlEnabled && voiceListening -> gestoColors.signalGreen
      uiState.voiceControlEnabled -> Color.White
      voiceDownloading -> gestoColors.amberPulse
      else -> null
    }
  val voiceButtonContentColor =
    when {
      voiceNeedsWarning || (voiceDownloading && !uiState.voiceControlEnabled) -> Color(0xFFFFD180)
      uiState.voiceControlEnabled && voiceListening -> Color(0xFF9AF2B5)
      uiState.voiceControlEnabled -> Color.White
      else -> Color(0xFFF5F5F7)
    }
  val voiceContentDesc =
    when {
      uiState.voiceControlEnabled -> stringResource(R.string.voice_quick_button_on)
      voiceModelState is VoiceModelState.Downloading ->
        stringResource(R.string.voice_quick_button_downloading, (voiceModelState.progress * 100).toInt())
      else -> stringResource(R.string.voice_quick_button_label)
    }

  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(10.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    if (!uiState.isDetectorActive) {
      LiquidPearlButton(
        onClick = onStartOrAllow,
        enabled = !uiState.isCameraTransitioning,
        modifier = Modifier.weight(1f).height(50.dp).testTag("toggle_detector_button"),
      ) {
        Icon(
          imageVector = if (!hasCameraPermission) Icons.Rounded.Videocam else Icons.Rounded.PlayArrow,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text =
            when {
              uiState.isCameraTransitioning -> stringResource(R.string.detector_preparing_camera)
              !hasCameraPermission -> stringResource(R.string.detector_allow_camera)
              else -> stringResource(R.string.detector_start)
            },
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
        )
      }

      LiquidGlassPillButton(
        onClick = { onToggleVoiceControl(!uiState.voiceControlEnabled) },
        tintColor = voiceButtonTint,
        contentColor = voiceButtonContentColor,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier =
          Modifier.height(50.dp)
            .semantics { contentDescription = voiceContentDesc }
            .testTag("quick_voice_toggle_button"),
      ) {
        Icon(
          imageVector = if (uiState.voiceControlEnabled) Icons.Rounded.Mic else Icons.Rounded.MicOff,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text =
            when {
              voiceModelState is VoiceModelState.Downloading ->
                stringResource(
                  R.string.voice_quick_button_downloading,
                  (voiceModelState.progress * 100).toInt(),
                )
              uiState.voiceControlEnabled -> stringResource(R.string.voice_quick_button_on)
              else -> stringResource(R.string.voice_quick_button_label)
            },
          style = MaterialTheme.typography.labelLarge,
          maxLines = 1,
        )
      }
    } else {
      val isPaused = uiState.telemetry.isUserSoftPaused
      LiquidGlassPillButton(
        onClick = onToggleSoftPause,
        tintColor = if (isPaused) gestoColors.amberPulse else null,
        contentColor = if (isPaused) Color(0xFFFFD180) else Color(0xFFF5F5F7),
        modifier = Modifier.weight(1f).height(50.dp).testTag("soft_pause_button"),
      ) {
        Icon(
          imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
          contentDescription = null,
          modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
          text =
            if (isPaused) stringResource(R.string.detector_resume)
            else stringResource(R.string.detector_pause),
          style = MaterialTheme.typography.titleSmall,
          maxLines = 1,
        )
      }

      LiquidGlassPillButton(
        onClick = { onToggleVoiceControl(!uiState.voiceControlEnabled) },
        tintColor = voiceButtonTint,
        contentColor = voiceButtonContentColor,
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 10.dp),
        modifier =
          Modifier.height(50.dp)
            .semantics { contentDescription = voiceContentDesc }
            .testTag("quick_voice_toggle_button"),
      ) {
        Icon(
          imageVector = if (uiState.voiceControlEnabled) Icons.Rounded.Mic else Icons.Rounded.MicOff,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        if (uiState.voiceControlEnabled || voiceDownloading) {
          Spacer(modifier = Modifier.width(5.dp))
          Box(
            modifier =
              Modifier.size(7.dp)
                .clip(CircleShape)
                .background(
                  when {
                    voiceNeedsWarning || voiceDownloading -> gestoColors.amberPulse
                    voiceListening -> gestoColors.signalGreen
                    else -> Color.White.copy(alpha = 0.7f)
                  }
                )
          )
        }
      }

      LiquidGlassPillButton(
        onClick = onStopDetector,
        enabled = !uiState.isCameraTransitioning,
        tintColor = MaterialTheme.colorScheme.error,
        contentColor = Color(0xFFFFD2CE),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = Modifier.height(50.dp).testTag("stop_detector_button"),
      ) {
        Icon(
          imageVector = Icons.Rounded.PowerSettingsNew,
          contentDescription = null,
          modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
          text = stringResource(R.string.detector_stop),
          style = MaterialTheme.typography.labelLarge,
          maxLines = 1,
        )
      }
    }
  }
}
