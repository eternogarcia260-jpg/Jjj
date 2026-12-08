import {
  DeviceAction,
  VoiceProtectionMode,
  WandPointerMode,
} from '../model/gestureModels';

export type VoiceTabId = 'camera' | 'controls' | 'guide' | 'auth';

export type VoiceActionTarget =
  | { kind: 'system_action'; action: DeviceAction }
  | { kind: 'set_wand_mode'; mode: WandPointerMode }
  | { kind: 'navigate_tab'; tab: VoiceTabId }
  | { kind: 'launch_app_query'; appQuery: string };

export interface VoiceWordToken {
  word: string;
  confidence: number;
  startSec: number;
  endSec: number;
}

export interface VoiceRecognitionPayload {
  text: string;
  words: VoiceWordToken[];
}

export interface VoiceCommandIntent {
  target: VoiceActionTarget;
  displayLabel: string;
  confidence: number;
  usedWakeWord: boolean;
  rawText: string;
}

export type VoiceParseDecision =
  | { status: 'accepted'; intent: VoiceCommandIntent }
  | { status: 'rejected'; reason: string };

export interface WebVoiceAppEntry {
  id: string;
  spokenAliases: readonly string[];
  displayLabel: string;
  kind: 'panel' | 'web_app';
  tab?: VoiceTabId;
  url?: string;
  androidPackages?: readonly string[];
}

export const WEB_VOICE_APP_CATALOG: readonly WebVoiceAppEntry[] = [
  {
    id: 'panel_camera',
    spokenAliases: ['camara', 'visor'],
    displayLabel: 'Cámara',
    kind: 'panel',
    tab: 'camera',
  },
  {
    id: 'panel_controls',
    spokenAliases: ['controles', 'ajustes', 'configuracion'],
    displayLabel: 'Controles',
    kind: 'panel',
    tab: 'controls',
  },
  {
    id: 'panel_guide',
    spokenAliases: ['guia', 'ayuda', 'comandos'],
    displayLabel: 'Guía',
    kind: 'panel',
    tab: 'guide',
  },
  {
    id: 'panel_auth',
    spokenAliases: ['autorizacion', 'permisos'],
    displayLabel: 'Autorización',
    kind: 'panel',
    tab: 'auth',
  },
  {
    id: 'app_youtube',
    spokenAliases: ['youtube', 'yutub'],
    displayLabel: 'YouTube',
    kind: 'web_app',
    url: 'https://www.youtube.com',
    androidPackages: ['com.google.android.youtube'],
  },
  {
    id: 'app_spotify',
    spokenAliases: ['spotify', 'musica'],
    displayLabel: 'Spotify',
    kind: 'web_app',
    url: 'https://open.spotify.com',
    androidPackages: ['com.spotify.music'],
  },
  {
    id: 'app_whatsapp',
    spokenAliases: ['whatsapp', 'wasap'],
    displayLabel: 'WhatsApp',
    kind: 'web_app',
    url: 'https://web.whatsapp.com',
    androidPackages: ['com.whatsapp'],
  },
  {
    id: 'app_instagram',
    spokenAliases: ['instagram'],
    displayLabel: 'Instagram',
    kind: 'web_app',
    url: 'https://www.instagram.com',
    androidPackages: ['com.instagram.android'],
  },
  {
    id: 'app_tiktok',
    spokenAliases: ['tiktok', 'tik tok'],
    displayLabel: 'TikTok',
    kind: 'web_app',
    url: 'https://www.tiktok.com',
    androidPackages: ['com.zhiliaoapp.musically'],
  },
  {
    id: 'app_netflix',
    spokenAliases: ['netflix'],
    displayLabel: 'Netflix',
    kind: 'web_app',
    url: 'https://www.netflix.com',
    androidPackages: ['com.netflix.mediaclient'],
  },
  {
    id: 'app_maps',
    spokenAliases: ['mapas', 'google maps', 'maps'],
    displayLabel: 'Google Maps',
    kind: 'web_app',
    url: 'https://maps.google.com',
    androidPackages: ['com.google.android.apps.maps'],
  },
  {
    id: 'app_gmail',
    spokenAliases: ['gmail', 'correo'],
    displayLabel: 'Gmail',
    kind: 'web_app',
    url: 'https://mail.google.com',
    androidPackages: ['com.google.android.gm'],
  },
  {
    id: 'app_google',
    spokenAliases: ['google', 'navegador', 'chrome'],
    displayLabel: 'Google',
    kind: 'web_app',
    url: 'https://www.google.com',
    androidPackages: ['com.android.chrome'],
  },
];

