export enum GestureType {
  SWIPE_LEFT = 'SWIPE_LEFT',
  SWIPE_RIGHT = 'SWIPE_RIGHT',
  SWIPE_UP = 'SWIPE_UP',
  SWIPE_DOWN = 'SWIPE_DOWN',
  PALM_HOLD = 'PALM_HOLD',
  PINCH_TAP = 'PINCH_TAP',
  FIST_GRAB = 'FIST_GRAB',
  PEACE_V = 'PEACE_V',
  THREE_FINGERS = 'THREE_FINGERS',
  OK_SIGN = 'OK_SIGN',
  THUMBS_UP = 'THUMBS_UP',
  THUMBS_DOWN = 'THUMBS_DOWN',
  AIR_PUSH = 'AIR_PUSH',
  WAVE_SHAKE = 'WAVE_SHAKE',
  BIMANUAL_SPREAD = 'BIMANUAL_SPREAD',
  BIMANUAL_PINCH = 'BIMANUAL_PINCH',
  PROXIMITY_COVER = 'PROXIMITY_COVER',
  HEAD_TURN_LEFT = 'HEAD_TURN_LEFT',
  HEAD_TURN_RIGHT = 'HEAD_TURN_RIGHT',
  BLINK_WINK = 'BLINK_WINK',
}

export interface GestureMetadata {
  type: GestureType;
  displayName: string;
  shortLabel: string;
  description: string;
  howToPerform: string;
}

