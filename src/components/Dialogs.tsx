import { useEffect } from 'react';
import { BellRing } from 'lucide-react';
import { AccessibilityIcon } from './GestureIcon';
import type { BackgroundFailureReason } from '../model/gestureModels';

interface AccessibilityDialogProps {
  open: boolean;
  onDismiss: () => void;
  onConfirm: () => void;
}

export function AccessibilityDialog({ open, onDismiss, onConfirm }: AccessibilityDialogProps) {
  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        onDismiss();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [open, onDismiss]);

  if (!open) return null;

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/78 backdrop-blur-md p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="accessibility-dialog-title"
    >
      <div className="w-full max-w-[380px] max-h-[calc(100dvh-2rem)] overflow-y-auto overscroll-contain rounded-[28px] bg-[#0B0B0D]/95 backdrop-blur-2xl border border-white/[0.18] p-5 sm:p-6 shadow-[inset_0_1px_0_rgba(255,255,255,0.22),0_24px_64px_rgba(0,0,0,0.88)]">
        <div className="flex justify-center mb-3.5">
          <div className="w-12 h-12 rounded-full bg-white/[0.07] border border-white/[0.16] shadow-[inset_0_1px_0_rgba(255,255,255,0.22)] flex items-center justify-center">
            <AccessibilityIcon className="w-6 h-6 text-[#F5F5F7]" aria-hidden="true" />
          </div>
        </div>
        <h2
          id="accessibility-dialog-title"
          className="font-display text-[20px] leading-[26px] font-semibold text-[#F5F5F7] text-center"
        >
          Modo de control en navegador
        </h2>
        <p className="mt-3 text-[13px] leading-[19px] text-[#A8A6A0] whitespace-pre-line">
          {
            'En la versión web, GestoCam controla directamente esta pestaña (panel interactivo, desplazamiento, vídeo y cursor varita) sin acceso al sistema operativo.\n\nPara controlar otras apps del móvil mediante el Servicio de Accesibilidad de Android, utiliza la aplicación nativa de GestoCam.'
          }
        </p>
        <div className="mt-6 flex flex-wrap justify-end gap-2">
          <button
            type="button"
            onClick={onDismiss}
            className="min-h-[44px] px-4 py-2 rounded-full liquid-btn-glass text-[13px] font-semibold cursor-pointer whitespace-nowrap"
          >
            Cancelar
          </button>
          <button
            type="button"
            data-testid="open_accessibility_settings_button"
            onClick={onConfirm}
            className="min-h-[44px] px-5 py-2 rounded-full liquid-btn-pearl text-[13px] font-semibold cursor-pointer whitespace-nowrap"
          >
            Activar en web
          </button>
        </div>
      </div>
    </div>
  );
}

interface NotificationDeniedDialogProps {
  open: boolean;
  permissionState: NotificationPermission | 'unsupported';
  showContinueOption?: boolean;
  onCancel: () => void;
  onContinueAnyway: () => void;
  onRequestPermission: () => void;
}

