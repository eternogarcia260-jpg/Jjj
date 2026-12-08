package com.aistudio.gestocam.vnxrkq.ui.components

import android.os.SystemClock
import androidx.camera.core.Preview
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Gesture
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aistudio.gestocam.vnxrkq.R
import com.aistudio.gestocam.vnxrkq.data.GesturePreferencesRepository
import com.aistudio.gestocam.vnxrkq.model.DetectorTelemetry
import com.aistudio.gestocam.vnxrkq.model.GestureType
import com.aistudio.gestocam.vnxrkq.model.PipelineStage
import com.aistudio.gestocam.vnxrkq.service.DetectorCoordinator
import com.aistudio.gestocam.vnxrkq.ui.theme.LocalGestoColors
import com.aistudio.gestocam.vnxrkq.voice.VoiceModelState
import kotlinx.coroutines.delay

@Composable
fun CameraHudView(
  isDetectorActive: Boolean,
  hasCameraPermission: Boolean,
  isBackgroundRunning: Boolean,
  isCameraYielded: Boolean = false,
  telemetry: DetectorTelemetry,
  cameraError: String?,
  modifier: Modifier = Modifier,
  allowPreviewAttach: Boolean = true,
  mirrorHorizontal: Boolean = true,
  isFrontCamera: Boolean = true,
  voiceModelState: VoiceModelState = VoiceModelState.NotInstalled,
) {
  val gestoColors = LocalGestoColors.current
  val primaryColor = MaterialTheme.colorScheme.primary
  val secondaryColor = gestoColors.signalGreen
  val amberColor = gestoColors.amberPulse

  var showGestureBanner by remember { mutableStateOf(false) }
  var bannerLabel by remember { mutableStateOf<String?>(null) }
  var bannerGesture by remember { mutableStateOf<GestureType?>(null) }
  var bannerIsVoice by remember { mutableStateOf(false) }
  var bannerToken by remember { mutableLongStateOf(0L) }
  var bannerDurationMs by remember { mutableLongStateOf(1300L) }
  var lastShownBannerElapsedMs by remember { mutableLongStateOf(telemetry.lastDetectionElapsedMs) }
  var lastShownBannerTs by remember { mutableLongStateOf(telemetry.lastDetectionTimestamp) }
  var lastShownWandClickTs by remember { mutableLongStateOf(telemetry.lastWandClickTimestamp) }
  var lastShownVoiceElapsedMs by remember { mutableLongStateOf(telemetry.lastVoiceCommandElapsedMs) }
  var lastShownVoiceTs by remember { mutableLongStateOf(telemetry.lastVoiceCommandTimestamp) }
  val wandClickBannerLabel = stringResource(R.string.hud_banner_wand_click)

  LaunchedEffect(isDetectorActive, showGestureBanner, bannerToken) {
    if (!isDetectorActive) {
      showGestureBanner = false
      return@LaunchedEffect
    }
    if (!showGestureBanner || bannerToken == 0L) return@LaunchedEffect
    val activeToken = bannerToken
    delay(bannerDurationMs)
    if (bannerToken == activeToken) {
      showGestureBanner = false
    }
  }

  LaunchedEffect(
    telemetry.lastDetectionTimestamp,
    telemetry.lastDetectionElapsedMs,
    telemetry.lastWandClickTimestamp,
    telemetry.lastVoiceCommandTimestamp,
    telemetry.lastVoiceCommandElapsedMs,
    isDetectorActive,
  ) {
    if (!isDetectorActive) {
      return@LaunchedEffect
    }
    val voiceElapsed = telemetry.lastVoiceCommandElapsedMs
    val voiceTs = telemetry.lastVoiceCommandTimestamp
    val voiceLabel = telemetry.lastVoiceCommandLabel
    val isVoiceFresh =
      !voiceLabel.isNullOrBlank() &&
        if (voiceElapsed > 0L) {
          val ageMs = SystemClock.elapsedRealtime() - voiceElapsed
          voiceElapsed > lastShownVoiceElapsedMs && ageMs in 0L..2500L
        } else {
          val ageMs = System.currentTimeMillis() - voiceTs
          voiceTs > lastShownVoiceTs && ageMs in 0L..2500L
        }
    if (isVoiceFresh) {
      if (voiceElapsed > 0L) lastShownVoiceElapsedMs = voiceElapsed
      lastShownVoiceTs = voiceTs
      bannerGesture = null
      bannerIsVoice = true
      bannerLabel = voiceLabel
      bannerDurationMs = 1500L
      bannerToken += 1L
      showGestureBanner = true
      return@LaunchedEffect
    }
    val wandClickTs = telemetry.lastWandClickTimestamp
    if (wandClickTs > lastShownWandClickTs && (System.currentTimeMillis() - wandClickTs) in 0L..2500L) {
      lastShownWandClickTs = wandClickTs
      bannerGesture = null
      bannerIsVoice = false
      bannerLabel = wandClickBannerLabel
      bannerDurationMs = 950L
      bannerToken += 1L
      showGestureBanner = true
      return@LaunchedEffect
    }
    val elapsed = telemetry.lastDetectionElapsedMs
    val ts = telemetry.lastDetectionTimestamp
    val detected = telemetry.lastDetectedGesture
    val customName = telemetry.lastCustomGestureName
    val isFresh =
      if (elapsed > 0L) {
        val ageMs = SystemClock.elapsedRealtime() - elapsed
        elapsed > lastShownBannerElapsedMs && ageMs in 0L..2500L
      } else {
        val ageMs = System.currentTimeMillis() - ts
        ts > lastShownBannerTs && ageMs in 0L..2500L
      }
    if ((detected != null || customName != null) && isFresh) {
      if (elapsed > 0L) lastShownBannerElapsedMs = elapsed
      lastShownBannerTs = ts
      bannerGesture = detected
      bannerIsVoice = false
      bannerLabel =
        customName
          ?: detected?.let { GesturePreferencesRepository.defaultActionFor(it).displayName }
          ?: detected?.displayName
      bannerDurationMs = 1300L
      bannerToken += 1L
      showGestureBanner = true
    }
  }

  val animatedHold by
    animateFloatAsState(
      targetValue = telemetry.holdProgress,
      animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
      label = "holdProgress",
    )

  val statusDotColor =
    when {
      !isDetectorActive -> Color(0xFF6E6D68)
      telemetry.isUserSoftPaused -> amberColor
      telemetry.pipelineStage == PipelineStage.REFRACTORY -> Color(0xFFE8E6E0)
      else -> secondaryColor
    }

  Box(
    modifier =
      modifier
        .clip(RoundedCornerShape(26.dp))
        .background(Color.Black)
        .border(
          width = 1.dp,
          brush =
            Brush.verticalGradient(
              colors =
                if (isDetectorActive) {
                  listOf(
                    Color.White.copy(alpha = 0.38f),
                    Color.White.copy(alpha = 0.14f),
                    amberColor.copy(alpha = 0.25f),
                  )
                } else {
                  listOf(
                    Color.White.copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.06f),
                  )
                }
            ),
          shape = RoundedCornerShape(26.dp),
        )
  ) {
    if (hasCameraPermission && isDetectorActive && (cameraError == null || isCameraYielded)) {
      val lifecycleOwner = LocalLifecycleOwner.current
      var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }
      var lastAttachedProvider by remember {
        mutableStateOf<Preview.SurfaceProvider?>(null)
      }

      AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
          PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            previewViewRef = this
            if (
              allowPreviewAttach &&
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            ) {
              val sp = surfaceProvider
              lastAttachedProvider = sp
              DetectorCoordinator.attachPreviewSurface(sp)
            }
          }
        },
        update = { previewView ->
          previewViewRef = previewView
          if (
            allowPreviewAttach &&
              lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
          ) {
            val sp = previewView.surfaceProvider
            if (lastAttachedProvider !== sp) {
              lastAttachedProvider = sp
              DetectorCoordinator.attachPreviewSurface(sp)
            }
          } else if (!allowPreviewAttach && lastAttachedProvider != null) {
            lastAttachedProvider = null
            DetectorCoordinator.attachPreviewSurface(null)
          }
        },
      )

      DisposableEffect(lifecycleOwner, allowPreviewAttach) {
        val observer = LifecycleEventObserver { _, event ->
          when (event) {
            Lifecycle.Event.ON_START -> {
              if (allowPreviewAttach) {
                previewViewRef?.let { view ->
                  val sp = view.surfaceProvider
                  if (lastAttachedProvider !== sp) {
                    lastAttachedProvider = sp
                    DetectorCoordinator.attachPreviewSurface(sp)
                  }
                }
              }
            }
            Lifecycle.Event.ON_STOP -> {
              if (lastAttachedProvider != null) {
                lastAttachedProvider = null
                DetectorCoordinator.attachPreviewSurface(null)
              }
            }
            else -> Unit
          }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
          lifecycleOwner.lifecycle.removeObserver(observer)
          if (lastAttachedProvider != null) {
            lastAttachedProvider = null
            DetectorCoordinator.attachPreviewSurface(null)
          }
        }
      }

      Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
        val w = size.width
        val h = size.height
        val fallbackLandscape = w >= h
        val srcW =
          (if (telemetry.frameWidth > 0) telemetry.frameWidth
          else if (fallbackLandscape) 640 else 480)
            .toFloat()
        val srcH =
          (if (telemetry.frameHeight > 0) telemetry.frameHeight
          else if (fallbackLandscape) 480 else 640)
            .toFloat()
        val previewScale = maxOf(w / srcW, h / srcH)
        val drawnW = srcW * previewScale
        val drawnH = srcH * previewScale
        val offsetX = (w - drawnW) * 0.5f
        val offsetY = (h - drawnH) * 0.5f
        val shouldFlipXToMatchPreview = isFrontCamera != mirrorHorizontal
        fun mapX(nx: Float): Float =
          offsetX + (if (shouldFlipXToMatchPreview) (1f - nx) else nx) * drawnW
        fun mapY(ny: Float): Float = offsetY + ny * drawnH

        // Subtle corner framing brackets in warm platinum
        val bracketLen = 22.dp.toPx()
        val inset = 14.dp.toPx()
        val bracketColor = Color(0xFFF5F5F7).copy(alpha = 0.36f)
        val strokeW = 1.75.dp.toPx()
        drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), strokeW)
        drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + bracketLen), strokeW)
        drawLine(
          bracketColor,
          Offset(w - inset, inset),
          Offset(w - inset - bracketLen, inset),
          strokeW,
        )
        drawLine(
          bracketColor,
          Offset(w - inset, inset),
          Offset(w - inset, inset + bracketLen),
          strokeW,
        )
        drawLine(
          bracketColor,
          Offset(inset, h - inset),
          Offset(inset + bracketLen, h - inset),
          strokeW,
        )
        drawLine(
          bracketColor,
          Offset(inset, h - inset),
          Offset(inset, h - inset - bracketLen),
          strokeW,
        )
        drawLine(
          bracketColor,
          Offset(w - inset, h - inset),
          Offset(w - inset - bracketLen, h - inset),
          strokeW,
        )
        drawLine(
          bracketColor,
          Offset(w - inset, h - inset),
          Offset(w - inset, h - inset - bracketLen),
          strokeW,
        )

        // Crisp 21-point hand skeleton (only raised hand is tracked)
        val pts = telemetry.handPoints
        val pearlColor = Color(0xFFF5F5F7)
        val platinumColor = Color(0xFFA8A6A0)
        if (pts.size == 21) {
          for ((a, b) in telemetry.handConnections) {
            if (a in pts.indices && b in pts.indices) {
              drawLine(
                color = pearlColor.copy(alpha = 0.72f),
                start = Offset(mapX(pts[a].x), mapY(pts[a].y)),
                end = Offset(mapX(pts[b].x), mapY(pts[b].y)),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round,
              )
            }
          }
          pts.forEachIndexed { idx, pt ->
            val pos = Offset(mapX(pt.x), mapY(pt.y))
            val isIndexTip = idx == 8
            val isTip = idx == 4 || idx == 8 || idx == 12 || idx == 16 || idx == 20
            val wandTipHighlight = isIndexTip && (telemetry.isWandActive || telemetry.isOnlyIndexPose)
            val jointColor =
              when {
                wandTipHighlight && telemetry.isPointerDragging -> amberColor
                wandTipHighlight && telemetry.isWandClickLocked -> secondaryColor
                wandTipHighlight -> pearlColor
                idx == 0 -> amberColor
                isTip -> Color(0xFFE8E6E0)
                else -> platinumColor
              }
            if (wandTipHighlight) {
              drawCircle(
                color = jointColor.copy(alpha = 0.25f),
                radius = 12.dp.toPx(),
                center = pos,
              )
              if (telemetry.wandEntryProgress in 0.05f..0.99f && !telemetry.isWandActive) {
                val r = 14.dp.toPx()
                drawArc(
                  color = pearlColor,
                  startAngle = -90f,
                  sweepAngle = 360f * telemetry.wandEntryProgress,
                  useCenter = false,
                  topLeft = Offset(pos.x - r, pos.y - r),
                  size = Size(r * 2f, r * 2f),
                  style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round),
                )
              }
            }
            drawCircle(
              color = Color.White.copy(alpha = 0.94f),
              radius = (if (wandTipHighlight) 6.2f else if (isTip) 4.6f else 3.4f).dp.toPx(),
              center = pos,
            )
            drawCircle(
              color = jointColor,
              radius = (if (wandTipHighlight) 4.4f else if (isTip) 3.2f else 2.2f).dp.toPx(),
              center = pos,
            )
          }
        } else if (pts.isNotEmpty()) {
          val pos = Offset(mapX(pts.last().x), mapY(pts.last().y))
          drawCircle(
            color = pearlColor.copy(alpha = 0.2f),
            radius = 20.dp.toPx(),
            center = pos,
          )
          drawCircle(
            color = pearlColor.copy(alpha = 0.85f),
            radius = 12.dp.toPx(),
            center = pos,
            style = Stroke(width = 2.dp.toPx()),
          )
        }

        // Open palm hold progress ring
        if (animatedHold > 0.05f) {
          val arcSize = 84.dp.toPx()
          val topLeft = Offset((w - arcSize) / 2f, (h - arcSize) / 2f)
          drawArc(
            color = secondaryColor,
            startAngle = -90f,
            sweepAngle = 360f * animatedHold,
            useCenter = false,
            topLeft = topLeft,
            size = Size(arcSize, arcSize),
            style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round),
          )
        }
      }

      if (isCameraYielded && cameraError != null) {
        Column(
          modifier = Modifier.fillMaxSize().background(Color(0xD9000000)).padding(24.dp),
          verticalArrangement = Arrangement.Center,
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Box(
            modifier =
              Modifier.size(58.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.07f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector = Icons.Rounded.Cameraswitch,
              contentDescription = null,
              tint = amberColor,
              modifier = Modifier.size(28.dp),
            )
          }
          Spacer(modifier = Modifier.height(12.dp))
          Text(
            text = cameraError,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
          )
        }
      }
    } else {
      BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isCompactHud = maxHeight < 220.dp
        Column(
          modifier = Modifier.fillMaxSize().padding(if (isCompactHud) 14.dp else 24.dp),
          verticalArrangement = Arrangement.Center,
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          Box(
            modifier =
              Modifier.size(if (isCompactHud) 44.dp else 64.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.065f))
                .border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape),
            contentAlignment = Alignment.Center,
          ) {
            Icon(
              imageVector =
                if (hasCameraPermission) Icons.Rounded.Cameraswitch else Icons.Rounded.VideocamOff,
              contentDescription = null,
              tint = primaryColor,
              modifier = Modifier.size(if (isCompactHud) 22.dp else 32.dp),
            )
          }
          Spacer(modifier = Modifier.height(if (isCompactHud) 8.dp else 14.dp))
          Text(
            text =
              when {
                cameraError != null -> cameraError
                !hasCameraPermission -> stringResource(R.string.hud_camera_required)
                else -> stringResource(R.string.hud_standby_title)
              },
            style =
              if (isCompactHud) MaterialTheme.typography.titleSmall
              else MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
          )
          Spacer(modifier = Modifier.height(if (isCompactHud) 4.dp else 6.dp))
          Text(
            text =
              if (!hasCameraPermission) {
                stringResource(R.string.hud_camera_required_desc)
              } else {
                stringResource(R.string.hud_standby_desc)
              },
            style =
              if (isCompactHud) MaterialTheme.typography.bodySmall
              else MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
          )
        }
      }
    }

    // Minimalist Top Status Bar (only 2 clean pills)
    Row(
      modifier = Modifier.fillMaxWidth().padding(14.dp).align(Alignment.TopCenter),
      horizontalArrangement = Arrangement.SpaceBetween,
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
        color = Color(0xB8000000),
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
        modifier = Modifier.testTag("hud_status_pill"),
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(statusDotColor))
          Spacer(modifier = Modifier.width(6.dp))
          val stageLabel =
            when {
              !isDetectorActive -> stringResource(R.string.hud_stage_paused)
              telemetry.isUserSoftPaused -> stringResource(R.string.hud_stage_soft_paused)
              isBackgroundRunning -> stringResource(R.string.hud_stage_background_short)
              else -> stringResource(R.string.hud_stage_ready)
            }
          Text(
            text = stageLabel,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFFF5F5F7),
          )
          val showVoiceIndicator =
            (isDetectorActive && (telemetry.isVoiceListening || telemetry.isVoiceEnabled)) ||
              voiceModelState is VoiceModelState.Downloading
          if (showVoiceIndicator) {
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
              imageVector = Icons.Rounded.Mic,
              contentDescription = null,
              tint =
                when {
                  telemetry.isVoiceSpeechActive -> secondaryColor
                  telemetry.isVoiceListening && !telemetry.isVoicePlaybackGuarded -> secondaryColor
                  telemetry.isVoicePlaybackGuarded -> amberColor
                  voiceModelState is VoiceModelState.Downloading -> amberColor
                  telemetry.isVoiceEnabled -> amberColor
                  else -> primaryColor.copy(alpha = 0.85f)
                },
              modifier = Modifier.size(12.dp).testTag("hud_voice_mic_icon"),
            )
            if (voiceModelState is VoiceModelState.Downloading) {
              Spacer(modifier = Modifier.width(3.dp))
              Text(
                text = "${(voiceModelState.progress * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = amberColor,
              )
            }
          }
        }
      }

      if (isDetectorActive) {
        val handStatusLabel =
          when {
            telemetry.isUserSoftPaused -> stringResource(R.string.hud_status_silenced)
            telemetry.egoMotionSuppressed -> stringResource(R.string.hud_status_imu_stabilizing)
            telemetry.isWandActive && telemetry.isPointerDragging ->
              stringResource(R.string.hud_status_wand_dragging)
            telemetry.isWandActive && telemetry.isWandClickLocked ->
              stringResource(R.string.hud_status_wand_locked)
            telemetry.isWandActive -> stringResource(R.string.hud_status_wand_active)
            telemetry.isOnlyIndexPose && telemetry.wandEntryProgress > 0.05f ->
              stringResource(R.string.hud_status_wand_arming)
            telemetry.activeStaticHandPose != null -> telemetry.activeStaticHandPose
            telemetry.handPoints.isNotEmpty() -> stringResource(R.string.hud_status_hand_visible)
            else -> stringResource(R.string.hud_status_searching_hand)
          }
        val pillTint =
          when {
            telemetry.egoMotionSuppressed || telemetry.isUserSoftPaused || telemetry.isPointerDragging ->
              amberColor
            telemetry.isWandActive -> secondaryColor
            else -> primaryColor
          }
        Surface(
          color = Color(0xB8000000),
          shape = RoundedCornerShape(50),
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
          modifier = Modifier.testTag("hud_hand_pill"),
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector = Icons.Rounded.Sensors,
              contentDescription = null,
              tint = pillTint,
              modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
              text = handStatusLabel,
              style = MaterialTheme.typography.labelSmall,
              color = pillTint,
            )
          }
        }
      }
    }

    // Center-Bottom Animated Trigger Banner (Dynamic Island Liquid Glass)
    AnimatedVisibility(
      visible = showGestureBanner && bannerLabel != null,
      enter = fadeIn() + scaleIn(initialScale = 0.85f),
      exit = fadeOut() + scaleOut(targetScale = 0.9f),
      modifier =
        Modifier.align(Alignment.BottomCenter)
          .padding(bottom = 16.dp)
          .testTag("gesture_trigger_banner"),
    ) {
      bannerLabel?.let { label ->
        Surface(
          color = Color(0xEB0E0E10),
          shape = RoundedCornerShape(50),
          border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
          shadowElevation = 8.dp,
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Icon(
              imageVector =
                when {
                  bannerIsVoice -> Icons.Rounded.Mic
                  bannerGesture != null -> bannerGesture!!.icon()
                  else -> Icons.Rounded.Gesture
                },
              contentDescription = null,
              tint = secondaryColor,
              modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = label,
              style = MaterialTheme.typography.labelLarge,
              fontWeight = FontWeight.SemiBold,
              color = Color(0xFFF5F5F7),
            )
          }
        }
      }
    }
  }
}
