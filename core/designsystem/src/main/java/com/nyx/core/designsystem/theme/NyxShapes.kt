package com.nyx.core.designsystem.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.rectangle
import androidx.graphics.shapes.toPath

/**
 * Named corner radii.
 *
 * The five-step [androidx.compose.material3.Shapes] contract is too coarse to describe a
 * product: it has no word for "the 6dp squares in a heatmap" or "the 3dp dot in a badge", so
 * those numbers used to be typed inline at twenty call sites and drifted (4, 6, 8, 10, 12 and
 * `CornerRadius(10f)` all coexisted). These tokens give every radius a name, so a surface's
 * corner is decided once and can be changed everywhere.
 *
 * The scale is deliberately uniform above [card] (+4, then +8) so it stays predictable at any
 * density and a larger screen can step the whole ramp up without breaking relationships.
 */
object NyxRadius {
  /** The 6dp priority dot. Rendered at 3dp so the dot itself is a circle. */
  val dot = 3.dp

  /** Heatmap cells, chart bar caps, and other dense data marks. */
  val cell = 6.dp

  /** Badges, small rows, and anything that reads as a "tag" rather than a "panel". */
  val chip = 10.dp

  /** Standalone icon wells, widget shortcut buttons, segmented controls. */
  val control = 12.dp

  /** The anchor of the whole system: [NyxSurfaceCard] and every content card. */
  val card = 14.dp

  /** Modal bottom sheet top corners, expanded panels. */
  val sheet = 20.dp

  /** Dialogs and the widget configuration preview card. */
  val dialog = 26.dp

  /** Hero surfaces: the focus timer card, empty-state art wells. */
  val hero = 28.dp
}

/**
 * The Material shape contract, expressed in [NyxRadius] terms.
 *
 * `extraSmall` is unused by Material 3 components but kept meaningful; `small` drives chips,
 * `medium` drives cards, `large` drives sheets and `extraLarge` drives large containers.
 */
val NyxShapes = Shapes(
  extraSmall = RoundedCornerShape(8.dp),
  small = RoundedCornerShape(NyxRadius.control),
  medium = RoundedCornerShape(NyxRadius.card),
  large = RoundedCornerShape(NyxRadius.sheet),
  extraLarge = RoundedCornerShape(NyxRadius.hero)
)

/** Chips, pills, nav indicators, calendar day cells: fully rounded on the short axis. */
val pillShape: Shape = CircleShape

/**
 * Radius for a surface that sits *inside* another surface.
 *
 * Two rounded rectangles only read as nested when their curves turn concentric: the inner
 * corner must be tighter than the outer one by exactly the inset, or the two arcs visibly
 * fight and the inner element looks pasted on rather than inlaid. The result is clamped to at
 * least 2dp so a deep inset flattens the corner instead of inverting it.
 *
 * Use this for surfaces that genuinely nest — a widget row inside a widget, a media tile
 * filling the edge of a card. For a small standalone element (an icon well, a badge) prefer
 * the fixed [NyxRadius.control] or [NyxRadius.chip]: those are separate objects, not inlays.
 */
fun concentricRadius(outer: Dp, inset: Dp): Dp = (outer - inset).coerceAtLeast(2.dp)

/** [concentricRadius] as a [Shape], for the common `clip`/`background` case. */
fun nestedShape(outer: Dp, inset: Dp): Shape = RoundedCornerShape(concentricRadius(outer, inset))

/**
 * A rectangle whose corners curve continuously instead of switching abruptly from straight to
 * circular.
 *
 * At [NyxRadius.card] the difference from [RoundedCornerShape] is invisible; at [NyxRadius.hero]
 * it is the difference between a box and a piece of paper. That is exactly why it is reserved for
 * the one or two surfaces per screen that anchor the layout — the cost is a generic path clip,
 * which should not be paid on every row of a `LazyColumn`.
 *
 * Built on `androidx.graphics.shapes`, the same engine behind Material's shape library. The
 * polygon is constructed inside [createOutline] because a corner radius only becomes meaningful
 * once the pixel size is known.
 */
private class SmoothedCornerShape(
  private val radius: Dp,
  private val smoothing: Float
) : Shape {

  override fun createOutline(
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density
  ): Outline {
    val shortestSide = size.minDimension
    if (shortestSide <= 0f) return Outline.Rectangle(size.toRect())

    // The polygon lives in a 2x2 box spanning -1..1, so a pixel radius maps onto it as
    // radius * (2 / shortestSide).
    val pxRadius = with(density) { radius.toPx() }.coerceAtMost(shortestSide / 2f)
    val polygon = RoundedPolygon.rectangle(
      width = 2f,
      height = 2f,
      rounding = CornerRounding(pxRadius * (2f / shortestSide), smoothing)
    )

    val path = polygon.toPath().asComposePath()
    val matrix = Matrix().apply {
      // Compose's Matrix post-multiplies, so translate must come first to be applied last.
      translate(size.width / 2f, size.height / 2f)
      scale(size.width / 2f, size.height / 2f)
    }
    path.transform(matrix)
    return Outline.Generic(path)
  }
}

/** [SmoothedCornerShape] as a remembered [Shape]. */
@Composable
fun rememberPaperShape(
  radius: Dp = NyxRadius.hero,
  smoothing: Float = 0.45f
): Shape = remember(radius, smoothing) { SmoothedCornerShape(radius, smoothing) }
