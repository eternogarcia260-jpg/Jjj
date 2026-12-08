import {
  Accessibility,
  ArrowLeft,
  ArrowRight,
  AudioLines,
  BookOpen,
  Expand,
  Hand,
  Layers,
  Mic,
  MicOff,
  Minimize2,
  Pause,
  Play,
  Power,
  Radio,
  ShieldCheck,
  SlidersHorizontal,
  Sparkles,
  SwitchCamera,
  Video,
  VideoOff,
  X,
} from 'lucide-react';
import { GestureType } from '../model/gestureModels';

interface GestureIconProps {
  gesture: GestureType;
  className?: string;
}

function PeaceVIcon({ className }: { className: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
      aria-hidden="true"
    >
      <path d="M9 13V5a1.5 1.5 0 0 1 3 0v7" />
      <path d="M12 12V4.5a1.5 1.5 0 0 1 3 0V13" />
      <path d="M15 13.5a1.5 1.5 0 0 1 3 0v2.5a6 6 0 0 1-12 0v-3a1.5 1.5 0 0 1 3 0" />
    </svg>
  );
}

function ThreeFingersIcon({ className }: { className: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
      aria-hidden="true"
    >
      <path d="M7.5 13V5.5a1.3 1.3 0 0 1 2.6 0V12" />
      <path d="M10.7 12V4a1.3 1.3 0 0 1 2.6 0v8" />
      <path d="M13.9 12V5.5a1.3 1.3 0 0 1 2.6 0V14" />
      <path d="M16.5 14a1.4 1.4 0 0 1 2.5 1v1a6 6 0 0 1-12 0v-3a1.3 1.3 0 0 1 2.6 0" />
    </svg>
  );
}

function FistGrabIcon({ className }: { className: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
      aria-hidden="true"
    >
      <rect x="6" y="7" width="12" height="10" rx="4" />
      <path d="M9 7v3M12 7v3M15 7v3" />
      <path d="M8 17v2a2 2 0 0 0 2 2h4a2 2 0 0 0 2-2v-2" />
    </svg>
  );
}

export function GestureIcon({ gesture, className = 'w-[18px] h-[18px]' }: GestureIconProps) {
  switch (gesture) {
    case GestureType.SWIPE_RIGHT:
      return <ArrowRight className={className} aria-hidden="true" />;
    case GestureType.SWIPE_LEFT:
      return <ArrowLeft className={className} aria-hidden="true" />;
    case GestureType.PEACE_V:
      return <PeaceVIcon className={className} />;
    case GestureType.THREE_FINGERS:
      return <ThreeFingersIcon className={className} />;
    case GestureType.FIST_GRAB:
      return <FistGrabIcon className={className} />;
    case GestureType.PINCH_TAP:
      return <Minimize2 className={className} aria-hidden="true" />;
    case GestureType.AIR_PUSH:
      return <Expand className={className} aria-hidden="true" />;
    case GestureType.PALM_HOLD:
      return <Hand className={className} aria-hidden="true" />;
    default:
      return <Hand className={className} aria-hidden="true" />;
  }
}

export function PointerWandIcon({ className = 'w-5 h-5' }: { className?: string }) {
  return (
    <svg
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="2"
      strokeLinecap="round"
      strokeLinejoin="round"
      className={className}
      aria-hidden="true"
    >
      <circle cx="10.5" cy="5.5" r="2.2" />
      <path d="M9 13V8.5a1.5 1.5 0 0 1 3 0V14" />
      <path d="M12 12.5a1.5 1.5 0 0 1 3 0V15" />
      <path d="M15 13.5a1.5 1.5 0 0 1 3 0v2.5a6 6 0 0 1-12 0v-2.5a1.5 1.5 0 0 1 3 0" />
    </svg>
  );
}

export {
  Accessibility as AccessibilityIcon,
  AudioLines as VoiceWaveIcon,
  BookOpen as GuideIcon,
  Hand as HandIcon,
  Layers as LayersIcon,
  Mic as MicIcon,
  MicOff as MicOffIcon,
  Pause as PauseIcon,
  Play as PlayIcon,
  Power as PowerIcon,
  Radio as SensorsIcon,
  ShieldCheck as ShieldCheckIcon,
  SlidersHorizontal as ControlDeckIcon,
  Sparkles as AutoAwesomeIcon,
  SwitchCamera as CameraSwitchIcon,
  Video as VideocamIcon,
  VideoOff as VideocamOffIcon,
  X as CloseIcon,
};