export const GESTURE_METADATA: Record<GestureType, GestureMetadata> = {
  [GestureType.SWIPE_LEFT]: {
    type: GestureType.SWIPE_LEFT,
    displayName: 'Cuatro dedos a la izquierda',
    shortLabel: '4 dedos ←',
    description: 'Cuatro dedos (sin pulgar) movidos hacia tu izquierda',
    howToPerform: 'Levanta los cuatro dedos sin el pulgar y muévelos hacia tu izquierda para volver atrás.',
  },
  [GestureType.SWIPE_RIGHT]: {
    type: GestureType.SWIPE_RIGHT,
    displayName: 'Cuatro dedos a la derecha',
    shortLabel: '4 dedos →',
    description: 'Cuatro dedos (sin pulgar) movidos hacia tu derecha',
    howToPerform: 'Levanta los cuatro dedos sin el pulgar y muévelos hacia tu derecha para pasar de página.',
  },
  [GestureType.SWIPE_UP]: {
    type: GestureType.SWIPE_UP,
    displayName: 'Subir la mano',
    shortLabel: 'Arriba',
    description: 'Movimiento rápido hacia arriba frente a la cámara',
    howToPerform: 'Sube tu mano desde el pecho hacia arriba de forma fluida.',
  },
  [GestureType.SWIPE_DOWN]: {
    type: GestureType.SWIPE_DOWN,
    displayName: 'Bajar la mano',
    shortLabel: 'Abajo',
    description: 'Movimiento rápido hacia abajo frente a la cámara',
    howToPerform: 'Baja tu mano de arriba hacia abajo frente a la cámara.',
  },
  [GestureType.PALM_HOLD]: {
    type: GestureType.PALM_HOLD,
    displayName: 'Palma abierta (reposo seguro)',
    shortLabel: 'Palma',
    description: 'Postura neutra de espera; nunca dispara acciones por error',
    howToPerform: 'Mantén los dedos extendidos para descansar frente a la cámara.',
  },
  [GestureType.PINCH_TAP]: {
    type: GestureType.PINCH_TAP,
    displayName: 'Pellizco',
    shortLabel: 'Pellizco',
    description: 'Junta un momento pulgar e índice',
    howToPerform: 'Une brevemente las puntas de pulgar e índice.',
  },
  [GestureType.FIST_GRAB]: {
    type: GestureType.FIST_GRAB,
    displayName: 'Puño cerrado',
    shortLabel: 'Puño',
    description: 'Cierra el puño firme un instante (~0,35 s)',
    howToPerform: 'Cierra todos los dedos en un puño firme frente a la cámara durante un instante.',
  },
  [GestureType.PEACE_V]: {
    type: GestureType.PEACE_V,
    displayName: 'Dos dedos (V)',
    shortLabel: '2 dedos V',
    description: 'Dos dedos separados en V quietos un instante (~0,35 s)',
    howToPerform: 'Levanta índice y corazón bien separados formando una V y mantenlos quietos un instante.',
  },
  [GestureType.THREE_FINGERS]: {
    type: GestureType.THREE_FINGERS,
    displayName: 'Tres dedos',
    shortLabel: '3 dedos',
    description: 'Tres dedos levantados quietos un instante (~0,35 s)',
    howToPerform: 'Muestra índice, corazón y anular levantados frente a la cámara durante un instante.',
  },
  [GestureType.OK_SIGN]: {
    type: GestureType.OK_SIGN,
    displayName: 'Signo OK',
    shortLabel: 'OK',
    description: 'Forma un círculo con pulgar e índice y deja tres dedos arriba',
    howToPerform: 'Haz el gesto de «OK» con claridad frente a la cámara.',
  },
  [GestureType.THUMBS_UP]: {
    type: GestureType.THUMBS_UP,
    displayName: 'Pulgar arriba',
    shortLabel: 'Pulgar ↑',
    description: 'Levanta el pulgar hacia arriba con el puño cerrado',
    howToPerform: 'Haz «pulgar arriba» de forma clara frente a la cámara.',
  },
  [GestureType.THUMBS_DOWN]: {
    type: GestureType.THUMBS_DOWN,
    displayName: 'Pulgar abajo',
    shortLabel: 'Pulgar ↓',
    description: 'Apunta el pulgar hacia abajo con el puño cerrado',
    howToPerform: 'Haz «pulgar abajo» de forma clara frente a la cámara.',
  },
  [GestureType.AIR_PUSH]: {
    type: GestureType.AIR_PUSH,
    displayName: 'Empujar al frente',
    shortLabel: 'Empujar',
    description: 'Empuja la palma hacia la pantalla',
    howToPerform: 'Acerca la palma abierta recta hacia la cámara (solo si lo activas manualmente).',
  },
  [GestureType.WAVE_SHAKE]: {
    type: GestureType.WAVE_SHAKE,
    displayName: 'Saludar / Agitar',
    shortLabel: 'Saludar',
    description: 'Agita la mano abierta de lado a lado',
    howToPerform: 'Mueve la mano rápidamente a izquierda y derecha dos veces.',
  },
  [GestureType.BIMANUAL_SPREAD]: {
    type: GestureType.BIMANUAL_SPREAD,
    displayName: 'Separar las 2 manos',
    shortLabel: 'Separar',
    description: 'Abre o separa ambas manos a la vez',
    howToPerform: 'Muestra las dos manos juntas y sepáralas hacia los lados.',
  },
  [GestureType.BIMANUAL_PINCH]: {
    type: GestureType.BIMANUAL_PINCH,
    displayName: 'Juntar las 2 manos',
    shortLabel: 'Juntar',
    description: 'Acerca ambas manos entre sí frente a la cámara',
    howToPerform: 'Muestra ambas manos separadas y júntalas hacia el centro.',
  },
  [GestureType.PROXIMITY_COVER]: {
    type: GestureType.PROXIMITY_COVER,
    displayName: 'Tapar la cámara',
    shortLabel: 'Tapar',
    description: 'Acerca la palma muy cerca de la cámara frontal',
    howToPerform: 'Acerca la palma a unos centímetros de la cámara medio segundo.',
  },
  [GestureType.HEAD_TURN_LEFT]: {
    type: GestureType.HEAD_TURN_LEFT,
    displayName: 'Girar cabeza a la izquierda',
    shortLabel: 'Cabeza izq.',
    description: 'Gira suavemente la cara hacia la izquierda',
    howToPerform: 'Gira la cabeza un poco hacia la izquierda y vuelve al centro.',
  },
  [GestureType.HEAD_TURN_RIGHT]: {
    type: GestureType.HEAD_TURN_RIGHT,
    displayName: 'Girar cabeza a la derecha',
    shortLabel: 'Cabeza der.',
    description: 'Gira suavemente la cara hacia la derecha',
    howToPerform: 'Gira la cabeza un poco hacia la derecha y vuelve al centro.',
  },
  [GestureType.BLINK_WINK]: {
    type: GestureType.BLINK_WINK,
    displayName: 'Guiño Sostenido',
    shortLabel: 'Guiño',
    description: 'Cierra un ojo un instante sin cerrar los dos',
    howToPerform: 'Haz un guiño claro durante casi medio segundo mirando a la cámara.',
  },
};

