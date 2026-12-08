package com.aistudio.gestocam.vnxrkq.model

enum class GestureType(
  val displayName: String,
  val shortLabel: String,
  val description: String,
  val howToPerform: String,
) {
  SWIPE_LEFT(
    displayName = "Cuatro dedos a la izquierda",
    shortLabel = "4 dedos ←",
    description = "Cuatro dedos sin pulgar movidos hacia tu izquierda",
    howToPerform = "Extiende los cuatro dedos (todos menos el pulgar) y muévelos hacia tu izquierda para volver atrás.",
  ),
  SWIPE_RIGHT(
    displayName = "Cuatro dedos a la derecha",
    shortLabel = "4 dedos →",
    description = "Cuatro dedos sin pulgar movidos hacia tu derecha",
    howToPerform = "Extiende los cuatro dedos (todos menos el pulgar) y muévelos hacia tu derecha para pasar de página.",
  ),
  SWIPE_UP(
    displayName = "Subir la mano",
    shortLabel = "Arriba",
    description = "Movimiento rápido hacia arriba frente a la cámara",
    howToPerform = "Sube tu mano desde el pecho hacia arriba de forma fluida.",
  ),
  SWIPE_DOWN(
    displayName = "Bajar la mano",
    shortLabel = "Abajo",
    description = "Movimiento rápido hacia abajo frente a la cámara",
    howToPerform = "Baja tu mano de arriba hacia abajo frente a la cámara.",
  ),
  PALM_HOLD(
    displayName = "Palma abierta (reposo)",
    shortLabel = "Palma",
    description = "Postura neutra y segura frente a la cámara (no dispara acciones)",
    howToPerform = "Mantén la palma abierta como punto muerto antes de hacer otro gesto.",
  ),
  PINCH_TAP(
    displayName = "Pellizco",
    shortLabel = "Pellizco",
    description = "Junta un momento pulgar e índice",
    howToPerform = "Une brevemente las puntas de pulgar e índice.",
  ),
  FIST_GRAB(
    displayName = "Puño cerrado",
    shortLabel = "Puño",
    description = "Cierra la mano en puño un instante",
    howToPerform = "Cierra todos los dedos en puño firme un instante para pausar o reanudar vídeo.",
  ),
  PEACE_V(
    displayName = "Dos dedos (V)",
    shortLabel = "2 dedos V",
    description = "Dos dedos separados en V quietos un instante",
    howToPerform = "Levanta índice y corazón bien separados formando una V y mantenlos quietos un instante para ir al menú principal.",
  ),
  THREE_FINGERS(
    displayName = "Tres dedos",
    shortLabel = "3 dedos",
    description = "Levanta tres dedos claros (índice, corazón y anular)",
    howToPerform = "Muestra tres dedos claros un instante para ver las apps abiertas.",
  ),
  OK_SIGN(
    displayName = "Signo OK",
    shortLabel = "OK",
    description = "Forma un círculo con pulgar e índice y deja tres dedos arriba",
    howToPerform = "Haz el gesto de «OK» con claridad frente a la cámara.",
  ),
  THUMBS_UP(
    displayName = "Pulgar arriba",
    shortLabel = "Pulgar ↑",
    description = "Levanta el pulgar hacia arriba con el puño cerrado",
    howToPerform = "Haz «pulgar arriba» de forma clara frente a la cámara.",
  ),
  THUMBS_DOWN(
    displayName = "Pulgar abajo",
    shortLabel = "Pulgar ↓",
    description = "Apunta el pulgar hacia abajo con el puño cerrado",
    howToPerform = "Haz «pulgar abajo» de forma clara frente a la cámara.",
  ),
  AIR_PUSH(
    displayName = "Empujar al frente",
    shortLabel = "Empujar",
    description = "Empuja la palma hacia la pantalla",
    howToPerform = "Acerca la palma abierta recta hacia la cámara.",
  ),
  WAVE_SHAKE(
    displayName = "Saludar / Agitar",
    shortLabel = "Saludar",
    description = "Agita la mano abierta de lado a lado",
    howToPerform = "Mueve la mano rápidamente a izquierda y derecha dos veces.",
  ),
  BIMANUAL_SPREAD(
    displayName = "Separar las 2 manos",
    shortLabel = "Separar",
    description = "Abre o separa ambas manos a la vez",
    howToPerform = "Muestra las dos manos juntas y sepáralas hacia los lados.",
  ),
  BIMANUAL_PINCH(
    displayName = "Juntar las 2 manos",
    shortLabel = "Juntar",
    description = "Acerca ambas manos entre sí frente a la cámara",
    howToPerform = "Muestra ambas manos separadas y júntalas hacia el centro.",
  ),
  PROXIMITY_COVER(
    displayName = "Tapar la cámara",
    shortLabel = "Tapar",
    description = "Acerca la palma muy cerca de la cámara frontal",
    howToPerform = "Acerca la palma a unos centímetros de la cámara medio segundo.",
  ),
  HEAD_TURN_LEFT(
    displayName = "Girar cabeza a la izquierda",
    shortLabel = "Cabeza izq.",
    description = "Gira suavemente la cara hacia la izquierda",
    howToPerform = "Gira la cabeza un poco hacia la izquierda y vuelve al centro.",
  ),
  HEAD_TURN_RIGHT(
    displayName = "Girar cabeza a la derecha",
    shortLabel = "Cabeza der.",
    description = "Gira suavemente la cara hacia la derecha",
    howToPerform = "Gira la cabeza un poco hacia la derecha y vuelve al centro.",
  ),
  BLINK_WINK(
    displayName = "Guiño Sostenido",
    shortLabel = "Guiño",
    description = "Cierra un ojo un instante sin cerrar los dos",
    howToPerform = "Haz un guiño claro durante casi medio segundo mirando a la cámara.",
  );

  companion object {
    val MINIMALIST_ACTIVE: List<GestureType> =
      listOf(SWIPE_RIGHT, SWIPE_LEFT, PEACE_V, THREE_FINGERS, FIST_GRAB)
  }
}

