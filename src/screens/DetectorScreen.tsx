import { useEffect, useRef, useState, type Ref } from 'react';
import { AnimatePresence, motion, useDragControls, useReducedMotion } from 'motion/react';
import { type MainUiState, VoiceProtectionMode, WandPointerMode } from '../model/gestureModels';
import { CameraHudView } from '../components/CameraHudView';
import {
  AccessibilityDialog,
  BackgroundModeNoticeDialog,
  NotificationDeniedDialog,
} from '../components/Dialogs';
import {
  CloseIcon,
  ControlDeckIcon,
  GuideIcon,
  ShieldCheckIcon,
  VideocamIcon,
} from '../components/GestureIcon';
import { CameraActionButtonsRow } from '../components/sheets/CameraActionButtonsRow';
import {
  BackgroundControlCard,
  ControlModesCard,
  EngineDiagnosticsCard,
  VoiceControlCard,
} from '../components/sheets/ControlsSheetContent';
import { GuideScreenContent } from '../components/sheets/GuideSheetContent';
import { AuthorizationScreenContent } from '../components/sheets/AuthorizationSheetContent';

type GestoScreenTab = 'camera' | 'controls' | 'guide' | 'auth';

const SCREEN_TABS: readonly {
  id: GestoScreenTab;
  label: string;
  title: string;
  subtitle: string;
}[] = [
  {
    id: 'camera',
    label: 'Cámara',
    title: 'Cámara',
    subtitle: 'Visor en vivo',
  },
  {
    id: 'controls',
    label: 'Controles',
    title: 'Controles',
    subtitle: 'Modos y funcionamiento',
  },
  {
    id: 'guide',
    label: 'Guía',
    title: 'Guía',
    subtitle: 'Gestos, puntero y modos',
  },
  {
    id: 'auth',
    label: 'Autorización',
    title: 'Autorización',
    subtitle: 'Permisos del sistema',
  },
];

const SHEET_SPRING = {
  type: 'spring' as const,
  stiffness: 340,
  damping: 32,
  mass: 0.88,
};

const DOCK_SPRING = {
  type: 'spring' as const,
  stiffness: 430,
  damping: 34,
};

interface DetectorScreenProps {
  uiState: MainUiState;
  hasCameraPermission: boolean;
  cameraPermissionState?: 'granted' | 'denied' | 'prompt';
  hasMicrophonePermission?: boolean;
  microphonePermissionState?: 'granted' | 'denied' | 'prompt';
  hasNotificationPermission: boolean;
  videoRef: Ref<HTMLVideoElement>;
  onStartDetector: () => void;
  onStopDetector: () => void;
  onToggleSoftPause: () => void;
  onToggleBackground: (enable: boolean) => void;
  onToggleAccessibility: (enabled: boolean) => void;
  onRequestNotificationPermission: () => Promise<boolean>;
  onRequestMicrophonePermission?: () => void;
  onDownloadHandModel: () => void;
  onCancelDownloadHandModel: () => void;
  onDownloadVoiceModel?: () => void;
  onCancelDownloadVoiceModel?: () => void;
  onToggleVoiceControl?: (enabled?: boolean) => void;
  onChangeVoiceProtectionMode?: (mode: VoiceProtectionMode) => void;
  onChangeWandMode?: (mode: WandPointerMode) => void;
  onDismissBackgroundError?: () => void;
}

