package com.nyx.core.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.rememberReducedMotion

/**
 * A thin ring showing how much of a period has elapsed.
 *
 * This exists to answer a question the digits cannot answer quickly: *how far through am I?*
 * "14:37" requires arithmetic; a 40% arc does not. It carries real data, which is the only reason
 * Nyx animates anything.
 *
 * Two deliberate restraints:
 *
 * - Progress is driven by [NyxMotion.clock], a strictly linear tween, never a spring. A ring that
 *   springs into place would make the clock visibly lie about elapsed time.
 * - No glow, no pulse, no gradient. A 3dp stroke on a quiet track. Anything more would compete
 *   with the digits for attention and cost a frame of work per tick for no information.
 *
 * Pass `null` progress to render only the track (for sessions of unknown length, such as a
 * stopwatch, where a proportion would be meaningless).
 */
@Composable
fun NyxProgressRing(
  progress: Float?,
  modifier: Modifier = Modifier,
  strokeWidth: Dp = 3.dp,
  progressColor: Color = MaterialTheme.colorScheme.primary,
  // `surfaceVariant` on the dark card (#1A1A18 on #101010) measured about 1.1:1 — the track was
  // effectively invisible in dark theme. outlineVariant is the token that actually separates.
  trackColor: Color = MaterialTheme.colorScheme.outlineVariant,
  /** Announced when [progress] is null (a stopwatch has no meaningful proportion to report). */
  contentDescription: String? = null
) {
  val target = (progress ?: 0f).coerceIn(0f, 1f)
  val reducedMotion = rememberReducedMotion()
  val animated by animateFloatAsState(
    targetValue = target,
    animationSpec = if (reducedMotion) snap() else NyxMotion.clock(),
    label = "ringProgress"
  )

  Canvas(
    modifier = modifier
      // Without a default the Canvas measures 0x0 when a caller omits a size, and every draw
      // call short-circuits on `diameter <= 0f` — a silently blank ring.
      .defaultMinSize(48.dp, 48.dp)
      // The ring is the only "how far through am I?" signal on the focus screen, and a bare
      // Canvas exposes nothing to TalkBack. Without this it read as an empty box.
      .semantics {
        if (progress != null) {
          progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f)
        } else if (contentDescription != null) {
          this.contentDescription = contentDescription
        }
      }
  ) {
    val stroke = strokeWidth.toPx()
    val inset = stroke / 2f
    val diameter = size.minDimension - stroke
    if (diameter <= 0f) return@Canvas
    val arcSize = Size(diameter, diameter)
    val topLeft = Offset(inset, inset)

    drawArc(
      color = trackColor,
      startAngle = 0f,
      sweepAngle = 360f,
      useCenter = false,
      topLeft = topLeft,
      size = arcSize,
      style = Stroke(width = stroke, cap = StrokeCap.Round)
    )

    if (progress != null && animated > 0f) {
      // Starts at twelve o'clock so the arc grows clockwise, the direction people read a dial.
      drawArc(
        color = progressColor,
        startAngle = -90f,
        sweepAngle = 360f * animated,
        useCenter = false,
        topLeft = topLeft,
        size = arcSize,
        style = Stroke(width = stroke, cap = StrokeCap.Round)
      )
    }
  }
}
