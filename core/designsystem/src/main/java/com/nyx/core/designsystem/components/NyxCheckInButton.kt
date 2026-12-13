package com.nyx.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxMotion

/**
 * The habit check-in control, and Nyx's second — and last — expressive moment.
 *
 * Colour alone is a single, inaccessible channel for "done": it says nothing to a user who
 * cannot distinguish the tertiary green from the container tint, and it is the same channel that
 * already produced a documented 2.1:1 contrast failure in `PriorityBadge`. So completion is
 * signalled by *shape* as well: the button starts as a circle (50% corner) and settles into a
 * softened square (34%), while lifting 5% and firing a confirm haptic. Both the morph and the
 * lift are deliberately free of overshoot.
 *
 * A square with a 50% corner radius is a circle and one with roughly a third is a squircle, so
 * animating the corner percentage is a true morph between the two — and it costs nothing to
 * render, unlike clipping a generic path every frame. Material's `MaterialShapes` polylines are
 * the richer version of this idea; swap in `Morph(Circle, Cookie4Sided)` if material3 1.5.0 ever
 * lands, which needs `compileSdk 37.1`.
 */
@Composable
fun NyxCheckInButton(
  checked: Boolean,
  onClickLabel: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  content: @Composable BoxScope.() -> Unit
) {
  val haptics = LocalHapticFeedback.current

  val cornerPercent by animateIntAsState(
    targetValue = if (checked) 34 else 50,
    animationSpec = NyxMotion.spatial(),
    label = "checkInCorner"
  )
  val fill by animateColorAsState(
    targetValue = if (checked) {
      MaterialTheme.colorScheme.tertiary
    } else {
      MaterialTheme.colorScheme.primaryContainer
    },
    animationSpec = NyxMotion.effects(),
    label = "checkInFill"
  )

  val scale = remember { Animatable(1f) }
  // The first emission is the initial value, not a tap; animating it would make a screen of
  // already-completed habits pulse on entry.
  var initialised by remember { mutableStateOf(false) }
  LaunchedEffect(checked) {
    if (!initialised) {
      initialised = true
      return@LaunchedEffect
    }
    if (checked) {
      haptics.performHapticFeedback(HapticFeedbackType.Confirm)
      scale.animateTo(
        targetValue = 1.05f,
        animationSpec = tween(durationMillis = 70, easing = LinearOutSlowInEasing)
      )
      scale.animateTo(targetValue = 1f, animationSpec = NyxMotion.confirm())
    } else {
      scale.animateTo(1f, NyxMotion.fastSpatial())
    }
  }

  Box(
    modifier = modifier
      .size(48.dp)
      .scale(scale.value)
      .clip(RoundedCornerShape(percent = cornerPercent))
      .background(fill)
      .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
      .semantics {
        stateDescription = if (checked) "Completed today" else "Not completed yet"
      },
    contentAlignment = Alignment.Center,
    content = content
  )
}
