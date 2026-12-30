package com.nyx.core.designsystem.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.rememberReducedMotion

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
  /** Announced state, e.g. "Completed today". Keep it in the caller's locale. */
  stateLabel: String? = null,
  /** Names the habit: without it TalkBack read "Check in, checkbox" with no subject. */
  contentDescription: String? = null,
  content: @Composable BoxScope.() -> Unit
) {
  val haptics = LocalHapticFeedback.current
  val reducedMotion = rememberReducedMotion()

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
  // already-completed habits pulse on entry. Saved across rotation so a real check-in after a
  // config change is not swallowed as the "first" one.
  var initialised by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(checked, reducedMotion) {
    if (!initialised) {
      initialised = true
      return@LaunchedEffect
    }
    if (checked) {
      haptics.performHapticFeedback(HapticFeedbackType.Confirm)
      if (reducedMotion) {
        scale.snapTo(1f)
      } else {
        scale.animateTo(
          targetValue = 1.05f,
          animationSpec = tween(durationMillis = 70, easing = LinearOutSlowInEasing)
        )
        scale.animateTo(targetValue = 1f, animationSpec = NyxMotion.confirm())
      }
    } else {
      scale.animateTo(1f, NyxMotion.fastSpatial())
    }
  }

  Box(
    modifier = modifier
      // A fixed 48dp Box clipped the trailing "+1" label at 200% text: the label needs ~26sp of
      // room inside a box whose corners are cut to 34%. The target stays at least 48dp, but the
      // control is allowed to grow with its content.
      .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
      .graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
      }
      .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onClick() })
      .semantics {
        onClick(label = onClickLabel, action = null)
        if (contentDescription != null) this.contentDescription = contentDescription
        stateDescription = stateLabel
          ?: if (checked) "Completed today" else "Not completed yet"
      },
    contentAlignment = Alignment.Center
  ) {
    // The clip belongs on the fill only. Clipping the whole Box also clipped the content, which
    // is what chopped the label at large text sizes.
    Box(
      modifier = Modifier
        .matchParentSize()
        .clip(RoundedCornerShape(percent = cornerPercent))
        .background(fill)
    )
    Box(
      modifier = Modifier.padding(PaddingValues(10.dp)),
      contentAlignment = Alignment.Center,
      content = content
    )
  }
}
