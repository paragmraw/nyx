package com.nyx.core.designsystem.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxMotion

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
  trackColor: Color = MaterialTheme.colorScheme.surfaceVariant
) {
  val target = (progress ?: 0f).coerceIn(0f, 1f)
  val animated by animateFloatAsState(
    targetValue = target,
    animationSpec = NyxMotion.clock(),
    label = "ringProgress"
  )

  Canvas(modifier = modifier) {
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