export const MINIMALIST_ACTIVE_GESTURES: readonly GestureType[] = [
  GestureType.SWIPE_RIGHT,
  GestureType.SWIPE_LEFT,
  GestureType.PEACE_V,
  GestureType.THREE_FINGERS,
  GestureType.FIST_GRAB,
];

export enum ActionCategory {
  NONE = 'NONE',
  MEDIA = 'MEDIA',
  SYSTEM = 'SYSTEM',
  TOUCH = 'TOUCH',
}

export enum DeviceAction {
  NONE = 'NONE',
  MEDIA_PLAY_PAUSE = 'MEDIA_PLAY_PAUSE',
  MEDIA_NEXT = 'MEDIA_NEXT',
  MEDIA_PREVIOUS = 'MEDIA_PREVIOUS',
  VOLUME_UP = 'VOLUME_UP',
  VOLUME_DOWN = 'VOLUME_DOWN',
  VOLUME_MUTE = 'VOLUME_MUTE',
  GLOBAL_BACK = 'GLOBAL_BACK',
  GLOBAL_HOME = 'GLOBAL_HOME',
  GLOBAL_RECENTS = 'GLOBAL_RECENTS',
  GLOBAL_NOTIFICATIONS = 'GLOBAL_NOTIFICATIONS',
  GLOBAL_QUICK_SETTINGS = 'GLOBAL_QUICK_SETTINGS',
  GLOBAL_LOCK_SCREEN = 'GLOBAL_LOCK_SCREEN',
  GLOBAL_SCREENSHOT = 'GLOBAL_SCREENSHOT',
  TOUCH_SCROLL_DOWN = 'TOUCH_SCROLL_DOWN',
  TOUCH_SCROLL_UP = 'TOUCH_SCROLL_UP',
  TOUCH_SWIPE_LEFT = 'TOUCH_SWIPE_LEFT',
  TOUCH_SWIPE_RIGHT = 'TOUCH_SWIPE_RIGHT',
  TOUCH_CENTER_TAP = 'TOUCH_CENTER_TAP',
  TOGGLE_DETECTOR_PAUSE = 'TOGGLE_DETECTOR_PAUSE',
}

export interface DeviceActionMetadata {
  action: DeviceAction;
  displayName: string;
  category: ActionCategory;
  requiresAccessibility: boolean;
  description: string;
}

