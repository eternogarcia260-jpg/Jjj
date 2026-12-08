package com.aistudio.gestocam.vnxrkq.ui.screens.sheets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import java.util.Locale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import com.aistudio.gestocam.vnxrkq.ui.MainUiState
import com.aistudio.gestocam.vnxrkq.ui.screens.LiquidGlassCard
import com.aistudio.gestocam.vnxrkq.ui.screens.LiquidPearlButton
import com.aistudio.gestocam.vnxrkq.ui.theme.LocalGestoColors
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState

@Composable
internal fun BackgroundControlCard(
  uiState: MainUiState,
  hasNotificationPermission: Boolean,
  onToggleBackground: (Boolean) -> Unit,
) {
  val gestoColors = LocalGestoColors.current
  LiquidGlassCard(
    borderAccentColor = if (uiState.isBackgroundRunning) gestoColors.signalGreen else null,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Box(
        modifier =
          Modifier.size(34.dp)
            .clip(CircleShape)
            .background(
              if (uiState.isBackgroundRunning) gestoColors.signalGreen.copy(alpha = 0.15f)
              else Color.White.copy(alpha = 0.06f)
            )
            .border(
              1.dp,
              if (uiState.isBackgroundRunning) gestoColors.signalGreen.copy(alpha = 0.36f)
              else Color.White.copy(alpha = 0.14f),
              CircleShape,
            ),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = Icons.Rounded.Layers,
          contentDescription = null,
          tint =
            if (uiState.isBackgroundRunning) gestoColors.signalGreen
            else MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(18.dp),
        )
      }
      Spacer(modifier = Modifier.width(10.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.bg_control_title),
          style = MaterialTheme.typography.titleSmall,
        )
        Text(
          text =
            when {
              uiState.isBackgroundRunning && !uiState.isAccessibilityEnabled ->
                stringResource(R.string.bg_control_missing_accessibility_warning)
              uiState.isBackgroundRunning && !hasNotificationPermission ->
                stringResource(R.string.bg_control_active_minimal)
              uiState.isBackgroundRunning -> stringResource(R.string.bg_control_active_minimal)
              uiState.isAccessibilityEnabled -> stringResource(R.string.bg_control_idle)
              else -> stringResource(R.string.bg_control_requires_accessibility)
            },
          style = MaterialTheme.typography.bodySmall,
          color =
            if (
              uiState.isBackgroundRunning &&
                (!uiState.isAccessibilityEnabled || !hasNotificationPermission)
            ) {
              gestoColors.amberPulse
            } else {
              MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
      }
      Switch(
        checked = uiState.isBackgroundRunning,
        onCheckedChange = onToggleBackground,
        colors =
          SwitchDefaults.colors(
            checkedThumbColor = Color(0xFF09090B),
            checkedTrackColor = Color(0xFFF5F5F7),
            checkedBorderColor = Color.White.copy(alpha = 0.85f),
            uncheckedThumbColor = Color(0xFFD6D3CB),
            uncheckedTrackColor = Color.White.copy(alpha = 0.1f),
            uncheckedBorderColor = Color.White.copy(alpha = 0.18f),
          ),
        modifier = Modifier.testTag("background_service_switch"),
      )
    }
  }
}

