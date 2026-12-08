package com.aistudio.gestocam.vnxrkq.service

import androidx.lifecycle.LifecycleOwner

/**
 * Explicit state machine representing the lifecycle and health of the detector camera session.
 */
sealed interface DetectorSessionState {
  data object Idle : DetectorSessionState

  data class Binding(
    val owner: LifecycleOwner,
    val includePreview: Boolean,
    val generation: Long,
  ) : DetectorSessionState

  data class Active(
    val owner: LifecycleOwner,
    val includePreview: Boolean,
    val generation: Long,
    val isSoftPaused: Boolean,
  ) : DetectorSessionState

  data class Yielded(
    val owner: LifecycleOwner?,
    val reason: String,
    val retryAttempt: Int,
  ) : DetectorSessionState

  data class ScreenSleep(
    val preservedSoftPaused: Boolean,
  ) : DetectorSessionState

  data class Error(
    val message: String,
  ) : DetectorSessionState
}
