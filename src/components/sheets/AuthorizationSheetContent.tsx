import { Bell } from 'lucide-react';
import type { HandModelState, VoiceModelState } from '../../model/gestureModels';
import {
  AccessibilityIcon,
  AutoAwesomeIcon,
  CloseIcon,
  MicIcon,
  VideocamIcon,
  VoiceWaveIcon,
} from '../GestureIcon';

export function AuthorizationScreenContent({
  hasCameraPermission,
  cameraPermissionState,
  hasMicrophonePermission = false,
  microphonePermissionState = 'prompt',
  hasNotificationPermission,
  isAccessibilityEnabled,
  handModelState,
  voiceModelState = { status: 'not_installed' },
  onRequestCamera,
  onRequestMicrophone = () => {},
  onToggleAccessibility,
  onRequestNotifications,
  onDownloadHandModel,
  onCancelDownloadHandModel,
  onDownloadVoiceModel = () => {},
  onCancelDownloadVoiceModel = () => {},
}: {
  hasCameraPermission: boolean;
  cameraPermissionState: 'granted' | 'denied' | 'prompt';
  hasMicrophonePermission?: boolean;
  microphonePermissionState?: 'granted' | 'denied' | 'prompt';
  hasNotificationPermission: boolean;
  isAccessibilityEnabled: boolean;
  handModelState: HandModelState;
  voiceModelState?: VoiceModelState;
  onRequestCamera: () => void;
  onRequestMicrophone?: () => void;
  onToggleAccessibility: (enabled: boolean) => void;
  onRequestNotifications: () => void;
  onDownloadHandModel: () => void;
  onCancelDownloadHandModel: () => void;
  onDownloadVoiceModel?: () => void;
  onCancelDownloadVoiceModel?: () => void;
}) {
  const hasModelError = handModelState.status === 'error';
  const modelReady = handModelState.status === 'ready';
  const hasVoiceModelError = voiceModelState.status === 'error';
  const voiceModelReady = voiceModelState.status === 'ready';
  const notifBlocked =
    typeof Notification !== 'undefined' && Notification.permission === 'denied';
  const notifUnsupported = typeof Notification === 'undefined';

  return (
    <div data-testid="auth_permissions_card" className="flex flex-col gap-3">
      {/* 1. Permiso de cámara */}
      <div
        data-testid="auth_camera_row"
        className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex items-center gap-3"
        style={{
          borderColor: hasCameraPermission
            ? 'rgba(48, 209, 88, 0.36)'
            : cameraPermissionState === 'denied'
              ? 'rgba(255, 69, 58, 0.45)'
              : 'rgba(255, 179, 64, 0.36)',
        }}
      >
        <div
          className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
            hasCameraPermission
              ? 'bg-[#30D158]/15 border-[#30D158]/35'
              : cameraPermissionState === 'denied'
                ? 'bg-[#FF453A]/15 border-[#FF453A]/35'
                : 'bg-[#FFB340]/14 border-[#FFB340]/35'
          }`}
        >
          <VideocamIcon
            className={`w-[18px] h-[18px] ${
              hasCameraPermission
                ? 'text-[#30D158]'
                : cameraPermissionState === 'denied'
                  ? 'text-[#FF453A]'
                  : 'text-[#FFB340]'
            }`}
            aria-hidden="true"
          />
        </div>
        <div className="flex-1 min-w-0">
          <p className="text-[14px] leading-[19px] font-semibold text-[#F5F5F7]">Cámara</p>
          <p className="text-[12px] leading-[16px] text-[#A8A6A0]">
            {hasCameraPermission
              ? 'Permiso concedido'
              : cameraPermissionState === 'denied'
                ? 'Bloqueada en el navegador'
                : 'Necesaria para ver tu mano'}
          </p>
        </div>
        {hasCameraPermission ? (
          <span
            data-testid="auth_camera_button"
            className="px-3 py-1 rounded-full bg-[#30D158]/15 border border-[#30D158]/35 text-[#9FF5B4] text-[12px] font-semibold whitespace-nowrap shrink-0"
          >
            Permitido
          </span>
        ) : (
          <button
            type="button"
            data-testid="auth_camera_button"
            onClick={onRequestCamera}
            className="min-h-[38px] px-4 py-1.5 rounded-full liquid-btn-pearl text-[12px] font-semibold cursor-pointer whitespace-nowrap shrink-0"
          >
            Permitir
          </button>
        )}
      </div>

      {/* 2. Permiso de micrófono (Voz Vosk) */}
      <div
        data-testid="auth_microphone_row"
        className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex items-center gap-3"
        style={{
          borderColor: hasMicrophonePermission
            ? 'rgba(48, 209, 88, 0.36)'
            : microphonePermissionState === 'denied'
              ? 'rgba(255, 69, 58, 0.45)'
              : 'rgba(255, 255, 255, 0.13)',
        }}
      >
        <div
          className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
            hasMicrophonePermission
              ? 'bg-[#30D158]/15 border-[#30D158]/35'
              : microphonePermissionState === 'denied'
                ? 'bg-[#FF453A]/15 border-[#FF453A]/35'
                : 'bg-white/[0.06] border-white/[0.14]'
          }`}
        >
          <MicIcon
            className={`w-[18px] h-[18px] ${
              hasMicrophonePermission
                ? 'text-[#30D158]'
                : microphonePermissionState === 'denied'
                  ? 'text-[#FF453A]'
                  : 'text-[#F5F5F7]'
            }`}
            aria-hidden="true"
          />
        </div>
        <div className="flex-1 min-w-0">
          <p className="text-[14px] leading-[19px] font-semibold text-[#F5F5F7]">
            Micrófono (Voz)
          </p>
          <p className="text-[12px] leading-[16px] text-[#A8A6A0]">
            {hasMicrophonePermission
              ? 'Permiso concedido'
              : microphonePermissionState === 'denied'
                ? 'Bloqueado en el navegador'
                : 'Solo si activas comandos de voz'}
          </p>
        </div>
        {hasMicrophonePermission ? (
          <span
            data-testid="auth_microphone_button"
            className="px-3 py-1 rounded-full bg-[#30D158]/15 border border-[#30D158]/35 text-[#9FF5B4] text-[12px] font-semibold whitespace-nowrap shrink-0"
          >
            Permitido
          </span>
        ) : (
          <button
            type="button"
            data-testid="auth_microphone_button"
            onClick={onRequestMicrophone}
            className="min-h-[38px] px-4 py-1.5 rounded-full liquid-btn-glass text-[12px] font-semibold cursor-pointer whitespace-nowrap shrink-0"
          >
            Permitir
          </button>
        )}
      </div>

      {/* 3. Control en pantalla (selector switch) */}
      <div
        data-testid="auth_accessibility_row"
        className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex items-center gap-3"
        style={{
          borderColor: isAccessibilityEnabled
            ? 'rgba(48, 209, 88, 0.36)'
            : 'rgba(255, 179, 64, 0.36)',
        }}
      >
        <div
          className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
            isAccessibilityEnabled
              ? 'bg-[#30D158]/15 border-[#30D158]/35'
              : 'bg-[#FFB340]/14 border-[#FFB340]/35'
          }`}
        >
          <AccessibilityIcon
            className={`w-[18px] h-[18px] ${
              isAccessibilityEnabled ? 'text-[#30D158]' : 'text-[#FFB340]'
            }`}
            aria-hidden="true"
          />
        </div>
        <div className="flex-1 min-w-0">
          <p className="text-[14px] leading-[19px] font-semibold text-[#F5F5F7]">
            Control en pantalla
          </p>
          <p className="text-[12px] leading-[16px] text-[#A8A6A0]">
            {isAccessibilityEnabled
              ? 'Activo en esta pestaña'
              : 'Permite pulsar, deslizar y controlar acciones'}
          </p>
        </div>
        <button
          type="button"
          role="switch"
          aria-checked={isAccessibilityEnabled}
          aria-label="Control en pantalla"
          data-testid="setup_accessibility_button"
          onClick={() => onToggleAccessibility(!isAccessibilityEnabled)}
          className={`relative w-[52px] h-[32px] rounded-full transition-colors shrink-0 cursor-pointer border ${
            isAccessibilityEnabled
              ? 'bg-[#F5F5F7] border-white/85 shadow-[inset_0_1px_0_rgba(255,255,255,0.9),0_0_16px_rgba(255,255,255,0.18)]'
              : 'bg-white/[0.1] border-white/[0.16]'
          }`}
        >
          <span
            className={`absolute top-1/2 -translate-y-1/2 rounded-full transition-all shadow-sm ${
              isAccessibilityEnabled
                ? 'right-1 w-6 h-6 bg-[#09090B]'
                : 'left-1.5 w-4 h-4 bg-[#D6D3CB]'
            }`}
          />
        </button>
      </div>

      {/* 4. Notificaciones */}
      <div
        data-testid="auth_notifications_row"
        className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex items-center gap-3"
        style={{
          borderColor: hasNotificationPermission
            ? 'rgba(48, 209, 88, 0.36)'
            : 'rgba(255, 255, 255, 0.13)',
        }}
      >
        <div
          className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
            hasNotificationPermission
              ? 'bg-[#30D158]/15 border-[#30D158]/35'
              : 'bg-white/[0.06] border-white/[0.14]'
          }`}
        >
          <Bell
            className={`w-[18px] h-[18px] ${
              hasNotificationPermission ? 'text-[#30D158]' : 'text-[#F5F5F7]'
            }`}
            aria-hidden="true"
          />
        </div>
        <div className="flex-1 min-w-0">
          <p className="text-[14px] leading-[19px] font-semibold text-[#F5F5F7]">
            Notificaciones
          </p>
          <p className="text-[12px] leading-[16px] text-[#A8A6A0]">
            {hasNotificationPermission
              ? 'Avisos activos al salir'
              : notifBlocked
                ? 'Bloqueadas en el navegador'
                : notifUnsupported
                  ? 'No disponibles en este navegador'
                  : 'Aviso rápido al usar fuera de la app'}
          </p>
        </div>
        {hasNotificationPermission ? (
          <span
            data-testid="auth_notifications_button"
            className="px-3 py-1 rounded-full bg-[#30D158]/15 border border-[#30D158]/35 text-[#9FF5B4] text-[12px] font-semibold whitespace-nowrap shrink-0"
          >
            Permitido
          </span>
        ) : (
          <button
            type="button"
            data-testid="auth_notifications_button"
            onClick={onRequestNotifications}
            className="min-h-[38px] px-4 py-1.5 rounded-full liquid-btn-glass text-[12px] font-semibold cursor-pointer whitespace-nowrap shrink-0"
          >
            {notifBlocked ? 'Ver ayuda' : 'Permitir'}
          </button>
        )}
      </div>

      {/* 5. Modelo de IA (Gestos 21p) */}
      <div
        data-testid="auth_model_row"
        className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex flex-col gap-2"
        style={{
          borderColor: modelReady
            ? 'rgba(48, 209, 88, 0.36)'
            : hasModelError
              ? 'rgba(255, 69, 58, 0.45)'
              : 'rgba(255, 179, 64, 0.36)',
        }}
      >
        <div className="flex items-center gap-3">
          <div
            className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
              modelReady
                ? 'bg-[#30D158]/15 border-[#30D158]/35'
                : hasModelError
                  ? 'bg-[#FF453A]/14 border-[#FF453A]/35'
                  : 'bg-white/[0.07] border-white/[0.16]'
            }`}
          >
            <AutoAwesomeIcon
              className={`w-[18px] h-[18px] shrink-0 ${
                modelReady ? 'text-[#30D158]' : hasModelError ? 'text-[#FF453A]' : 'text-[#F5F5F7]'
              }`}
              aria-hidden="true"
            />
          </div>
          <div className="flex-1 min-w-0">
            <p className="text-[14px] leading-[19px] font-semibold text-[#F5F5F7]">
              Modelo de IA
            </p>
            <p
              className={`text-[12px] leading-[16px] truncate ${
                hasModelError ? 'text-[#FF8A80]' : 'text-[#A8A6A0]'
              }`}
            >
              {modelReady
                ? 'Detección de mano lista'
                : handModelState.status === 'downloading'
                  ? `Descargando (${Math.round(handModelState.progress * 100)}%)…`
                  : handModelState.status === 'error'
                    ? handModelState.message
                    : 'Detección de 21 puntos (7,8 MB)'}
            </p>
          </div>
          {modelReady ? (
            <span className="px-3 py-1 rounded-full bg-[#30D158]/15 border border-[#30D158]/35 text-[#9FF5B4] text-[12px] font-semibold whitespace-nowrap shrink-0">
              Listo
            </span>
          ) : handModelState.status === 'downloading' ? (
            <button
              type="button"
              data-testid="cancel_download_21p_button"
              onClick={onCancelDownloadHandModel}
              className="min-h-[38px] px-3 py-1 rounded-full liquid-btn-glass text-[12px] font-medium flex items-center gap-1 shrink-0 cursor-pointer whitespace-nowrap"
            >
              <CloseIcon className="w-3.5 h-3.5" aria-hidden="true" />
              <span>Cancelar</span>
            </button>
          ) : (
            <button
              type="button"
              data-testid="quick_install_21p_button"
              onClick={onDownloadHandModel}
              className="min-h-[38px] px-4 py-1.5 rounded-full liquid-btn-pearl text-[12px] font-semibold shrink-0 cursor-pointer whitespace-nowrap"
            >
              {hasModelError ? 'Reintentar' : 'Descargar'}
            </button>
          )}
        </div>

        {handModelState.status === 'downloading' && (
          <div className="w-full h-[4px] rounded-full bg-white/[0.1] overflow-hidden">
            <div
              className="h-full bg-gradient-to-r from-[#D6D3CB] to-white transition-all duration-150"
              style={{
                width: `${Math.min(100, Math.max(0, handModelState.progress * 100))}%`,
              }}
            />
          </div>
        )}
      </div>

      {/* 6. Modelo de voz (Vosk español offline) */}
      <div
        data-testid="auth_voice_model_row"
        className="rounded-[18px] liquid-glass-subcard px-4 py-3.5 flex flex-col gap-2"
        style={{
          borderColor: voiceModelReady
            ? 'rgba(48, 209, 88, 0.36)'
            : hasVoiceModelError
              ? 'rgba(255, 69, 58, 0.45)'
              : 'rgba(255, 179, 64, 0.36)',
        }}
      >
        <div className="flex items-center gap-3">
          <div
            className={`w-9 h-9 rounded-full flex items-center justify-center shrink-0 border ${
              voiceModelReady
                ? 'bg-[#30D158]/15 border-[#30D158]/35'
                : hasVoiceModelError
                  ? 'bg-[#FF453A]/14 border-[#FF453A]/35'
                  : 'bg-white/[0.07] border-white/[0.16]'
            }`}
          >
            <VoiceWaveIcon
              className={`w-[18px] h-[18px] shrink-0 ${
                voiceModelReady
                  ? 'text-[#30D158]'
                  : hasVoiceModelError
                    ? 'text-[#FF453A]'
                    : 'text-[#F5F5F7]'
              }`}
              aria-hidden="true"
            />
          </div>
          <div className="flex-1 min-w-0">
            <p className="text-[14px] leading-[19px] font-semibold text-[#F5F5F7]">
              Modelo de voz Vosk (ES)
            </p>
            <p
              className={`text-[12px] leading-[16px] truncate ${
                hasVoiceModelError ? 'text-[#FF8A80]' : 'text-[#A8A6A0]'
              }`}
            >
              {voiceModelReady
                ? 'Reconocimiento offline listo'
                : voiceModelState.status === 'downloading'
                  ? `Descargando (${Math.round(voiceModelState.progress * 100)}%)…`
                  : voiceModelState.status === 'error'
                    ? voiceModelState.message
                    : 'Comandos offline en español (40 MB)'}
            </p>
          </div>
          {voiceModelReady ? (
            <span className="px-3 py-1 rounded-full bg-[#30D158]/15 border border-[#30D158]/35 text-[#9FF5B4] text-[12px] font-semibold whitespace-nowrap shrink-0">
              Listo
            </span>
          ) : voiceModelState.status === 'downloading' ? (
            <button
              type="button"
              data-testid="cancel_download_voice_button"
              onClick={onCancelDownloadVoiceModel}
              className="min-h-[38px] px-3 py-1 rounded-full liquid-btn-glass text-[12px] font-medium flex items-center gap-1 shrink-0 cursor-pointer whitespace-nowrap"
            >
              <CloseIcon className="w-3.5 h-3.5" aria-hidden="true" />
              <span>Cancelar</span>
            </button>
          ) : (
            <button
              type="button"
              data-testid="quick_install_voice_button"
              onClick={onDownloadVoiceModel}
              className="min-h-[38px] px-4 py-1.5 rounded-full liquid-btn-pearl text-[12px] font-semibold shrink-0 cursor-pointer whitespace-nowrap"
            >
              {hasVoiceModelError ? 'Reintentar' : 'Descargar'}
            </button>
          )}
        </div>

        {voiceModelState.status === 'downloading' && (
          <div className="w-full h-[4px] rounded-full bg-white/[0.1] overflow-hidden">
            <div
              className="h-full bg-gradient-to-r from-[#D6D3CB] to-white transition-all duration-150"
              style={{
                width: `${Math.min(100, Math.max(0, voiceModelState.progress * 100))}%`,
              }}
            />
          </div>
        )}
      </div>
    </div>
  );
}
