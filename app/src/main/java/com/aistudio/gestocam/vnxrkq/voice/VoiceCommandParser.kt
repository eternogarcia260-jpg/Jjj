package com.aistudio.gestocam.vnxrkq.voice

import com.aistudio.gestocam.vnxrkq.model.DeviceAction
import com.aistudio.gestocam.vnxrkq.model.VoiceProtectionMode
import com.aistudio.gestocam.vnxrkq.model.WandPointerMode
import java.text.Normalizer
import java.util.Locale

sealed interface VoiceActionTarget {
  data class SystemAction(val action: DeviceAction) : VoiceActionTarget

  data class SetWandMode(val mode: WandPointerMode) : VoiceActionTarget

  data class LaunchAppQuery(val appQuery: String) : VoiceActionTarget
}

data class VoiceWordToken(
  val word: String,
  val confidence: Float,
  val startSec: Float,
  val endSec: Float,
)

data class VoiceRecognitionPayload(
  val text: String,
  val words: List<VoiceWordToken> = emptyList(),
)

data class VoiceCommandIntent(
  val target: VoiceActionTarget,
  val displayLabel: String,
  val confidence: Float,
  val usedWakeWord: Boolean,
  val rawText: String,
)

sealed interface VoiceParseDecision {
  data class Accepted(val intent: VoiceCommandIntent) : VoiceParseDecision

  data class Rejected(val reason: String) : VoiceParseDecision
}

object VoiceTextNormalizer {
  private val combiningMarks = Regex("\\p{InCombiningDiacriticalMarks}+")
  private val nonAlphaNum = Regex("[^a-z0-9 ]+")
  private val multiSpace = Regex("\\s+")

  fun normalize(raw: String): String {
    if (raw.isBlank()) return ""
    val decomposed = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
    val stripped = combiningMarks.replace(decomposed, "")
    return nonAlphaNum.replace(stripped, " ").replace(multiSpace, " ").trim()
  }
}

object VoiceGrammarBuilder {
  private val wakePrefixes = listOf("", "gesto ", "oye gesto ")

  private val baseCommandPhrases: List<String> =
    listOf(
      "atras",
      "ir atras",
      "volver",
      "volver atras",
      "regresar",
      "inicio",
      "menu principal",
      "ir al inicio",
      "pantalla principal",
      "recientes",
      "apps abiertas",
      "aplicaciones abiertas",
      "apps recientes",
      "notificaciones",
      "ver notificaciones",
      "panel rapido",
      "accesos rapidos",
      "bajar",
      "bajar pagina",
      "siguiente video",
      "subir",
      "subir pagina",
      "video anterior",
      "pasar pagina",
      "deslizar derecha",
      "deslizar izquierda",
      "tocar centro",
      "hacer clic",
      "captura",
      "captura de pantalla",
      "hacer captura",
      "bloquear pantalla",
      "pausar video",
      "reanudar video",
      "reproducir",
      "siguiente cancion",
      "cancion anterior",
      "subir volumen",
      "bajar volumen",
      "silenciar",
      "quitar silencio",
      "pausar camara",
      "pausar detector",
      "reanudar camara",
      "reanudar detector",
      "modo automatico",
      "activar varita",
      "solo puntero",
      "modo puntero",
      "solo gestos",
      "desactivar varita",
    )

  fun buildGrammarPhrases(appSpokenNames: List<String>): List<String> {
    val phrases = LinkedHashSet<String>()
    for (cmd in baseCommandPhrases) {
      for (prefix in wakePrefixes) {
        phrases.add((prefix + cmd).trim())
      }
    }
    val launchVerbs = listOf("abre", "abrir", "inicia", "iniciar", "pon")
    for (rawApp in appSpokenNames) {
      val cleanApp = VoiceTextNormalizer.normalize(rawApp)
      if (cleanApp.length < 2) continue
      for (verb in launchVerbs) {
        phrases.add("$verb $cleanApp")
        phrases.add("gesto $verb $cleanApp")
      }
    }
    phrases.add("[unk]")
    return phrases.toList()
  }

