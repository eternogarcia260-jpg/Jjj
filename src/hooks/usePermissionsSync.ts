import { useCallback, useEffect, useState } from 'react';

export type CameraPermissionState = 'granted' | 'denied' | 'prompt';

export function usePermissionsSync() {
  const [hasCameraPermission, setHasCameraPermission] = useState(false);
  const [cameraPermissionState, setCameraPermissionState] =
    useState<CameraPermissionState>('prompt');
  const [hasMicrophonePermission, setHasMicrophonePermission] = useState(false);
  const [microphonePermissionState, setMicrophonePermissionState] =
    useState<CameraPermissionState>('prompt');
  const [hasNotificationPermission, setHasNotificationPermission] = useState<boolean>(() =>
    typeof Notification !== 'undefined' && Notification.permission === 'granted',
  );

  // Sync live browser camera, microphone, & notification permission state when supported
  useEffect(() => {
    if (typeof navigator === 'undefined' || !navigator.permissions?.query) return;
    let active = true;
    const cleanups: Array<() => void> = [];

    navigator.permissions
      .query({ name: 'camera' as PermissionName })
      .then((status) => {
        if (!active) return;
        const apply = () => {
          const s: CameraPermissionState =
            status.state === 'granted' || status.state === 'denied' ? status.state : 'prompt';
          setCameraPermissionState(s);
          setHasCameraPermission(s === 'granted');
        };
        apply();
        status.onchange = apply;
        cleanups.push(() => {
          status.onchange = null;
        });
      })
      .catch(() => {});

    navigator.permissions
      .query({ name: 'microphone' as PermissionName })
      .then((status) => {
        if (!active) return;
        const apply = () => {
          const s: CameraPermissionState =
            status.state === 'granted' || status.state === 'denied' ? status.state : 'prompt';
          setMicrophonePermissionState(s);
          setHasMicrophonePermission(s === 'granted');
        };
        apply();
        status.onchange = apply;
        cleanups.push(() => {
          status.onchange = null;
        });
      })
      .catch(() => {});

    navigator.permissions
      .query({ name: 'notifications' as PermissionName })
      .then((status) => {
        if (!active) return;
        const apply = () => {
          setHasNotificationPermission(status.state === 'granted');
        };
        apply();
        status.onchange = apply;
        cleanups.push(() => {
          status.onchange = null;
        });
      })
      .catch(() => {});

    return () => {
      active = false;
      cleanups.forEach((fn) => fn());
    };
  }, []);

  useEffect(() => {
    const syncNotificationOnVisible = () => {
      if (typeof Notification !== 'undefined') {
        setHasNotificationPermission(Notification.permission === 'granted');
      }
    };
    document.addEventListener('visibilitychange', syncNotificationOnVisible);
    return () => {
      document.removeEventListener('visibilitychange', syncNotificationOnVisible);
    };
  }, []);

  const requestMicrophonePermission = useCallback(async (): Promise<{
    granted: boolean;
    denied: boolean;
    error: string | null;
  }> => {
    if (typeof navigator === 'undefined' || !navigator.mediaDevices?.getUserMedia) {
      return {
        granted: false,
        denied: false,
        error: 'Micrófono no disponible en este navegador',
      };
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        audio: {
          echoCancellation: true,
          noiseSuppression: true,
          autoGainControl: true,
          channelCount: 1,
        },
        video: false,
      });
      stream.getTracks().forEach((track) => track.stop());
      setHasMicrophonePermission(true);
      setMicrophonePermissionState('granted');
      return { granted: true, denied: false, error: null };
    } catch (err) {
      const errName = err instanceof DOMException ? err.name : '';
      const denied = errName === 'NotAllowedError' || errName === 'PermissionDeniedError';
      if (denied) {
        setHasMicrophonePermission(false);
        setMicrophonePermissionState('denied');
      }
      return {
        granted: false,
        denied,
        error: denied ? 'Permiso de micrófono denegado' : 'No se pudo acceder al micrófono',
      };
    }
  }, []);

  const requestNotificationPermission = useCallback(async (): Promise<boolean> => {
    if (typeof Notification === 'undefined') {
      setHasNotificationPermission(false);
      return false;
    }
    if (Notification.permission === 'granted') {
      setHasNotificationPermission(true);
      return true;
    }
    if (Notification.permission === 'denied') {
      setHasNotificationPermission(false);
      return false;
    }
    try {
      const status = await Notification.requestPermission();
      const granted = status === 'granted';
      setHasNotificationPermission(granted);
      return granted;
    } catch {
      setHasNotificationPermission(false);
      return false;
    }
  }, []);

  return {
    hasCameraPermission,
    setHasCameraPermission,
    cameraPermissionState,
    setCameraPermissionState,
    hasMicrophonePermission,
    setHasMicrophonePermission,
    microphonePermissionState,
    setMicrophonePermissionState,
    requestMicrophonePermission,
    hasNotificationPermission,
    requestNotificationPermission,
  };
}
