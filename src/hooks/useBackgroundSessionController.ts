import { useCallback, useEffect, useRef, type Dispatch, type MutableRefObject, type SetStateAction } from 'react';
import {
  activateBackgroundMode,
  type BackgroundSessionHandle,
} from '../control/backgroundMode';
import {
  toggleHtmlMediaPlayback,
  tryExitPictureInPicture,
} from '../control/webActionExecutor';
import {
  createInitialTelemetry,
  type CalibrationSettings,
  type DetectorTelemetry,
  type HandModelState,
  type MainUiState,
} from '../model/gestureModels';

interface UseBackgroundSessionControllerParams {
  isDetectorActive: boolean;
  isUserSoftPaused: boolean;
  isBackgroundRunning: boolean;
  isMountedRef: MutableRefObject<boolean>;
  isActiveRef: MutableRefObject<boolean>;
  videoRef: MutableRefObject<HTMLVideoElement | null>;
  settingsRef: MutableRefObject<CalibrationSettings>;
  handModelStateRef: MutableRefObject<HandModelState>;
  lastTelemetryRef: MutableRefObject<DetectorTelemetry | null>;
  processFrameRef: MutableRefObject<((nowMs: number, fromVideoFrameCallback: boolean) => void) | null>;
  startDetector: () => Promise<{ active: boolean; cameraError: string | null; denied: boolean }>;
  runAnalysisLoop: () => void;
  toggleSoftPauseRef: MutableRefObject<(() => void) | null>;
  stopCameraRef: MutableRefObject<(() => void) | null>;
  setUiState: Dispatch<SetStateAction<MainUiState>>;
}