  fun buildGrammarJson(appSpokenNames: List<String>): String {
    val phrases = buildGrammarPhrases(appSpokenNames)
    val sb = StringBuilder(phrases.size * 22 + 8)
    sb.append('[')
    phrases.forEachIndexed { idx, phrase ->
      if (idx > 0) sb.append(',')
      sb.append('"')
      for (ch in phrase) {
        when (ch) {
          '"' -> sb.append("\\\"")
          '\\' -> sb.append("\\\\")
          '\n' -> sb.append(' ')
          '\r' -> sb.append(' ')
          else -> sb.append(ch)
        }
      }
      sb.append('"')
    }
    sb.append(']')
    return sb.toString()
  }
}

object VoiceJsonDecoder {
  private val textFieldRegex = Regex(""""text"\s*:\s*"((?:[^"\\]|\\.)*)"""")
  private val partialFieldRegex = Regex(""""partial"\s*:\s*"((?:[^"\\]|\\.)*)"""")
  private val wordObjectRegex =
    Regex("""\{[^{}]*?"conf"\s*:\s*([0-9.]+)[^{}]*?"end"\s*:\s*([0-9.]+)[^{}]*?"start"\s*:\s*([0-9.]+)[^{}]*?"word"\s*:\s*"((?:[^"\\]|\\.)*)"[^{}]*?\}""")
  private val wordObjectAltRegex =
    Regex("""\{[^{}]*?"word"\s*:\s*"((?:[^"\\]|\\.)*)"[^{}]*?"conf"\s*:\s*([0-9.]+)[^{}]*?\}""")

  fun decodeFinalResult(json: String?): VoiceRecognitionPayload {
    if (json.isNullOrBlank()) return VoiceRecognitionPayload("")
    val text =
      textFieldRegex.find(json)?.groupValues?.getOrNull(1)?.let(::unescapeJsonString).orEmpty()
    val tokens = mutableListOf<VoiceWordToken>()
    for (match in wordObjectRegex.findAll(json)) {
      val conf = match.groupValues[1].toFloatOrNull() ?: 1f
      val endSec = match.groupValues[2].toFloatOrNull() ?: 0f
      val startSec = match.groupValues[3].toFloatOrNull() ?: 0f
      val word = unescapeJsonString(match.groupValues[4])
      tokens.add(VoiceWordToken(word = word, confidence = conf, startSec = startSec, endSec = endSec))
    }
    if (tokens.isEmpty()) {
      for (match in wordObjectAltRegex.findAll(json)) {
        val word = unescapeJsonString(match.groupValues[1])
        val conf = match.groupValues[2].toFloatOrNull() ?: 1f
        tokens.add(VoiceWordToken(word = word, confidence = conf, startSec = 0f, endSec = 0f))
      }
    }
    return VoiceRecognitionPayload(text = text.trim(), words = tokens)
  }

  fun decodePartialText(json: String?): String {
    if (json.isNullOrBlank()) return ""
    return partialFieldRegex.find(json)?.groupValues?.getOrNull(1)?.let(::unescapeJsonString)?.trim().orEmpty()
  }

  private fun unescapeJsonString(raw: String): String {
    if (!raw.contains('\\')) return raw
    val sb = StringBuilder(raw.length)
    var i = 0
    while (i < raw.length) {
      val c = raw[i]
      if (c == '\\' && i + 1 < raw.length) {
        val next = raw[i + 1]
        when (next) {
          '"', '\\', '/' -> {
            sb.append(next)
            i += 2
          }
          'u' -> {
            if (i + 5 < raw.length) {
              val hex = raw.substring(i + 2, i + 6).toIntOrNull(16)
              if (hex != null) {
                sb.append(hex.toChar())
                i += 6
              } else {
                sb.append(c)
                i++
              }
            } else {
              sb.append(c)
              i++
            }
          }
          else -> {
            sb.append(next)
            i += 2
          }
        }
      } else {
        sb.append(c)
        i++
      }
    }
    return sb.toString()
  }
}

object VoiceCommandParser {
  private const val BASE_MIN_MEAN_CONF = 0.68f
  private const val BASE_MIN_WORD_CONF = 0.50f
  private const val SPEAKER_GUARD_MIN_MEAN_CONF = 0.74f
  private const val SPEAKER_GUARD_MIN_WORD_CONF = 0.56f
  private const val MAX_DIRECT_CONTINUOUS_SPEECH_MS = 2_800L

  private val wakeWords = listOf("oye gesto ", "hola gesto ", "gesto ")
  private val openPrefixes = listOf("abre ", "abrir ", "inicia ", "iniciar ", "pon ", "poner ", "lanza ")

  fun evaluate(
    payload: VoiceRecognitionPayload,
    protectionMode: VoiceProtectionMode,
    isSpeakerMediaPlaying: Boolean,
    hasHeadphones: Boolean,
    continuousSpeechMs: Long,
  ): VoiceParseDecision {
    val rawNormalized = VoiceTextNormalizer.normalize(payload.text)
    if (rawNormalized.isBlank()) {
      return VoiceParseDecision.Rejected("Silencio o texto vacío")
    }
    if (payload.text.contains("[unk]", ignoreCase = true) || rawNormalized == "unk") {
      return VoiceParseDecision.Rejected("Frase fuera de comandos ([unk])")
    }

    val speakerBleedRisk = isSpeakerMediaPlaying && !hasHeadphones
    val minMeanConf = if (speakerBleedRisk) SPEAKER_GUARD_MIN_MEAN_CONF else BASE_MIN_MEAN_CONF
    val minWordConf = if (speakerBleedRisk) SPEAKER_GUARD_MIN_WORD_CONF else BASE_MIN_WORD_CONF

    val validWords = payload.words.filter { it.word.isNotBlank() && it.word != "[unk]" }
    val meanConf =
      if (validWords.isNotEmpty()) {
        val avg = validWords.map { it.confidence }.average().toFloat()
        val worst = validWords.minOf { it.confidence }
        if (avg < minMeanConf || worst < minWordConf) {
          return VoiceParseDecision.Rejected(
            "Confianza insuficiente (${"%.2f".format(Locale.US, avg)} / ${"%.2f".format(Locale.US, worst)})"
          )
        }
        avg
      } else {
        0.82f
      }

    var usedWakeWord = false
    var commandText = rawNormalized
    for (prefix in wakeWords) {
      if (commandText.startsWith(prefix)) {
        usedWakeWord = true
        commandText = commandText.removePrefix(prefix).trim()
        break
      }
    }

    val requiresWakeWord =
      when (protectionMode) {
        VoiceProtectionMode.ALWAYS_WAKE_WORD -> true
        VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD -> speakerBleedRisk
        VoiceProtectionMode.DIRECT -> false
      }

    if (requiresWakeWord && !usedWakeWord) {
      return VoiceParseDecision.Rejected("Palabra clave «gesto» requerida")
    }

    // Reject sustained monologue (e.g. a person speaking inside a video without silence gaps)
    if (!usedWakeWord && continuousSpeechMs > MAX_DIRECT_CONTINUOUS_SPEECH_MS) {
      return VoiceParseDecision.Rejected("Discurso continuo prolongado descartado")
    }

    val mapped =
      mapCommandToTarget(commandText)
        ?: return VoiceParseDecision.Rejected("Comando no reconocido: $commandText")

    return VoiceParseDecision.Accepted(
      VoiceCommandIntent(
        target = mapped.first,
        displayLabel = mapped.second,
        confidence = meanConf,
        usedWakeWord = usedWakeWord,
        rawText = payload.text,
      )
    )
  }

  private fun mapCommandToTarget(commandText: String): Pair<VoiceActionTarget, String>? {
    for (prefix in openPrefixes) {
      if (commandText.startsWith(prefix)) {
        val query = commandText.removePrefix(prefix).trim()
        if (query.length >= 2) {
          return VoiceActionTarget.LaunchAppQuery(query) to "Abrir $query"
        }
      }
    }

    return when (commandText) {
      "atras", "ir atras", "volver", "volver atras", "regresar" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_BACK) to "Voz: Ir atrás"

      "inicio", "menu principal", "ir al inicio", "pantalla principal" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_HOME) to "Voz: Menú principal"

      "recientes", "apps abiertas", "aplicaciones abiertas", "apps recientes" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_RECENTS) to "Voz: Apps abiertas"

      "notificaciones", "ver notificaciones", "bajar notificaciones" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_NOTIFICATIONS) to "Voz: Notificaciones"

