import type { MainUiState } from '../../model/gestureModels';
import {
  MicIcon,
  MicOffIcon,
  PauseIcon,
  PlayIcon,
  PowerIcon,
  VideocamIcon,
} from '../GestureIcon';

export interface CameraActionButtonsRowProps {
  uiState: MainUiState;
  hasCameraPermission: boolean;
  onStartOrAllow: () => void;
  onStopDetector: () => void;
  onToggleSoftPause: () => void;
  onToggleVoiceControl?: () => void;
}

function getVoiceQuickLabel(uiState: MainUiState): string {
  const { voiceControlEnabled, voiceModelState, telemetry } = uiState;
  if (!voiceControlEnabled) return 'Voz';
  if (voiceModelState.status === 'downloading') {
    return `Voz ${Math.round(voiceModelState.progress * 100)}%`;
  }
  if (telemetry.isVoiceListening) {
    return uiState.isDetectorActive ? 'Voz' : 'Voz activa';
  }
  return 'Voz';
}

export function CameraActionButtonsRow({
  uiState,
  hasCameraPermission,
  onStartOrAllow,
  onStopDetector,
  onToggleSoftPause,
  onToggleVoiceControl,
}: CameraActionButtonsRowProps) {
  const voiceEnabled = uiState.voiceControlEnabled;
  const voiceListening = uiState.telemetry.isVoiceListening;
  const voiceSpeechActive = uiState.telemetry.isVoiceSpeechActive;
  const voiceGuarded = uiState.telemetry.isVoicePlaybackGuarded;
  const voiceLabel = getVoiceQuickLabel(uiState);

  const renderVoiceButton = (compact: boolean) => {
    if (!onToggleVoiceControl) return null;
    const dotColor = voiceSpeechActive
      ? '#30D158'
      : voiceListening
        ? voiceGuarded
          ? '#FFB340'
          : '#30D158'
        : voiceEnabled
          ? '#FFB340'
          : null;

    return (
      <button
        type="button"
        data-testid="quick_voice_toggle_button"
        aria-pressed={voiceEnabled}
        aria-label={voiceEnabled ? 'Desactivar control por voz' : 'Activar control por voz'}
        onClick={onToggleVoiceControl}
        className={`h-[48px] [@media(max-height:499px)]:h-[44px] ${
          compact ? 'px-3.5' : 'px-4'
        } rounded-full font-semibold text-[13px] sm:text-[14px] leading-[20px] flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap shrink-0 transition-colors ${
          voiceEnabled
            ? 'liquid-btn-glass border border-[#30D158]/45 text-[#F5F5F7]'
            : 'liquid-btn-glass text-[#D6D3CB]'
        }`}
      >
        {voiceEnabled ? (
          <MicIcon
            className="w-[17px] h-[17px] shrink-0"
            style={{ color: dotColor ?? '#F5F5F7' }}
            aria-hidden="true"
          />
        ) : (
          <MicOffIcon className="w-[17px] h-[17px] shrink-0 text-[#A8A6A0]" aria-hidden="true" />
        )}
        <span>{voiceLabel}</span>
        {dotColor && (
          <span
            className="w-1.5 h-1.5 rounded-full shrink-0"
            style={{ backgroundColor: dotColor }}
            aria-hidden="true"
          />
        )}
      </button>
    );
  };

  if (!uiState.isDetectorActive) {
    const label = uiState.isCameraTransitioning
      ? 'Preparando cámara…'
      : !hasCameraPermission
        ? 'Permitir cámara'
        : 'Empezar';

    return (
      <div className="w-full flex gap-2.5">
        <button
          type="button"
          data-testid="toggle_detector_button"
          disabled={uiState.isCameraTransitioning}
          onClick={onStartOrAllow}
          className="flex-1 min-w-0 h-[48px] [@media(max-height:499px)]:h-[44px] rounded-full liquid-btn-pearl font-semibold text-[14px] leading-[20px] flex items-center justify-center gap-2 disabled:opacity-55 cursor-pointer whitespace-nowrap"
        >
          {!hasCameraPermission ? (
            <VideocamIcon className="w-5 h-5 shrink-0" aria-hidden="true" />
          ) : (
            <PlayIcon className="w-5 h-5 shrink-0" aria-hidden="true" />
          )}
          <span className="truncate">{label}</span>
        </button>
        {renderVoiceButton(false)}
      </div>
    );
  }

  const isSoftPaused = uiState.telemetry.isUserSoftPaused;

  return (
    <div className="w-full flex gap-2">
      <button
        type="button"
        data-testid="soft_pause_button"
        onClick={onToggleSoftPause}
        className={`flex-1 min-w-0 h-[48px] [@media(max-height:499px)]:h-[44px] rounded-full font-semibold text-[13px] sm:text-[14px] leading-[20px] flex items-center justify-center gap-1.5 cursor-pointer whitespace-nowrap ${
          isSoftPaused ? 'liquid-btn-amber' : 'liquid-btn-glass'
        }`}
      >
        {isSoftPaused ? (
          <PlayIcon className="w-[18px] h-[18px] shrink-0" aria-hidden="true" />
        ) : (
          <PauseIcon className="w-[18px] h-[18px] shrink-0" aria-hidden="true" />
        )}
        <span className="truncate">{isSoftPaused ? 'Reanudar' : 'Pausar'}</span>
      </button>

      <button
        type="button"
        data-testid="stop_detector_button"
        disabled={uiState.isCameraTransitioning}
        onClick={onStopDetector}
        className="h-[48px] [@media(max-height:499px)]:h-[44px] px-4 rounded-full liquid-btn-crimson font-semibold text-[13px] sm:text-[14px] leading-[20px] flex items-center justify-center gap-1.5 disabled:opacity-55 cursor-pointer whitespace-nowrap shrink-0"
      >
        <PowerIcon className="w-[17px] h-[17px] shrink-0" aria-hidden="true" />
        <span>Apagar</span>
      </button>

      {renderVoiceButton(true)}
    </div>
  );
}
