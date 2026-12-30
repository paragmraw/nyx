package com.nyx.core.designsystem.theme

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * The product's motion vocabulary.
 *
 * Nyx is a tool, so the rule is **stillness by default, and motion only where it carries
 * information**. Nothing here is decorative and nothing overshoots. Three consequences shape
 * these tokens:
 *
 * - Chrome (navigation, lists, sheets, switches) uses barely-underdamped springs. They arrive
 *   quickly and settle without any visible wobble, which is what keeps a dense list of chores
 *   feeling precise rather than skittish. Material 3 Expressive's stock presets (damping ratio
 *   0.6-0.8) are looser than a task list wants.
 * - Completion gets [confirm], a short two-leg tween with deliberately zero overshoot: the
 *   feedback for finishing something should feel like a switch closing, not a bounce.
 * - Time gets [clock], which is strictly linear. Never spring a clock.
 *
 * The split between `spatial` and `effects` is not cosmetic. Anything that moves, resizes,
 * rotates or morphs is spatial. Anything that changes colour, alpha or elevation is effects and
 * is critically damped ([Spring.DampingRatioNoBouncy]) — an overshooting colour reads as a
 * rendering bug rather than as feedback.
 *
 * ### Why this is a plain object rather than a `MotionScheme`
 * `androidx.compose.material3.MotionScheme` is `internal` in material3 1.4.0; it only became
 * public in 1.5.0, which requires `compileSdk 37.1`. Material components therefore animate on
 * Material's own scheme while these specs drive Nyx's own animations. If the toolchain reaches
 * 1.5.0, implementing [MotionScheme] from these same numbers is the drop-in upgrade.
 */
object NyxMotion {

  /** Small elements changing geometry: a switch thumb, an icon, a chip. */
  fun <T> fastSpatial(): FiniteAnimationSpec<T> =
    spring(dampingRatio = 0.90f, stiffness = 900f)

  /** The workhorse. Sizes, positions, corner radii, morphs. */
  fun <T> spatial(): FiniteAnimationSpec<T> =
    spring(dampingRatio = 0.85f, stiffness = 380f)

  /** Full-screen and large-container movement. */
  fun <T> slowSpatial(): FiniteAnimationSpec<T> =
    spring(dampingRatio = 0.88f, stiffness = 200f)

  /** Small colour and alpha changes. */
  fun <T> fastEffects(): FiniteAnimationSpec<T> =
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 3800f)

  /** The workhorse for colour, alpha and elevation. */
  fun <T> effects(): FiniteAnimationSpec<T> =
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 1600f)

  /** Large fades and scrims. */
  fun <T> slowEffects(): FiniteAnimationSpec<T> =
    spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 800f)

  /**
   * A single crisp acknowledgement, for a bounded property such as a tap confirmation.
   *
   * Deliberately has **no overshoot**. Use it once, only when something the user just did has
   * completed, and pair it with a `HapticFeedbackType.Confirm`. A two-leg "lift then settle" is
   * built from this plus a 70ms [FastOutSlowInEasing] tween at the call site.
   */
  fun <T> confirm(): FiniteAnimationSpec<T> =
    tween(durationMillis = 170, easing = FastOutSlowInEasing)

  /**
   * Real elapsed time. Never a spring.
   *
   * A timer ring or a countdown that springs into place makes the clock visibly lie about how
   * much time has passed, so time-driven progress is strictly linear.
   */
  fun <T> clock(): FiniteAnimationSpec<T> =
    tween(durationMillis = 1000, easing = LinearEasing)

  /** Screen pushes. Curves are more predictable than springs across a full window. */
  fun <T> screenIn(): FiniteAnimationSpec<T> =
    tween(durationMillis = 300, easing = FastOutSlowInEasing)

  /** Screen pops and dismissals: leaving must feel faster than arriving. */
  fun <T> screenOut(): FiniteAnimationSpec<T> =
    tween(durationMillis = 200, easing = LinearOutSlowInEasing)

  /** Delay between consecutive list items on a staggered entrance. */
  const val StaggerMillis = 28L

  /**
   * How many items may join an entrance stagger.
   *
   * A `LazyColumn` may hold hundreds of tasks; staggering all of them would animate for seconds
   * and, worse, keep re-triggering as the list scrolls. Only the first screenful participates.
   */
  const val StaggerCap = 6
}

/**
 * `true` when the user has asked the system to remove animations.
 *
 * Compose already collapses duration-scaled specs (and springs) to zero when the animator scale
 * is 0, so no guard is needed for ordinary transitions. This exists for *decorative, infinite*
 * animation — a breathing glow, a looping shimmer — which should be switched off outright rather
 * than played once in a single frame.
 */
@Composable
fun rememberReducedMotion(): Boolean {
  val resolver = LocalContext.current.contentResolver
  var reduced by remember(resolver) {
    mutableStateOf(resolver.animationsDisabled())
  }
  // The setting used to be read once and remembered for the life of the composition, so turning
  // "Remove animations" on (or off) while Nyx was alive had no effect until the Activity was
  // recreated — which made the reduced-motion contract this file documents untrue. Observing the
  // URI is the only way to stay honest about a system-wide preference the user can flip in
  // another window.
  DisposableEffect(resolver) {
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) {
        reduced = resolver.animationsDisabled()
      }
    }
    resolver.registerContentObserver(
      Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
      false,
      observer
    )
    onDispose { resolver.unregisterContentObserver(observer) }
  }
  return reduced
}

private fun android.content.ContentResolver.animationsDisabled(): Boolean =
  Settings.Global.getFloat(this, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

/**
 * The system font scale, clamped to [max].
 *
 * A hero numeral lives inside a fixed-size dial, so letting it follow 200% text would push the
 * value outside the geometry that gives it meaning. Capping is a deliberate accessibility
 * trade-off: the component keeps its shape, and the same value stays reachable through
 * semantics. Everything that is not geometry-bound must still scale freely — only pass a cap
 * here when the container genuinely cannot grow.
 */
fun cappedFontScale(fontScale: Float, max: Float): Float = fontScale.coerceAtMost(max)

/**
 * A 0..1 factor for growing a chart out of its baseline on first appearance.
 *
 * Charts used to be drawn at full height on the very first frame, so a week's data arrived
 * fully formed and the relative shape of the bars was easy to misread. Multiplying bar height by
 * this factor lets the series rise once, when it first appears, and stay put afterwards — the
 * animatable is remembered, so scrolling away and back does not replay it.
 */
@Composable
fun rememberGrowProgress(): State<Float> {
  // Decorative-ish entries are the first thing to drop when the user has asked the system to
  // remove animations: show the final bars immediately rather than playing the growth in one
  // frame.
  val reducedMotion = rememberReducedMotion()
  val progress = remember { Animatable(0f) }
  LaunchedEffect(reducedMotion) {
    if (reducedMotion) {
      progress.snapTo(1f)
    } else {
      progress.animateTo(1f, NyxMotion.slowSpatial())
    }
  }
  // Returned as State rather than a plain Float: reading `.value` during composition made every
  // frame of the 200-stiffness spring recompose the whole chart card. Callers now read it inside
  // drawBehind / graphicsLayer, where a changing value costs a redraw and nothing else.
  return remember(reducedMotion, progress) {
    derivedStateOf { if (reducedMotion) 1f else progress.value }
  }
}