      "panel rapido", "ajustes rapidos", "accesos rapidos" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_QUICK_SETTINGS) to "Voz: Panel rápido"

      "bajar", "bajar pagina", "siguiente video" ->
        VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SCROLL_DOWN) to "Voz: Bajar página"

      "subir", "subir pagina", "video anterior" ->
        VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SCROLL_UP) to "Voz: Subir página"

      "pasar pagina", "deslizar izquierda" ->
        VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SWIPE_LEFT) to "Voz: Pasar página"

      "deslizar derecha" ->
        VoiceActionTarget.SystemAction(DeviceAction.TOUCH_SWIPE_RIGHT) to "Voz: Deslizar derecha"

      "tocar centro", "hacer clic" ->
        VoiceActionTarget.SystemAction(DeviceAction.TOUCH_CENTER_TAP) to "Voz: Tocar centro"

      "captura", "captura de pantalla", "hacer captura" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_SCREENSHOT) to "Voz: Captura"

      "bloquear pantalla" ->
        VoiceActionTarget.SystemAction(DeviceAction.GLOBAL_LOCK_SCREEN) to "Voz: Bloquear pantalla"

      "pausar video", "reanudar video", "reproducir" ->
        VoiceActionTarget.SystemAction(DeviceAction.MEDIA_PLAY_PAUSE) to "Voz: Pausar / Reanudar"

      "siguiente cancion" ->
        VoiceActionTarget.SystemAction(DeviceAction.MEDIA_NEXT) to "Voz: Siguiente"

      "cancion anterior" ->
        VoiceActionTarget.SystemAction(DeviceAction.MEDIA_PREVIOUS) to "Voz: Anterior"

      "subir volumen" ->
        VoiceActionTarget.SystemAction(DeviceAction.VOLUME_UP) to "Voz: Subir volumen"

      "bajar volumen" ->
        VoiceActionTarget.SystemAction(DeviceAction.VOLUME_DOWN) to "Voz: Bajar volumen"

      "silenciar", "quitar silencio" ->
        VoiceActionTarget.SystemAction(DeviceAction.VOLUME_MUTE) to "Voz: Silencio"

      "pausar camara", "pausar detector", "reanudar camara", "reanudar detector" ->
        VoiceActionTarget.SystemAction(DeviceAction.TOGGLE_DETECTOR_PAUSE) to "Voz: Pausa / Reanudar cámara"

      "modo automatico", "activar varita" ->
        VoiceActionTarget.SetWandMode(WandPointerMode.AUTO_WAND) to "Voz: Modo Automático"

      "solo puntero", "modo puntero" ->
        VoiceActionTarget.SetWandMode(WandPointerMode.ALWAYS_ON) to "Voz: Solo puntero"

      "solo gestos", "desactivar varita" ->
        VoiceActionTarget.SetWandMode(WandPointerMode.OFF) to "Voz: Solo gestos"

      else -> null
    }
  }
}