export const VoiceTextNormalizer = {
  normalize(raw: string): string {
    if (!raw || !raw.trim()) return '';
    return raw
      .toLowerCase()
      .normalize('NFD')
      .replace(/[\u0300-\u036f]+/g, '')
      .replace(/[^a-z0-9 ]+/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  },
};

const WAKE_PREFIXES_FOR_GRAMMAR = ['', 'gesto ', 'oye gesto '] as const;

const BASE_COMMAND_PHRASES: readonly string[] = [
  'atras',
  'ir atras',
  'volver',
  'volver atras',
  'regresar',
  'inicio',
  'menu principal',
  'ir al inicio',
  'pantalla principal',
  'recientes',
  'apps abiertas',
  'aplicaciones abiertas',
  'apps recientes',
  'notificaciones',
  'ver notificaciones',
  'bajar notificaciones',
  'panel rapido',
  'ajustes rapidos',
  'accesos rapidos',
  'bajar',
  'bajar pagina',
  'siguiente video',
  'subir',
  'subir pagina',
  'video anterior',
  'pasar pagina',
  'deslizar derecha',
  'deslizar izquierda',
  'tocar centro',
  'hacer clic',
  'captura',
  'captura de pantalla',
  'hacer captura',
  'bloquear pantalla',
  'pausar video',
  'reanudar video',
  'reproducir',
  'siguiente cancion',
  'cancion anterior',
  'subir volumen',
  'bajar volumen',
  'silenciar',
  'quitar silencio',
  'pausar camara',
  'pausar detector',
  'reanudar camara',
  'reanudar detector',
  'modo automatico',
  'activar varita',
  'solo puntero',
  'modo puntero',
  'solo gestos',
  'desactivar varita',
];

export const VoiceGrammarBuilder = {
  getDefaultAppSpokenNames(): string[] {
    const names = new Set<string>();
    for (const entry of WEB_VOICE_APP_CATALOG) {
      for (const alias of entry.spokenAliases) {
        const normalized = VoiceTextNormalizer.normalize(alias);
        if (normalized.length >= 2) {
          names.add(normalized);
        }
      }
    }
    return Array.from(names);
  },

  buildGrammarPhrases(
    appSpokenNames: readonly string[] = VoiceGrammarBuilder.getDefaultAppSpokenNames(),
  ): string[] {
    const phrases = new Set<string>();
    for (const cmd of BASE_COMMAND_PHRASES) {
      for (const prefix of WAKE_PREFIXES_FOR_GRAMMAR) {
        phrases.add(`${prefix}${cmd}`.trim());
      }
    }
    const launchVerbs = ['abre', 'abrir', 'inicia', 'iniciar', 'pon'] as const;
    for (const rawApp of appSpokenNames) {
      const cleanApp = VoiceTextNormalizer.normalize(rawApp);
      if (cleanApp.length < 2) continue;
      for (const verb of launchVerbs) {
        phrases.add(`${verb} ${cleanApp}`);
        phrases.add(`gesto ${verb} ${cleanApp}`);
      }
    }
    phrases.add('[unk]');
    return Array.from(phrases);
  },

  buildGrammarJson(
    appSpokenNames: readonly string[] = VoiceGrammarBuilder.getDefaultAppSpokenNames(),
  ): string {
    return JSON.stringify(VoiceGrammarBuilder.buildGrammarPhrases(appSpokenNames));
  },
};

export interface VoskRawWordItem {
  word?: unknown;
  conf?: unknown;
  start?: unknown;
  end?: unknown;
}

export interface VoskRawResultObject {
  text?: unknown;
  result?: unknown;
}

export const VoiceJsonDecoder = {
  decodeResult(input: string | VoskRawResultObject | null | undefined): VoiceRecognitionPayload {
    if (!input) return { text: '', words: [] };
    let parsed: VoskRawResultObject | null = null;
    if (typeof input === 'string') {
      if (!input.trim()) return { text: '', words: [] };
      try {
        parsed = JSON.parse(input) as VoskRawResultObject;
      } catch {
        return { text: '', words: [] };
      }
    } else if (typeof input === 'object') {
      parsed = input;
    }

    if (!parsed) return { text: '', words: [] };
    const text = typeof parsed.text === 'string' ? parsed.text.trim() : '';
    const words: VoiceWordToken[] = [];
    if (Array.isArray(parsed.result)) {
      for (const item of parsed.result) {
        if (!item || typeof item !== 'object') continue;
        const wObj = item as VoskRawWordItem;
        const word = typeof wObj.word === 'string' ? wObj.word : '';
        const confidence =
          typeof wObj.conf === 'number' && Number.isFinite(wObj.conf) ? wObj.conf : 1;
        const startSec =
          typeof wObj.start === 'number' && Number.isFinite(wObj.start) ? wObj.start : 0;
        const endSec =
          typeof wObj.end === 'number' && Number.isFinite(wObj.end) ? wObj.end : 0;
        words.push({ word, confidence, startSec, endSec });
      }
    }
    return { text, words };
  },
};

const BASE_MIN_MEAN_CONF = 0.68;
const BASE_MIN_WORD_CONF = 0.5;
const SPEAKER_GUARD_MIN_MEAN_CONF = 0.74;
const SPEAKER_GUARD_MIN_WORD_CONF = 0.56;
const MAX_DIRECT_CONTINUOUS_SPEECH_MS = 2_800;

const WAKE_WORDS = ['oye gesto ', 'hola gesto ', 'gesto '] as const;
const OPEN_PREFIXES = ['abre ', 'abrir ', 'inicia ', 'iniciar ', 'pon ', 'poner ', 'lanza '] as const;

export function resolveWebVoiceLaunchTarget(query: string): WebVoiceAppEntry | null {
  const normalizedQuery = VoiceTextNormalizer.normalize(query);
  if (normalizedQuery.length < 2) return null;

  for (const entry of WEB_VOICE_APP_CATALOG) {
    for (const alias of entry.spokenAliases) {
      if (VoiceTextNormalizer.normalize(alias) === normalizedQuery) {
        return entry;
      }
    }
  }
  for (const entry of WEB_VOICE_APP_CATALOG) {
    for (const alias of entry.spokenAliases) {
      const cleanAlias = VoiceTextNormalizer.normalize(alias);
      if (normalizedQuery.includes(cleanAlias) || cleanAlias.includes(normalizedQuery)) {
        return entry;
      }
    }
  }
  return null;
}

function mapCommandToTarget(
  commandText: string,
): { target: VoiceActionTarget; displayLabel: string } | null {
  for (const prefix of OPEN_PREFIXES) {
    if (commandText.startsWith(prefix)) {
      const query = commandText.slice(prefix.length).trim();
      if (query.length >= 2) {
        const resolved = resolveWebVoiceLaunchTarget(query);
        if (resolved?.kind === 'panel' && resolved.tab) {
          return {
            target: { kind: 'navigate_tab', tab: resolved.tab },
            displayLabel: `Abrir ${resolved.displayLabel}`,
          };
        }
        return {
          target: { kind: 'launch_app_query', appQuery: query },
          displayLabel: resolved ? `Abrir ${resolved.displayLabel}` : `Abrir ${query}`,
        };
      }
    }
  }

  switch (commandText) {
    case 'atras':
    case 'ir atras':
    case 'volver':
    case 'volver atras':
    case 'regresar':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_BACK },
        displayLabel: 'Voz: Ir atrás',
      };
    case 'inicio':
    case 'menu principal':
    case 'ir al inicio':
    case 'pantalla principal':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_HOME },
        displayLabel: 'Voz: Menú principal',
      };
    case 'recientes':
    case 'apps abiertas':
    case 'aplicaciones abiertas':
    case 'apps recientes':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_RECENTS },
        displayLabel: 'Voz: Apps abiertas',
      };
    case 'notificaciones':
    case 'ver notificaciones':
    case 'bajar notificaciones':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_NOTIFICATIONS },
        displayLabel: 'Voz: Notificaciones',
      };
    case 'panel rapido':
    case 'ajustes rapidos':
    case 'accesos rapidos':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_QUICK_SETTINGS },
        displayLabel: 'Voz: Panel rápido',
      };
    case 'bajar':
    case 'bajar pagina':
    case 'siguiente video':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SCROLL_DOWN },
        displayLabel: 'Voz: Bajar página',
      };
    case 'subir':
    case 'subir pagina':
    case 'video anterior':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SCROLL_UP },
        displayLabel: 'Voz: Subir página',
      };
    case 'pasar pagina':
    case 'deslizar izquierda':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SWIPE_LEFT },
        displayLabel: 'Voz: Pasar página',
      };
    case 'deslizar derecha':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_SWIPE_RIGHT },
        displayLabel: 'Voz: Deslizar derecha',
      };
    case 'tocar centro':
    case 'hacer clic':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOUCH_CENTER_TAP },
        displayLabel: 'Voz: Tocar centro',
      };
    case 'captura':
    case 'captura de pantalla':
    case 'hacer captura':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_SCREENSHOT },
        displayLabel: 'Voz: Captura',
      };
    case 'bloquear pantalla':
      return {
        target: { kind: 'system_action', action: DeviceAction.GLOBAL_LOCK_SCREEN },
        displayLabel: 'Voz: Bloquear pantalla',
      };
    case 'pausar video':
    case 'reanudar video':
    case 'reproducir':
      return {
        target: { kind: 'system_action', action: DeviceAction.MEDIA_PLAY_PAUSE },
        displayLabel: 'Voz: Pausar / Reanudar',
      };
    case 'siguiente cancion':
      return {
        target: { kind: 'system_action', action: DeviceAction.MEDIA_NEXT },
        displayLabel: 'Voz: Siguiente',
      };
    case 'cancion anterior':
      return {
        target: { kind: 'system_action', action: DeviceAction.MEDIA_PREVIOUS },
        displayLabel: 'Voz: Anterior',
      };
    case 'subir volumen':
      return {
        target: { kind: 'system_action', action: DeviceAction.VOLUME_UP },
        displayLabel: 'Voz: Subir volumen',
      };
    case 'bajar volumen':
      return {
        target: { kind: 'system_action', action: DeviceAction.VOLUME_DOWN },
        displayLabel: 'Voz: Bajar volumen',
      };
    case 'silenciar':
    case 'quitar silencio':
      return {
        target: { kind: 'system_action', action: DeviceAction.VOLUME_MUTE },
        displayLabel: 'Voz: Silencio',
      };
    case 'pausar camara':
    case 'pausar detector':
    case 'reanudar camara':
    case 'reanudar detector':
      return {
        target: { kind: 'system_action', action: DeviceAction.TOGGLE_DETECTOR_PAUSE },
        displayLabel: 'Voz: Pausa / Reanudar cámara',
      };
    case 'modo automatico':
    case 'activar varita':
      return {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.AUTO_WAND },
        displayLabel: 'Voz: Modo Automático',
      };
    case 'solo puntero':
    case 'modo puntero':
      return {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.ALWAYS_ON },
        displayLabel: 'Voz: Solo puntero',
      };
    case 'solo gestos':
    case 'desactivar varita':
      return {
        target: { kind: 'set_wand_mode', mode: WandPointerMode.OFF },
        displayLabel: 'Voz: Solo gestos',
      };
    default:
      return null;
  }
}

