package com.aistudio.gestocam.vnxrkq.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.aistudio.gestocam.vnxrkq.control.DeviceActionExecutor
import com.aistudio.gestocam.vnxrkq.model.DetectionSource
import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.GestureEvent
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

data class VoiceEngineTelemetry(
  val isListening: Boolean = false,
  val isSpeechActive: Boolean = false,
  val isPlaybackGuarded: Boolean = false,
  val lastCommandLabel: String? = null,
  val lastCommandTimestamp: Long = 0L,
  val lastCommandElapsedMs: Long = 0L,
  val inferenceLatencyMs: Float = 0f,
  val errorMessage: String? = null,
)

internal data class PreVadStepResult(
  val shouldFeedRecognizer: Boolean,
  val isSpeechActive: Boolean,
  val flushUtterance: Boolean,
  val continuousSpeechMs: Long,
  val rms: Float,
)

/**
 * Ultra-fast (~0.02 ms) Pre-VAD gate that skips Vosk JNI/Kaldi decoding completely during silence,
 * adapts to ambient background noise, and tracks continuous speech duration to reject video dialogue.
 */
internal class PreVadGate(
  private val minThresholdRms: Float = 260f,
  private val constrainedMinThresholdRms: Float = 360f,
  private val hangoverMs: Long = 700L,
) {
  private var noiseFloorRms = 110f
  private var speechStartedElapsedMs = 0L
  private var lastSpeechEnergyElapsedMs = 0L
  private var wasActive = false

  fun reset() {
    noiseFloorRms = 110f
    speechStartedElapsedMs = 0L
    lastSpeechEnergyElapsedMs = 0L
    wasActive = false
  }

  fun analyzeChunk(
    samples: ShortArray,
    count: Int,
    nowElapsedMs: Long,
    isSpeakerGuarded: Boolean = false,
    isConstrained: Boolean = false,
  ): PreVadStepResult {
    if (count <= 0) {
      return PreVadStepResult(
        shouldFeedRecognizer = false,
        isSpeechActive = false,
        flushUtterance = false,
        continuousSpeechMs = 0L,
        rms = 0f,
      )
    }

    var sumSq = 0.0
    var zeroCrossings = 0
    var prevPositive = samples[0] >= 0
    for (i in 0 until count) {
      val s = samples[i]
      val d = s.toDouble()
      sumSq += d * d
      val curPositive = s >= 0
      if (i > 0 && curPositive != prevPositive) {
        zeroCrossings++
        prevPositive = curPositive
      }
    }

    val rms = sqrt(sumSq / count.toDouble()).toFloat()
    val zcr = zeroCrossings.toFloat() / count.toFloat()

    val baseFloor = if (isConstrained) constrainedMinThresholdRms else minThresholdRms
    val multiplier =
      when {
        isSpeakerGuarded -> 2.75f
        isConstrained -> 2.55f
        else -> 2.25f
      }
    val energyThreshold = maxOf(baseFloor, noiseFloorRms * multiplier)
    val speechLikeZcr = zcr in 0.015f..0.48f
    val hasVoiceEnergy = rms >= energyThreshold && speechLikeZcr

    if (!wasActive && !hasVoiceEnergy) {
      // Adapt ambient noise floor slowly only while quiet
      noiseFloorRms = (noiseFloorRms * 0.94f + rms * 0.06f).coerceIn(60f, 900f)
    }

    if (hasVoiceEnergy) {
      if (!wasActive) {
        speechStartedElapsedMs = nowElapsedMs
      }
      lastSpeechEnergyElapsedMs = nowElapsedMs
      wasActive = true
      val continuousMs = (nowElapsedMs - speechStartedElapsedMs).coerceAtLeast(0L)
      return PreVadStepResult(
        shouldFeedRecognizer = true,
        isSpeechActive = true,
        flushUtterance = false,
        continuousSpeechMs = continuousMs,
        rms = rms,
      )
    }

    if (wasActive) {
      val silenceMs = nowElapsedMs - lastSpeechEnergyElapsedMs
      if (silenceMs <= hangoverMs) {
        val continuousMs = (nowElapsedMs - speechStartedElapsedMs).coerceAtLeast(0L)
        return PreVadStepResult(
          shouldFeedRecognizer = true,
          isSpeechActive = true,
          flushUtterance = false,
          continuousSpeechMs = continuousMs,
          rms = rms,
        )
      }
      val totalSpeechMs = (lastSpeechEnergyElapsedMs - speechStartedElapsedMs).coerceAtLeast(0L)
      wasActive = false
      speechStartedElapsedMs = 0L
      return PreVadStepResult(
        shouldFeedRecognizer = false,
        isSpeechActive = false,
        flushUtterance = true,
        continuousSpeechMs = totalSpeechMs,
        rms = rms,
      )
    }

    return PreVadStepResult(
      shouldFeedRecognizer = false,
      isSpeechActive = false,
      flushUtterance = false,
      continuousSpeechMs = 0L,
      rms = rms,
    )
  }
}

