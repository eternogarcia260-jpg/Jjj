import { useCallback, useEffect, useRef, useState, type Ref } from 'react';
import { mapNormalizedXToCanvas } from '../control/webActionExecutor';
import {
  type DetectorTelemetry,
  type HandModelState,
  type NormalizedPoint,
  PipelineStage,
  type VoiceModelState,
} from '../model/gestureModels';
import {
  createInitialHudBannerState,
  hideHudBannerForToken,
  type HudBannerState,
  type HudBannerWatermark,
  resolveNextHudBanner,
  showWandNavHudBanner,
} from './cameraHudBanner';
import {
  CameraSwitchIcon,
  GestureIcon,
  MicIcon,
  SensorsIcon,
  VideocamOffIcon,
} from './GestureIcon';

export interface CameraHudSkeletonFrame {
  handPoints: NormalizedPoint[];
  handConnections: ReadonlyArray<readonly [number, number]>;
  frameWidth: number;
  frameHeight: number;
  holdProgress: number;
  isWandActive: boolean;
  isOnlyIndexPose: boolean;
  isWandDragging: boolean;
  isWandClickLocked: boolean;
  wandEntryProgress: number;
}

class CameraHudBus {
  private readonly listeners = new Set<(frame: CameraHudSkeletonFrame) => void>();
  private latestFrame: CameraHudSkeletonFrame | null = null;

  subscribe(listener: (frame: CameraHudSkeletonFrame) => void): () => void {
    this.listeners.add(listener);
    if (this.latestFrame) {
      listener(this.latestFrame);
    }
    return () => {
      this.listeners.delete(listener);
    };
  }

  publish(frame: CameraHudSkeletonFrame): void {
    this.latestFrame = frame;
    this.listeners.forEach((listener) => {
      listener(frame);
    });
  }

  getLatest(): CameraHudSkeletonFrame | null {
    return this.latestFrame;
  }
}

export const cameraHudBus = new CameraHudBus();

interface CameraHudViewProps {
  isDetectorActive: boolean;
  hasCameraPermission: boolean;
  isBackgroundRunning: boolean;
  isCameraYielded: boolean;
  telemetry: DetectorTelemetry;
  handModelState?: HandModelState;
  voiceModelState?: VoiceModelState;
  cameraError: string | null;
  videoRef: Ref<HTMLVideoElement>;
  mirrorHorizontal?: boolean;
  aspectClassName?: string;
}

