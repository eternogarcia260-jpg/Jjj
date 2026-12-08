import {
  type BackgroundFailureReason,
  DEVICE_ACTION_METADATA,
  type DetectorTelemetry,
  defaultActionFor,
  GestureType,
  type HandModelState,
  PipelineStage,
} from '../model/gestureModels';
import { mapNormalizedXToCanvas } from './webActionExecutor';

export type { BackgroundFailureReason };

export type BackgroundModeKind =
  | 'none'
  | 'native_bridge'
  | 'document_pip'
  | 'video_pip';

export interface BackgroundCapabilities {
  hasNativeBridge: boolean;
  supportsDocumentPip: boolean;
  supportsVideoPip: boolean;
  isEmbeddedIframe: boolean;
  isTouchMobileDevice: boolean;
}

export interface DocumentPictureInPictureApi {
  readonly window?: Window | null;
  requestWindow(options?: {
    width?: number;
    height?: number;
    disallowReturnToOpener?: boolean;
  }): Promise<Window>;
}

interface BackgroundWindowLike {
  AndroidGestoCam?: {
    setBackgroundMode?: (enable: boolean) => boolean;
    executeAction?: (actionName: string, gestureName: string) => boolean;
  };
  documentPictureInPicture?: DocumentPictureInPictureApi;
  self?: unknown;
  top?: unknown;
  matchMedia?: (query: string) => { matches: boolean };
}

interface BackgroundDocumentLike {
  pictureInPictureEnabled?: boolean;
  pictureInPictureElement?: Element | null;
  exitPictureInPicture?: () => Promise<void>;
}

interface BackgroundNavigatorLike {
  userAgent?: string;
}

export function detectBackgroundCapabilities(env?: {
  win?: BackgroundWindowLike;
  doc?: BackgroundDocumentLike;
  nav?: BackgroundNavigatorLike;
  videoEl?: { requestPictureInPicture?: unknown } | null;
}): BackgroundCapabilities {
  const win =
    env?.win ??
    (typeof window !== 'undefined'
      ? (window as unknown as BackgroundWindowLike)
      : undefined);
  const doc =
    env?.doc ??
    (typeof document !== 'undefined'
      ? (document as unknown as BackgroundDocumentLike)
      : undefined);
  const nav =
    env?.nav ??
    (typeof navigator !== 'undefined'
      ? (navigator as unknown as BackgroundNavigatorLike)
      : undefined);

  const hasNativeBridge = typeof win?.AndroidGestoCam?.setBackgroundMode === 'function';
  const supportsDocumentPip =
    typeof win?.documentPictureInPicture?.requestWindow === 'function';

  const hasVideoPipApi =
    typeof env?.videoEl?.requestPictureInPicture === 'function' ||
    (typeof HTMLVideoElement !== 'undefined' &&
      typeof HTMLVideoElement.prototype?.requestPictureInPicture === 'function');
  const supportsVideoPip = Boolean(doc?.pictureInPictureEnabled) && hasVideoPipApi;

  let isEmbeddedIframe = false;
  if (win) {
    try {
      isEmbeddedIframe = win.self !== undefined && win.top !== undefined && win.self !== win.top;
    } catch {
      isEmbeddedIframe = true;
    }
  }

  const ua = nav?.userAgent ?? '';
  const coarsePointer =
    typeof win?.matchMedia === 'function'
      ? Boolean(win.matchMedia('(pointer: coarse)').matches)
      : false;
  const isTouchMobileDevice =
    /Android|iPhone|iPad|iPod|Mobile/i.test(ua) || coarsePointer;

  return {
    hasNativeBridge,
    supportsDocumentPip,
    supportsVideoPip,
    isEmbeddedIframe,
    isTouchMobileDevice,
  };
}