export const DEVICE_ACTION_METADATA: Record<DeviceAction, DeviceActionMetadata> = {
  [DeviceAction.NONE]: {
    action: DeviceAction.NONE,
    displayName: 'Desactivado',
    category: ActionCategory.NONE,
    requiresAccessibility: false,
    description: 'Este gesto no hará nada.',
  },
  [DeviceAction.MEDIA_PLAY_PAUSE]: {
    action: DeviceAction.MEDIA_PLAY_PAUSE,
    displayName: 'Pausar / Reanudar vídeo',
    category: ActionCategory.MEDIA,
    requiresAccessibility: false,
    description: 'Pausa o reanuda el vídeo o la reproducción actual.',
  },
  [DeviceAction.MEDIA_NEXT]: {
    action: DeviceAction.MEDIA_NEXT,
    displayName: 'Siguiente canción / vídeo',
    category: ActionCategory.MEDIA,
    requiresAccessibility: false,
    description: 'Pasa a la siguiente canción o capítulo.',
  },
  [DeviceAction.MEDIA_PREVIOUS]: {
    action: DeviceAction.MEDIA_PREVIOUS,
    displayName: 'Canción / vídeo anterior',
    category: ActionCategory.MEDIA,
    requiresAccessibility: false,
    description: 'Vuelve a la pista o capítulo anterior.',
  },
  [DeviceAction.VOLUME_UP]: {
    action: DeviceAction.VOLUME_UP,
    displayName: 'Subir volumen',
    category: ActionCategory.MEDIA,
    requiresAccessibility: false,
    description: 'Sube un poco el volumen multimedia.',
  },
  [DeviceAction.VOLUME_DOWN]: {
    action: DeviceAction.VOLUME_DOWN,
    displayName: 'Bajar volumen',
    category: ActionCategory.MEDIA,
    requiresAccessibility: false,
    description: 'Baja un poco el volumen multimedia.',
  },
  [DeviceAction.VOLUME_MUTE]: {
    action: DeviceAction.VOLUME_MUTE,
    displayName: 'Silenciar / Activar sonido',
    category: ActionCategory.MEDIA,
    requiresAccessibility: false,
    description: 'Silencia o devuelve el sonido.',
  },
  [DeviceAction.GLOBAL_BACK]: {
    action: DeviceAction.GLOBAL_BACK,
    displayName: 'Ir atrás',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Vuelve a la pantalla anterior en cualquier app.',
  },
  [DeviceAction.GLOBAL_HOME]: {
    action: DeviceAction.GLOBAL_HOME,
    displayName: 'Menú principal',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Vuelve al menú principal del dispositivo.',
  },
  [DeviceAction.GLOBAL_RECENTS]: {
    action: DeviceAction.GLOBAL_RECENTS,
    displayName: 'Galería de apps abiertas',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Abre la vista de pestañas y aplicaciones activas.',
  },
  [DeviceAction.GLOBAL_NOTIFICATIONS]: {
    action: DeviceAction.GLOBAL_NOTIFICATIONS,
    displayName: 'Ver notificaciones',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Baja el panel de notificaciones.',
  },
  [DeviceAction.GLOBAL_QUICK_SETTINGS]: {
    action: DeviceAction.GLOBAL_QUICK_SETTINGS,
    displayName: 'Panel rápido (Wi-Fi / brillo)',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Abre los accesos rápidos de Wi-Fi, Bluetooth y brillo.',
  },
  [DeviceAction.GLOBAL_LOCK_SCREEN]: {
    action: DeviceAction.GLOBAL_LOCK_SCREEN,
    displayName: 'Bloquear pantalla',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Apaga y bloquea la pantalla.',
  },
  [DeviceAction.GLOBAL_SCREENSHOT]: {
    action: DeviceAction.GLOBAL_SCREENSHOT,
    displayName: 'Hacer captura de pantalla',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: true,
    description: 'Guarda una foto de lo que hay en pantalla.',
  },
  [DeviceAction.TOUCH_SCROLL_DOWN]: {
    action: DeviceAction.TOUCH_SCROLL_DOWN,
    displayName: 'Bajar página / siguiente vídeo',
    category: ActionCategory.TOUCH,
    requiresAccessibility: true,
    description: 'Desliza la pantalla hacia abajo (ideal para Reels, TikTok o web).',
  },
  [DeviceAction.TOUCH_SCROLL_UP]: {
    action: DeviceAction.TOUCH_SCROLL_UP,
    displayName: 'Subir página / vídeo anterior',
    category: ActionCategory.TOUCH,
    requiresAccessibility: true,
    description: 'Desliza la pantalla hacia arriba.',
  },
  [DeviceAction.TOUCH_SWIPE_LEFT]: {
    action: DeviceAction.TOUCH_SWIPE_LEFT,
    displayName: 'Pasar página',
    category: ActionCategory.TOUCH,
    requiresAccessibility: true,
    description: 'Pasa a la página siguiente deslizando en pantalla.',
  },
  [DeviceAction.TOUCH_SWIPE_RIGHT]: {
    action: DeviceAction.TOUCH_SWIPE_RIGHT,
    displayName: 'Pasar a la derecha',
    category: ActionCategory.TOUCH,
    requiresAccessibility: true,
    description: 'Desliza el dedo en la pantalla hacia la derecha.',
  },
  [DeviceAction.TOUCH_CENTER_TAP]: {
    action: DeviceAction.TOUCH_CENTER_TAP,
    displayName: 'Tocar en el centro',
    category: ActionCategory.TOUCH,
    requiresAccessibility: true,
    description: 'Pulsa una vez en el centro de la pantalla.',
  },
  [DeviceAction.TOGGLE_DETECTOR_PAUSE]: {
    action: DeviceAction.TOGGLE_DETECTOR_PAUSE,
    displayName: 'Pausar / Reanudar cámara',
    category: ActionCategory.SYSTEM,
    requiresAccessibility: false,
    description: 'Pausa o reactiva rápidamente el detector de gestos.',
  },
};

