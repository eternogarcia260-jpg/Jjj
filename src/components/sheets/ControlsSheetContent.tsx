import {
  type MainUiState,
  VOICE_PROTECTION_MODE_META,
  VoiceProtectionMode,
  WAND_POINTER_MODE_META,
  WandPointerMode,
} from '../../model/gestureModels';
import {
  CloseIcon,
  LayersIcon,
  MicIcon,
  MicOffIcon,
  PointerWandIcon,
} from '../GestureIcon';

const WAND_MODES_ORDER: readonly WandPointerMode[] = [
  WandPointerMode.AUTO_WAND,
  WandPointerMode.ALWAYS_ON,
  WandPointerMode.OFF,
];

const VOICE_MODES_ORDER: readonly VoiceProtectionMode[] = [
  VoiceProtectionMode.ADAPTIVE_SPEAKER_GUARD,
  VoiceProtectionMode.ALWAYS_WAKE_WORD,
  VoiceProtectionMode.DIRECT,
];

export function ControlModesCard({
  wandMode,
  isWandActive,
  isWandDragging,
  onChangeWandMode,
}: {
  wandMode: WandPointerMode;
  isWandActive: boolean;
  isWandDragging: boolean;
  onChangeWandMode: (mode: WandPointerMode) => void;
}) {
  const activeMeta = WAND_POINTER_MODE_META[wandMode];

  return (
    <div
      data-testid="wand_pointer_card"
      className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex flex-col gap-3 flex-1"
      style={{
        borderColor: isWandDragging
          ? 'rgba(255, 179, 64, 0.52)'
          : isWandActive
            ? 'rgba(48, 209, 88, 0.42)'
            : 'rgba(255, 255, 255, 0.13)',
      }}
    >
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-2.5 min-w-0">
          <div
            className={`w-8 h-8 rounded-full flex items-center justify-center shrink-0 border ${
              isWandDragging
                ? 'bg-[#FFB340]/16 border-[#FFB340]/40'
                : isWandActive
                  ? 'bg-[#30D158]/16 border-[#30D158]/40'
                  : 'bg-white/[0.06] border-white/[0.14]'
            }`}
          >
            <PointerWandIcon
              className={`w-4 h-4 ${
                isWandDragging
                  ? 'text-[#FFB340]'
                  : isWandActive
                    ? 'text-[#30D158]'
                    : 'text-[#F5F5F7]'
              }`}
            />
          </div>
          <h3 className="text-[14px] leading-[20px] font-semibold text-[#F5F5F7]">
            Modo de control
          </h3>
        </div>
        {isWandActive && (
          <span
            className={`px-2.5 py-0.5 rounded-full font-mono-hud text-[10px] font-medium shrink-0 border whitespace-nowrap ${
              isWandDragging
                ? 'bg-[#FFB340]/15 border-[#FFB340]/40 text-[#FFD180]'
                : 'bg-[#30D158]/15 border-[#30D158]/35 text-[#9FF5B4]'
            }`}
          >
            {isWandDragging ? 'Palma (ancla)' : 'Puntero activo'}
          </span>
        )}
      </div>

      <div
        className="grid grid-cols-3 gap-1 p-1 rounded-[16px] liquid-segmented-track"
        role="group"
        aria-label="Modo de control"
      >
        {WAND_MODES_ORDER.map((mode) => {
          const meta = WAND_POINTER_MODE_META[mode];
          const selected = wandMode === mode;
          return (
            <button
              key={mode}
              type="button"
              data-testid={`wand_mode_${mode.toLowerCase()}`}
              aria-pressed={selected}
              onClick={() => onChangeWandMode(mode)}
              className={`min-h-[40px] px-2 py-1.5 rounded-[12px] text-[12px] leading-[16px] font-semibold transition-all cursor-pointer truncate whitespace-nowrap ${
                selected
                  ? 'liquid-segmented-pill'
                  : 'text-[#A8A6A0] hover:text-[#F5F5F7] border border-transparent'
              }`}
            >
              {meta.shortLabel}
            </button>
          );
        })}
      </div>

      <p
        data-testid="wand_mode_description"
        className="text-[12px] leading-[16px] text-[#A8A6A0]"
      >
        {activeMeta.description}
      </p>
    </div>
  );
}

