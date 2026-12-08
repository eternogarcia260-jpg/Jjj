export const DEFAULT_VIDEO_STALL_THRESHOLD_MS = 350;

export interface VideoFrameCheckInput {
  readyState: number;
  videoWidth: number;
  videoHeight: number;
  trackLive: boolean;
  currentTime: number;
  lastProcessedVideoTime: number;
  lastTimeAdvancedAtMs: number;
  nowMs: number;
  stallThresholdMs?: number;
}

export type VideoFrameDecision =
  | {
      status: 'not_ready';
      nextProcessedVideoTime: number;
      nextTimeAdvancedAtMs: number;
    }
  | {
      status: 'new_frame';
      nextProcessedVideoTime: number;
      nextTimeAdvancedAtMs: number;
    }
  | {
      status: 'duplicate_skip';
      nextProcessedVideoTime: number;
      nextTimeAdvancedAtMs: number;
    }
  | {
      status: 'stalled';
      nextProcessedVideoTime: number;
      nextTimeAdvancedAtMs: number;
    };

export function evaluateVideoFrameProcessing(input: VideoFrameCheckInput): VideoFrameDecision {
  const threshold = input.stallThresholdMs ?? DEFAULT_VIDEO_STALL_THRESHOLD_MS;

  if (
    input.readyState < 2 ||
    input.videoWidth <= 0 ||
    input.videoHeight <= 0 ||
    !input.trackLive ||
    !Number.isFinite(input.currentTime)
  ) {
    return {
      status: 'not_ready',
      nextProcessedVideoTime: -1,
      nextTimeAdvancedAtMs: 0,
    };
  }

  if (input.lastProcessedVideoTime < 0 || input.currentTime !== input.lastProcessedVideoTime) {
    return {
      status: 'new_frame',
      nextProcessedVideoTime: input.currentTime,
      nextTimeAdvancedAtMs: input.nowMs,
    };
  }

  if (input.lastTimeAdvancedAtMs > 0 && input.nowMs - input.lastTimeAdvancedAtMs >= threshold) {
    return {
      status: 'stalled',
      nextProcessedVideoTime: input.currentTime,
      nextTimeAdvancedAtMs: input.lastTimeAdvancedAtMs,
    };
  }

  return {
    status: 'duplicate_skip',
    nextProcessedVideoTime: input.currentTime,
    nextTimeAdvancedAtMs: input.lastTimeAdvancedAtMs,
  };
}