export function defaultActionFor(gesture: GestureType): DeviceAction {
  switch (gesture) {
    case GestureType.SWIPE_RIGHT:
      return DeviceAction.TOUCH_SWIPE_LEFT;
    case GestureType.SWIPE_LEFT:
      return DeviceAction.GLOBAL_BACK;
    case GestureType.PEACE_V:
      return DeviceAction.GLOBAL_HOME;
    case GestureType.THREE_FINGERS:
      return DeviceAction.GLOBAL_RECENTS;
    case GestureType.FIST_GRAB:
      return DeviceAction.MEDIA_PLAY_PAUSE;
    default:
      return DeviceAction.NONE;
  }
}

export enum DetectionSource {
  MEDIAPIPE_21 = 'MEDIAPIPE_21',
  VOSK_VOICE = 'VOSK_VOICE',
}

export enum PipelineStage {
  STANDBY_WATCHDOG = 'STANDBY_WATCHDOG',
  ACTIVE_TRACKING = 'ACTIVE_TRACKING',
  REFRACTORY = 'REFRACTORY',
  SLEEP_SCREEN_OFF = 'SLEEP_SCREEN_OFF',
  SLEEP_USER_PAUSED = 'SLEEP_USER_PAUSED',
}

export interface NormalizedPoint {
  x: number;
  y: number;
}

export interface NormalizedRect {
  left: number;
  top: number;
  right: number;
  bottom: number;
}

export enum WandPointerMode {
  AUTO_WAND = 'AUTO_WAND',
  ALWAYS_ON = 'ALWAYS_ON',
  OFF = 'OFF',
}

export interface WandPointerModeMetadata {
  mode: WandPointerMode;
  label: string;
  shortLabel: string;
  description: string;
}

export const WAND_POINTER_MODE_META: Record<WandPointerMode, WandPointerModeMetadata> = {
  [WandPointerMode.AUTO_WAND]: {
    mode: WandPointerMode.AUTO_WAND,
    label: 'Automático',
    shortLabel: 'Automático',
    description: 'Gestos normales; apunta con el índice para usar el puntero.',
  },
  [WandPointerMode.ALWAYS_ON]: {
    mode: WandPointerMode.ALWAYS_ON,
    label: 'Solo puntero',
    shortLabel: 'Solo puntero',
    description: 'Puntero siempre activo con el índice (pausa los 5 gestos).',
  },
  [WandPointerMode.OFF]: {
    mode: WandPointerMode.OFF,
    label: 'Solo gestos',
    shortLabel: 'Solo gestos',
    description: 'Solo los 5 gestos de mano, sin puntero.',
  },
};