export function VoiceControlCard({
  uiState,
  hasMicrophonePermission,
  onToggleVoiceControl,
  onChangeVoiceProtectionMode,
  onDownloadVoiceModel,
  onCancelDownloadVoiceModel,
}: {
  uiState: MainUiState;
  hasMicrophonePermission: boolean;
  onToggleVoiceControl: (enabled: boolean) => void;
  onChangeVoiceProtectionMode: (mode: VoiceProtectionMode) => void;
  onDownloadVoiceModel: () => void;
  onCancelDownloadVoiceModel: () => void;
}) {
  const { voiceControlEnabled, voiceProtectionMode, voiceModelState, telemetry } = uiState;
  const activeMeta = VOICE_PROTECTION_MODE_META[voiceProtectionMode];
  const listening = telemetry.isVoiceListening;
  const speechActive = telemetry.isVoiceSpeechActive;
  const playbackGuarded = telemetry.isVoicePlaybackGuarded;
  const isDownloading = voiceModelState.status === 'downloading';
  const hasModelError = voiceModelState.status === 'error';

  const statusBadge = listening
    ? speechActive
      ? 'Voz detectada'
      : playbackGuarded
        ? 'Modo altavoz'
        : 'Escuchando'
    : isDownloading
      ? `Descargando ${Math.round(voiceModelState.progress * 100)}%`
      : null;

  const subtitle =
    voiceModelState.status === 'downloading'
      ? `Descargando modelo español (${Math.round(voiceModelState.progress * 100)}%)…`
      : voiceModelState.status === 'error'
        ? voiceModelState.message
        : voiceModelState.status === 'not_installed'
          ? 'Falta descargar el modelo offline (40 MB)'
          : !hasMicrophonePermission && voiceControlEnabled
            ? 'Permite el micrófono para escuchar comandos'
            : voiceControlEnabled
              ? 'Escucha local offline (simultánea a gestos)'
              : 'Di «gesto abre YouTube», «gesto ir atrás», «bajar»…';

  return (
    <div
      data-testid="voice_control_card"
      className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex flex-col gap-3"
      style={{
        borderColor: listening
          ? playbackGuarded
            ? 'rgba(255, 179, 64, 0.5)'
            : 'rgba(48, 209, 88, 0.42)'
          : hasModelError
            ? 'rgba(255, 69, 58, 0.42)'
            : 'rgba(255, 255, 255, 0.13)',
      }}
    >
      <div className="flex items-center justify-between gap-3">
        <div className="flex items-center gap-2.5 min-w-0 flex-1">
          <div
            className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
              listening
                ? playbackGuarded
                  ? 'bg-[#FFB340]/16 border-[#FFB340]/40'
                  : 'bg-[#30D158]/16 border-[#30D158]/40'
                : 'bg-white/[0.06] border-white/[0.14]'
            }`}
          >
            {voiceControlEnabled ? (
              <MicIcon
                className={`w-[18px] h-[18px] ${
                  listening
                    ? playbackGuarded
                      ? 'text-[#FFB340]'
                      : 'text-[#30D158]'
                    : 'text-[#F5F5F7]'
                }`}
                aria-hidden="true"
              />
            ) : (
              <MicOffIcon className="w-[18px] h-[18px] text-[#A8A6A0]" aria-hidden="true" />
            )}
          </div>
          <div className="min-w-0 flex-1">
            <div className="flex items-center gap-2">
              <h3 className="text-[14px] leading-[20px] font-semibold text-[#F5F5F7] truncate">
                Control por voz (Vosk)
              </h3>
              {statusBadge && (
                <span
                  className={`px-2 py-0.5 rounded-full font-mono-hud text-[10px] font-medium shrink-0 border whitespace-nowrap ${
                    playbackGuarded || isDownloading
                      ? 'bg-[#FFB340]/15 border-[#FFB340]/40 text-[#FFD180]'
                      : 'bg-[#30D158]/15 border-[#30D158]/35 text-[#9FF5B4]'
                  }`}
                >
                  {statusBadge}
                </span>
              )}
            </div>
            <p
              className={`text-[12px] leading-[16px] truncate ${
                hasModelError ? 'text-[#FF8A80]' : 'text-[#A8A6A0]'
              }`}
            >
              {subtitle}
            </p>
          </div>
        </div>

        <button
          type="button"
          role="switch"
          aria-checked={voiceControlEnabled}
          aria-label="Activar control por voz"
          data-testid="voice_control_switch"
          onClick={() => onToggleVoiceControl(!voiceControlEnabled)}
          className={`relative w-[52px] h-[32px] rounded-full transition-colors shrink-0 cursor-pointer border ${
            voiceControlEnabled
              ? 'bg-[#F5F5F7] border-white/85 shadow-[inset_0_1px_0_rgba(255,255,255,0.9),0_0_16px_rgba(255,255,255,0.18)]'
              : 'bg-white/[0.1] border-white/[0.16]'
          }`}
        >
          <span
            className={`absolute top-1/2 -translate-y-1/2 rounded-full transition-all shadow-sm ${
              voiceControlEnabled
                ? 'right-1 w-6 h-6 bg-[#09090B]'
                : 'left-1.5 w-4 h-4 bg-[#D6D3CB]'
            }`}
          />
        </button>
      </div>

      {isDownloading && (
        <div className="flex items-center gap-2.5">
          <div className="flex-1 h-[4px] rounded-full bg-white/[0.1] overflow-hidden">
            <div
              className="h-full bg-gradient-to-r from-[#D6D3CB] to-white transition-all duration-150"
              style={{
                width: `${Math.min(100, Math.max(0, voiceModelState.progress * 100))}%`,
              }}
            />
          </div>
          <button
            type="button"
            data-testid="cancel_download_voice_button"
            onClick={onCancelDownloadVoiceModel}
            className="min-h-[32px] px-2.5 py-1 rounded-full liquid-btn-glass text-[11px] font-medium flex items-center gap-1 shrink-0 cursor-pointer whitespace-nowrap"
          >
            <CloseIcon className="w-3 h-3" aria-hidden="true" />
            <span>Cancelar</span>
          </button>
        </div>
      )}

      {(voiceModelState.status === 'not_installed' || voiceModelState.status === 'error') && (
        <div className="flex justify-end">
          <button
            type="button"
            data-testid="controls_install_voice_button"
            onClick={onDownloadVoiceModel}
            className="min-h-[36px] px-4 py-1.5 rounded-full liquid-btn-pearl text-[12px] font-semibold cursor-pointer whitespace-nowrap"
          >
            {hasModelError ? 'Reintentar descarga de voz' : 'Descargar modelo de voz (40 MB)'}
          </button>
        </div>
      )}

      <div
        className="grid grid-cols-3 gap-1 p-1 rounded-[16px] liquid-segmented-track"
        role="group"
        aria-label="Protección contra vídeos en voz"
      >
        {VOICE_MODES_ORDER.map((mode) => {
          const meta = VOICE_PROTECTION_MODE_META[mode];
          const selected = voiceProtectionMode === mode;
          return (
            <button
              key={mode}
              type="button"
              data-testid={`voice_mode_${mode.toLowerCase()}`}
              aria-pressed={selected}
              onClick={() => onChangeVoiceProtectionMode(mode)}
              className={`min-h-[38px] px-1.5 py-1.5 rounded-[12px] text-[11px] sm:text-[12px] leading-[15px] font-semibold transition-all cursor-pointer truncate whitespace-nowrap ${
                selected
                  ? 'liquid-segmented-pill'
                  : 'text-[#A8A6A0] hover:text-[#F5F5F7] border border-transparent'
              }`}
            >
              {meta.shortLabel}
            </button>
          );
        })}
      </div>

      <p
        data-testid="voice_mode_description"
        className="text-[12px] leading-[16px] text-[#A8A6A0]"
      >
        {activeMeta.description}
      </p>
    </div>
  );
}

export function BackgroundControlCard({
  uiState,
  hasNotificationPermission: _hasNotificationPermission,
  onToggleBackground,
}: {
  uiState: MainUiState;
  hasNotificationPermission: boolean;
  onToggleBackground: (enable: boolean) => void;
}) {
  const active = uiState.isBackgroundRunning;
  const hasBgError = Boolean(uiState.backgroundError);
  const bgErrorSubtitle = (() => {
    switch (uiState.backgroundFailureReason) {
      case 'camera_denied':
        return 'Falta permiso de cámara para iniciar';
      case 'camera_unavailable':
        return 'Error al iniciar la cámara frontal';
      case 'pip_blocked':
        return 'Ventana flotante bloqueada por el navegador';
      case 'bridge_rejected':
        return 'Activa cámara y Accesibilidad en Ajustes';
      default:
        return 'Ventana flotante no disponible en este navegador';
    }
  })();
  const subtitle = active
    ? uiState.backgroundModeKind === 'native_bridge'
      ? 'Activo en otras apps'
      : 'Ventana flotante activa'
    : hasBgError
      ? bgErrorSubtitle
      : 'Ventana flotante al cambiar de pestaña';

  return (
    <div
      data-testid="background_control_card"
      className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex items-center gap-3 flex-1"
      style={{
        borderColor: active
          ? 'rgba(48, 209, 88, 0.38)'
          : hasBgError
            ? 'rgba(255, 179, 64, 0.42)'
            : 'rgba(255, 255, 255, 0.13)',
      }}
    >
      <div
        className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
          active ? 'bg-[#30D158]/15 border-[#30D158]/35' : 'bg-white/[0.06] border-white/[0.14]'
        }`}
      >
        <LayersIcon
          className={`w-[18px] h-[18px] ${active ? 'text-[#30D158]' : 'text-[#F5F5F7]'}`}
          aria-hidden="true"
        />
      </div>

      <div className="flex-1 min-w-0">
        <p className="text-[14px] leading-[20px] font-semibold text-[#F5F5F7]">
          Usar fuera de la app
        </p>
        <p
          className={`text-[12px] leading-[16px] ${
            hasBgError && !active ? 'text-[#FFB340]' : 'text-[#A8A6A0]'
          }`}
        >
          {subtitle}
        </p>
      </div>

      <button
        type="button"
        role="switch"
        aria-checked={active}
        aria-label="Usar fuera de la app"
        data-testid="background_service_switch"
        onClick={() => onToggleBackground(!active)}
        className={`relative w-[52px] h-[32px] rounded-full transition-colors shrink-0 cursor-pointer border ${
          active
            ? 'bg-[#F5F5F7] border-white/85 shadow-[inset_0_1px_0_rgba(255,255,255,0.9),0_0_16px_rgba(255,255,255,0.18)]'
            : 'bg-white/[0.1] border-white/[0.16]'
        }`}
      >
        <span
          className={`absolute top-1/2 -translate-y-1/2 rounded-full transition-all shadow-sm ${
            active ? 'right-1 w-6 h-6 bg-[#09090B]' : 'left-1.5 w-4 h-4 bg-[#D6D3CB]'
          }`}
        />
      </button>
    </div>
  );
}

