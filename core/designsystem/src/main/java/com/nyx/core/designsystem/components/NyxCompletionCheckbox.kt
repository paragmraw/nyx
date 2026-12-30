package com.nyx.core.designsystem.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.rememberReducedMotion

/**
 * A checkbox that acknowledges being checked.
 *
 * Checking something off is the whole point of a task app, and it used to happen as an instant
 * state flip: the box filled, the title struck through, nothing else. This is the one control in
 * Nyx that gets a deliberate acknowledgement — the box lifts 7% and settles, with **no overshoot**,
 * paired with a confirm haptic. Small enough to read as a switch closing rather than a bounce.
 *
 * The animation only runs on an actual change. A bare `LaunchedEffect(checked)` would otherwise
 * fire when a completed task merely scrolls into view, and a list of already-done items would
 * twitch as it is scrolled — the opposite of calm.
 */
@Composable
fun NyxCompletionCheckbox(
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier
) {
  val scale = remember { Animatable(1f) }
  val haptics = LocalHapticFeedback.current
  val reducedMotion = rememberReducedMotion()
  // Skip the very first emission: that is the initial value, not a user action. Saved, so a
  // rotation does not make the next real check read as the first one and lose its haptic.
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
        // Two legs, both tweens with zero overshoot: a short lift, then a settle. A spring that
        // starts and ends at the same value cannot overshoot anyway, and wobble is deliberately
        // absent here — completion should read as a switch closing.
        scale.animateTo(
          targetValue = 1.07f,
          animationSpec = tween(durationMillis = 70, easing = LinearOutSlowInEasing)
        )
        scale.animateTo(targetValue = 1f, animationSpec = NyxMotion.confirm())
      }
    } else {
      scale.animateTo(targetValue = 1f, animationSpec = NyxMotion.fastSpatial())
    }
  }

  Checkbox(
    checked = checked,
    onCheckedChange = onCheckedChange,
    // Graphics-layer scale rather than Modifier.scale: reading the animatable during composition
    // recomposed the whole hosting row on every frame of the acknowledgement.
    modifier = modifier.graphicsLayer {
      scaleX = scale.value
      scaleY = scale.value
    },
    colors = CheckboxDefaults.colors(
      checkedColor = MaterialTheme.colorScheme.tertiary,
      checkmarkColor = MaterialTheme.colorScheme.onTertiary
    )
  )
}