/**
 * Background low-CPU Vosk voice command engine with hardware AEC, AudioPlaybackCallback guard,
 * grammar-constrained decoding, and dynamic installed app launcher integration.
 */
class VoiceCommandEngine(
  context: Context,
  private val protectionModeProvider: () -> VoiceProtectionMode,
  private val hapticEnabledProvider: () -> Boolean,
  private val isSystemConstrainedProvider: () -> Boolean,
  private val onCommandExecuted: (VoiceCommandIntent, GestureEvent?) -> Unit,
  private val onSetWandMode: (WandPointerMode) -> Unit,
  private val onToggleDetectorPause: () -> Unit,
) {
  companion object {
    private const val TAG = "VoiceCommandEngine"
    private const val SAMPLE_RATE_HZ = 16_000
    private const val CHUNK_SAMPLES = 1_600 // 100 ms @ 16 kHz mono PCM16
    private const val COMMAND_COOLDOWN_MS = 1_200L
    private const val POST_ACTION_SUPPRESS_MS = 280L

    @Volatile private var voskLogInitialized = false

    private fun ensureVoskLogLevel() {
      if (!voskLogInitialized) {
        voskLogInitialized = true
        runCatching { LibVosk.setLogLevel(LogLevel.WARNINGS) }
      }
    }
  }

  private val appContext = context.applicationContext
  private val playbackGuard = VoicePlaybackGuard(appContext)
  private val grammarDirty = AtomicBoolean(true)
  private val appLaunchResolver =
    AppLaunchResolver(appContext) {
      grammarDirty.set(true)
    }
  private val preVadGate = PreVadGate()

  private val running = AtomicBoolean(false)
  private val workerThreadRef = AtomicReference<Thread?>(null)

  private val _telemetry = MutableStateFlow(VoiceEngineTelemetry())
  val telemetry: StateFlow<VoiceEngineTelemetry> = _telemetry.asStateFlow()

  @Volatile private var lastCommandTriggerElapsedMs = 0L

  fun start(): Boolean {
    if (running.get()) return true
    val hasMicPermission =
      ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    if (!hasMicPermission) {
      _telemetry.value =
        VoiceEngineTelemetry(
          isListening = false,
          errorMessage = "Permiso de micrófono requerido",
        )
      return false
    }
    if (!VoiceModelManager.hasUsableModel(appContext)) {
      _telemetry.value =
        VoiceEngineTelemetry(
          isListening = false,
          errorMessage = "Descarga el modelo de voz en Autorización",
        )
      return false
    }
    if (!running.compareAndSet(false, true)) return true

    preVadGate.reset()
    grammarDirty.set(true)
    playbackGuard.start()
    appLaunchResolver.startWatching()

    val thread =
      Thread(
        {
          Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
          runCaptureLoop()
        },
        "GestoCam-Voice",
      )
    workerThreadRef.set(thread)
    thread.start()
    return true
  }

  fun stop() {
    running.set(false)
    val thread = workerThreadRef.getAndSet(null)
    if (thread != null && thread !== Thread.currentThread()) {
      thread.interrupt()
      runCatching { thread.join(900L) }
    }
    playbackGuard.stop()
    appLaunchResolver.stopWatching()
    _telemetry.value =
      _telemetry.value.copy(
        isListening = false,
        isSpeechActive = false,
        isPlaybackGuarded = false,
      )
  }

  private fun runCaptureLoop() {
    ensureVoskLogLevel()
    var model: Model? = null
    var recognizer: Recognizer? = null
    var loadedGeneration = -1
    var audioRecord: AudioRecord? = null
    var aec: AcousticEchoCanceler? = null
    var ns: NoiseSuppressor? = null
    var agc: AutomaticGainControl? = null

    val shortBuf = ShortArray(CHUNK_SAMPLES)
    val byteBuf = ByteArray(CHUNK_SAMPLES * 2)
    var lastTelemetryUiMs = 0L

    try {
      audioRecord = openAudioRecord()
      if (audioRecord == null) {
        _telemetry.value =
          VoiceEngineTelemetry(
            isListening = false,
            errorMessage = "No se pudo abrir el micrófono",
          )
        return
      }

      val sessionId = audioRecord.audioSessionId
      if (AcousticEchoCanceler.isAvailable()) {
        aec = runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
      }
      if (NoiseSuppressor.isAvailable()) {
        ns = runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
      }
      if (AutomaticGainControl.isAvailable()) {
        agc = runCatching { AutomaticGainControl.create(sessionId)?.apply { enabled = true } }.getOrNull()
      }

      audioRecord.startRecording()
      if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
        _telemetry.value =
          VoiceEngineTelemetry(
            isListening = false,
            errorMessage = "El micrófono está ocupado por otra app",
          )
        return
      }

      _telemetry.value = _telemetry.value.copy(isListening = true, errorMessage = null)

      while (running.get()) {
        if (
          ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
          _telemetry.value =
            _telemetry.value.copy(
              isListening = false,
              errorMessage = "Permiso de micrófono revocado",
            )
          break
        }

        val currentGen = VoiceModelManager.modelGeneration
        if (model == null || loadedGeneration != currentGen) {
          runCatching { recognizer?.close() }
          recognizer = null
          runCatching { model?.close() }
          model = null

          if (!VoiceModelManager.hasUsableModel(appContext)) {
            _telemetry.value =
              _telemetry.value.copy(
                isListening = false,
                errorMessage = "Modelo de voz no disponible",
              )
            break
          }
          model =
            runCatching { Model(VoiceModelManager.modelRootDir(appContext).absolutePath) }
              .onFailure { Log.e(TAG, "Failed to load Vosk model", it) }
              .getOrNull()
          if (model == null) {
            _telemetry.value =
              _telemetry.value.copy(
                isListening = false,
                errorMessage = "Error cargando modelo de voz",
              )
            break
          }
          loadedGeneration = currentGen
          grammarDirty.set(true)
        }

        if (recognizer == null || grammarDirty.compareAndSet(true, false)) {
          runCatching { recognizer?.close() }
          recognizer = createConfiguredRecognizer(model)
        }

        val samplesRead = audioRecord.read(shortBuf, 0, shortBuf.size)
        if (samplesRead <= 0) {
          if (samplesRead == AudioRecord.ERROR_INVALID_OPERATION || samplesRead == AudioRecord.ERROR_DEAD_OBJECT) {
            _telemetry.value =
              _telemetry.value.copy(
                isListening = false,
                errorMessage = "Captura de micrófono interrumpida",
              )
            break
          }
          continue
        }

        val nowElapsed = SystemClock.elapsedRealtime()
        val guardSnap = playbackGuard.currentSnapshot(nowElapsed)
        val isConstrained = isSystemConstrainedProvider()
        val protectionMode = protectionModeProvider()
        val vad =
          preVadGate.analyzeChunk(
            samples = shortBuf,
            count = samplesRead,
            nowElapsedMs = nowElapsed,
            isSpeakerGuarded = guardSnap.isSpeakerBleedRisk,
            isConstrained = isConstrained,
          )

        val lastActionElapsed = DeviceActionExecutor.lastActionExecutedElapsedMs()
        val insideHapticWindow =
          lastActionElapsed > 0L && nowElapsed - lastActionElapsed < POST_ACTION_SUPPRESS_MS

        var inferenceMs = 0f
        if (recognizer != null && !insideHapticWindow) {
          if (vad.shouldFeedRecognizer) {
            shortsToLittleEndianBytes(shortBuf, samplesRead, byteBuf)
            val t0 = SystemClock.elapsedRealtimeNanos()
            val accepted = recognizer.acceptWaveForm(byteBuf, samplesRead * 2)
            inferenceMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            if (accepted) {
              val rawJson = recognizer.result
              handleRecognizedJson(
                rawJson = rawJson,
                continuousSpeechMs = vad.continuousSpeechMs,
                guardSnap = guardSnap,
                protectionMode = protectionMode,
                nowElapsedMs = nowElapsed,
                inferenceMs = inferenceMs,
              )
            }
          } else if (vad.flushUtterance) {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val rawJson = recognizer.finalResult
            inferenceMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            handleRecognizedJson(
              rawJson = rawJson,
              continuousSpeechMs = vad.continuousSpeechMs,
              guardSnap = guardSnap,
              protectionMode = protectionMode,
              nowElapsedMs = nowElapsed,
              inferenceMs = inferenceMs,
            )
            runCatching { recognizer.reset() }
          }
        }

        val curState = _telemetry.value
        val stateChanged =
          curState.isSpeechActive != vad.isSpeechActive ||
            curState.isPlaybackGuarded != guardSnap.isSpeakerBleedRisk ||
            !curState.isListening
        if (stateChanged || (vad.isSpeechActive && nowElapsed - lastTelemetryUiMs >= 250L)) {
          lastTelemetryUiMs = nowElapsed
          _telemetry.value =
            curState.copy(
              isListening = true,
              isSpeechActive = vad.isSpeechActive,
              isPlaybackGuarded = guardSnap.isSpeakerBleedRisk,
              inferenceLatencyMs =
                if (inferenceMs > 0f) inferenceMs else curState.inferenceLatencyMs,
              errorMessage = null,
            )
        }
      }
    } catch (_: InterruptedException) {
      // Expected on clean stop()
    } catch (t: Throwable) {
      Log.e(TAG, "Unexpected voice capture error", t)
      _telemetry.value =
        _telemetry.value.copy(
          isListening = false,
          isSpeechActive = false,
          errorMessage = "Error en motor de voz",
        )
    } finally {
      running.set(false)
      runCatching { aec?.release() }
      runCatching { ns?.release() }
      runCatching { agc?.release() }
      runCatching {
        if (audioRecord?.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
          audioRecord.stop()
        }
      }
      runCatching { audioRecord?.release() }
      runCatching { recognizer?.close() }
      runCatching { model?.close() }
      _telemetry.value =
        _telemetry.value.copy(
          isListening = false,
          isSpeechActive = false,
          isPlaybackGuarded = false,
        )
    }
  }

  private fun createConfiguredRecognizer(model: Model): Recognizer? {
    val grammarJson = VoiceGrammarBuilder.buildGrammarJson(appLaunchResolver.grammarAppNames())
    val withGrammar =
      runCatching {
        Recognizer(model, SAMPLE_RATE_HZ.toFloat(), grammarJson).apply {
          setWords(true)
          setPartialWords(false)
        }
      }.getOrNull()
    if (withGrammar != null) return withGrammar

    return runCatching {
      Recognizer(model, SAMPLE_RATE_HZ.toFloat()).apply {
        setWords(true)
        setPartialWords(false)
      }
    }.getOrNull()
  }

  private fun handleRecognizedJson(
    rawJson: String?,
    continuousSpeechMs: Long,
    guardSnap: VoiceGuardSnapshot,
    protectionMode: VoiceProtectionMode,
    nowElapsedMs: Long,
    inferenceMs: Float,
  ) {
    val payload = VoiceJsonDecoder.decodeFinalResult(rawJson)
    if (payload.text.isBlank()) return
    if (nowElapsedMs - lastCommandTriggerElapsedMs < COMMAND_COOLDOWN_MS) return

    when (
      val decision =
        VoiceCommandParser.evaluate(
          payload = payload,
          protectionMode = protectionMode,
          isSpeakerMediaPlaying = guardSnap.isMediaPlaying,
          hasHeadphones = guardSnap.hasHeadphonesConnected,
          continuousSpeechMs = continuousSpeechMs,
        )
    ) {
      is VoiceParseDecision.Rejected -> Unit
      is VoiceParseDecision.Accepted -> {
        lastCommandTriggerElapsedMs = nowElapsedMs
        val event = dispatchIntent(decision.intent)
        val bannerLabel = event?.gestureLabel ?: decision.intent.displayLabel
        val nowWall = System.currentTimeMillis()
        _telemetry.value =
          _telemetry.value.copy(
            lastCommandLabel = bannerLabel,
            lastCommandTimestamp = nowWall,
            lastCommandElapsedMs = nowElapsedMs,
            inferenceLatencyMs = inferenceMs,
          )
        onCommandExecuted(decision.intent, event)
      }
    }
  }

  private fun dispatchIntent(intent: VoiceCommandIntent): GestureEvent? {
    val haptic = hapticEnabledProvider()
    return when (val target = intent.target) {
      is VoiceActionTarget.SystemAction -> {
        if (target.action == DeviceAction.TOGGLE_DETECTOR_PAUSE) {
          onToggleDetectorPause()
        }
        DeviceActionExecutor.execute(
          context = appContext,
          gesture = null,
          gestureLabel = intent.displayLabel,
          action = target.action,
          source = DetectionSource.VOSK_VOICE,
          confidence = intent.confidence,
          hapticEnabled = haptic,
        )
      }

      is VoiceActionTarget.SetWandMode -> {
        onSetWandMode(target.mode)
        DeviceActionExecutor.execute(
          context = appContext,
          gesture = null,
          gestureLabel = intent.displayLabel,
          action = DeviceAction.NONE,
          source = DetectionSource.VOSK_VOICE,
          confidence = intent.confidence,
          hapticEnabled = haptic,
        )
      }

      is VoiceActionTarget.LaunchAppQuery -> {
        val resolved = appLaunchResolver.resolveLaunchIntent(target.appQuery)
        if (resolved == null) {
          DeviceActionExecutor.execute(
            context = appContext,
            gesture = null,
            gestureLabel = "No encontrada: ${target.appQuery}",
            action = DeviceAction.NONE,
            source = DetectionSource.VOSK_VOICE,
            confidence = intent.confidence,
            hapticEnabled = false,
          )
        } else {
          val (appCandidate, launchIntent) = resolved
          DeviceActionExecutor.executeLaunchApp(
            context = appContext,
            appLabel = appCandidate.displayLabel,
            launchIntent = launchIntent,
            confidence = intent.confidence,
            hapticEnabled = haptic,
            gestureLabel = "Abrir ${appCandidate.displayLabel}",
          )
        }
      }
    }
  }

  @SuppressLint("MissingPermission")
  private fun openAudioRecord(): AudioRecord? {
    val minBuf =
      AudioRecord.getMinBufferSize(
        SAMPLE_RATE_HZ,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
      )
    if (minBuf <= 0) return null
    val bufBytes = maxOf(minBuf * 2, CHUNK_SAMPLES * 4)
    val sources =
      intArrayOf(
        MediaRecorder.AudioSource.VOICE_RECOGNITION,
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        MediaRecorder.AudioSource.MIC,
      )
    for (src in sources) {
      val record =
        runCatching {
            AudioRecord(
              src,
              SAMPLE_RATE_HZ,
              AudioFormat.CHANNEL_IN_MONO,
              AudioFormat.ENCODING_PCM_16BIT,
              bufBytes,
            )
          }
          .getOrNull()
      if (record != null && record.state == AudioRecord.STATE_INITIALIZED) {
        return record
      }
      runCatching { record?.release() }
    }
    return null
  }

  @VisibleForTesting
  internal fun analyzePreVadForTest(
    samples: ShortArray,
    nowElapsedMs: Long,
    isSpeakerGuarded: Boolean = false,
  ): PreVadStepResult =
    preVadGate.analyzeChunk(
      samples = samples,
      count = samples.size,
      nowElapsedMs = nowElapsedMs,
      isSpeakerGuarded = isSpeakerGuarded,
      isConstrained = false,
    )

  private fun shortsToLittleEndianBytes(
    samples: ShortArray,
    count: Int,
    outBytes: ByteArray,
  ) {
    var bi = 0
    for (i in 0 until count) {
      val v = samples[i].toInt()
      outBytes[bi++] = (v and 0xFF).toByte()
      outBytes[bi++] = ((v ushr 8) and 0xFF).toByte()
    }
  }
}
