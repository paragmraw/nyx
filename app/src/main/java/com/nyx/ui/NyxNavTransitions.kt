package com.nyx.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import com.nyx.core.designsystem.theme.NyxMotion

/**
 * Screen-to-screen choreography.
 *
 * The default `NavHost` transition is a 700ms cross-fade applied to every destination. That is
 * both slow and directionless: switching to the next top-level tab and pushing Settings look
 * identical, so the user gets no answer to "where am I, and how did I get here?".
 *
 * Two shared-axis patterns fix that:
 *
 * - **Lateral (X)** for switches between the three top-level tabs. Direction follows tab order,
 *   and reverses on pop, so the three lenses sit in a stable spatial relationship.
 * - **Deeper (Z)** for pushing or popping a secondary screen. The new surface scales up into
 *   place, which reads as "on top of" rather than "next to".
 *
 * Pop transitions mirror push transitions, which is what makes predictive back feel continuous
 * rather than like an unrelated animation.
 *
 * Timings come from [NyxMotion.screenIn] / [NyxMotion.screenOut]: leaving is deliberately faster
 * than arriving.
 */
internal object NyxNavTransitions {

  private fun isPrimary(entry: NavBackStackEntry): Boolean =
    primaryTabs.any { entry.destination.hasRoute(it.route::class) }

  private fun primaryIndex(entry: NavBackStackEntry): Int =
    primaryTabs.indexOfFirst { entry.destination.hasRoute(it.route::class) }

  /** Both ends of the transition are top-level tabs, so the move is lateral. */
  private fun AnimatedContentTransitionScope<NavBackStackEntry>.isLateral(): Boolean =
    isPrimary(initialState) && isPrimary(targetState)

  /** `true` when moving towards a higher tab index (Plan -> Focus -> Habits). */
  private fun AnimatedContentTransitionScope<NavBackStackEntry>.movesForward(): Boolean =
    primaryIndex(targetState) >= primaryIndex(initialState)

  private fun direction(forward: Boolean): SlideDirection =
    if (forward) SlideDirection.Left else SlideDirection.Right

  val enter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    if (isLateral()) {
      slideIntoContainer(direction(movesForward()), NyxMotion.screenIn()) +
        fadeIn(NyxMotion.screenIn())
    } else {
      scaleIn(initialScale = 0.94f, animationSpec = NyxMotion.screenIn()) +
        fadeIn(NyxMotion.screenIn())
    }
  }

  val exit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    if (isLateral()) {
      slideOutOfContainer(direction(movesForward()), NyxMotion.screenOut()) +
        fadeOut(NyxMotion.screenOut())
    } else {
      scaleOut(targetScale = 1.02f, animationSpec = NyxMotion.screenOut()) +
        fadeOut(NyxMotion.screenOut())
    }
  }

  /** Popping back to a tab: the outgoing secondary screen recedes, the tab scales back in. */
  val popEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    if (isLateral()) {
      // Returning to an earlier tab slides the other way.
      slideIntoContainer(direction(!movesForward()), NyxMotion.screenIn()) +
        fadeIn(NyxMotion.screenIn())
    } else {
      scaleIn(initialScale = 1.02f, animationSpec = NyxMotion.screenIn()) +
        fadeIn(NyxMotion.screenIn())
    }
  }

  val popExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    if (isLateral()) {
      slideOutOfContainer(direction(!movesForward()), NyxMotion.screenOut()) +
        fadeOut(NyxMotion.screenOut())
    } else {
      scaleOut(targetScale = 0.94f, animationSpec = NyxMotion.screenOut()) +
        fadeOut(NyxMotion.screenOut())
    }
  }
}
