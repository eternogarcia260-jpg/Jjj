import { useEffect } from 'react';
import { DetectorScreen } from './screens/DetectorScreen';
import { WandCursorOverlay } from './components/WandCursorOverlay';
import { useGestoDetectorController } from './hooks/useGestoDetectorController';

export default function App() {
  const {
    uiState,
    hasCameraPermission,
    cameraPermissionState,
    hasMicrophonePermission,
    microphonePermissionState,
    hasNotificationPermission,
    attachVideoElement,
    startDetector,
    stopCameraStream,
    handleToggleSoftPause,
    handleToggleBackground,
    handleSetAccessibilityEnabled,
    requestNotificationPermission,
    requestMicrophonePermission,
    handleDownloadHandModel,
    handleCancelDownloadHandModel,
    handleDownloadVoiceModel,
    handleCancelDownloadVoiceModel,
    handleToggleVoiceControl,
    handleChangeVoiceProtectionMode,
    handleChangeWandMode,
    handleDismissBackgroundError,
  } = useGestoDetectorController();

  // Expose high-level state on <body> for browser inspection
  useEffect(() => {
    const state = uiState.isDetectorActive
      ? uiState.telemetry.isUserSoftPaused
        ? 'paused'
        : 'active'
      : 'idle';
    document.body.setAttribute('data-state', state);
  }, [uiState.isDetectorActive, uiState.telemetry.isUserSoftPaused]);

  return (
    <div className="h-[100dvh] w-full overflow-hidden bg-black text-[#F5F5F7] flex flex-col">
      {/* CenterAlignedTopAppBar */}
      <header className="w-full h-10 [@media(min-height:540px)]:h-12 bg-black/95 border-b border-white/[0.08] flex items-center justify-center shrink-0 z-30">
        <h1 className="font-display text-[17px] leading-[22px] font-semibold text-[#F5F5F7] tracking-tight whitespace-nowrap shrink-0">
          GestoCam
        </h1>
      </header>

      <main className="flex-1 min-h-0 w-full relative overflow-hidden">
        <DetectorScreen
          uiState={uiState}
          hasCameraPermission={hasCameraPermission}
          cameraPermissionState={cameraPermissionState}
          hasMicrophonePermission={hasMicrophonePermission}
          microphonePermissionState={microphonePermissionState}
          hasNotificationPermission={hasNotificationPermission}
          videoRef={attachVideoElement}
          onStartDetector={() => {
            void startDetector();
          }}
          onStopDetector={stopCameraStream}
          onToggleSoftPause={handleToggleSoftPause}
          onToggleBackground={(enable) => {
            void handleToggleBackground(enable);
          }}
          onToggleAccessibility={handleSetAccessibilityEnabled}
          onRequestNotificationPermission={requestNotificationPermission}
          onRequestMicrophonePermission={() => {
            void requestMicrophonePermission();
          }}
          onDownloadHandModel={() => {
            void handleDownloadHandModel();
          }}
          onCancelDownloadHandModel={handleCancelDownloadHandModel}
          onDownloadVoiceModel={() => {
            void handleDownloadVoiceModel();
          }}
          onCancelDownloadVoiceModel={handleCancelDownloadVoiceModel}
          onToggleVoiceControl={(enabled) => {
            void handleToggleVoiceControl(enabled);
          }}
          onChangeVoiceProtectionMode={handleChangeVoiceProtectionMode}
          onChangeWandMode={handleChangeWandMode}
          onDismissBackgroundError={handleDismissBackgroundError}
        />
      </main>

      <WandCursorOverlay
        visible={
          uiState.isDetectorActive &&
          !uiState.telemetry.isUserSoftPaused &&
          uiState.telemetry.isWandActive
        }
        cursorPosition={uiState.telemetry.pointerPosition}
        isClickLocked={uiState.telemetry.isWandClickLocked}
        isDragging={uiState.telemetry.isWandDragging}
        actionProgress={uiState.telemetry.wandActionProgress}
        lastClickTimestamp={uiState.telemetry.lastWandClickTimestamp}
      />
    </div>
  );
}