export function formatBackgroundFailureMessage(
  reason: BackgroundFailureReason,
  caps: BackgroundCapabilities,
  cameraError?: string | null,
): string {
  switch (reason) {
    case 'camera_denied':
      return (
        cameraError ??
        'Permiso de cámara requerido para usar GestoCam en ventana flotante.'
      );
    case 'camera_unavailable':
      return (
        cameraError ??
        'No se pudo iniciar la cámara frontal para abrir el modo fuera de la app.'
      );
    case 'bridge_rejected':
      return 'No se pudo activar el servicio en segundo plano. Revisa los permisos de cámara y Accesibilidad.';
    case 'pip_cancelled':
      return 'Se cerró la ventana flotante antes de completar el inicio.';
    case 'pip_blocked':
      if (caps.isEmbeddedIframe) {
        return 'El navegador o el marco incrustado bloqueó la ventana flotante. Abre GestoCam en una pestaña propia (Chrome o Edge) o habilita Picture-in-Picture.';
      }
      if (caps.isTouchMobileDevice) {
        return 'Este navegador móvil bloqueó la ventana flotante. Para controlar otras apps en el móvil necesitas la aplicación nativa de Android con el servicio de Accesibilidad.';
      }
      return 'El navegador bloqueó la ventana flotante. Vuelve a pulsar el interruptor o revisa si Picture-in-Picture está permitido en esta página.';
    case 'pip_unsupported':
      if (caps.isTouchMobileDevice) {
        return 'Este navegador móvil no permite ventana flotante ni controlar otras apps. En el móvil, utiliza la app nativa de GestoCam para Android con Accesibilidad.';
      }
      if (caps.isEmbeddedIframe) {
        return 'Este contexto incrustado no admite ventana flotante (Picture-in-Picture). Abre GestoCam en una pestaña independiente de Chrome o Edge.';
      }
      return 'Este navegador no admite ventana flotante (Picture-in-Picture). Usa Chrome o Edge en ordenador para mantener el visor flotando sobre otras pestañas o apps.';
  }
}

export interface FloatingHudSyncPayload {
  video: HTMLVideoElement | null;
  telemetry: DetectorTelemetry;
  isDetectorActive: boolean;
  isCameraTransitioning: boolean;
  cameraError: string | null;
  mirrorHorizontal: boolean;
  handModelState: HandModelState;
}

export interface BackgroundSessionHandle {
  kind: Exclude<BackgroundModeKind, 'none'>;
  pipWindow: Window | null;
  syncFrame: (payload: FloatingHudSyncPayload) => void;
  close: () => Promise<void>;
}

export interface BackgroundActivationCallbacks {
  ensureCameraReady: () => Promise<{
    active: boolean;
    cameraError: string | null;
    denied: boolean;
  }>;
  getPrimaryVideo: () => HTMLVideoElement | null;
  onToggleSoftPause: () => void;
  onStopDetector: () => void;
  onExternalClose: () => void;
}

export type BackgroundActivationResult =
  | { ok: true; session: BackgroundSessionHandle }
  | {
      ok: false;
      reason: BackgroundFailureReason;
      message: string;
      capabilities: BackgroundCapabilities;
    };

