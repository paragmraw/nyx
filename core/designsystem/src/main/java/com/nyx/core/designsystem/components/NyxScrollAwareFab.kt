package com.nyx.core.designsystem.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.rememberReducedMotion

/**
 * A floating action button that steps out of the way once the user is reading.
 *
 * The purpose is purely functional: on a long list the FAB permanently covers the bottom-right
 * corner, which is exactly where the last row's trailing content sits. Hiding it once a couple of
 * rows have scrolled past reclaims that space, and it returns as soon as the user is back near the
 * top — the only place it is needed.
 *
 * Deliberately keyed on *position* rather than scroll *direction*. Direction-based hiding needs
 * velocity tracking and makes the button flicker during small backwards flicks. A single
 * threshold is predictable and cheap.
 *
 * Fade plus an 8% scale rather than a slide: the button's job is to be absent, and a slide would
 * draw the eye to the movement itself.
 */
@Composable
fun NyxScrollAwareFab(
  listState: LazyListState,
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit
) {
  // Counts a partial item as "past" too. With tall rows, index alone kept the FAB parked over
  // most of the visible list while the user was already deep into it.
  val scrolledPast = remember(listState) {
    derivedStateOf {
      listState.firstVisibleItemIndex > HideAfterItems ||
        (listState.firstVisibleItemIndex == HideAfterItems &&
          listState.firstVisibleItemScrollOffset > 0)
    }
  }
  val reducedMotion = rememberReducedMotion()

  AnimatedVisibility(
    visible = !scrolledPast.value,
    // The FAB hosts itself in whatever window region the host leaves it; without this it sat
    // directly under the gesture bar on an edge-to-edge window.
    modifier = modifier.navigationBarsPadding(),
    // Fade only when the user has asked for reduced motion — the scale is decoration.
    enter = if (reducedMotion) {
      fadeIn(NyxMotion.fastEffects())
    } else {
      scaleIn(NyxMotion.fastSpatial(), initialScale = 0.92f) + fadeIn(NyxMotion.fastEffects())
    },
    exit = if (reducedMotion) {
      fadeOut(NyxMotion.fastEffects())
    } else {
      scaleOut(NyxMotion.fastSpatial(), targetScale = 0.92f) + fadeOut(NyxMotion.fastEffects())
    }
  ) {
    content()
  }
}

private const val HideAfterItems = 2