export function CameraHudView({
  isDetectorActive,
  hasCameraPermission,
  isBackgroundRunning,
  isCameraYielded,
  telemetry,
  handModelState,
  voiceModelState,
  cameraError,
  videoRef,
  mirrorHorizontal = true,
  aspectClassName = 'aspect-[16/9]',
}: CameraHudViewProps) {
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const canvasSizeRef = useRef<{ width: number; height: number }>({ width: 0, height: 0 });
  const latestSkeletonRef = useRef<CameraHudSkeletonFrame>({
    handPoints: telemetry.handPoints,
    handConnections: telemetry.handConnections,
    frameWidth: telemetry.frameWidth,
    frameHeight: telemetry.frameHeight,
    holdProgress: telemetry.holdProgress,
    isWandActive: telemetry.isWandActive,
    isOnlyIndexPose: telemetry.isOnlyIndexPose,
    isWandDragging: telemetry.isWandDragging,
    isWandClickLocked: telemetry.isWandClickLocked,
    wandEntryProgress: telemetry.wandEntryProgress,
  });
  const [canvasTick, setCanvasTick] = useState(0);
  const [bannerState, setBannerState] = useState<HudBannerState>(createInitialHudBannerState);
  const bannerWatermarkRef = useRef<HudBannerWatermark>({
    lastShownTs: telemetry.lastDetectionTimestamp,
    lastShownElapsed: telemetry.lastDetectionElapsedMs,
    lastShownWandClickTs: telemetry.lastWandClickTimestamp,
    lastShownVoiceTs: telemetry.lastVoiceCommandTimestamp,
    lastShownVoiceElapsed: telemetry.lastVoiceCommandElapsedMs,
  });

  const isHudTriggerActive = isDetectorActive || telemetry.isVoiceListening;

  useEffect(() => {
    if (!isHudTriggerActive) {
      setBannerState((prev) => (prev.visible ? { ...prev, visible: false } : prev));
    }
  }, [isHudTriggerActive]);

  useEffect(() => {
    if (!isHudTriggerActive || !bannerState.visible || bannerState.token === 0) return;
    const activeToken = bannerState.token;
    const timer = window.setTimeout(() => {
      setBannerState((prev) => hideHudBannerForToken(prev, activeToken));
    }, bannerState.durationMs);
    return () => window.clearTimeout(timer);
  }, [isHudTriggerActive, bannerState.visible, bannerState.token, bannerState.durationMs]);

  useEffect(() => {
    if (!isDetectorActive) return;
    const onWandNav = (event: Event) => {
      const detail = (event as CustomEvent<{ direction?: 'back' | 'forward' }>).detail;
      const direction = detail?.direction;
      if (direction !== 'back' && direction !== 'forward') return;
      setBannerState((prev) => showWandNavHudBanner(prev, direction));
    };
    window.addEventListener('gestocam:wandnav', onWandNav);
    return () => {
      window.removeEventListener('gestocam:wandnav', onWandNav);
    };
  }, [isDetectorActive]);

  const showLiveFeed =
    hasCameraPermission && isDetectorActive && (!cameraError || isCameraYielded);

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const syncSize = (width: number, height: number) => {
      canvasSizeRef.current.width = Math.max(1, Math.round(width));
      canvasSizeRef.current.height = Math.max(1, Math.round(height));
    };
    const initialRect = canvas.getBoundingClientRect();
    syncSize(initialRect.width, initialRect.height);
    if (typeof ResizeObserver === 'undefined') return;
    const ro = new ResizeObserver((entries) => {
      const entry = entries[0];
      if (entry) {
        syncSize(entry.contentRect.width, entry.contentRect.height);
      }
      setCanvasTick((t) => t + 1);
    });
    ro.observe(canvas);
    return () => ro.disconnect();
  }, [showLiveFeed]);

  useEffect(() => {
    if (!isHudTriggerActive) return;
    const resolved = resolveNextHudBanner(
      isDetectorActive,
      {
        lastDetectionTimestamp: telemetry.lastDetectionTimestamp,
        lastDetectionElapsedMs: telemetry.lastDetectionElapsedMs,
        lastDetectedGesture: telemetry.lastDetectedGesture,
        lastCustomGestureName: telemetry.lastCustomGestureName,
        lastWandClickTimestamp: telemetry.lastWandClickTimestamp,
        lastVoiceCommandLabel: telemetry.lastVoiceCommandLabel,
        lastVoiceCommandTimestamp: telemetry.lastVoiceCommandTimestamp,
        lastVoiceCommandElapsedMs: telemetry.lastVoiceCommandElapsedMs,
      },
      bannerWatermarkRef.current,
      Date.now(),
      performance.now(),
      createInitialHudBannerState(),
    );
    if (!resolved) return;
    bannerWatermarkRef.current = resolved.nextWatermark;
    setBannerState((prev) => ({
      ...resolved.banner,
      token: prev.token + 1,
    }));
  }, [
    isHudTriggerActive,
    isDetectorActive,
    telemetry.lastDetectionTimestamp,
    telemetry.lastDetectionElapsedMs,
    telemetry.lastDetectedGesture,
    telemetry.lastCustomGestureName,
    telemetry.lastWandClickTimestamp,
    telemetry.lastVoiceCommandLabel,
    telemetry.lastVoiceCommandTimestamp,
    telemetry.lastVoiceCommandElapsedMs,
  ]);

  // Draw HUD brackets, 21-point hand skeleton, and hold progress ring on canvas
  const drawHudOverlay = useCallback(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    let w = canvasSizeRef.current.width;
    let h = canvasSizeRef.current.height;
    if (w <= 0 || h <= 0) {
      const rect = canvas.getBoundingClientRect();
      w = Math.max(1, Math.round(rect.width));
      h = Math.max(1, Math.round(rect.height));
      canvasSizeRef.current.width = w;
      canvasSizeRef.current.height = h;
    }
    const targetWidth = Math.max(1, Math.round(w * dpr));
    const targetHeight = Math.max(1, Math.round(h * dpr));
    if (canvas.width !== targetWidth || canvas.height !== targetHeight) {
      canvas.width = targetWidth;
      canvas.height = targetHeight;
    }

    ctx.save();
    ctx.scale(targetWidth / w, targetHeight / h);
    ctx.clearRect(0, 0, w, h);

    if (hasCameraPermission && isDetectorActive && (!cameraError || isCameraYielded)) {
      const skeleton = latestSkeletonRef.current;
      const fallbackLandscape = w >= h;
      const srcW = skeleton.frameWidth > 0 ? skeleton.frameWidth : fallbackLandscape ? 640 : 480;
      const srcH = skeleton.frameHeight > 0 ? skeleton.frameHeight : fallbackLandscape ? 480 : 640;
      const previewScale = Math.max(w / srcW, h / srcH);
      const drawnW = srcW * previewScale;
      const drawnH = srcH * previewScale;
      const offsetX = (w - drawnW) * 0.5;
      const offsetY = (h - drawnH) * 0.5;

      const mapX = (nx: number) => mapNormalizedXToCanvas(nx, offsetX, drawnW);
      const mapY = (ny: number) => offsetY + ny * drawnH;

      // Subtle corner framing brackets in warm platinum
      const bracketLen = 22;
      const inset = 14;
      ctx.strokeStyle = 'rgba(245, 245, 247, 0.36)';
      ctx.lineWidth = 1.75;
      ctx.lineCap = 'round';
      ctx.beginPath();
      // Top-left
      ctx.moveTo(inset, inset + bracketLen);
      ctx.lineTo(inset, inset);
      ctx.lineTo(inset + bracketLen, inset);
      // Top-right
      ctx.moveTo(w - inset - bracketLen, inset);
      ctx.lineTo(w - inset, inset);
      ctx.lineTo(w - inset, inset + bracketLen);
      // Bottom-left
      ctx.moveTo(inset, h - inset - bracketLen);
      ctx.lineTo(inset, h - inset);
      ctx.lineTo(inset + bracketLen, h - inset);
      // Bottom-right
      ctx.moveTo(w - inset - bracketLen, h - inset);
      ctx.lineTo(w - inset, h - inset);
      ctx.lineTo(w - inset, h - inset - bracketLen);
      ctx.stroke();

      // 21-point hand skeleton
      const pts = skeleton.handPoints;
      if (pts.length === 21) {
        ctx.strokeStyle = 'rgba(245, 245, 247, 0.72)';
        ctx.lineWidth = 2.2;
        ctx.lineCap = 'round';
        ctx.beginPath();
        for (const [a, b] of skeleton.handConnections) {
          if (pts[a] && pts[b]) {
            ctx.moveTo(mapX(pts[a].x), mapY(pts[a].y));
            ctx.lineTo(mapX(pts[b].x), mapY(pts[b].y));
          }
        }
        ctx.stroke();

        pts.forEach((pt, idx) => {
          const cx = mapX(pt.x);
          const cy = mapY(pt.y);
          const isIndexTip = idx === 8;
          const isTip = idx === 4 || isIndexTip || idx === 12 || idx === 16 || idx === 20;
          const isWandTipHighlight =
            isIndexTip && (skeleton.isWandActive || skeleton.isOnlyIndexPose);
          const jointColor =
            idx === 0
              ? '#FFB340'
              : isWandTipHighlight
                ? skeleton.isWandDragging
                  ? '#FFB340'
                  : skeleton.isWandClickLocked
                    ? '#30D158'
                    : '#F5F5F7'
                : isTip
                  ? '#E8E6E0'
                  : '#A8A6A0';

          if (isWandTipHighlight) {
            ctx.strokeStyle = skeleton.isWandDragging
              ? '#FFB340'
              : skeleton.isWandClickLocked
                ? '#30D158'
                : '#F5F5F7';
            ctx.lineWidth = skeleton.isWandDragging ? 2.6 : 2;
            ctx.beginPath();
            ctx.arc(cx, cy, skeleton.isWandDragging ? 13 : 11, 0, Math.PI * 2);
            ctx.stroke();

            if (!skeleton.isWandActive && skeleton.wandEntryProgress > 0.04) {
              ctx.strokeStyle = '#F5F5F7';
              ctx.lineWidth = 3;
              ctx.beginPath();
              ctx.arc(
                cx,
                cy,
                14,
                -Math.PI / 2,
                -Math.PI / 2 + Math.PI * 2 * skeleton.wandEntryProgress,
              );
              ctx.stroke();
            }
          }

          ctx.fillStyle = 'rgba(255, 255, 255, 0.94)';
          ctx.beginPath();
          ctx.arc(cx, cy, isWandTipHighlight ? 6 : isTip ? 4.6 : 3.4, 0, Math.PI * 2);
          ctx.fill();

          ctx.fillStyle = jointColor;
          ctx.beginPath();
          ctx.arc(cx, cy, isWandTipHighlight ? 4.4 : isTip ? 3.2 : 2.2, 0, Math.PI * 2);
          ctx.fill();
        });
      }

      // Open palm hold progress ring
      if (skeleton.holdProgress > 0.05) {
        const radius = 42;
        const startAngle = -Math.PI / 2;
        const endAngle = startAngle + Math.PI * 2 * skeleton.holdProgress;
        ctx.strokeStyle = '#30D158';
        ctx.lineWidth = 5;
        ctx.lineCap = 'round';
        ctx.beginPath();
        ctx.arc(w / 2, h / 2, radius, startAngle, endAngle);
        ctx.stroke();
      }
    }

    ctx.restore();
  }, [hasCameraPermission, isDetectorActive, isCameraYielded, cameraError]);

  useEffect(() => {
    latestSkeletonRef.current = {
      handPoints: telemetry.handPoints,
      handConnections: telemetry.handConnections,
      frameWidth: telemetry.frameWidth,
      frameHeight: telemetry.frameHeight,
      holdProgress: telemetry.holdProgress,
      isWandActive: telemetry.isWandActive,
      isOnlyIndexPose: telemetry.isOnlyIndexPose,
      isWandDragging: telemetry.isWandDragging,
      isWandClickLocked: telemetry.isWandClickLocked,
      wandEntryProgress: telemetry.wandEntryProgress,
    };
    drawHudOverlay();
  }, [drawHudOverlay, telemetry, canvasTick]);

  useEffect(() => {
    if (!showLiveFeed) return;
    return cameraHudBus.subscribe((frame) => {
      latestSkeletonRef.current = frame;
      drawHudOverlay();
    });
  }, [showLiveFeed, drawHudOverlay]);

  const statusDotColor = !isDetectorActive
    ? '#6E6D68'
    : telemetry.isUserSoftPaused
      ? '#FFB340'
      : telemetry.pipelineStage === PipelineStage.REFRACTORY
        ? '#E8E6E0'
        : '#30D158';

  const stageLabel = !isDetectorActive
    ? 'APAGADO'
    : telemetry.isUserSoftPaused
      ? 'EN PAUSA'
      : isBackgroundRunning
        ? 'FUERA DE APP'
        : 'LISTO';

  const isAiWaiting =
    isDetectorActive && !telemetry.isUserSoftPaused && !telemetry.isMediaPipeActive;

  const handStatusLabel = telemetry.isUserSoftPaused
    ? 'Pausado'
    : isAiWaiting
      ? handModelState?.status === 'downloading'
        ? `IA ${Math.round(handModelState.progress * 100)}%`
        : handModelState?.status === 'ready'
          ? 'Iniciando IA…'
          : 'Falta modelo IA'
      : telemetry.egoMotionSuppressed
        ? 'Estabilizando'
        : telemetry.isWandActive
          ? telemetry.isWandDragging
            ? 'Anclado: scroll / ← →'
            : telemetry.isWandClickLocked
              ? 'Clic (2 dedos)…'
              : 'Varita activa'
          : telemetry.isOnlyIndexPose && telemetry.wandEntryProgress > 0.04
            ? 'Activando varita…'
            : telemetry.activeStaticHandPose
              ? telemetry.activeStaticHandPose
              : telemetry.handPoints.length > 0
                ? 'Mano visible'
                : 'Buscando mano';

  const pillTint =
    telemetry.egoMotionSuppressed || telemetry.isUserSoftPaused || isAiWaiting
      ? '#FFB340'
      : telemetry.isWandDragging
        ? '#FFB340'
        : telemetry.isWandActive
          ? '#30D158'
          : '#F5F5F7';

  return (
    <div
      data-testid="camera_hud_view"
      className={`relative w-full ${aspectClassName} rounded-[26px] p-[1px] overflow-hidden shadow-[0_18px_42px_rgba(0,0,0,0.85)] ${
        isDetectorActive
          ? 'bg-gradient-to-b from-white/40 via-white/15 to-[#FFB340]/25'
          : 'bg-gradient-to-b from-white/22 via-white/[0.08] to-white/[0.04]'
      }`}
    >
      <div className="relative w-full h-full rounded-[25px] bg-black overflow-hidden">
        <video
          ref={videoRef}
          autoPlay
          playsInline
          muted
          aria-hidden={!showLiveFeed}
          className={`absolute inset-0 w-full h-full object-cover transition-opacity duration-150 ${
            mirrorHorizontal ? '-scale-x-100' : ''
          } ${showLiveFeed ? 'opacity-100' : 'opacity-0 pointer-events-none'}`}
        />
        {showLiveFeed ? (
          <>
            <canvas
              ref={canvasRef}
              className="absolute inset-0 w-full h-full pointer-events-none"
            />
            {isCameraYielded && cameraError && (
              <div className="absolute inset-0 bg-black/85 backdrop-blur-md flex flex-col items-center justify-center p-6 text-center">
                <div className="w-[58px] h-[58px] rounded-full bg-white/[0.07] border border-white/[0.16] flex items-center justify-center shadow-[inset_0_1px_0_rgba(255,255,255,0.2)]">
                  <CameraSwitchIcon className="w-7 h-7 text-[#FFB340]" aria-hidden="true" />
                </div>
                <p className="mt-3 text-[16px] font-semibold text-[#F5F5F7]">{cameraError}</p>
              </div>
            )}
          </>
        ) : (
          <div className="absolute inset-0 bg-[radial-gradient(circle_at_50%_0%,rgba(255,255,255,0.06),transparent_62%)] flex flex-col items-center justify-center pt-9 pb-2.5 px-3.5 [@media(min-height:540px)]:p-6 text-center overflow-y-auto">
            <div className="w-9 h-9 [@media(min-height:540px)]:w-16 [@media(min-height:540px)]:h-16 rounded-full bg-white/[0.065] border border-white/[0.16] shadow-[inset_0_1px_0_rgba(255,255,255,0.22)] flex items-center justify-center shrink-0">
              {hasCameraPermission ? (
                <CameraSwitchIcon className="w-[18px] h-[18px] [@media(min-height:540px)]:w-8 [@media(min-height:540px)]:h-8 text-[#F5F5F7]" aria-hidden="true" />
              ) : (
                <VideocamOffIcon className="w-[18px] h-[18px] [@media(min-height:540px)]:w-8 [@media(min-height:540px)]:h-8 text-[#E8E6E0]" aria-hidden="true" />
              )}
            </div>
            <p className="mt-1.5 [@media(min-height:540px)]:mt-3.5 text-[14px] [@media(min-height:540px)]:text-[16px] font-semibold leading-[18px] [@media(min-height:540px)]:leading-[22px] text-[#F5F5F7]">
              {cameraError ??
                (!hasCameraPermission
                  ? 'Necesitamos acceso a la cámara'
                  : 'Cámara apagada')}
            </p>
            <p className="mt-0.5 [@media(min-height:540px)]:mt-1.5 text-[11px] [@media(min-height:540px)]:text-[13px] leading-[15px] [@media(min-height:540px)]:leading-[19px] text-[#A8A6A0] max-w-[320px]">
              {!hasCameraPermission
                ? 'Permite el uso de la cámara frontal para reconocer tu mano.'
                : 'Pulsa «Empezar» y levanta la mano frente a la cámara.'}
            </p>
          </div>
        )}

        {/* Minimalist Top Status Bar (only 2 clean Liquid Glass pills) */}
        <div className="absolute top-0 inset-x-0 p-2.5 [@media(min-height:540px)]:p-3.5 flex items-center justify-between pointer-events-none">
          <div
            data-testid="hud_status_pill"
            className="flex items-center gap-1.5 px-3 py-[5px] rounded-full bg-black/65 backdrop-blur-xl border border-white/[0.18] shadow-[inset_0_1px_0_rgba(255,255,255,0.2)]"
          >
            <span
              className="w-2 h-2 rounded-full shrink-0"
              style={{ backgroundColor: statusDotColor }}
            />
            <span className="font-mono-hud text-[10px] leading-[14px] font-medium text-[#F5F5F7] tracking-wide whitespace-nowrap">
              {stageLabel}
            </span>
            {(telemetry.isVoiceListening ||
              telemetry.isVoiceEnabled ||
              voiceModelState?.status === 'downloading') && (
              <span
                data-testid="hud_voice_mic_icon"
                className="flex items-center gap-1 pl-1.5 ml-0.5 border-l border-white/[0.18]"
              >
                <MicIcon
                  className="w-3 h-3 shrink-0"
                  style={{
                    color: telemetry.isVoiceSpeechActive
                      ? '#30D158'
                      : telemetry.isVoiceListening
                        ? telemetry.isVoicePlaybackGuarded
                          ? '#FFB340'
                          : '#30D158'
                        : '#FFB340',
                  }}
                  aria-hidden="true"
                />
                {voiceModelState?.status === 'downloading' && !telemetry.isVoiceListening && (
                  <span className="font-mono-hud text-[10px] leading-[14px] font-medium text-[#FFB340] whitespace-nowrap">
                    {`Voz ${Math.round(voiceModelState.progress * 100)}%`}
                  </span>
                )}
              </span>
            )}
          </div>

          {isDetectorActive && (
            <div
              data-testid="hud_hand_pill"
              className="flex items-center gap-1.5 px-3 py-[5px] rounded-full bg-black/65 backdrop-blur-xl border border-white/[0.18] shadow-[inset_0_1px_0_rgba(255,255,255,0.2)]"
            >
              <SensorsIcon
                className="w-3.5 h-3.5 shrink-0"
                style={{ color: pillTint }}
                aria-hidden="true"
              />
              <span
                className="font-mono-hud text-[10px] leading-[14px] font-medium whitespace-nowrap"
                style={{ color: pillTint }}
              >
                {handStatusLabel}
              </span>
            </div>
          )}
        </div>

        {/* Center-Bottom Animated Trigger Banner */}
        {bannerState.visible && bannerState.label && (
          <div
            data-testid="gesture_trigger_banner"
            className="absolute bottom-4 left-1/2 -translate-x-1/2 px-4 py-2 rounded-full bg-[#0E0E10]/92 backdrop-blur-xl border border-white/25 text-[#F5F5F7] shadow-[inset_0_1px_0_rgba(255,255,255,0.26),0_12px_32px_rgba(0,0,0,0.75)] flex items-center gap-2 transition-all duration-150"
          >
            {bannerState.isVoice ? (
              <MicIcon className="w-[18px] h-[18px] text-[#30D158] shrink-0" aria-hidden="true" />
            ) : (
              bannerState.gesture && (
                <GestureIcon gesture={bannerState.gesture} className="w-[18px] h-[18px] text-[#30D158]" />
              )
            )}
            <span className="text-[14px] leading-[20px] font-semibold whitespace-nowrap">
              {bannerState.label}
            </span>
          </div>
        )}
      </div>
    </div>
  );
}