export function createDocumentPipSession(
  pipWindow: Window,
  callbacks: {
    onToggleSoftPause: () => void;
    onStopDetector: () => void;
    onExternalClose: () => void;
  },
): BackgroundSessionHandle {
  const doc = pipWindow.document;
  doc.title = 'GestoCam — Ventana flotante';

  if (doc.head) {
    const style = doc.createElement('style');
    style.textContent = `
      * { box-sizing: border-box; margin: 0; padding: 0; }
      html, body {
        width: 100%;
        height: 100%;
        background: #09090B;
        color: #F5F5F7;
        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
        overflow: hidden;
        user-select: none;
      }
      .shell {
        position: relative;
        width: 100%;
        height: 100%;
        display: flex;
        flex-direction: column;
        background: radial-gradient(circle at 50% 0%, rgba(255,255,255,0.08), #09090B 72%);
      }
      .stage {
        position: relative;
        flex: 1;
        min-height: 0;
        background: #000;
        overflow: hidden;
      }
      canvas {
        width: 100%;
        height: 100%;
        display: block;
      }
      .hud-top {
        position: absolute;
        top: 8px;
        left: 8px;
        right: 8px;
        display: flex;
        justify-content: space-between;
        align-items: center;
        gap: 6px;
        pointer-events: none;
      }
      .pill {
        display: inline-flex;
        align-items: center;
        gap: 5px;
        padding: 4px 9px;
        border-radius: 999px;
        background: rgba(11, 11, 13, 0.78);
        border: 1px solid rgba(255, 255, 255, 0.18);
        font-size: 10px;
        font-weight: 600;
        letter-spacing: 0.03em;
        white-space: nowrap;
        max-width: 56%;
        overflow: hidden;
        text-overflow: ellipsis;
      }
      .dot {
        width: 7px;
        height: 7px;
        border-radius: 50%;
        flex-shrink: 0;
        background: #30D158;
      }
      .toast {
        position: absolute;
        left: 50%;
        bottom: 8px;
        transform: translateX(-50%);
        padding: 4px 10px;
        border-radius: 999px;
        background: rgba(14, 14, 16, 0.9);
        border: 1px solid rgba(48, 209, 88, 0.45);
        color: #9FF5B4;
        font-size: 11px;
        font-weight: 600;
        white-space: nowrap;
        opacity: 0;
        transition: opacity 150ms ease;
        pointer-events: none;
      }
      .toast.visible { opacity: 1; }
      .bar {
        display: flex;
        align-items: center;
        gap: 8px;
        padding: 8px 10px;
        background: rgba(16, 16, 20, 0.95);
        border-top: 1px solid rgba(255, 255, 255, 0.1);
      }
      .btn {
        height: 32px;
        border-radius: 999px;
        border: 1px solid rgba(255, 255, 255, 0.2);
        background: rgba(255, 255, 255, 0.1);
        color: #F5F5F7;
        font-size: 12px;
        font-weight: 600;
        cursor: pointer;
        padding: 0 12px;
        display: inline-flex;
        align-items: center;
        justify-content: center;
      }
      .btn-pause { flex: 1; }
      .btn-pause.paused {
        background: rgba(255, 179, 64, 0.22);
        border-color: rgba(255, 179, 64, 0.48);
        color: #FFE0A6;
      }
      .btn-stop {
        background: rgba(255, 69, 58, 0.2);
        border-color: rgba(255, 69, 58, 0.45);
        color: #FFD2CE;
      }
    `;
    doc.head.appendChild(style);
  }

  doc.body.innerHTML = '';
  const shell = doc.createElement('div');
  shell.className = 'shell';

  const stage = doc.createElement('div');
  stage.className = 'stage';

  const canvas = doc.createElement('canvas');
  canvas.width = 320;
  canvas.height = 180;
  stage.appendChild(canvas);

  const hudTop = doc.createElement('div');
  hudTop.className = 'hud-top';

  const stagePill = doc.createElement('div');
  stagePill.className = 'pill';
  const stageDot = doc.createElement('span');
  stageDot.className = 'dot';
  const stageText = doc.createElement('span');
  stageText.textContent = 'FUERA DE APP';
  stagePill.append(stageDot, stageText);

  const handPill = doc.createElement('div');
  handPill.className = 'pill';
  handPill.textContent = 'Preparando…';

  hudTop.append(stagePill, handPill);
  stage.appendChild(hudTop);

  const toastEl = doc.createElement('div');
  toastEl.className = 'toast';
  stage.appendChild(toastEl);

  const bar = doc.createElement('div');
  bar.className = 'bar';

  const pauseBtn = doc.createElement('button');
  pauseBtn.type = 'button';
  pauseBtn.className = 'btn btn-pause';
  pauseBtn.textContent = 'Pausar';

  const stopBtn = doc.createElement('button');
  stopBtn.type = 'button';
  stopBtn.className = 'btn btn-stop';
  stopBtn.textContent = 'Apagar';

  bar.append(pauseBtn, stopBtn);
  shell.append(stage, bar);
  doc.body.appendChild(shell);

  let closedProgrammatically = false;
  let lastStageLabel = '';
  let lastHandLabel = '';
  let lastPauseText = '';
  let lastToastKey = '';
  let toastHideAt = 0;

  const onPauseClick = () => callbacks.onToggleSoftPause();
  const onStopClick = () => callbacks.onStopDetector();
  const onPageHide = () => {
    if (!closedProgrammatically) {
      callbacks.onExternalClose();
    }
  };

  pauseBtn.addEventListener('click', onPauseClick);
  stopBtn.addEventListener('click', onStopClick);
  pipWindow.addEventListener('pagehide', onPageHide, { once: true });

  const renderCanvas = (payload: FloatingHudSyncPayload) => {
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    const targetW = Math.max(160, stage.clientWidth || 320);
    const targetH = Math.max(100, stage.clientHeight || 176);
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }
    drawFloatingHudFrame(ctx, targetW, targetH, payload);
  };

  const syncFrame = (payload: FloatingHudSyncPayload) => {
    if (pipWindow.closed) return;
    renderCanvas(payload);

    const { telemetry, isDetectorActive, isCameraTransitioning, cameraError, handModelState } =
      payload;

    const stageLabel = cameraError
      ? 'SIN CÁMARA'
      : isCameraTransitioning
        ? 'INICIANDO'
        : !isDetectorActive
          ? 'APAGADO'
          : telemetry.isUserSoftPaused
            ? 'EN PAUSA'
            : 'FUERA DE APP';

    if (stageLabel !== lastStageLabel) {
      lastStageLabel = stageLabel;
      stageText.textContent = stageLabel;
      stageDot.style.background = cameraError
        ? '#FF453A'
        : telemetry.isUserSoftPaused || isCameraTransitioning
          ? '#FFB340'
          : !isDetectorActive
            ? '#6E6D68'
            : '#30D158';
    }

    const aiWaiting =
      isDetectorActive && !telemetry.isUserSoftPaused && !telemetry.isMediaPipeActive;
    const handLabel = cameraError
      ? 'Error'
      : isCameraTransitioning
        ? 'Cámara…'
        : telemetry.isUserSoftPaused
          ? 'Pausado'
          : aiWaiting
            ? handModelState.status === 'downloading'
              ? `IA ${Math.round(handModelState.progress * 100)}%`
              : 'Iniciando IA…'
            : telemetry.isWandActive
              ? telemetry.isWandDragging
                ? 'Palma (ancla)'
                : telemetry.isWandClickLocked
                  ? 'Clic (2 dedos)'
                  : 'Varita activa'
              : telemetry.activeStaticHandPose ??
                (telemetry.handPoints.length > 0 ? 'Mano visible' : 'Buscando mano');

    if (handLabel !== lastHandLabel) {
      lastHandLabel = handLabel;
      handPill.textContent = handLabel;
      handPill.style.color = telemetry.isWandActive ? '#9FF5B4' : '#F5F5F7';
    }

    const pauseText = telemetry.isUserSoftPaused ? 'Reanudar' : 'Pausar';
    if (pauseText !== lastPauseText) {
      lastPauseText = pauseText;
      pauseBtn.textContent = pauseText;
      pauseBtn.classList.toggle('paused', telemetry.isUserSoftPaused);
    }

    const now = Date.now();
    const freshWand =
      telemetry.lastWandClickTimestamp > 0 && now - telemetry.lastWandClickTimestamp <= 1100;
    const freshGesture =
      telemetry.lastDetectedGesture &&
      telemetry.lastDetectionTimestamp > 0 &&
      now - telemetry.lastDetectionTimestamp <= 1300;
    const nextToast = freshWand
      ? 'Clic con varita'
      : freshGesture && telemetry.lastDetectedGesture
        ? DEVICE_ACTION_METADATA[defaultActionFor(telemetry.lastDetectedGesture)].displayName
        : '';
    const toastKey = freshWand
      ? `w:${telemetry.lastWandClickTimestamp}`
      : freshGesture
        ? `g:${telemetry.lastDetectionTimestamp}`
        : '';

    if (toastKey && toastKey !== lastToastKey) {
      lastToastKey = toastKey;
      toastHideAt = now + 1250;
      toastEl.textContent = nextToast;
      toastEl.classList.add('visible');
    } else if (toastEl.classList.contains('visible') && now > toastHideAt) {
      toastEl.classList.remove('visible');
    }
  };

  return {
    kind: 'document_pip',
    pipWindow,
    syncFrame,
    close: async () => {
      closedProgrammatically = true;
      pauseBtn.removeEventListener('click', onPauseClick);
      stopBtn.removeEventListener('click', onStopClick);
      pipWindow.removeEventListener('pagehide', onPageHide);
      if (!pipWindow.closed) {
        try {
          pipWindow.close();
        } catch {
          // Ignore already-closed window errors
        }
      }
    },
  };
}