export enum VoiceProtectionMode {
  ADAPTIVE_SPEAKER_GUARD = 'ADAPTIVE_SPEAKER_GUARD',
  ALWAYS_WAKE_WORD = 'ALWAYS_WAKE_WORD',
  DIRECT = 'DIRECT',
}

export interface VoiceProtectionModeMetadata {
  mode: VoiceProtectionMode;
  label: string;
  shortLabel: string;
  description: string;
}

export const VOICE_PROTECTION_MODE_META: Record<
  VoiceProtectionMode,
  VoiceProtectionModeMetadata
> = {
  [VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD]: {
    mode: VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
    label: 'Protegido en altavoz',
    shortLabel: 'Auto (seguro)',
    description: 'Si hay vídeo o música en altavoz, exige decir «gesto» antes del comando.',
  },
  [VoiceProtectionMode.ALWAYS_WAKE_WORD]: {
    mode: VoiceProtectionMode.ALWAYS_WAKE_WORD,
    label: 'Siempre «gesto»',
    shortLabel: 'Palabra clave',
    description: 'Exige decir «gesto» antes de cualquier comando de voz.',
  },
  [VoiceProtectionMode.DIRECT]: {
    mode: VoiceProtectionMode.DIRECT,
    label: 'Directo',
    shortLabel: 'Directo',
    description: 'Ejecuta comandos directos sin decir «gesto» (ideal con auriculares).',
  },
};

export interface CalibrationSettings {
  sensitivity: number;
  cooldownMs: number;
  holdDurationMs: number;
  mirrorHorizontal: boolean;
  hapticFeedback: boolean;
  targetFps: number;
  intervalMs: number;
  wandPointerMode: WandPointerMode;
}

export function minimalistDefaults(): CalibrationSettings {
  return {
    sensitivity: 0.55,
    cooldownMs: 950,
    holdDurationMs: 340,
    mirrorHorizontal: true,
    hapticFeedback: true,
    targetFps: 15,
    intervalMs: 66,
    wandPointerMode: WandPointerMode.AUTO_WAND,
  };
}

export interface DetectorTelemetry {
  fps: number;
  handPoints: NormalizedPoint[];
  handConnections: ReadonlyArray<readonly [number, number]>;
  handPoints3dCount: number;
  handsDetectedCount: number;
  primaryHandSide: string | null;
  isMediaPipeActive: boolean;
  predictedRoi: NormalizedRect | null;
  activeStaticHandPose: string | null;
  fingerCount: number | null;
  wristAngleDeg: number;
  handDepthZ: number;
  holdProgress: number;
  pinchRatio: number;
  pinchDistanceCm: number | null;
  peakVelocity: number;
  pipelineStage: PipelineStage;
  egoMotionSuppressed: boolean;
  isUserSoftPaused: boolean;
  lastDetectedGesture: GestureType | null;
  lastCustomGestureName: string | null;
  lastDetectionTimestamp: number;
  lastDetectionElapsedMs: number;
  frameWidth: number;
  frameHeight: number;
  mirrorHorizontal: boolean;
  pointerPosition: NormalizedPoint | null;
  wandMode: WandPointerMode;
  isWandActive: boolean;
  isWandClickLocked: boolean;
  isWandDragging: boolean;
  isOnlyIndexPose: boolean;
  wandEntryProgress: number;
  wandActionProgress: number;
  lastWandClickTimestamp: number;
  inferenceLatencyMs: number;
  inferenceLatencyP50Ms: number;
  inferenceLatencyP95Ms: number;
  inferenceLatencyP99Ms: number;
  sessionTotalFrames: number;
  sessionDurationMs: number;
  maxInferenceLatencyMs: number;
  latencyDriftRatio: number;
  isPerformanceDegraded: boolean;
  pipelineBackend: 'worker' | 'main' | 'none';
  activeDelegate: 'GPU' | 'CPU' | null;
  droppedFramesCount: number;
  workerStallCount: number;
  isVoiceEnabled: boolean;
  isVoiceListening: boolean;
  isVoiceSpeechActive: boolean;
  isVoicePlaybackGuarded: boolean;
  lastVoiceCommandLabel: string | null;
  lastVoiceCommandTimestamp: number;
  lastVoiceCommandElapsedMs: number;
  voiceInferenceLatencyMs: number;
}