export function useBackgroundSessionController({
  isDetectorActive,
  isUserSoftPaused,
  isBackgroundRunning,
  isMountedRef,
  isActiveRef,
  videoRef,
  settingsRef,
  handModelStateRef,
  lastTelemetryRef,
  processFrameRef,
  startDetector,
  runAnalysisLoop,
  toggleSoftPauseRef,
  stopCameraRef,
  setUiState,
}: UseBackgroundSessionControllerParams) {
  const wakeLockRef = useRef<WakeLockSentinel | null>(null);
  const activeNotificationRef = useRef<Notification | null>(null);
  const backgroundSessionRef = useRef<BackgroundSessionHandle | null>(null);
  const isBackgroundRunningRef = useRef(false);
  const bgWorkerRef = useRef<Worker | null>(null);
  const bgWorkerUrlRef = useRef<string | null>(null);
  const bgFallbackTimerRef = useRef<number | null>(null);
  const pipRafRef = useRef<{ win: Window; id: number } | null>(null);
  const lastPipSyncAtRef = useRef(0);
  const bgActivationGenRef = useRef(0);

  const clearBackgroundTimersAndSession = useCallback((releaseWakeLock: boolean) => {
    bgActivationGenRef.current += 1;
    isBackgroundRunningRef.current = false;
    if (pipRafRef.current) {
      const { win, id } = pipRafRef.current;
      if (!win.closed) win.cancelAnimationFrame(id);
      pipRafRef.current = null;
    }
    if (bgWorkerRef.current) {
      bgWorkerRef.current.terminate();
      bgWorkerRef.current = null;
    }
    if (bgWorkerUrlRef.current) {
      URL.revokeObjectURL(bgWorkerUrlRef.current);
      bgWorkerUrlRef.current = null;
    }
    if (bgFallbackTimerRef.current !== null) {
      window.clearInterval(bgFallbackTimerRef.current);
      bgFallbackTimerRef.current = null;
    }
    activeNotificationRef.current?.close();
    activeNotificationRef.current = null;
    void backgroundSessionRef.current?.close();
    backgroundSessionRef.current = null;
    if (releaseWakeLock) {
      void wakeLockRef.current?.release().catch(() => {});
      wakeLockRef.current = null;
    }
  }, []);

  // Screen wake lock while detector is actively tracking
  useEffect(() => {
    const shouldHoldWakeLock = isDetectorActive && !isUserSoftPaused;
    let effectCancelled = false;

    if (
      shouldHoldWakeLock &&
      'wakeLock' in navigator &&
      (!wakeLockRef.current || wakeLockRef.current.released)
    ) {
      wakeLockRef.current = null;
      void navigator.wakeLock
        .request('screen')
        .then((sentinel) => {
          if (effectCancelled || !isActiveRef.current) {
            void sentinel.release().catch(() => {});
            return;
          }
          wakeLockRef.current = sentinel;
          sentinel.addEventListener(
            'release',
            () => {
              if (wakeLockRef.current === sentinel) {
                wakeLockRef.current = null;
              }
            },
            { once: true },
          );
        })
        .catch(() => {});
    } else if (!shouldHoldWakeLock && wakeLockRef.current) {
      const prevLock = wakeLockRef.current;
      wakeLockRef.current = null;
      void prevLock.release().catch(() => {});
    }

    return () => {
      effectCancelled = true;
    };
  }, [isDetectorActive, isUserSoftPaused, isActiveRef]);

  // Keep MediaSession synced and prevent hidden-tab rAF suspension during active background mode
  useEffect(() => {
    if (typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
      try {
        if (isDetectorActive) {
          if (typeof MediaMetadata !== 'undefined') {
            navigator.mediaSession.metadata = new MediaMetadata({
              title: isBackgroundRunning ? 'GestoCam — Ventana flotante' : 'GestoCam activo',
              artist: 'Control por gestos de mano',
            });
          }
          navigator.mediaSession.setActionHandler('play', () => toggleHtmlMediaPlayback());
          navigator.mediaSession.setActionHandler('pause', () => toggleHtmlMediaPlayback());
        } else {
          navigator.mediaSession.metadata = null;
          navigator.mediaSession.setActionHandler('play', null);
          navigator.mediaSession.setActionHandler('pause', null);
        }
      } catch {
        // Ignore MediaSession restrictions in unsupported frames
      }
    }

    const syncHiddenTicker = () => {
      const needsTicker =
        isDetectorActive &&
        isBackgroundRunning &&
        typeof document !== 'undefined' &&
        document.hidden &&
        (!backgroundSessionRef.current?.pipWindow || backgroundSessionRef.current.pipWindow.closed);

      if (needsTicker && !bgWorkerRef.current && bgFallbackTimerRef.current === null) {
        let workerStarted = false;
        if (typeof Worker !== 'undefined') {
          try {
            const blob = new Blob(['setInterval(() => postMessage(0), 50);'], {
              type: 'application/javascript',
            });
            const url = URL.createObjectURL(blob);
            const worker = new Worker(url);
            worker.onmessage = () => {
              if (isActiveRef.current && isBackgroundRunningRef.current) {
                processFrameRef.current?.(performance.now(), false);
              }
            };
            bgWorkerUrlRef.current = url;
            bgWorkerRef.current = worker;
            workerStarted = true;
          } catch {
            // Fall through to window.setInterval fallback ticker under strict CSP
          }
        }
        if (!workerStarted) {
          bgFallbackTimerRef.current = window.setInterval(() => {
            if (isActiveRef.current && isBackgroundRunningRef.current) {
              processFrameRef.current?.(performance.now(), false);
            }
          }, 100);
        }
      } else if (!needsTicker) {
        if (bgWorkerRef.current) {
          bgWorkerRef.current.terminate();
          bgWorkerRef.current = null;
        }
        if (bgWorkerUrlRef.current) {
          URL.revokeObjectURL(bgWorkerUrlRef.current);
          bgWorkerUrlRef.current = null;
        }
        if (bgFallbackTimerRef.current !== null) {
          window.clearInterval(bgFallbackTimerRef.current);
          bgFallbackTimerRef.current = null;
        }
      }
    };

    syncHiddenTicker();
    document.addEventListener('visibilitychange', syncHiddenTicker);
    return () => {
      document.removeEventListener('visibilitychange', syncHiddenTicker);
      if (isDetectorActive && typeof navigator !== 'undefined' && 'mediaSession' in navigator) {
        try {
          navigator.mediaSession.metadata = null;
          navigator.mediaSession.setActionHandler('play', null);
          navigator.mediaSession.setActionHandler('pause', null);
        } catch {
          // Ignore MediaSession restrictions in unsupported frames
        }
      }
      if (bgWorkerRef.current) {
        bgWorkerRef.current.terminate();
        bgWorkerRef.current = null;
      }
      if (bgWorkerUrlRef.current) {
        URL.revokeObjectURL(bgWorkerUrlRef.current);
        bgWorkerUrlRef.current = null;
      }
      if (bgFallbackTimerRef.current !== null) {
        window.clearInterval(bgFallbackTimerRef.current);
        bgFallbackTimerRef.current = null;
      }
    };
  }, [isDetectorActive, isBackgroundRunning, isActiveRef, processFrameRef]);

  const handleToggleBackground = useCallback(
    async (enable: boolean) => {
      if (!enable) {
        bgActivationGenRef.current += 1;
        isBackgroundRunningRef.current = false;
        activeNotificationRef.current?.close();
        activeNotificationRef.current = null;
        const prevSession = backgroundSessionRef.current;
        backgroundSessionRef.current = null;
        await prevSession?.close();
        await tryExitPictureInPicture();
        setUiState((prev) => ({
          ...prev,
          isBackgroundRunning: false,
          backgroundModeKind: 'none',
          backgroundError: null,
          backgroundFailureReason: null,
        }));
        if (isActiveRef.current) {
          runAnalysisLoop();
        }
        return;
      }

      if (backgroundSessionRef.current) {
        return;
      }

      const activationGen = ++bgActivationGenRef.current;
      setUiState((prev) => ({
        ...prev,
        backgroundError: null,
        backgroundFailureReason: null,
      }));

      const result = await activateBackgroundMode({
        ensureCameraReady: startDetector,
        getPrimaryVideo: () => videoRef.current,
        onToggleSoftPause: () => toggleSoftPauseRef.current?.(),
        onStopDetector: () => stopCameraRef.current?.(),
        onExternalClose: () => {
          if (!isMountedRef.current) return;
          bgActivationGenRef.current += 1;
          backgroundSessionRef.current = null;
          isBackgroundRunningRef.current = false;
          activeNotificationRef.current?.close();
          activeNotificationRef.current = null;
          setUiState((prev) => ({
            ...prev,
            isBackgroundRunning: false,
            backgroundModeKind: 'none',
          }));
          if (isActiveRef.current) {
            runAnalysisLoop();
          }
        },
      });

      if (!isMountedRef.current || bgActivationGenRef.current !== activationGen) {
        if (result.ok) {
          await result.session.close();
        }
        return;
      }

      if (!result.ok) {
        isBackgroundRunningRef.current = false;
        const userClosedEarly =
          result.reason === 'pip_cancelled' ||
          (result.reason === 'camera_unavailable' && result.message === 'Inicio cancelado');
        setUiState((prev) => ({
          ...prev,
          isBackgroundRunning: false,
          backgroundModeKind: 'none',
          backgroundError: userClosedEarly ? null : result.message,
          backgroundFailureReason: userClosedEarly ? null : result.reason,
        }));
        return;
      }

      backgroundSessionRef.current = result.session;
      isBackgroundRunningRef.current = true;
      result.session.syncFrame({
        video: videoRef.current,
        telemetry: lastTelemetryRef.current ?? createInitialTelemetry(),
        isDetectorActive: isActiveRef.current,
        isCameraTransitioning: false,
        cameraError: null,
        mirrorHorizontal: settingsRef.current.mirrorHorizontal,
        handModelState: handModelStateRef.current,
      });

      setUiState((prev) => ({
        ...prev,
        isBackgroundRunning: true,
        backgroundModeKind: result.session.kind,
        backgroundError: null,
        backgroundFailureReason: null,
      }));

      if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
        try {
          activeNotificationRef.current?.close();
          activeNotificationRef.current = new Notification('GestoCam activo', {
            body: 'Ventana flotante activa al cambiar de pestaña.',
            tag: 'gestocam-active',
          });
        } catch {
          // Notification constructor can fail in some PWA/sandbox frames
        }
      }

      if (isActiveRef.current) {
        runAnalysisLoop();
      }
    },
    [
      handModelStateRef,
      isActiveRef,
      isMountedRef,
      lastTelemetryRef,
      runAnalysisLoop,
      setUiState,
      settingsRef,
      startDetector,
      stopCameraRef,
      toggleSoftPauseRef,
      videoRef,
    ],
  );

  const handleDismissBackgroundError = useCallback(() => {
    setUiState((prev) => ({
      ...prev,
      backgroundError: null,
      backgroundFailureReason: null,
    }));
  }, [setUiState]);

  return {
    backgroundSessionRef,
    isBackgroundRunningRef,
    pipRafRef,
    lastPipSyncAtRef,
    clearBackgroundTimersAndSession,
    handleToggleBackground,
    handleDismissBackgroundError,
  };
}