export function drawFloatingHudFrame(
  ctx: CanvasRenderingContext2D,
  w: number,
  h: number,
  payload: FloatingHudSyncPayload,
): void {
  ctx.save();
  ctx.fillStyle = '#09090B';
  ctx.fillRect(0, 0, w, h);

  const { video, telemetry, isDetectorActive, mirrorHorizontal, cameraError } = payload;
  if (
    !cameraError &&
    isDetectorActive &&
    video &&
    video.readyState >= 2 &&
    video.videoWidth > 0 &&
    video.videoHeight > 0
  ) {
    const srcW = video.videoWidth;
    const srcH = video.videoHeight;
    const scale = Math.max(w / srcW, h / srcH);
    const drawnW = srcW * scale;
    const drawnH = srcH * scale;
    const offsetX = (w - drawnW) * 0.5;
    const offsetY = (h - drawnH) * 0.5;

    ctx.save();
    if (mirrorHorizontal) {
      ctx.translate(w, 0);
      ctx.scale(-1, 1);
      ctx.drawImage(video, w - offsetX - drawnW, offsetY, drawnW, drawnH);
    } else {
      ctx.drawImage(video, offsetX, offsetY, drawnW, drawnH);
    }
    ctx.restore();

    const pts = telemetry.handPoints;
    if (pts.length === 21) {
      const mapX = (nx: number) => mapNormalizedXToCanvas(nx, offsetX, drawnW);
      const mapY = (ny: number) => offsetY + ny * drawnH;

      ctx.strokeStyle = 'rgba(245, 245, 247, 0.78)';
      ctx.lineWidth = 1.8;
      ctx.lineCap = 'round';
      ctx.beginPath();
      for (const [a, b] of telemetry.handConnections) {
        if (pts[a] && pts[b]) {
          ctx.moveTo(mapX(pts[a].x), mapY(pts[a].y));
          ctx.lineTo(mapX(pts[b].x), mapY(pts[b].y));
        }
      }
      ctx.stroke();

      pts.forEach((pt, idx) => {
        const cx = mapX(pt.x);
        const cy = mapY(pt.y);
        ctx.fillStyle =
          idx === 8 && telemetry.isWandActive
            ? telemetry.isWandDragging
              ? '#FFB340'
              : '#30D158'
            : '#F5F5F7';
        ctx.beginPath();
        ctx.arc(cx, cy, idx === 8 ? 3.5 : 2.2, 0, Math.PI * 2);
        ctx.fill();
      });
    }
  } else {
    ctx.fillStyle = 'rgba(255, 255, 255, 0.72)';
    ctx.font = '600 13px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    const label = cameraError
      ? cameraError
      : payload.isCameraTransitioning
        ? 'Preparando cámara frontal…'
        : telemetry.pipelineStage === PipelineStage.SLEEP_USER_PAUSED
          ? 'Detector en pausa'
          : 'GestoCam activo';
    ctx.fillText(label, w / 2, h / 2);
  }

  ctx.restore();
}