export function NotificationDeniedDialog({
  open,
  permissionState,
  showContinueOption = true,
  onCancel,
  onContinueAnyway,
  onRequestPermission,
}: NotificationDeniedDialogProps) {
  useEffect(() => {
    if (!open) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        onCancel();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [open, onCancel]);

  if (!open) return null;

  const isBlockedInBrowser = permissionState === 'denied';
  const isUnsupported = permissionState === 'unsupported';
  const canPromptPermission = permissionState === 'default';

  const title = isBlockedInBrowser
    ? 'Notificaciones bloqueadas'
    : isUnsupported
      ? 'Avisos no disponibles'
      : 'Notificación oculta';

  const description = isBlockedInBrowser
    ? 'El navegador bloqueó las notificaciones para este sitio.\n\nActívalo desde el icono del candado o permisos en la barra de direcciones.'
    : isUnsupported
      ? 'Este navegador o contexto no admite notificaciones de sistema.'
      : 'Sin permiso de notificaciones no verás el aviso ni el botón rápido al cambiar de pestaña.';

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/78 backdrop-blur-md p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="notification-dialog-title"
    >
      <div className="w-full max-w-[400px] max-h-[calc(100dvh-2rem)] overflow-y-auto overscroll-contain rounded-[28px] bg-[#0B0B0D]/95 backdrop-blur-2xl border border-white/[0.18] p-5 sm:p-6 shadow-[inset_0_1px_0_rgba(255,255,255,0.22),0_24px_64px_rgba(0,0,0,0.88)]">
        <div className="flex justify-center mb-3.5">
          <div className="w-12 h-12 rounded-full bg-[#FFB340]/14 border border-[#FFB340]/35 shadow-[inset_0_1px_0_rgba(255,236,200,0.22)] flex items-center justify-center">
            <BellRing className="w-6 h-6 text-[#FFB340]" aria-hidden="true" />
          </div>
        </div>
        <h2
          id="notification-dialog-title"
          className="font-display text-[20px] leading-[26px] font-semibold text-[#F5F5F7] text-center"
        >
          {title}
        </h2>
        <p className="mt-3 text-[13px] leading-[19px] text-[#A8A6A0] whitespace-pre-line">
          {description}
        </p>
        <div className="mt-6 flex flex-wrap justify-end gap-2">
          <button
            type="button"
            data-testid="cancel_background_notif_button"
            onClick={onCancel}
            className="min-h-[42px] px-3.5 py-2 rounded-full text-[13px] font-semibold text-[#A8A6A0] hover:text-[#F5F5F7] hover:bg-white/[0.07] transition-colors cursor-pointer whitespace-nowrap"
          >
            {showContinueOption ? 'Cancelar' : 'Cerrar'}
          </button>
          {showContinueOption && (
            <button
              type="button"
              data-testid="continue_background_without_notif_button"
              onClick={onContinueAnyway}
              className="min-h-[42px] px-4 py-2 rounded-full liquid-btn-glass text-[13px] font-semibold cursor-pointer whitespace-nowrap"
            >
              Continuar sin aviso
            </button>
          )}
          {canPromptPermission && (
            <button
              type="button"
              data-testid="open_notification_settings_button"
              onClick={onRequestPermission}
              className="min-h-[42px] px-4 py-2 rounded-full liquid-btn-pearl text-[13px] font-semibold cursor-pointer whitespace-nowrap"
            >
              Permitir avisos
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

interface BackgroundModeNoticeDialogProps {
  open: boolean;
  message: string | null;
  reason?: BackgroundFailureReason | null;
  onClose: () => void;
}

export function BackgroundModeNoticeDialog({
  open,
  message,
  reason,
  onClose,
}: BackgroundModeNoticeDialogProps) {
  useEffect(() => {
    if (!open || !message) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        onClose();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [open, message, onClose]);

  if (!open || !message) return null;

  const title =
    reason === 'camera_unavailable'
      ? 'No se pudo iniciar la cámara'
      : reason === 'camera_denied'
        ? 'Permiso de cámara necesario'
        : reason === 'pip_blocked'
          ? 'Ventana flotante bloqueada'
          : reason === 'bridge_rejected'
            ? 'No se pudo activar en segundo plano'
            : 'Ventana flotante no disponible aquí';

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/78 backdrop-blur-md p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="background-notice-title"
    >
      <div
        data-testid="background_mode_notice_dialog"
        className="w-full max-w-[410px] max-h-[calc(100dvh-2rem)] overflow-y-auto overscroll-contain rounded-[28px] bg-[#0B0B0D]/95 backdrop-blur-2xl border border-white/[0.18] p-5 sm:p-6 shadow-[inset_0_1px_0_rgba(255,255,255,0.22),0_24px_64px_rgba(0,0,0,0.88)]"
      >
        <div className="flex justify-center mb-3.5">
          <div className="w-12 h-12 rounded-full bg-[#FFB340]/14 border border-[#FFB340]/35 shadow-[inset_0_1px_0_rgba(255,236,200,0.22)] flex items-center justify-center">
            <AccessibilityIcon className="w-6 h-6 text-[#FFB340]" aria-hidden="true" />
          </div>
        </div>
        <h2
          id="background-notice-title"
          className="font-display text-[20px] leading-[26px] font-semibold text-[#F5F5F7] text-center"
        >
          {title}
        </h2>
        <p className="mt-3 text-[13px] leading-[19px] text-[#A8A6A0] whitespace-pre-line">
          {`${message}\n\nRecuerda: en un navegador web, los gestos y la varita actúan dentro de GestoCam o mediante controles multimedia / ventana flotante; para pulsar, hacer scroll o ir atrás dentro de otras apps del móvil (TikTok, YouTube, etc.) hace falta la app nativa de Android con Accesibilidad.`}
        </p>
        <div className="mt-6 flex justify-end">
          <button
            type="button"
            data-testid="dismiss_background_notice_button"
            onClick={onClose}
            className="min-h-[44px] px-5 py-2 rounded-full liquid-btn-pearl text-[13px] font-semibold cursor-pointer whitespace-nowrap"
          >
            Entendido
          </button>
        </div>
      </div>
    </div>
  );
}