enum class ActionCategory(val label: String) {
  NONE("Sin acción"),
  MEDIA("Música y Vídeo"),
  SYSTEM("Botones del Móvil"),
  TOUCH("Deslizar y Tocar"),
}

enum class DeviceAction(
  val displayName: String,
  val category: ActionCategory,
  val requiresAccessibility: Boolean,
  val description: String,
) {
  NONE(
    displayName = "Desactivado",
    category = ActionCategory.NONE,
    requiresAccessibility = false,
    description = "Este gesto no hará nada.",
  ),
  MEDIA_PLAY_PAUSE(
    displayName = "Pausar / Reanudar vídeo",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Pausa o reanuda el vídeo o la reproducción actual.",
  ),
  MEDIA_NEXT(
    displayName = "Siguiente canción / vídeo",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Pasa a la siguiente canción o capítulo.",
  ),
  MEDIA_PREVIOUS(
    displayName = "Canción / vídeo anterior",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Vuelve a la pista o capítulo anterior.",
  ),
  VOLUME_UP(
    displayName = "Subir volumen",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Sube un poco el volumen multimedia.",
  ),
  VOLUME_DOWN(
    displayName = "Bajar volumen",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Baja un poco el volumen multimedia.",
  ),
  VOLUME_MUTE(
    displayName = "Silenciar / Activar sonido",
    category = ActionCategory.MEDIA,
    requiresAccessibility = false,
    description = "Silencia o devuelve el sonido.",
  ),
  GLOBAL_BACK(
    displayName = "Ir atrás",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Vuelve a la pantalla anterior en cualquier app.",
  ),
  GLOBAL_HOME(
    displayName = "Menú principal",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Vuelve al menú principal del dispositivo.",
  ),
  GLOBAL_RECENTS(
    displayName = "Galería de apps abiertas",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Abre la vista de pestañas y aplicaciones activas.",
  ),
  GLOBAL_NOTIFICATIONS(
    displayName = "Ver notificaciones",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Baja el panel de notificaciones.",
  ),
  GLOBAL_QUICK_SETTINGS(
    displayName = "Panel rápido (Wi-Fi / brillo)",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Abre los accesos rápidos de Wi-Fi, Bluetooth y brillo.",
  ),
  GLOBAL_LOCK_SCREEN(
    displayName = "Bloquear pantalla",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Apaga y bloquea la pantalla.",
  ),
  GLOBAL_SCREENSHOT(
    displayName = "Hacer captura de pantalla",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = true,
    description = "Guarda una foto de lo que hay en pantalla.",
  ),
  TOUCH_SCROLL_DOWN(
    displayName = "Bajar página / siguiente vídeo",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Desliza la pantalla hacia abajo (ideal para Reels, TikTok o web).",
  ),
  TOUCH_SCROLL_UP(
    displayName = "Subir página / vídeo anterior",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Desliza la pantalla hacia arriba.",
  ),
  TOUCH_SWIPE_LEFT(
    displayName = "Pasar página",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Pasa a la página siguiente deslizando en pantalla.",
  ),
  TOUCH_SWIPE_RIGHT(
    displayName = "Pasar a la derecha",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Desliza el dedo en la pantalla hacia la derecha.",
  ),
  TOUCH_CENTER_TAP(
    displayName = "Tocar en el centro",
    category = ActionCategory.TOUCH,
    requiresAccessibility = true,
    description = "Pulsa una vez en el centro de la pantalla.",
  ),
  TOGGLE_DETECTOR_PAUSE(
    displayName = "Pausar / Reanudar cámara",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = false,
    description = "Pausa o reactiva rápidamente el detector de gestos.",
  ),
  LAUNCH_APP(
    displayName = "Abrir aplicación",
    category = ActionCategory.SYSTEM,
    requiresAccessibility = false,
    description = "Abre una aplicación instalada mediante comando de voz offline.",
  ),
}