export async function waitForVideoReadyForPip(
  video: HTMLVideoElement | null,
  timeoutMs = 1500,
): Promise<boolean> {
  if (!video) return false;
  if (video.readyState >= 1 && video.videoWidth > 0) {
    try {
      await video.play();
    } catch {
      // Autoplay might already be active
    }
    return true;
  }

  return new Promise<boolean>((resolve) => {
    let settled = false;
    const finish = (ok: boolean) => {
      if (settled) return;
      settled = true;
      window.clearTimeout(timer);
      video.removeEventListener('loadedmetadata', onReady);
      video.removeEventListener('loadeddata', onReady);
      resolve(ok);
    };
    const onReady = () => {
      void video.play().catch(() => {});
      finish(video.readyState >= 1);
    };
    const timer = window.setTimeout(() => {
      finish(video.readyState >= 1);
    }, timeoutMs);
    video.addEventListener('loadedmetadata', onReady, { once: true });
    video.addEventListener('loadeddata', onReady, { once: true });
  });
}

async function createVideoPipSession(
  videoEl: HTMLVideoElement,
  onExternalClose: () => void,
): Promise<{ ok: true; session: BackgroundSessionHandle } | { ok: false; errorName: string }> {
  if (typeof document === 'undefined' || !document.pictureInPictureEnabled) {
    return { ok: false, errorName: 'NotSupportedError' };
  }

  // Try composite mirrored canvas stream when available so PiP displays skeleton & status too
  let pipVideoTarget: HTMLVideoElement = videoEl;
  let compositeCanvas: HTMLCanvasElement | null = null;
  let compositeVideo: HTMLVideoElement | null = null;
  let compositeStream: MediaStream | null = null;

  const canCaptureCanvas =
    typeof HTMLCanvasElement !== 'undefined' &&
    typeof HTMLCanvasElement.prototype?.captureStream === 'function';

  if (canCaptureCanvas) {
    try {
      compositeCanvas = document.createElement('canvas');
      compositeCanvas.width = 320;
      compositeCanvas.height = 180;
      const ctx = compositeCanvas.getContext('2d');
      if (ctx) {
        ctx.fillStyle = '#09090B';
        ctx.fillRect(0, 0, 320, 180);
      }
      compositeStream = compositeCanvas.captureStream(24);
      compositeVideo = document.createElement('video');
      compositeVideo.muted = true;
      compositeVideo.playsInline = true;
      compositeVideo.autoplay = true;
      compositeVideo.setAttribute('data-gestocam-pip', 'true');
      compositeVideo.style.position = 'fixed';
      compositeVideo.style.width = '2px';
      compositeVideo.style.height = '2px';
      compositeVideo.style.opacity = '0.001';
      compositeVideo.style.pointerEvents = 'none';
      compositeVideo.style.bottom = '0';
      compositeVideo.style.right = '0';
      compositeVideo.srcObject = compositeStream;
      document.body.appendChild(compositeVideo);
      await compositeVideo.play();
      await waitForVideoReadyForPip(compositeVideo, 350);
      if (typeof compositeVideo.requestPictureInPicture === 'function') {
        await compositeVideo.requestPictureInPicture();
        pipVideoTarget = compositeVideo;
      }
    } catch {
      compositeStream?.getTracks().forEach((t) => t.stop());
      compositeStream = null;
      if (compositeVideo?.parentNode) {
        compositeVideo.parentNode.removeChild(compositeVideo);
      }
      compositeVideo = null;
      compositeCanvas = null;
      pipVideoTarget = videoEl;
    }
  }

  if (pipVideoTarget === videoEl) {
    if (typeof videoEl.requestPictureInPicture !== 'function') {
      return { ok: false, errorName: 'NotSupportedError' };
    }
    try {
      await waitForVideoReadyForPip(videoEl, 1200);
      await videoEl.requestPictureInPicture();
    } catch (err) {
      const errorName = err instanceof DOMException ? err.name : 'NotAllowedError';
      return { ok: false, errorName };
    }
  }

  let closedProgrammatically = false;
  const releaseCompositeResources = () => {
    if (compositeStream) {
      compositeStream.getTracks().forEach((t) => t.stop());
      compositeStream = null;
    }
    if (compositeVideo) {
      try {
        compositeVideo.srcObject = null;
      } catch {
        // Ignore
      }
      if (compositeVideo.parentNode) {
        compositeVideo.parentNode.removeChild(compositeVideo);
      }
      compositeVideo = null;
    }
    if (compositeCanvas) {
      compositeCanvas.width = 0;
      compositeCanvas.height = 0;
      compositeCanvas = null;
    }
  };
  const onLeavePip = () => {
    releaseCompositeResources();
    if (!closedProgrammatically) {
      onExternalClose();
    }
  };
  pipVideoTarget.addEventListener('leavepictureinpicture', onLeavePip, { once: true });

  return {
    ok: true,
    session: {
      kind: 'video_pip',
      pipWindow: null,
      syncFrame: (payload) => {
        if (!compositeCanvas) return;
        const ctx = compositeCanvas.getContext('2d');
        if (!ctx) return;
        drawFloatingHudFrame(ctx, compositeCanvas.width, compositeCanvas.height, payload);
      },
      close: async () => {
        closedProgrammatically = true;
        pipVideoTarget.removeEventListener('leavepictureinpicture', onLeavePip);
        try {
          if (
            document.pictureInPictureElement === pipVideoTarget &&
            typeof document.exitPictureInPicture === 'function'
          ) {
            await document.exitPictureInPicture();
          }
        } catch {
          // Ignore exit errors
        }
        releaseCompositeResources();
      },
    },
  };
}

