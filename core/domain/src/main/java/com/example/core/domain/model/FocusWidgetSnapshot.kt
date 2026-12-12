package com.example.core.domain.model

/**
 * A tiny, widget-safe view of the live focus session.
 *
 * The full [com.example.feature.focus.LiveFocusState] lives in the focus feature module, which the
 * widgets module deliberately does not depend on. Publishing only what a home-screen widget can
 * render keeps the module graph acyclic while still letting the "Focus Timer" widget show real
 * state instead of a hardcoded 25:00.
 */
data class FocusWidgetSnapshot(
  val isRunning: Boolean = false,
  val isPaused: Boolean = false,
  val remainingSeconds: Int = 25 * 60,
  val linkedTaskTitle: String = ""
) {
  val statusLabel: String
    get() = when {
      !isRunning -> "READY"
      isPaused -> "PAUSED"
      else -> "FOCUSING"
    }

  /** `mm:ss`, the same shape the foreground notification uses. */
  val formattedRemaining: String
    get() = "%02d:%02d".format(remainingSeconds / 60, remainingSeconds % 60)
}