@Composable
internal fun WandPointerModeCard(
  selectedMode: WandPointerMode,
  isWandActive: Boolean,
  onSelectMode: (WandPointerMode) -> Unit,
) {
  val gestoColors = LocalGestoColors.current
  LiquidGlassCard(
    borderAccentColor = if (isWandActive) gestoColors.signalGreen else null,
    modifier = Modifier.fillMaxWidth().testTag("wand_pointer_card"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier =
            Modifier.size(34.dp)
              .clip(CircleShape)
              .background(
                if (isWandActive) gestoColors.signalGreen.copy(alpha = 0.16f)
                else Color.White.copy(alpha = 0.06f)
              )
              .border(
                1.dp,
                if (isWandActive) gestoColors.signalGreen.copy(alpha = 0.38f)
                else Color.White.copy(alpha = 0.14f),
                CircleShape,
              ),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.TouchApp,
            contentDescription = null,
            tint =
              if (isWandActive) gestoColors.signalGreen
              else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
          text = stringResource(R.string.wand_card_title),
          style = MaterialTheme.typography.titleSmall,
        )
      }

      Row(
        modifier =
          Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(1.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(16.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
      ) {
        WandPointerMode.entries.forEach { mode ->
          val isSelected = selectedMode == mode
          val label =
            when (mode) {
              WandPointerMode.AUTO_WAND -> stringResource(R.string.wand_mode_auto_short)
              WandPointerMode.ALWAYS_ON -> stringResource(R.string.wand_mode_fixed_short)
              WandPointerMode.OFF -> stringResource(R.string.wand_mode_off_short)
            }
          val pillShape = RoundedCornerShape(12.dp)
          Box(
            contentAlignment = Alignment.Center,
            modifier =
              Modifier.weight(1f)
                .heightIn(min = 44.dp)
                .clip(pillShape)
                .then(
                  if (isSelected) {
                    Modifier.background(
                        Brush.verticalGradient(
                          listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.09f))
                        ),
                        pillShape,
                      )
                      .border(1.dp, Color.White.copy(alpha = 0.28f), pillShape)
                  } else {
                    Modifier
                  }
                )
                .semantics(mergeDescendants = true) {
                  role = Role.RadioButton
                  selected = isSelected
                }
                .clickable { onSelectMode(mode) }
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .testTag("wand_mode_${mode.name.lowercase()}"),
          ) {
            Text(
              text = label,
              style = MaterialTheme.typography.labelMedium,
              color = if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }

      Text(
        text = selectedMode.description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
internal fun VoiceControlCard(
  uiState: MainUiState,
  hasMicrophonePermission: Boolean,
  onToggleVoiceControl: (Boolean) -> Unit,
  onSelectProtectionMode: (VoiceProtectionMode) -> Unit,
  onDownloadVoiceModel: () -> Unit = {},
  onForceDownloadVoiceOverCellular: () -> Unit = onDownloadVoiceModel,
) {
  val gestoColors = LocalGestoColors.current
  val voiceModelState = uiState.voiceModelState
  val isListening = uiState.telemetry.isVoiceListening
  val isGuarded = uiState.telemetry.isVoicePlaybackGuarded
  val hasAttentionWarning =
    uiState.voiceControlEnabled &&
      (!hasMicrophonePermission ||
        voiceModelState is VoiceModelState.Error ||
        voiceModelState is VoiceModelState.WaitingWifi ||
        (voiceModelState !is VoiceModelState.Ready && voiceModelState !is VoiceModelState.Downloading))
  val accentColor =
    when {
      hasAttentionWarning -> gestoColors.amberPulse
      isListening && isGuarded -> gestoColors.amberPulse
      isListening -> gestoColors.signalGreen
      voiceModelState is VoiceModelState.Downloading || voiceModelState is VoiceModelState.WaitingWifi ->
        gestoColors.amberPulse
      else -> null
    }
  val statusText =
    when {
      !uiState.voiceControlEnabled ->
        when (voiceModelState) {
          is VoiceModelState.Downloading ->
            stringResource(R.string.voice_model_downloading, (voiceModelState.progress * 100).toInt())
          is VoiceModelState.WaitingWifi -> stringResource(R.string.voice_model_waiting_wifi)
          is VoiceModelState.Error -> voiceModelState.message
          is VoiceModelState.Ready -> stringResource(R.string.voice_control_ready_idle_desc)
          else -> stringResource(R.string.voice_control_idle_desc)
        }
      !hasMicrophonePermission -> stringResource(R.string.voice_control_missing_mic_desc)
      voiceModelState is VoiceModelState.Downloading ->
        stringResource(R.string.voice_model_downloading, (voiceModelState.progress * 100).toInt())
      voiceModelState is VoiceModelState.WaitingWifi ->
        stringResource(R.string.voice_model_waiting_wifi)
      voiceModelState is VoiceModelState.Error -> voiceModelState.message
      voiceModelState !is VoiceModelState.Ready ->
        stringResource(R.string.voice_control_missing_model_desc)
      isListening && isGuarded -> stringResource(R.string.voice_control_guarded_desc)
      isListening -> stringResource(R.string.voice_control_active_desc)
      else -> stringResource(R.string.voice_control_standby_desc)
    }

  LiquidGlassCard(
    borderAccentColor = accentColor,
    modifier = Modifier.fillMaxWidth().testTag("voice_control_card"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        val iconTint =
          when {
            hasAttentionWarning || (isListening && isGuarded) -> gestoColors.amberPulse
            isListening -> gestoColors.signalGreen
            voiceModelState is VoiceModelState.Downloading || voiceModelState is VoiceModelState.WaitingWifi ->
              gestoColors.amberPulse
            else -> MaterialTheme.colorScheme.primary
          }
        Box(
          modifier =
            Modifier.size(34.dp)
              .clip(CircleShape)
              .background(
                if (
                  isListening ||
                    hasAttentionWarning ||
                    voiceModelState is VoiceModelState.Downloading ||
                    voiceModelState is VoiceModelState.WaitingWifi
                ) {
                  iconTint.copy(alpha = 0.15f)
                } else {
                  Color.White.copy(alpha = 0.06f)
                }
              )
              .border(
                1.dp,
                if (
                  isListening ||
                    hasAttentionWarning ||
                    voiceModelState is VoiceModelState.Downloading ||
                    voiceModelState is VoiceModelState.WaitingWifi
                ) {
                  iconTint.copy(alpha = 0.36f)
                } else {
                  Color.White.copy(alpha = 0.14f)
                },
                CircleShape,
              ),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Mic,
            contentDescription = null,
            tint = iconTint,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.voice_control_title),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color =
              if (
                hasAttentionWarning ||
                  (isListening && isGuarded) ||
                  voiceModelState is VoiceModelState.Error ||
                  voiceModelState is VoiceModelState.WaitingWifi
              ) {
                gestoColors.amberPulse
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
          )
        }
        if (voiceModelState is VoiceModelState.WaitingWifi) {
          LiquidPearlButton(
            onClick = onForceDownloadVoiceOverCellular,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier.padding(end = 8.dp).heightIn(min = 36.dp),
          ) {
            Text(
              text = stringResource(R.string.action_use_mobile_data),
              style = MaterialTheme.typography.labelSmall,
              maxLines = 1,
            )
          }
        } else if (voiceModelState is VoiceModelState.NotInstalled || voiceModelState is VoiceModelState.Error) {
          LiquidPearlButton(
            onClick = onDownloadVoiceModel,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier.padding(end = 8.dp).heightIn(min = 36.dp),
          ) {
            Text(
              text =
                if (voiceModelState is VoiceModelState.Error) stringResource(R.string.action_retry)
                else stringResource(R.string.action_download),
              style = MaterialTheme.typography.labelSmall,
              maxLines = 1,
            )
          }
        }
        Switch(
          checked = uiState.voiceControlEnabled,
          onCheckedChange = onToggleVoiceControl,
          colors =
            SwitchDefaults.colors(
              checkedThumbColor = Color(0xFF09090B),
              checkedTrackColor = Color(0xFFF5F5F7),
              checkedBorderColor = Color.White.copy(alpha = 0.85f),
              uncheckedThumbColor = Color(0xFFD6D3CB),
              uncheckedTrackColor = Color.White.copy(alpha = 0.1f),
              uncheckedBorderColor = Color.White.copy(alpha = 0.18f),
            ),
          modifier = Modifier.testTag("voice_control_switch"),
        )
      }

      if (voiceModelState is VoiceModelState.Downloading) {
        LinearProgressIndicator(
          progress = { voiceModelState.progress.coerceIn(0f, 1f) },
          color = Color(0xFFF5F5F7),
          trackColor = Color.White.copy(alpha = 0.1f),
          modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
        )
      }

      if (uiState.voiceControlEnabled) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = stringResource(R.string.voice_protection_mode_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color.White.copy(alpha = 0.045f))
                .border(1.dp, Color.White.copy(alpha = 0.11f), RoundedCornerShape(16.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            VoiceProtectionMode.entries.forEach { mode ->
              val isSelected = uiState.voiceProtectionMode == mode
              val pillShape = RoundedCornerShape(12.dp)
              Box(
                contentAlignment = Alignment.Center,
                modifier =
                  Modifier.weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(pillShape)
                    .then(
                      if (isSelected) {
                        Modifier.background(
                            Brush.verticalGradient(
                              listOf(Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.09f))
                            ),
                            pillShape,
                          )
                          .border(1.dp, Color.White.copy(alpha = 0.28f), pillShape)
                      } else {
                        Modifier
                      }
                    )
                    .semantics(mergeDescendants = true) {
                      role = Role.RadioButton
                      selected = isSelected
                    }
                    .clickable { onSelectProtectionMode(mode) }
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .testTag("voice_mode_${mode.name.lowercase()}"),
              ) {
                Text(
                  text = mode.shortLabel,
                  style = MaterialTheme.typography.labelSmall,
                  color =
                    if (isSelected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                )
              }
            }
          }
          Text(
            text = uiState.voiceProtectionMode.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}

@Composable
internal fun EngineDiagnosticsCard(
  telemetry: DetectorTelemetry,
  modifier: Modifier = Modifier,
) {
  val formatMs: (Float) -> String = { ms ->
    if (ms > 0f && ms.isFinite()) "${String.format(Locale.US, "%.1f", ms)} ms" else "— ms"
  }
  val standbyLabel = stringResource(R.string.engine_diag_standby)
  val engineLabel =
    telemetry.activeDelegate?.let { delegate -> "MediaPipe · $delegate" }
      ?: if (telemetry.isMediaPipeActive) "MediaPipe" else standbyLabel

  val gestoColors = LocalGestoColors.current
  val totalSeconds = (telemetry.sessionDurationMs / 1000L).coerceAtLeast(0L)
  val sessionMinutes = totalSeconds / 60L
  val sessionSeconds = totalSeconds % 60L
  val sessionSummaryText =
    if (telemetry.sessionTotalFrames > 0L) {
      stringResource(
        R.string.engine_diag_session_summary,
        sessionMinutes,
        sessionSeconds,
        telemetry.sessionTotalFrames,
        telemetry.maxInferenceLatencyMs,
      )
    } else {
      stringResource(R.string.engine_diag_session_empty)
    }

  LiquidGlassCard(
    borderAccentColor = if (telemetry.isPerformanceDegraded) gestoColors.amberPulse else null,
    modifier = modifier.fillMaxWidth().testTag("engine_diagnostics_card"),
  ) {
    Column(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Box(
          modifier =
            Modifier.size(34.dp)
              .clip(CircleShape)
              .background(Color.White.copy(alpha = 0.06f))
              .border(1.dp, Color.White.copy(alpha = 0.14f), CircleShape),
          contentAlignment = Alignment.Center,
        ) {
          Icon(
            imageVector = Icons.Rounded.Speed,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
          )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = stringResource(R.string.engine_diag_title),
            style = MaterialTheme.typography.titleSmall,
          )
          Text(
            text = engineLabel,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
          )
        }
        Text(
          text =
            stringResource(
              R.string.engine_diag_fps_desc,
              telemetry.fps,
              telemetry.droppedFramesCount,
            ),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        val tileShape = RoundedCornerShape(14.dp)
        listOf(
          "p50" to formatMs(telemetry.inferenceLatencyP50Ms),
          "p95" to formatMs(telemetry.inferenceLatencyP95Ms),
          "p99" to formatMs(telemetry.inferenceLatencyP99Ms),
        ).forEach { (label, value) ->
          Box(
            modifier =
              Modifier.weight(1f)
                .clip(tileShape)
                .background(Color.White.copy(alpha = 0.045f), tileShape)
                .border(1.dp, Color.White.copy(alpha = 0.11f), tileShape),
          ) {
            Column(
              modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
              Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
              Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
              )
            }
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
      ) {
        Text(
          text = sessionSummaryText,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f).testTag("session_health_summary"),
        )
        if (telemetry.isPerformanceDegraded) {
          val badgeShape = RoundedCornerShape(8.dp)
          Box(
            modifier =
              Modifier.padding(start = 8.dp)
                .clip(badgeShape)
                .background(gestoColors.amberPulse.copy(alpha = 0.16f), badgeShape)
                .border(1.dp, gestoColors.amberPulse.copy(alpha = 0.42f), badgeShape)
                .padding(horizontal = 8.dp, vertical = 3.dp)
                .testTag("session_degradation_badge"),
          ) {
            Text(
              text = stringResource(R.string.engine_diag_degraded, telemetry.latencyDriftRatio),
              style = MaterialTheme.typography.labelSmall,
              color = gestoColors.amberPulse,
              maxLines = 1,
            )
          }
        }
      }
    }
  }
}