export function EngineDiagnosticsCard({ uiState }: { uiState: MainUiState }) {
  const { telemetry, isDetectorActive } = uiState;
  const backendLabel =
    telemetry.pipelineBackend === 'worker'
      ? `Worker · ${telemetry.activeDelegate ?? 'AUTO'}`
      : telemetry.pipelineBackend === 'main'
        ? `Principal · ${telemetry.activeDelegate ?? 'CPU'}`
        : 'En espera';

  const fmtMs = (val: number) => (val > 0 ? `${val.toFixed(1)} ms` : '—');
  const totalSeconds = Math.max(0, Math.floor(telemetry.sessionDurationMs / 1000));
  const sessionMinutes = Math.floor(totalSeconds / 60);
  const sessionSeconds = totalSeconds % 60;
  const durationLabel =
    telemetry.sessionTotalFrames > 0
      ? `${sessionMinutes}:${String(sessionSeconds).padStart(2, '0')} · ${telemetry.sessionTotalFrames} fr · máx ${telemetry.maxInferenceLatencyMs.toFixed(1)} ms`
      : telemetry.isVoiceListening
        ? `Voz Vosk activa · ${telemetry.voiceInferenceLatencyMs > 0 ? `${telemetry.voiceInferenceLatencyMs.toFixed(1)} ms` : 'reposo VAD'}`
        : 'Sin muestras en esta sesión';

  return (
    <div
      data-testid="engine_diagnostics_card"
      className="rounded-[18px] liquid-glass-subcard px-4 py-3 flex flex-col gap-2.5"
      style={{
        borderColor: telemetry.isPerformanceDegraded
          ? 'rgba(255, 179, 64, 0.48)'
          : 'rgba(255, 255, 255, 0.13)',
      }}
    >
      <div className="flex items-center justify-between gap-2">
        <span className="text-[13px] leading-[18px] font-semibold text-[#F5F5F7]">
          Rendimiento del motor
        </span>
        <span className="font-mono-hud text-[11px] leading-[15px] text-[#D6D3CB]">
          {isDetectorActive
            ? backendLabel
            : telemetry.isVoiceListening
              ? 'Vosk WASM · Voz'
              : 'Cámara detenida'}
        </span>
      </div>

      <div className="grid grid-cols-4 gap-2 text-center">
        <div className="rounded-[12px] bg-white/[0.04] border border-white/[0.08] px-2 py-1.5">
          <p className="text-[10px] text-[#A8A6A0] uppercase tracking-wider">p50</p>
          <p data-testid="latency_p50_value" className="font-mono-hud text-[12px] font-semibold text-[#F5F5F7]">
            {fmtMs(telemetry.inferenceLatencyP50Ms)}
          </p>
        </div>
        <div className="rounded-[12px] bg-white/[0.04] border border-white/[0.08] px-2 py-1.5">
          <p className="text-[10px] text-[#A8A6A0] uppercase tracking-wider">p95</p>
          <p data-testid="latency_p95_value" className="font-mono-hud text-[12px] font-semibold text-[#F5F5F7]">
            {fmtMs(telemetry.inferenceLatencyP95Ms)}
          </p>
        </div>
        <div className="rounded-[12px] bg-white/[0.04] border border-white/[0.08] px-2 py-1.5">
          <p className="text-[10px] text-[#A8A6A0] uppercase tracking-wider">p99</p>
          <p data-testid="latency_p99_value" className="font-mono-hud text-[12px] font-semibold text-[#F5F5F7]">
            {fmtMs(telemetry.inferenceLatencyP99Ms)}
          </p>
        </div>
        <div className="rounded-[12px] bg-white/[0.04] border border-white/[0.08] px-2 py-1.5">
          <p className="text-[10px] text-[#A8A6A0] uppercase tracking-wider">FPS / Desc.</p>
          <p className="font-mono-hud text-[12px] font-semibold text-[#F5F5F7]">
            {isDetectorActive ? `${telemetry.fps} / ${telemetry.droppedFramesCount}` : '—'}
          </p>
        </div>
      </div>

      <div className="flex items-center justify-between gap-2 pt-0.5 text-[11px] leading-[15px]">
        <span data-testid="session_health_summary" className="font-mono-hud text-[#A8A6A0] truncate">
          {durationLabel}
        </span>
        {telemetry.isPerformanceDegraded && (
          <span
            data-testid="session_degradation_badge"
            className="px-2 py-0.5 rounded-[8px] font-mono-hud text-[10px] font-medium bg-[#FFB340]/15 border border-[#FFB340]/40 text-[#FFD180] shrink-0 whitespace-nowrap"
          >
            {`Degradación ×${telemetry.latencyDriftRatio.toFixed(1)}`}
          </span>
        )}
      </div>
    </div>
  );
}