export function DetectorScreen({
  uiState,
  hasCameraPermission,
  cameraPermissionState = hasCameraPermission ? 'granted' : 'prompt',
  hasMicrophonePermission = false,
  microphonePermissionState = hasMicrophonePermission ? 'granted' : 'prompt',
  hasNotificationPermission,
  videoRef,
  onStartDetector,
  onStopDetector,
  onToggleSoftPause,
  onToggleBackground,
  onToggleAccessibility,
  onRequestNotificationPermission,
  onRequestMicrophonePermission = () => {},
  onDownloadHandModel,
  onCancelDownloadHandModel,
  onDownloadVoiceModel = () => {},
  onCancelDownloadVoiceModel = () => {},
  onToggleVoiceControl = () => {},
  onChangeVoiceProtectionMode = () => {},
  onChangeWandMode = () => {},
  onDismissBackgroundError = () => {},
}: DetectorScreenProps) {
  const [activeTab, setActiveTab] = useState<GestoScreenTab>('camera');
  const activeTabRef = useRef<GestoScreenTab>('camera');
  activeTabRef.current = activeTab;
  const prevTabRef = useRef<GestoScreenTab>('camera');
  const [sheetDirection, setSheetDirection] = useState(1);
  const [showAccessibilityDialog, setShowAccessibilityDialog] = useState(false);
  const [notifDialogContext, setNotifDialogContext] = useState<'background' | 'auth' | null>(null);
  const shouldReduceMotion = useReducedMotion();
  const sheetDragControls = useDragControls();

  const selectTab = (next: GestoScreenTab) => {
    if (next === activeTab) return;
    const prevIdx = SCREEN_TABS.findIndex((t) => t.id === activeTab);
    const nextIdx = SCREEN_TABS.findIndex((t) => t.id === next);
    setSheetDirection(nextIdx >= prevIdx ? 1 : -1);
    prevTabRef.current = activeTab;
    setActiveTab(next);
  };

  useEffect(() => {
    const onWandNav = (event: Event) => {
      const detail = (event as CustomEvent<{ direction?: 'back' | 'forward' }>).detail;
      const direction = detail?.direction;
      if (direction !== 'back' && direction !== 'forward') return;
      const curr = activeTabRef.current;
      const currIdx = SCREEN_TABS.findIndex((t) => t.id === curr);
      if (currIdx < 0) return;
      const nextIdx =
        direction === 'forward'
          ? Math.min(SCREEN_TABS.length - 1, currIdx + 1)
          : Math.max(0, currIdx - 1);
      if (nextIdx === currIdx) return;
      setSheetDirection(nextIdx >= currIdx ? 1 : -1);
      prevTabRef.current = curr;
      setActiveTab(SCREEN_TABS[nextIdx].id);
    };
    const onVoiceNav = (event: Event) => {
      const detail = (
        event as CustomEvent<{ tab?: GestoScreenTab; direction?: 'back' }>
      ).detail;
      const curr = activeTabRef.current;
      if (detail?.tab && detail.tab !== curr) {
        const currIdx = SCREEN_TABS.findIndex((t) => t.id === curr);
        const nextIdx = SCREEN_TABS.findIndex((t) => t.id === detail.tab);
        if (nextIdx >= 0) {
          setSheetDirection(nextIdx >= currIdx ? 1 : -1);
          prevTabRef.current = curr;
          setActiveTab(detail.tab);
        }
        return;
      }
      if (detail?.direction === 'back' && curr !== 'camera') {
        event.preventDefault();
        setSheetDirection(-1);
        prevTabRef.current = curr;
        setActiveTab('camera');
      }
    };
    window.addEventListener('gestocam:wandnav', onWandNav);
    window.addEventListener('gestocam:voicenav', onVoiceNav);
    return () => {
      window.removeEventListener('gestocam:wandnav', onWandNav);
      window.removeEventListener('gestocam:voicenav', onVoiceNav);
    };
  }, []);

  const isAnyDialogOpen =
    showAccessibilityDialog || notifDialogContext !== null || Boolean(uiState.backgroundError);

  useEffect(() => {
    if (activeTab === 'camera' || isAnyDialogOpen) return;
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        setActiveTab('camera');
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, [activeTab, isAnyDialogOpen]);

  const isPortraitFeed =
    uiState.telemetry.frameWidth > 0 &&
    uiState.telemetry.frameHeight > 0 &&
    uiState.telemetry.frameHeight > uiState.telemetry.frameWidth;

  const needsAuthorization =
    !hasCameraPermission ||
    !uiState.isAccessibilityEnabled ||
    uiState.handModelState.status !== 'ready' ||
    uiState.voiceModelState.status !== 'ready' ||
    (uiState.voiceControlEnabled && !hasMicrophonePermission);

  const adaptiveAspectClass = isPortraitFeed
    ? 'aspect-[3/4] max-h-[calc(100dvh-210px)] max-w-[min(380px,calc((100dvh-210px)*3/4))] mx-auto [@media(max-height:499px)]:max-h-[calc(100dvh-118px)] [@media(max-height:499px)]:max-w-[max(112px,calc((100dvh-118px)*3/4))]'
    : 'aspect-[16/9] min-[720px]:aspect-[16/10] max-h-[calc(100dvh-225px)] max-w-[min(820px,calc((100dvh-225px)*16/10))] mx-auto [@media(max-height:499px)]:aspect-[16/9] [@media(max-height:499px)]:max-h-[calc(100dvh-120px)] [@media(max-height:499px)]:max-w-[max(210px,calc((100dvh-120px)*16/9))]';

  const handleToggleBackground = (enable: boolean) => {
    onToggleBackground(enable);
  };

  const handleRequestNotificationsFromAuth = async () => {
    if (hasNotificationPermission) return;
    if (typeof Notification !== 'undefined' && Notification.permission === 'default') {
      const granted = await onRequestNotificationPermission();
      if (granted) return;
    }
    setNotifDialogContext('auth');
  };

  const isSheetOpen = activeTab !== 'camera';
  const activeTabMeta = SCREEN_TABS.find((t) => t.id === activeTab) ?? SCREEN_TABS[0];

  const renderDockIcon = (id: GestoScreenTab, active: boolean) => {
    const cls = `w-3 h-3 min-[370px]:w-3.5 min-[370px]:h-3.5 sm:w-4 sm:h-4 shrink-0 ${active ? 'text-[#09090B]' : 'text-[#D6D3CB]'}`;
    switch (id) {
      case 'camera':
        return <VideocamIcon className={cls} aria-hidden="true" />;
      case 'controls':
        return <ControlDeckIcon className={cls} aria-hidden="true" />;
      case 'guide':
        return <GuideIcon className={cls} aria-hidden="true" />;
      case 'auth':
        return <ShieldCheckIcon className={cls} aria-hidden="true" />;
    }
  };

  const renderSheetHeaderIcon = (id: GestoScreenTab) => {
    switch (id) {
      case 'controls':
        return <ControlDeckIcon className="w-[18px] h-[18px] text-[#F5F5F7]" aria-hidden="true" />;
      case 'guide':
        return <GuideIcon className="w-[18px] h-[18px] text-[#F5F5F7]" aria-hidden="true" />;
      case 'auth':
        return <ShieldCheckIcon className="w-[18px] h-[18px] text-[#F5F5F7]" aria-hidden="true" />;
      default:
        return <VideocamIcon className="w-[18px] h-[18px] text-[#F5F5F7]" aria-hidden="true" />;
    }
  };

  return (
    <div className="w-full h-full flex flex-col overflow-hidden bg-black relative">
      {/* Spatial Layered Stage */}
      <div className="flex-1 min-h-0 relative overflow-hidden">
        {/* LAYER 0: Camera Base Stage (Strictly camera visor + primary controls, zero selectors) */}
        <motion.div
          aria-hidden={isSheetOpen}
          data-testid="camera_base_stage"
          animate={
            isSheetOpen
              ? {
                  scale: shouldReduceMotion ? 1 : 0.925,
                  y: shouldReduceMotion ? 0 : -10,
                  opacity: 0.24,
                }
              : {
                  scale: 1,
                  y: 0,
                  opacity: 1,
                }
          }
          transition={shouldReduceMotion ? { duration: 0 } : SHEET_SPRING}
          className={`w-full h-full flex items-center justify-center px-3.5 sm:px-6 py-2 origin-top ${
            isSheetOpen ? 'pointer-events-none select-none' : ''
          }`}
        >
          <div className="w-full h-full max-w-[880px] flex flex-col [@media(max-height:499px)]:flex-row items-center justify-center gap-3 [@media(max-height:499px)]:gap-4">
            <div className="w-full [@media(max-height:499px)]:flex-1 min-w-0 flex justify-center">
              <CameraHudView
                isDetectorActive={uiState.isDetectorActive}
                hasCameraPermission={hasCameraPermission}
                isBackgroundRunning={uiState.isBackgroundRunning}
                isCameraYielded={uiState.isCameraYielded}
                telemetry={uiState.telemetry}
                handModelState={uiState.handModelState}
                voiceModelState={uiState.voiceModelState}
                cameraError={uiState.cameraError}
                videoRef={videoRef}
                mirrorHorizontal={uiState.telemetry.mirrorHorizontal}
                aspectClassName={adaptiveAspectClass}
              />
            </div>

            <div className="w-full max-w-[540px] [@media(max-height:499px)]:w-[clamp(235px,40vw,345px)] [@media(max-height:499px)]:shrink-0 flex flex-col gap-2.5">
              <CameraActionButtonsRow
                uiState={uiState}
                hasCameraPermission={hasCameraPermission}
                onStartOrAllow={onStartDetector}
                onStopDetector={onStopDetector}
                onToggleSoftPause={onToggleSoftPause}
                onToggleVoiceControl={() => onToggleVoiceControl()}
              />
            </div>
          </div>
        </motion.div>

        {/* LAYER 1+: Superimposed Spatial Liquid Glass Sheet Screens */}
        <AnimatePresence>
          {isSheetOpen && (
            <motion.div
              key="layered-sheet-backdrop"
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              transition={shouldReduceMotion ? { duration: 0 } : { duration: 0.22 }}
              className="absolute inset-0 z-20 flex flex-col items-center justify-end sm:justify-center px-2.5 sm:px-6 pt-4 sm:pt-6 pb-2 bg-black/62"
              onClick={(e) => {
                if (e.target === e.currentTarget) {
                  selectTab('camera');
                }
              }}
            >
              <motion.div
                key="layered-sheet-container"
                role="dialog"
                aria-modal="false"
                aria-label={activeTabMeta.title}
                data-testid={`screen_sheet_${activeTab}`}
                initial={
                  shouldReduceMotion
                    ? { opacity: 0 }
                    : { opacity: 0, y: 68, scale: 0.94 }
                }
                animate={
                  shouldReduceMotion
                    ? { opacity: 1 }
                    : { opacity: 1, y: 0, scale: 1 }
                }
                exit={
                  shouldReduceMotion
                    ? { opacity: 0 }
                    : { opacity: 0, y: 56, scale: 0.95 }
                }
                transition={shouldReduceMotion ? { duration: 0 } : SHEET_SPRING}
                drag={shouldReduceMotion ? false : 'y'}
                dragControls={sheetDragControls}
                dragListener={false}
                dragConstraints={{ top: 0, bottom: 0 }}
                dragElastic={{ top: 0.04, bottom: 0.35 }}
                onDragEnd={(_, info) => {
                  if (info.offset.y > 76 || info.velocity.y > 420) {
                    selectTab('camera');
                  }
                }}
                className="w-full max-w-[840px] max-h-full flex flex-col items-center"
              >
                {/* Stacked Deck Card Rim Peek behind the foreground Liquid Glass sheet */}
                <div
                  aria-hidden="true"
                  className="w-[88%] h-3.5 -mb-1.5 rounded-t-[22px] liquid-sheet-peek pointer-events-none"
                />

                {/* Foreground Liquid Glass Sheet */}
                <div className="w-full max-h-[calc(100%-8px)] rounded-[28px] liquid-sheet-surface flex flex-col overflow-hidden">
                  {/* Top Grabber + Sheet Header (drag handle isolated from scrollable body) */}
                  <div
                    onPointerDown={(e) => {
                      if (!shouldReduceMotion) {
                        sheetDragControls.start(e);
                      }
                    }}
                    className="shrink-0 pt-2 pb-2.5 px-4 sm:px-5 border-b border-white/[0.09] flex flex-col gap-2 touch-none cursor-grab active:cursor-grabbing"
                  >
                    <div
                      aria-hidden="true"
                      className="w-10 h-1 rounded-full bg-white/25 mx-auto"
                    />
                    <div className="flex items-center justify-between gap-3">
                      <div className="flex items-center gap-2.5 min-w-0">
                        <div className="w-8 h-8 rounded-full bg-white/[0.08] border border-white/[0.16] flex items-center justify-center shrink-0">
                          {renderSheetHeaderIcon(activeTab)}
                        </div>
                        <div className="min-w-0">
                          <h2 className="text-[15px] leading-[20px] font-semibold text-[#F5F5F7] truncate">
                            {activeTabMeta.title}
                          </h2>
                          <p className="text-[11px] leading-[14px] text-[#A8A6A0] truncate">
                            {activeTabMeta.subtitle}
                          </p>
                        </div>
                      </div>

                      <button
                        type="button"
                        data-testid="close_sheet_button"
                        aria-label="Volver a cámara"
                        onPointerDown={(e) => e.stopPropagation()}
                        onClick={() => selectTab('camera')}
                        className="min-h-[38px] px-3 rounded-full liquid-btn-glass text-[12px] font-medium flex items-center gap-1.5 cursor-pointer shrink-0 whitespace-nowrap"
                      >
                        <CloseIcon className="w-3.5 h-3.5" aria-hidden="true" />
                        <span>Cerrar</span>
                      </button>
                    </div>
                  </div>

                  {/* Sheet Body with Fluid Horizontal+Depth Screen Transitions */}
                  <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain p-3.5 sm:p-5">
                    <AnimatePresence mode="wait" custom={sheetDirection}>
                      <motion.div
                        key={activeTab}
                        custom={sheetDirection}
                        initial={
                          shouldReduceMotion
                            ? { opacity: 0 }
                            : { opacity: 0, x: sheetDirection * 44, scale: 0.97 }
                        }
                        animate={
                          shouldReduceMotion
                            ? { opacity: 1 }
                            : { opacity: 1, x: 0, scale: 1 }
                        }
                        exit={
                          shouldReduceMotion
                            ? { opacity: 0 }
                            : { opacity: 0, x: sheetDirection * -44, scale: 0.97 }
                        }
                        transition={
                          shouldReduceMotion
                            ? { duration: 0 }
                            : { type: 'spring', stiffness: 380, damping: 34, mass: 0.8 }
                        }
                      >
                        {activeTab === 'controls' && (
                          <div className="flex flex-col gap-3.5">
                            <div className="grid grid-cols-1 min-[700px]:grid-cols-12 gap-3.5 items-stretch">
                              <div className="min-[700px]:col-span-7 flex flex-col">
                                <ControlModesCard
                                  wandMode={uiState.wandPointerMode}
                                  isWandActive={
                                    uiState.isDetectorActive && uiState.telemetry.isWandActive
                                  }
                                  isWandDragging={
                                    uiState.isDetectorActive && uiState.telemetry.isWandDragging
                                  }
                                  onChangeWandMode={onChangeWandMode}
                                />
                              </div>
                              <div className="min-[700px]:col-span-5 flex flex-col">
                                <BackgroundControlCard
                                  uiState={uiState}
                                  hasNotificationPermission={hasNotificationPermission}
                                  onToggleBackground={handleToggleBackground}
                                />
                              </div>
                            </div>
                            <VoiceControlCard
                              uiState={uiState}
                              hasMicrophonePermission={hasMicrophonePermission}
                              onToggleVoiceControl={(enabled) => onToggleVoiceControl(enabled)}
                              onChangeVoiceProtectionMode={onChangeVoiceProtectionMode}
                              onDownloadVoiceModel={onDownloadVoiceModel}
                              onCancelDownloadVoiceModel={onCancelDownloadVoiceModel}
                            />
                            <EngineDiagnosticsCard uiState={uiState} />
                          </div>
                        )}

                        {activeTab === 'guide' && (
                          <GuideScreenContent lastGesture={uiState.telemetry.lastDetectedGesture} />
                        )}

                        {activeTab === 'auth' && (
                          <AuthorizationScreenContent
                            hasCameraPermission={hasCameraPermission}
                            cameraPermissionState={cameraPermissionState}
                            hasMicrophonePermission={hasMicrophonePermission}
                            microphonePermissionState={microphonePermissionState}
                            hasNotificationPermission={hasNotificationPermission}
                            isAccessibilityEnabled={uiState.isAccessibilityEnabled}
                            handModelState={uiState.handModelState}
                            voiceModelState={uiState.voiceModelState}
                            onRequestCamera={onStartDetector}
                            onRequestMicrophone={onRequestMicrophonePermission}
                            onToggleAccessibility={(enable) => {
                              if (enable) {
                                setShowAccessibilityDialog(true);
                              } else {
                                onToggleAccessibility(false);
                              }
                            }}
                            onRequestNotifications={() => {
                              void handleRequestNotificationsFromAuth();
                            }}
                            onDownloadHandModel={onDownloadHandModel}
                            onCancelDownloadHandModel={onCancelDownloadHandModel}
                            onDownloadVoiceModel={onDownloadVoiceModel}
                            onCancelDownloadVoiceModel={onCancelDownloadVoiceModel}
                          />
                        )}
                      </motion.div>
                    </AnimatePresence>
                  </div>
                </div>
              </motion.div>
            </motion.div>
          )}
        </AnimatePresence>
      </div>

      {/* Bottom Floating Apple Liquid Glass Dock */}
      <div className="shrink-0 pb-2.5 pt-1 [@media(max-height:499px)]:pb-1.5 [@media(max-height:499px)]:pt-0.5 px-2 sm:px-3 flex justify-center z-40">
        <nav
          aria-label="Navegación principal"
          data-testid="floating_screen_dock"
          className="liquid-dock-bar rounded-full p-1 flex items-center justify-between gap-0.5 sm:gap-1 w-full max-w-[396px] sm:w-auto sm:max-w-full overflow-x-auto"
        >
          {SCREEN_TABS.map((tab) => {
            const isActive = activeTab === tab.id;
            const showLiveCameraDot =
              tab.id === 'camera' && uiState.isDetectorActive && activeTab !== 'camera';
            const showLiveControlsDot =
              tab.id === 'controls' &&
              ((uiState.isDetectorActive && uiState.telemetry.isWandActive) ||
                uiState.telemetry.isVoiceListening) &&
              activeTab !== 'controls';
            const showAuthAmberDot =
              tab.id === 'auth' && needsAuthorization && activeTab !== 'auth';

            return (
              <button
                key={tab.id}
                type="button"
                data-testid={`nav_tab_${tab.id}`}
                aria-current={isActive ? 'page' : undefined}
                onClick={() => selectTab(tab.id)}
                className="relative min-h-[40px] [@media(max-height:499px)]:min-h-[34px] px-1.5 min-[370px]:px-2 sm:px-4 rounded-full flex items-center justify-center gap-0.5 min-[370px]:gap-1 sm:gap-1.5 cursor-pointer whitespace-nowrap shrink-0 transition-colors"
              >
                {isActive && (
                  <motion.span
                    layoutId="gestocam_dock_pill"
                    transition={shouldReduceMotion ? { duration: 0 } : DOCK_SPRING}
                    className="absolute inset-0 rounded-full liquid-dock-pill"
                  />
                )}
                <span className="relative z-10 flex items-center justify-center gap-0.5 min-[370px]:gap-1 sm:gap-1.5">
                  {renderDockIcon(tab.id, isActive)}
                  <span
                    className={`text-[10px] min-[370px]:text-[11px] sm:text-[12px] leading-[15px] font-semibold ${
                      isActive ? 'text-[#09090B]' : 'text-[#E8E6E0]'
                    }`}
                  >
                    {tab.label}
                  </span>
                  {(showLiveCameraDot || showLiveControlsDot || showAuthAmberDot) && (
                    <span
                      aria-hidden="true"
                      className={`w-1.5 h-1.5 rounded-full shrink-0 ${
                        showLiveCameraDot || showLiveControlsDot ? 'bg-[#30D158]' : 'bg-[#FFB340]'
                      }`}
                    />
                  )}
                </span>
              </button>
            );
          })}
        </nav>
      </div>

      <AccessibilityDialog
        open={showAccessibilityDialog}
        onDismiss={() => setShowAccessibilityDialog(false)}
        onConfirm={() => {
          setShowAccessibilityDialog(false);
          onToggleAccessibility(true);
        }}
      />

      <NotificationDeniedDialog
        open={notifDialogContext !== null}
        showContinueOption={notifDialogContext === 'background'}
        permissionState={
          typeof Notification !== 'undefined' ? Notification.permission : 'unsupported'
        }
        onCancel={() => setNotifDialogContext(null)}
        onContinueAnyway={() => {
          setNotifDialogContext(null);
          onToggleBackground(true);
        }}
        onRequestPermission={() => {
          const fromBg = notifDialogContext === 'background';
          setNotifDialogContext(null);
          void onRequestNotificationPermission().then((granted) => {
            if (fromBg || granted) {
              if (fromBg) onToggleBackground(true);
            }
          });
        }}
      />

      <BackgroundModeNoticeDialog
        open={Boolean(uiState.backgroundError)}
        message={uiState.backgroundError ?? null}
        reason={uiState.backgroundFailureReason ?? null}
        onClose={onDismissBackgroundError}
      />
    </div>
  );
}