enum class DetectionSource(val label: String) {
  MEDIAPIPE_21("Alta precisión dedos"),
  TEMPORAL_SEQ("Movimiento continuo"),
  BIMANUAL_21("Dos manos"),
  POSE_HAND("Brazos y cuerpo"),
  OPTICAL_FLOW("Movimiento rápido"),
  YUV_CHROMA("Detección básica"),
  FACE_HEAD("Rostro y cabeza"),
  DTW_CUSTOM("Gesto propio"),
  VOSK_VOICE("Voz offline (Vosk)"),
}

enum class PipelineStage(val label: String) {
  STANDBY_WATCHDOG("En reposo"),
  ACTIVE_TRACKING("Detectando"),
  REFRACTORY("Pausa breve"),
  SLEEP_SCREEN_OFF("Pantalla apagada"),
  SLEEP_USER_PAUSED("Pausado"),
}

enum class AnalysisFpsMode(val label: String, val intervalMs: Long, val targetFps: Int) {
  ECO("Ahorro batería", 100L, 10),
  BALANCED("Normal", 66L, 15),
  TURBO("Muy fluido", 42L, 24),
}

enum class AppProfile(val label: String, val shortLabel: String, val description: String) {
  GENERAL("General", "General", "Tus gestos principales para cualquier app"),
  SHORT_VIDEO("Vídeos cortos (Reels / TikTok)", "Reels", "Pasa vídeos subiendo o bajando la mano"),
  MUSIC("Música y Podcasts", "Música", "Cambia de canción y volumen sin tocar la pantalla"),
  READER("Lectura y Web", "Lectura", "Pasa páginas con la mano, la cabeza o un guiño"),
  CAMERA("Cámara y Fotos", "Cámara", "Haz fotos a distancia con la mano"),
}

enum class AnalogControlMode(val label: String, val shortLabel: String) {
  OFF("Desactivado", "Desactivado"),
  VOLUME("Volumen subiendo o bajando la mano", "Volumen"),
  BRIGHTNESS("Brillo subiendo o bajando la mano", "Brillo"),
  ROTARY_VOLUME("Volumen girando la mano", "Girar mano"),
}

enum class PointerMode(val label: String, val shortLabel: String) {
  OFF("Gestos normales", "Gestos"),
  HAND_POINTER("Ratón con la mano", "Con la mano"),
  HEAD_POINTER("Ratón con la cabeza", "Con la cabeza"),
  HEAD_HAND_FUSION("Cabeza + pellizco", "Cabeza + pellizco"),
}

enum class WandPointerMode(
  val label: String,
  val shortLabel: String,
  val description: String,
) {
  AUTO_WAND(
    label = "Automático",
    shortLabel = "Automático",
    description = "Gestos normales; apunta con el índice para usar el puntero.",
  ),
  ALWAYS_ON(
    label = "Solo puntero",
    shortLabel = "Solo puntero",
    description = "Puntero siempre activo con el índice (pausa los 5 gestos).",
  ),
  OFF(
    label = "Solo gestos",
    shortLabel = "Solo gestos",
    description = "Solo los 5 gestos de mano, sin puntero.",
  ),
}