export function createInitialTelemetry(): DetectorTelemetry {
  return {
    fps: 0,
    handPoints: [],
    handConnections: [],
    handPoints3dCount: 0,
    handsDetectedCount: 0,
    primaryHandSide: null,
    isMediaPipeActive: false,
    predictedRoi: null,
    activeStaticHandPose: null,
    fingerCount: null,
    wristAngleDeg: 0,
    handDepthZ: 0,
    holdProgress: 0,
    pinchRatio: 1,
    pinchDistanceCm: null,
    peakVelocity: 0,
    pipelineStage: PipelineStage.ACTIVE_TRACKING,
    egoMotionSuppressed: false,
    isUserSoftPaused: false,
    lastDetectedGesture: null,
    lastCustomGestureName: null,
    lastDetectionTimestamp: 0,
    lastDetectionElapsedMs: 0,
    frameWidth: 0,
    frameHeight: 0,
    mirrorHorizontal: true,
    pointerPosition: null,
    wandMode: WandPointerMode.AUTO_WAND,
    isWandActive: false,
    isWandClickLocked: false,
    isWandDragging: false,
    isOnlyIndexPose: false,
    wandEntryProgress: 0,
    wandActionProgress: 0,
    lastWandClickTimestamp: 0,
    inferenceLatencyMs: 0,
    inferenceLatencyP50Ms: 0,
    inferenceLatencyP95Ms: 0,
    inferenceLatencyP99Ms: 0,
    sessionTotalFrames: 0,
    sessionDurationMs: 0,
    maxInferenceLatencyMs: 0,
    latencyDriftRatio: 1,
    isPerformanceDegraded: false,
    pipelineBackend: 'none',
    activeDelegate: null,
    droppedFramesCount: 0,
    workerStallCount: 0,
    isVoiceEnabled: false,
    isVoiceListening: false,
    isVoiceSpeechActive: false,
    isVoicePlaybackGuarded: false,
    lastVoiceCommandLabel: null,
    lastVoiceCommandTimestamp: 0,
    lastVoiceCommandElapsedMs: 0,
    voiceInferenceLatencyMs: 0,
  };
}

export type HandModelState =
  | { status: 'not_installed' }
  | { status: 'downloading'; progress: number }
  | { status: 'ready'; sourceLabel: string; sizeBytes: number }
  | { status: 'error'; message: string };

export type VoiceModelState =
  | { status: 'not_installed' }
  | { status: 'downloading'; progress: number }
  | { status: 'ready'; sourceLabel: string; sizeBytes: number }
  | { status: 'error'; message: string };

export type BackgroundFailureReason =
  | 'camera_unavailable'
  | 'camera_denied'
  | 'pip_unsupported'
  | 'pip_blocked'
  | 'pip_cancelled'
  | 'bridge_rejected';

export interface MainUiState {
  telemetry: DetectorTelemetry;
  isDetectorActive: boolean;
  isBackgroundRunning: boolean;
  backgroundModeKind?: 'none' | 'native_bridge' | 'document_pip' | 'video_pip';
  backgroundError?: string | null;
  backgroundFailureReason?: BackgroundFailureReason | null;
  isCameraYielded: boolean;
  isCameraTransitioning: boolean;
  userStoppedDetector: boolean;
  isAccessibilityEnabled: boolean;
  wandPointerMode: WandPointerMode;
  cameraError: string | null;
  handModelState: HandModelState;
  voiceControlEnabled: boolean;
  voiceProtectionMode: VoiceProtectionMode;
  voiceModelState: VoiceModelState;
  isStateHydrated: boolean;
}