export const VoiceCommandParser = {
  evaluate(params: {
    payload: VoiceRecognitionPayload;
    protectionMode: VoiceProtectionMode;
    isSpeakerMediaPlaying: boolean;
    hasHeadphones: boolean;
    continuousSpeechMs: number;
  }): VoiceParseDecision {
    const {
      payload,
      protectionMode,
      isSpeakerMediaPlaying,
      hasHeadphones,
      continuousSpeechMs,
    } = params;

    const rawNormalized = VoiceTextNormalizer.normalize(payload.text);
    if (!rawNormalized) {
      return { status: 'rejected', reason: 'Silencio o texto vacío' };
    }
    if (payload.text.toLowerCase().includes('[unk]') || rawNormalized === 'unk') {
      return { status: 'rejected', reason: 'Frase fuera de comandos ([unk])' };
    }

    const speakerBleedRisk = isSpeakerMediaPlaying && !hasHeadphones;
    const minMeanConf = speakerBleedRisk ? SPEAKER_GUARD_MIN_MEAN_CONF : BASE_MIN_MEAN_CONF;
    const minWordConf = speakerBleedRisk ? SPEAKER_GUARD_MIN_WORD_CONF : BASE_MIN_WORD_CONF;

    const validWords = payload.words.filter((w) => w.word.trim() !== '' && w.word !== '[unk]');
    let meanConf = 0.82;
    if (validWords.length > 0) {
      let sum = 0;
      let worst = Infinity;
      for (const w of validWords) {
        sum += w.confidence;
        if (w.confidence < worst) worst = w.confidence;
      }
      const avg = sum / validWords.length;
      if (avg < minMeanConf || worst < minWordConf) {
        return {
          status: 'rejected',
          reason: `Confianza insuficiente (${avg.toFixed(2)} / ${worst.toFixed(2)})`,
        };
      }
      meanConf = avg;
    }

    let usedWakeWord = false;
    let commandText = rawNormalized;
    for (const prefix of WAKE_WORDS) {
      if (commandText.startsWith(prefix)) {
        usedWakeWord = true;
        commandText = commandText.slice(prefix.length).trim();
        break;
      }
    }

    const requiresWakeWord =
      protectionMode === VoiceProtectionMode.ALWAYS_WAKE_WORD
        ? true
        : protectionMode === VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD
          ? speakerBleedRisk
          : false;

    if (requiresWakeWord && !usedWakeWord) {
      return { status: 'rejected', reason: 'Palabra clave «gesto» requerida' };
    }

    if (!usedWakeWord && continuousSpeechMs > MAX_DIRECT_CONTINUOUS_SPEECH_MS) {
      return { status: 'rejected', reason: 'Discurso continuo prolongado descartado' };
    }

    const mapped = mapCommandToTarget(commandText);
    if (!mapped) {
      return { status: 'rejected', reason: `Comando no reconocido: ${commandText}` };
    }

    return {
      status: 'accepted',
      intent: {
        target: mapped.target,
        displayLabel: mapped.displayLabel,
        confidence: meanConf,
        usedWakeWord,
        rawText: payload.text,
      },
    };
  },
};