enum class VoiceProtectionMode(
  val label: String,
  val shortLabel: String,
  val description: String,
) {
  ADAPTIVE_SPEAKER_GUARD(
    label = "Protegido en altavoz",
    shortLabel = "Auto (seguro)",
    description = "Si hay vídeo o música en altavoz, exige decir «gesto» antes del comando.",
  ),
  ALWAYS_WAKE_WORD(
    label = "Siempre «gesto»",
    shortLabel = "Palabra clave",
    description = "Exige decir «gesto» antes de cualquier comando de voz.",
  ),
  DIRECT(
    label = "Directo",
    shortLabel = "Directo",
    description = "Ejecuta comandos directos sin decir «gesto» (ideal con auriculares).",
  ),
}

data class NormalizedPoint(val x: Float, val y: Float)

data class NormalizedRect(
  val left: Float,
  val top: Float,
  val right: Float,
  val bottom: Float,
) {
  val width: Float get() = (right - left).coerceAtLeast(0f)
  val height: Float get() = (bottom - top).coerceAtLeast(0f)
  val centerX: Float get() = (left + right) * 0.5f
  val centerY: Float get() = (top + bottom) * 0.5f
}

data class CalibrationSettings(
  val sensitivity: Float = 0.55f,
  val cooldownMs: Int = 950,
  val holdDurationMs: Int = 340,
  val mirrorHorizontal: Boolean = true,
  val hapticFeedback: Boolean = true,
  val fpsMode: AnalysisFpsMode = AnalysisFpsMode.BALANCED,
  val enableMediaPipeEngine: Boolean = true,
  val enablePoseEngine: Boolean = false,
  val enableFaceEngine: Boolean = false,
  val enableOpticalEngine: Boolean = false,
  val enableYuvSegmentation: Boolean = false,
  val enableKalmanRoi: Boolean = true,
  val adaptivePowerWatchdog: Boolean = false,
  val imuCompensationEnabled: Boolean = true,
  val wakeGestureGuardEnabled: Boolean = false,
  val autoSwitchAppProfiles: Boolean = false,
  val manualProfileOverride: AppProfile = AppProfile.GENERAL,
  val analogControlMode: AnalogControlMode = AnalogControlMode.OFF,
  val analogMinY: Float = 0.16f,
  val analogMaxY: Float = 0.74f,
  val pointerMode: PointerMode = PointerMode.OFF,
  val wandPointerMode: WandPointerMode = WandPointerMode.AUTO_WAND,
  val adaptiveLowLightEnabled: Boolean = true,
  val dtwSensitivity: Float = 0.65f,
  val enableTemporalClassifier: Boolean = false,
  val enableBimanualGestures: Boolean = false,
  val wifiOnlyModelDownload: Boolean = false,
  val enableVoiceControl: Boolean = false,
  val voiceProtectionMode: VoiceProtectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
) {
  companion object {
    fun minimalistDefaults(): CalibrationSettings =
      CalibrationSettings(
        sensitivity = 0.55f,
        cooldownMs = 950,
        holdDurationMs = 340,
        mirrorHorizontal = true,
        hapticFeedback = true,
        fpsMode = AnalysisFpsMode.BALANCED,
        enableMediaPipeEngine = true,
        enablePoseEngine = false,
        enableFaceEngine = false,
        enableOpticalEngine = false,
        enableYuvSegmentation = false,
        enableKalmanRoi = true,
        adaptivePowerWatchdog = false,
        imuCompensationEnabled = true,
        wakeGestureGuardEnabled = false,
        autoSwitchAppProfiles = false,
        manualProfileOverride = AppProfile.GENERAL,
        analogControlMode = AnalogControlMode.OFF,
        pointerMode = PointerMode.OFF,
        wandPointerMode = WandPointerMode.AUTO_WAND,
        adaptiveLowLightEnabled = true,
        dtwSensitivity = 0.65f,
        enableTemporalClassifier = false,
        enableBimanualGestures = false,
        wifiOnlyModelDownload = false,
        enableVoiceControl = false,
        voiceProtectionMode = VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
      )
  }
}

data class GestureMappingConfig(
  val gesture: GestureType,
  val action: DeviceAction,
  val enabled: Boolean,
  val hasExplicitEnabledOverride: Boolean = false,
  val profileEnabledOverrides: Map<AppProfile, Boolean> = emptyMap(),
)

