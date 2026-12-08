package com.aistudio.gestocam.vnxrkq.ui.screens.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.ui.screens.LiquidGlassCard
import com.aistudio.gestocam.vnxrkq.ui.screens.LiquidGlassPillButton
import com.aistudio.gestocam.vnxrkq.ui.screens.LiquidPearlButton
import com.aistudio.gestocam.vnxrkq.ui.screens.StatusBadgePill
import com.aistudio.gestocam.vnxrkq.ui.theme.LocalGestoColors
import com.aistudio.gestocam.vnxrkq.vision.HandModelState
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState

@Composable
internal fun AuthorizationScreenContent(
  hasCameraPermission: Boolean,
  hasNotificationPermission: Boolean,
  isAccessibilityEnabled: Boolean,
  isAccessibilityDisconnectedBySystem: Boolean,
  handModelState: HandModelState,
  wifiOnlyModelDownload: Boolean = false,
  onRequestCameraPermission: () -> Unit,
  onOpenAccessibility: () -> Unit,
  onRequestNotificationPermission: () -> Unit,
  onDownloadHandModel: () -> Unit,
  onForceDownloadOverCellular: () -> Unit = onDownloadHandModel,
  onCancelDownloadHandModel: () -> Unit,
  onToggleWifiOnlyModelDownload: (Boolean) -> Unit = {},
  hasMicrophonePermission: Boolean = false,
  voiceModelState: VoiceModelState = VoiceModelState.NotInstalled,
  onRequestMicrophonePermission: () -> Unit = {},
  onDownloadVoiceModel: () -> Unit = {},
  onForceDownloadVoiceOverCellular: () -> Unit = onDownloadVoiceModel,
  onCancelDownloadVoiceModel: () -> Unit = {},
) {
  val gestoColors = LocalGestoColors.current
  val hasModelError = handModelState is HandModelState.Error
  val modelReady = handModelState is HandModelState.Ready

  Column(
    modifier = Modifier.fillMaxWidth().testTag("auth_permissions_card"),
    verticalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    LiquidGlassCard(
      borderAccentColor = if (hasCameraPermission) gestoColors.signalGreen else gestoColors.amberPulse,
      modifier = Modifier.fillMaxWidth().testTag("auth_camera_row"),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val accent = if (hasCameraPermission) gestoColors.signalGreen else gestoColors.amberPulse
        Box(
          modifier =
            Modifier.size(36.dp)
              .clip(CircleShape)
              .background(accent.copy(alpha = 0.14f))
              .border(1.dp, accent.copy(alpha = 0.34f), CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Videocam,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.camera_perm_title),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text =
              stringResource(
                if (hasCameraPermission) R.string.camera_perm_granted_desc
                else R.string.camera_perm_needed_desc
              ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (hasCameraPermission) {
          StatusBadgePill(
            label = stringResource(R.string.status_permitted),
            color = gestoColors.signalGreen,
          )
        } else {
          LiquidPearlButton(
            onClick = onRequestCameraPermission,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 40.dp).testTag("auth_camera_button"),
          ) {
            Text(
              text = stringResource(R.string.action_allow),
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
            )
          }
        }
      }
    }

    LiquidGlassCard(
      borderAccentColor =
        if (isAccessibilityEnabled) gestoColors.signalGreen else gestoColors.amberPulse,
      modifier = Modifier.fillMaxWidth().testTag("auth_accessibility_row"),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val accent =
          if (isAccessibilityEnabled) gestoColors.signalGreen else gestoColors.amberPulse
        Box(
          modifier =
            Modifier.size(36.dp)
              .clip(CircleShape)
              .background(accent.copy(alpha = 0.14f))
              .border(1.dp, accent.copy(alpha = 0.34f), CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.AccessibilityNew,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text =
              stringResource(
                if (isAccessibilityDisconnectedBySystem) R.string.accessibility_disconnected_title
                else R.string.accessibility_missing_title
              ),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text =
              when {
                isAccessibilityEnabled -> stringResource(R.string.accessibility_active_desc)
                isAccessibilityDisconnectedBySystem ->
                  stringResource(R.string.accessibility_disconnected_desc)
                else -> stringResource(R.string.accessibility_missing_desc)
              },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (isAccessibilityEnabled) {
          StatusBadgePill(
            label = stringResource(R.string.status_active),
            color = gestoColors.signalGreen,
          )
        } else {
          LiquidGlassPillButton(
            onClick = onOpenAccessibility,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 40.dp).testTag("setup_accessibility_button"),
          ) {
            Text(
              stringResource(
                if (isAccessibilityDisconnectedBySystem) R.string.action_reconnect
                else R.string.action_activate
              ),
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
            )
          }
        }
      }
    }

    LiquidGlassCard(
      borderAccentColor = if (hasNotificationPermission) gestoColors.signalGreen else null,
      modifier = Modifier.fillMaxWidth().testTag("auth_notifications_row"),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val accent =
          if (hasNotificationPermission) gestoColors.signalGreen else MaterialTheme.colorScheme.primary
        Box(
          modifier =
            Modifier.size(36.dp)
              .clip(CircleShape)
              .background(accent.copy(alpha = 0.14f))
              .border(1.dp, accent.copy(alpha = 0.3f), CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.NotificationsActive,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.notifications_title),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text =
              stringResource(
                if (hasNotificationPermission) R.string.notifications_active_desc
                else R.string.notifications_needed_desc
              ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (hasNotificationPermission) {
          StatusBadgePill(
            label = stringResource(R.string.status_permitted),
            color = gestoColors.signalGreen,
          )
        } else {
          LiquidGlassPillButton(
            onClick = onRequestNotificationPermission,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 40.dp).testTag("auth_notifications_button"),
          ) {
            Text(
              text = stringResource(R.string.action_allow),
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
            )
          }
        }
      }
    }

    LiquidGlassCard(
      borderAccentColor = if (hasMicrophonePermission) gestoColors.signalGreen else null,
      modifier = Modifier.fillMaxWidth().testTag("auth_microphone_row"),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val accent =
          if (hasMicrophonePermission) gestoColors.signalGreen else MaterialTheme.colorScheme.primary
        Box(
          modifier =
            Modifier.size(36.dp)
              .clip(CircleShape)
              .background(accent.copy(alpha = 0.14f))
              .border(1.dp, accent.copy(alpha = 0.3f), CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.voice_perm_title),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text =
              stringResource(
                if (hasMicrophonePermission) R.string.voice_perm_granted_desc
                else R.string.voice_perm_needed_desc
              ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        Spacer(modifier = Modifier.width(8.dp))
        if (hasMicrophonePermission) {
          StatusBadgePill(
            label = stringResource(R.string.status_permitted),
            color = gestoColors.signalGreen,
          )
        } else {
          LiquidGlassPillButton(
            onClick = onRequestMicrophonePermission,
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.heightIn(min = 40.dp).testTag("auth_microphone_button"),
          ) {
            Text(
              text = stringResource(R.string.action_allow),
              style = MaterialTheme.typography.labelMedium,
              maxLines = 1,
            )
          }
        }
      }
    }

    LiquidGlassCard(
      borderAccentColor =
        when {
          modelReady -> gestoColors.signalGreen
          hasModelError -> MaterialTheme.colorScheme.error
          else -> gestoColors.amberPulse
        },
      modifier = Modifier.fillMaxWidth().testTag("auth_model_row"),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val iconAccent =
            when {
              modelReady -> gestoColors.signalGreen
              hasModelError -> MaterialTheme.colorScheme.error
              else -> MaterialTheme.colorScheme.primary
            }
          Box(
            modifier =
              Modifier.size(36.dp)
                .clip(CircleShape)
                .background(iconAccent.copy(alpha = 0.12f))
                .border(1.dp, iconAccent.copy(alpha = 0.28f), CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.AutoAwesome,
              contentDescription = null,
              tint = iconAccent,
              modifier = Modifier.size(18.dp),
            )
          }
          Spacer(modifier = Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.neural_21p_title),
              style = MaterialTheme.typography.titleSmall,
            )
            Text(
              text =
                when (handModelState) {
                  is HandModelState.Ready -> stringResource(R.string.neural_21p_ready_desc)
                  is HandModelState.Downloading ->
                    stringResource(
                      R.string.neural_21p_downloading,
                      (handModelState.progress * 100).toInt(),
                    )
                  is HandModelState.WaitingWifi -> stringResource(R.string.neural_21p_waiting_wifi)
                  is HandModelState.Error -> handModelState.message
                  else -> stringResource(R.string.neural_21p_preparing)
                },
              style = MaterialTheme.typography.bodySmall,
              color =
                if (hasModelError) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          when {
            modelReady ->
              StatusBadgePill(
                label = stringResource(R.string.status_ready),
                color = gestoColors.signalGreen,
              )
            handModelState is HandModelState.Downloading -> {
              LiquidGlassPillButton(
                onClick = onCancelDownloadHandModel,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 40.dp).testTag("cancel_download_21p_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.action_cancel),
                  modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.labelSmall)
              }
            }
            handModelState is HandModelState.WaitingWifi -> {
              LiquidPearlButton(
                onClick = onForceDownloadOverCellular,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 40.dp).testTag("quick_install_21p_button"),
              ) {
                Text(
                  text = stringResource(R.string.action_use_mobile_data),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              }
            }
            else -> {
              LiquidPearlButton(
                onClick = onDownloadHandModel,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 40.dp).testTag("quick_install_21p_button"),
              ) {
                Text(
                  text =
                    if (hasModelError) stringResource(R.string.action_retry)
                    else stringResource(R.string.action_download),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              }
            }
          }
        }
        if (handModelState is HandModelState.Downloading) {
          LinearProgressIndicator(
            progress = { handModelState.progress.coerceIn(0f, 1f) },
            color = Color(0xFFF5F5F7),
            trackColor = Color.White.copy(alpha = 0.1f),
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
          )
        }
        if (!modelReady) {
          WifiOnlyModelDownloadToggle(
            wifiOnlyModelDownload = wifiOnlyModelDownload,
            onToggleWifiOnlyModelDownload = onToggleWifiOnlyModelDownload,
          )
        }
      }
    }

    val voiceModelReady = voiceModelState is VoiceModelState.Ready
    val hasVoiceModelError = voiceModelState is VoiceModelState.Error

    LiquidGlassCard(
      borderAccentColor =
        when {
          voiceModelReady -> gestoColors.signalGreen
          hasVoiceModelError -> MaterialTheme.colorScheme.error
          else -> gestoColors.amberPulse
        },
      modifier = Modifier.fillMaxWidth().testTag("auth_voice_model_row"),
    ) {
      Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          val iconAccent =
            when {
              voiceModelReady -> gestoColors.signalGreen
              hasVoiceModelError -> MaterialTheme.colorScheme.error
              else -> MaterialTheme.colorScheme.primary
            }
          Box(
            modifier =
              Modifier.size(36.dp)
                .clip(CircleShape)
                .background(iconAccent.copy(alpha = 0.12f))
                .border(1.dp, iconAccent.copy(alpha = 0.28f), CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.GraphicEq,
              contentDescription = null,
              tint = iconAccent,
              modifier = Modifier.size(18.dp),
            )
          }
          Spacer(modifier = Modifier.width(10.dp))
          Column(modifier = Modifier.weight(1f)) {
            Text(
              text = stringResource(R.string.voice_model_title),
              style = MaterialTheme.typography.titleSmall,
            )
            Text(
              text =
                when (voiceModelState) {
                  is VoiceModelState.Ready -> stringResource(R.string.voice_model_ready_desc)
                  is VoiceModelState.Downloading ->
                    stringResource(
                      R.string.voice_model_downloading,
                      (voiceModelState.progress * 100).toInt(),
                    )
                  is VoiceModelState.WaitingWifi -> stringResource(R.string.voice_model_waiting_wifi)
                  is VoiceModelState.Error -> voiceModelState.message
                  else -> stringResource(R.string.voice_model_preparing)
                },
              style = MaterialTheme.typography.bodySmall,
              color =
                if (hasVoiceModelError) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Spacer(modifier = Modifier.width(8.dp))
          when {
            voiceModelReady ->
              StatusBadgePill(
                label = stringResource(R.string.status_ready),
                color = gestoColors.signalGreen,
              )
            voiceModelState is VoiceModelState.Downloading -> {
              LiquidGlassPillButton(
                onClick = onCancelDownloadVoiceModel,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.heightIn(min = 40.dp).testTag("cancel_download_voice_button"),
              ) {
                Icon(
                  imageVector = Icons.Rounded.Close,
                  contentDescription = stringResource(R.string.action_cancel),
                  modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.labelSmall)
              }
            }
            voiceModelState is VoiceModelState.WaitingWifi -> {
              LiquidPearlButton(
                onClick = onForceDownloadVoiceOverCellular,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 40.dp).testTag("quick_install_voice_button"),
              ) {
                Text(
                  text = stringResource(R.string.action_use_mobile_data),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              }
            }
            else -> {
              LiquidPearlButton(
                onClick = onDownloadVoiceModel,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                modifier = Modifier.heightIn(min = 40.dp).testTag("quick_install_voice_button"),
              ) {
                Text(
                  text =
                    if (hasVoiceModelError) stringResource(R.string.action_retry)
                    else stringResource(R.string.action_download),
                  style = MaterialTheme.typography.labelMedium,
                  maxLines = 1,
                )
              }
            }
          }
        }
        if (voiceModelState is VoiceModelState.Downloading) {
          LinearProgressIndicator(
            progress = { voiceModelState.progress.coerceIn(0f, 1f) },
            color = Color(0xFFF5F5F7),
            trackColor = Color.White.copy(alpha = 0.1f),
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
          )
        }
        if (modelReady && !voiceModelReady) {
          WifiOnlyModelDownloadToggle(
            wifiOnlyModelDownload = wifiOnlyModelDownload,
            onToggleWifiOnlyModelDownload = onToggleWifiOnlyModelDownload,
          )
        }
      }
    }
  }
}

@Composable
private fun WifiOnlyModelDownloadToggle(
  wifiOnlyModelDownload: Boolean,
  onToggleWifiOnlyModelDownload: (Boolean) -> Unit,
) {
  HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = stringResource(R.string.wifi_only_download_title),
        style = MaterialTheme.typography.labelLarge,
      )
      Text(
        text = stringResource(R.string.wifi_only_download_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Spacer(modifier = Modifier.width(8.dp))
    Switch(
      checked = wifiOnlyModelDownload,
      onCheckedChange = onToggleWifiOnlyModelDownload,
      colors =
        SwitchDefaults.colors(
          checkedThumbColor = Color(0xFF09090B),
          checkedTrackColor = Color(0xFFF5F5F7),
          checkedBorderColor = Color.White.copy(alpha = 0.85f),
          uncheckedThumbColor = Color(0xFFD6D3CB),
          uncheckedTrackColor = Color.White.copy(alpha = 0.1f),
          uncheckedBorderColor = Color.White.copy(alpha = 0.18f),
        ),
      modifier = Modifier.testTag("wifi_only_model_switch"),
    )
  }
}