/**
 * Enters floating/background mode while carefully preserving transient user activation
 * for Document Picture-in-Picture and falling back to Video Picture-in-Picture cleanly.
 */
export async function activateBackgroundMode(
  callbacks: BackgroundActivationCallbacks,
): Promise<BackgroundActivationResult> {
  const caps = detectBackgroundCapabilities({
    videoEl: callbacks.getPrimaryVideo(),
  });

  // 1. Native Android WebView bridge if running inside native wrapper
  if (caps.hasNativeBridge && typeof window !== 'undefined') {
    const bridge = (window as unknown as BackgroundWindowLike).AndroidGestoCam;
    let bridgeOk = false;
    try {
      bridgeOk = Boolean(bridge?.setBackgroundMode?.(true));
    } catch {
      bridgeOk = false;
    }
    if (!bridgeOk) {
      return {
        ok: false,
        reason: 'bridge_rejected',
        message: formatBackgroundFailureMessage('bridge_rejected', caps),
        capabilities: caps,
      };
    }
    const camRes = await callbacks.ensureCameraReady();
    if (!camRes.active) {
      try {
        bridge?.setBackgroundMode?.(false);
      } catch {
        // Ignore rollback failure
      }
      const reason: BackgroundFailureReason = camRes.denied
        ? 'camera_denied'
        : 'camera_unavailable';
      return {
        ok: false,
        reason,
        message: formatBackgroundFailureMessage(reason, caps, camRes.cameraError),
        capabilities: caps,
      };
    }
    return {
      ok: true,
      session: {
        kind: 'native_bridge',
        pipWindow: null,
        syncFrame: () => {},
        close: async () => {
          try {
            bridge?.setBackgroundMode?.(false);
          } catch {
            // Ignore close failure
          }
        },
      },
    };
  }

  // 2. Document Picture-in-Picture (must be opened IMMEDIATELY on click gesture before awaits)
  const docPip =
    typeof window !== 'undefined'
      ? (window as unknown as BackgroundWindowLike).documentPictureInPicture
      : undefined;

  let docPipErrorName: string | null = null;
  if (docPip && typeof docPip.requestWindow === 'function') {
    try {
      const pipWin = await docPip.requestWindow({
        width: 320,
        height: 224,
      });
      let closedBeforeCameraReady = Boolean(pipWin.closed);
      let isActivationReady = false;
      const onEarlyPageHide = () => {
        closedBeforeCameraReady = true;
      };
      if (typeof pipWin.addEventListener === 'function') {
        pipWin.addEventListener('pagehide', onEarlyPageHide, { once: true });
      }
      const session = createDocumentPipSession(pipWin, {
        onToggleSoftPause: callbacks.onToggleSoftPause,
        onStopDetector: callbacks.onStopDetector,
        onExternalClose: () => {
          if (isActivationReady) {
            callbacks.onExternalClose();
          }
        },
      });

      const camRes = await callbacks.ensureCameraReady();
      if (typeof pipWin.removeEventListener === 'function') {
        pipWin.removeEventListener('pagehide', onEarlyPageHide);
      }
      if (closedBeforeCameraReady || pipWin.closed) {
        await session.close();
        return {
          ok: false,
          reason: 'pip_cancelled',
          message: formatBackgroundFailureMessage('pip_cancelled', caps),
          capabilities: caps,
        };
      }
      if (!camRes.active) {
        await session.close();
        const reason: BackgroundFailureReason = camRes.denied
          ? 'camera_denied'
          : 'camera_unavailable';
        return {
          ok: false,
          reason,
          message: formatBackgroundFailureMessage(reason, caps, camRes.cameraError),
          capabilities: caps,
        };
      }
      isActivationReady = true;
      return { ok: true, session };
    } catch (err) {
      docPipErrorName = err instanceof DOMException ? err.name : 'NotAllowedError';
    }
  }

  // 3. Start camera & fall back to standard Video Picture-in-Picture
  const camRes = await callbacks.ensureCameraReady();
  if (!camRes.active) {
    const reason: BackgroundFailureReason = camRes.denied
      ? 'camera_denied'
      : 'camera_unavailable';
    return {
      ok: false,
      reason,
      message: formatBackgroundFailureMessage(reason, caps, camRes.cameraError),
      capabilities: caps,
    };
  }

  const videoEl = callbacks.getPrimaryVideo();
  if (caps.supportsVideoPip && videoEl) {
    const videoPipRes = await createVideoPipSession(videoEl, callbacks.onExternalClose);
    if (videoPipRes.ok) {
      return { ok: true, session: videoPipRes.session };
    }
    const blockedReason: BackgroundFailureReason =
      videoPipRes.errorName === 'NotSupportedError' ? 'pip_unsupported' : 'pip_blocked';
    return {
      ok: false,
      reason: blockedReason,
      message: formatBackgroundFailureMessage(blockedReason, caps),
      capabilities: caps,
    };
  }

  const fallbackReason: BackgroundFailureReason =
    docPipErrorName === 'NotAllowedError' || docPipErrorName === 'SecurityError'
      ? 'pip_blocked'
      : 'pip_unsupported';
  return {
    ok: false,
    reason: fallbackReason,
    message: formatBackgroundFailureMessage(fallbackReason, caps),
    capabilities: caps,
  };
}
