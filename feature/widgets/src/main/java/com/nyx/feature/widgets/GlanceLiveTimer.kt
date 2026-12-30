package com.nyx.feature.widgets

import android.os.SystemClock
import android.util.TypedValue
import android.widget.RemoteViews
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.glance.appwidget.AndroidRemoteViews

/**
 * A live `mm:ss` countdown for the focus widget.
 *
 * The widget previously rendered `snapshot.formattedRemaining` — a string pushed by the timer
 * service. That string is only correct at the instant it was pushed, so a 25-minute session showed
 * a number that stopped moving until something else triggered an update. That is a correctness
 * bug, and `Chronometer` is the only way to fix it: it holds a base timestamp and ticks inside the
 * launcher, needing no further work from us.
 *
 * Three details decide whether this works or silently misbehaves:
 *
 * - `base` **must** be in the [SystemClock.elapsedRealtime] timebase. Using wall-clock
 *   `currentTimeMillis` is the classic silent failure.
 * - `base` is derived from `remainingSeconds` at bind time (which is update time), never from
 *   "now" recomputed later, or the countdown visibly resets on every push.
 * - The view structure must stay identical between updates. Glance re-applies `RemoteViews` onto a
 *   recycled host view, so adding or removing the chronometer mid-flight can leave it ticking
 *   forever. It is therefore always present and [running] only toggles whether it counts.
 */
@Composable
internal fun GlanceLiveTimer(
  remainingSeconds: Int,
  running: Boolean,
  color: Color,
  textSizeSp: Float,
  /** Announced by a screen reader in place of the ticking digits, which it cannot summarise. */
  contentDescription: String
) {
  val context = LocalContext.current
  // Only the countdown inputs may move `base`. Keying the RemoteViews on colour or size re-derived
  // the base from "now" whenever the user changed either, which briefly reset the visible time.
  val base = remember(remainingSeconds, running) {
    SystemClock.elapsedRealtime() + remainingSeconds * 1000L
  }
  // The style keys stay on the views so a colour or size change is still applied — it just no
  // longer recomputes the base it is applied to.
  val views = remember(base, running, color, textSizeSp, contentDescription) {
    RemoteViews(context.packageName, R.layout.widget_chronometer).apply {
      setChronometer(R.id.widget_chronometer, base, "%s", running)
      setChronometerCountDown(R.id.widget_chronometer, true)
      setTextColor(R.id.widget_chronometer, color.toArgb())
      setTextViewTextSize(R.id.widget_chronometer, TypedValue.COMPLEX_UNIT_SP, textSizeSp)
      // A Chronometer carries no text of its own, so it was announced as an unlabelled view.
      setContentDescription(R.id.widget_chronometer, contentDescription)
    }
  }
  AndroidRemoteViews(views)
}