data class DetectorTelemetry(
  val fps: Int = 0,
  val handPoints: List<NormalizedPoint> = emptyList(),
  val secondaryHandPoints: List<NormalizedPoint> = emptyList(),
  val handConnections: List<Pair<Int, Int>> = emptyList(),
  val handPoints3dCount: Int = 0,
  val handsDetectedCount: Int = 0,
  val primaryHandSide: String? = null,
  val isMediaPipeActive: Boolean = false,
  val predictedRoi: NormalizedRect? = null,
  val yuvForegroundCentroid: NormalizedPoint? = null,
  val yuvForegroundRatio: Float = 0f,
  val activeStaticHandPose: String? = null,
  val temporalSequenceLabel: String? = null,
  val fingerCount: Int? = null,
  val wristAngleDeg: Float = 0f,
  val handDepthZ: Float = 0f,
  val faceCenter: NormalizedPoint? = null,
  val faceYaw: Float = 0f,
  val facePitch: Float = 0f,
  val faceRoll: Float = 0f,
  val leftEyeOpen: Float? = null,
  val rightEyeOpen: Float? = null,
  val opticalMotionDx: Float = 0f,
  val opticalMotionDy: Float = 0f,
  val opticalEnergy: Float = 0f,
  val proximityRatio: Float = 0f,
  val holdProgress: Float = 0f,
  val pinchRatio: Float = 1f,
  val pinchDistanceCm: Float? = null,
  val peakVelocity: Float = 0f,
  val meanLuma: Float = 0.5f,
  val exposureEv: Int = 0,
  val isLowLightBoostActive: Boolean = false,
  val pipelineStage: PipelineStage = PipelineStage.ACTIVE_TRACKING,
  val egoMotionSuppressed: Boolean = false,
  val thermalThrottled: Boolean = false,
  val isWakeLocked: Boolean = false,
  val wakeWindowRemainingMs: Long = 0L,
  val isUserSoftPaused: Boolean = false,
  val analogLevel: Float = 0.5f,
  val isAnalogEngaged: Boolean = false,
  val pointerPosition: NormalizedPoint? = null,
  val isPointerDragging: Boolean = false,
  val isPointerPinching: Boolean = false,
  val wandMode: WandPointerMode = WandPointerMode.AUTO_WAND,
  val isWandActive: Boolean = false,
  val isWandClickLocked: Boolean = false,
  val isOnlyIndexPose: Boolean = false,
  val wandEntryProgress: Float = 0f,
  val wandActionProgress: Float = 0f,
  val lastWandClickTimestamp: Long = 0L,
  val activeTrail: List<NormalizedPoint> = emptyList(),
  val lastDetectedGesture: GestureType? = null,
  val lastCustomGestureName: String? = null,
  val lastDetectionTimestamp: Long = 0L,
  val lastDetectionElapsedMs: Long = 0L,
  val lastHandSeenElapsedMs: Long = 0L,
  val frameWidth: Int = 0,
  val frameHeight: Int = 0,
  val isFrontCamera: Boolean = true,
  val mirrorHorizontal: Boolean = true,
  val inferenceLatencyMs: Float = 0f,
  val inferenceLatencyP50Ms: Float = 0f,
  val inferenceLatencyP95Ms: Float = 0f,
  val inferenceLatencyP99Ms: Float = 0f,
  val sessionTotalFrames: Long = 0L,
  val sessionDurationMs: Long = 0L,
  val maxInferenceLatencyMs: Float = 0f,
  val latencyDriftRatio: Float = 1f,
  val isPerformanceDegraded: Boolean = false,
  val activeDelegate: String? = null,
  val droppedFramesCount: Int = 0,
  val isVoiceEnabled: Boolean = false,
  val isVoiceListening: Boolean = false,
  val isVoicePlaybackGuarded: Boolean = false,
  val isVoiceSpeechActive: Boolean = false,
  val lastVoiceCommandLabel: String? = null,
  val lastVoiceCommandTimestamp: Long = 0L,
  val lastVoiceCommandElapsedMs: Long = 0L,
  val voiceInferenceLatencyMs: Float = 0f,
)

enum class ActionLifecycleState {
  QUEUED,
  ACCEPTED,
  COMPLETED,
  REJECTED,
  CANCELLED,
}

data class ActionDispatchOutcome(
  val action: DeviceAction,
  val state: ActionLifecycleState,
  val errorMessage: String? = null,
  val correlationId: Long = 0L,
)

data class GestureEvent(
  val id: Long,
  val gestureLabel: String,
  val gestureType: GestureType?,
  val action: DeviceAction,
  val source: DetectionSource,
  val confidence: Float,
  val timestampMs: Long,
  val executedGlobally: Boolean,
  val statusMessage: String,
  val activeProfile: AppProfile = AppProfile.GENERAL,
  val countsTowardSandboxNav: Boolean = true,
  val lifecycleState: ActionLifecycleState? = null,
  val correlationId: Long = 0L,
)
