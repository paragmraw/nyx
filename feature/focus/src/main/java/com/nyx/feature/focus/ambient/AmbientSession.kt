package com.nyx.feature.focus.ambient

import com.nyx.core.domain.model.FocusMode
import com.nyx.feature.focus.LiveFocusState

/** What the Focus screen is doing right now, as far as the ambient layer is concerned. */
enum class AmbientMood {
  /** No session: a calm field that only suggests the dial is ready. */
  IDLE,

  /** A session is running: brighter, faster, warmer, and it charges with progress. */
  RUNNING,

  /** Paused: everything settles and desaturates so a halted timer visibly holds its breath. */
  PAUSED,

  /** Break phase: the field relaxes and cools so a rest is distinguishable from work at a glance. */
  BREAK
}

/**
 * Snapshot of the session projected onto the three numbers the simulation needs.
 *
 * The ambient layer is not decoration: its motion and its grade encode whether a session is
 * running, paused, resting or idle, and how much of the session has elapsed. Keeping that mapping
 * here as a pure function means the visuals stay honest when the timer rules change, and it can be
 * tested without a frame of Compose.
 */
data class AmbientSession(
  val mood: AmbientMood = AmbientMood.IDLE,
  /** 0..1 fraction of a fixed-length session that has elapsed (0 for a stopwatch). */
  val progress: Float = 0f,
  /** Emissive intensity, ~0.1..1.0. */
  val energy: Float = 0.38f,
  /** Angular speed multiplier for the field and the Verlet halo. */
  val flow: Float = 0.42f
)

fun LiveFocusState.toAmbientSession(): AmbientSession {
  val mood = when {
    isRunning && isBreakPhase -> AmbientMood.BREAK
    isRunning && isPaused -> AmbientMood.PAUSED
    isRunning -> AmbientMood.RUNNING
    else -> AmbientMood.IDLE
  }
  // A stopwatch has no proportion, so it gets no progress charge.
  val progress = if (mode == FocusMode.POMODORO && plannedSeconds > 0) {
    (elapsedSeconds.toFloat() / plannedSeconds.toFloat()).coerceIn(0f, 1f)
  } else {
    0f
  }
  return AmbientSession(
    mood = mood,
    progress = progress,
    energy = when (mood) {
      AmbientMood.RUNNING -> 0.72f + 0.28f * progress
      AmbientMood.BREAK -> 0.55f
      AmbientMood.PAUSED -> 0.18f
      AmbientMood.IDLE -> 0.38f
    },
    flow = when (mood) {
      AmbientMood.RUNNING -> 0.85f + 0.55f * progress
      AmbientMood.BREAK -> 0.60f
      AmbientMood.PAUSED -> 0.08f
      AmbientMood.IDLE -> 0.42f
    }
  )
}
