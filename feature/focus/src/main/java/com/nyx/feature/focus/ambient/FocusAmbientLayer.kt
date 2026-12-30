package com.nyx.feature.focus.ambient

import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.designsystem.theme.rememberReducedMotion
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * The colours the ambient layer is allowed to use, resolved from the active theme.
 *
 * The layer never invents a colour: sparks and beads cycle through the theme's accent ramp, and the
 * vignette (drawn from the live card fill in [FocusAmbientLayer]) fades into whichever surface the
 * layer is sitting on.
 */
@Immutable
data class AmbientPalette(
  val primary: Color,
  val secondary: Color,
  val tertiary: Color,
  val isDark: Boolean
) {
  /**
   * Emissive light adds in dark theme and composites in light theme. `Plus` on white paper just
   * clips to white, so light mode leans on alpha instead.
   */
  val blendMode: BlendMode get() = if (isDark) BlendMode.Plus else BlendMode.SrcOver
  val coreAlpha: Float get() = if (isDark) 1f else 0.80f
  val bloomAlpha: Float get() = if (isDark) 1f else 0.50f

  fun slotColor(slot: Int): Color = when (slot % 3) {
    0 -> primary
    1 -> secondary
    else -> tertiary
  }
}

@Composable
fun rememberAmbientPalette(): AmbientPalette {
  val scheme = MaterialTheme.colorScheme
  val semantic = LocalNyxColors.current
  // Keyed on the accent ramp and the theme polarity only — deliberately not on
  // `semantic.cardSurface`. In translucent mode that token changes on every step of the opacity
  // slider, so each step of a drag was rebuilding this palette and reallocating the three radial
  // Brushes derived from it, for a field whose spark colours had not changed at all. The card fill
  // the vignette fades into is read at draw time instead, where re-reading costs nothing.
  return remember(
    scheme.primary,
    scheme.secondary,
    scheme.tertiary,
    semantic.isDark
  ) {
    AmbientPalette(
      primary = scheme.primary,
      secondary = scheme.secondary,
      tertiary = scheme.tertiary,
      isDark = semantic.isDark
    )
  }
}

/**
 * An animated ambient layer for the Focus screen, drawn behind the timer dial.
 *
 * The layer is a small software render pipeline painted into one Compose `Canvas` stack:
 *
 * 1. **Procedural instancing** — [ProceduralInstanceField] drives dozens of sparks from one shared
 *    four-point geometry, each with its own transform, twinkle and palette slot.
 * 2. **Verlet physics** — [VerletHalo] simulates a closed elastic rope around the dial and the
 *    renderer traces a smoothed path through its nodes.
 * 3. **Emissive bloom** — an additive glow pass is drawn underneath the core pass: soft radial
 *    brushes on every API level, plus a real blur layer on Android 12+.
 * 4. **Colour grading** — the finished layer is composited through the 4x5 colour matrix from
 *    [AmbientGrade.forMood], then a vignette fades it into the card it sits on.
 *
 * Everything is driven by [AmbientSession], so the motion carries information: idle drifts, running
 * charges and warms, pausing settles and desaturates, a break cools. When the user has asked the
 * system to remove animations the layer renders one static frame and never starts a frame loop —
 * and, since there is nothing to animate either, so does a session that has settled to a low-energy
 * state such as a paused timer.
 */
@Composable
fun FocusAmbientLayer(
  session: AmbientSession,
  modifier: Modifier = Modifier,
  palette: AmbientPalette = rememberAmbientPalette()
) {
  val reducedMotion = rememberReducedMotion()
  // A scene with no energy left to spend renders one static frame, exactly like reduced motion.
  // The frame loop exists to move the sparks and the rope; with the field at rest it was an
  // infinite 60fps `saveLayer` + 14dp-blur composite of a picture that never changes. The threshold
  // is a quarter rather than zero because [AmbientSession] floors at PAUSED's 0.18 — a literal
  // "approximately 0" of 0.0 would never be true.
  val staticScene = reducedMotion || session.energy <= STATIC_SCENE_ENERGY
  // Seeded with a snapshot so the very first frame (and a preview) has something to draw even
  // before the first animation frame arrives.
  val scene = remember { AmbientScene().also { it.snapshot(session) } }
  val frame = remember { mutableFloatStateOf(0f) }
  val currentSession by rememberUpdatedState(session)
  val grade = remember(session.mood, palette.isDark) { AmbientGrade.forMood(session.mood, palette.isDark) }
  val shapes = remember { AmbientShapes() }
  val brushes = remember(palette) { AmbientBrushes(palette) }
  val gradePaint = remember(grade) {
    Paint().apply { colorFilter = ColorFilter.colorMatrix(ColorMatrix(grade.toColorMatrix())) }
  }
  // The card fill the vignette fades into. Deliberately NOT part of the palette: in translucent
  // mode this token changes on every step of the opacity slider, and carrying it in the palette
  // made each step rebuild the palette and the three radial Brushes built from it.
  val cardSurface = LocalNyxColors.current.cardSurface

  LaunchedEffect(staticScene) {
    if (staticScene) {
      scene.snapshot(currentSession)
      frame.floatValue += 1f
      return@LaunchedEffect
    }
    var previousNanos = 0L
    while (true) {
      // withInfiniteAnimationFrameNanos is the frame clock that also respects Compose's
      // infinite-animation policy, so previews and tests can cancel the loop cleanly.
      withInfiniteAnimationFrameNanos { nanos ->
        if (previousNanos != 0L) {
          val dt = ((nanos - previousNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
          scene.advance(dt, currentSession)
          frame.floatValue += dt
        }
        previousNanos = nanos
      }
    }
  }

  // A static frame still reacts to the session, but only by re-rendering that one frame. This
  // effect is absent in the animated branch so a once-per-second timer tick never restarts it.
  if (staticScene) {
    LaunchedEffect(session) {
      scene.snapshot(session)
      frame.floatValue += 1f
    }
  }

  Box(
    modifier = modifier
      // Purely decorative: nothing here is announced or focusable.
      .clearAndSetSemantics { }
      .drawWithCache {
        val centre = Offset(size.width / 2f, size.height / 2f)
        // Both ends of the ramp use the card colour's own RGB, only alpha changes: `Color.Transparent`
        // is transparent black and interpolates through grey into a light card. The fill is read
        // here rather than kept in the palette so an opacity-slider step redraws this layer
        // instead of rebuilding the palette and its brushes.
        val cardFill = cardSurface
        val clearEdge = cardFill.copy(alpha = 0f)
        val vignette = Brush.radialGradient(
          0f to clearEdge,
          0.42f to clearEdge,
          1f to cardFill.copy(alpha = grade.vignette),
          center = centre,
          radius = min(size.width, size.height) * 0.58f
        )
        onDrawWithContent {
          val canvas = drawContext.canvas
          // Colour grade the whole ambient layer in one composite instead of grading each element.
          canvas.saveLayer(Rect(Offset.Zero, size), gradePaint)
          drawContent()
          canvas.restore()
          // The vignette sits outside the graded layer so its fade lands exactly on the card colour.
          drawRect(brush = vignette)
        }
      }
  ) {
    // Bloom pass: soft, additive, and blurred into a real glow where the platform supports it
    // (Modifier.blur is a no-op below Android 12, where the soft radial brushes carry the glow).
    Canvas(modifier = Modifier.matchParentSize().blur(14.dp)) {
      val clock = frame.floatValue
      drawBloomPass(scene, palette, brushes, clock)
    }
    // Emissive core pass: the instanced sparks, the Verlet rope and its charge comet.
    Canvas(modifier = Modifier.matchParentSize()) {
      val clock = frame.floatValue
      drawCorePass(scene, palette, shapes, brushes, clock)
    }
  }
}

/** Reusable geometry: the unit spark every instance draws and the path the rope is traced into. */
private class AmbientShapes {
  /** Four-point spark with concave sides, normalised to radius 1. */
  val spark: Path = Path().apply {
    moveTo(0f, -1f)
    quadraticTo(0.16f, -0.16f, 1f, 0f)
    quadraticTo(0.16f, 0.16f, 0f, 1f)
    quadraticTo(-0.16f, 0.16f, -1f, 0f)
    quadraticTo(-0.16f, -0.16f, 0f, -1f)
    close()
  }

  val halo: Path = Path()
}

/**
 * Soft radial brushes, one per palette slot. Built once per palette and reused at any radius by
 * scaling the canvas: the gradient is defined in a unit circle, so drawing it at radius `r` is a
 * scale transform rather than a new shader allocation per particle.
 */
private class AmbientBrushes(palette: AmbientPalette) {
  val slots: Array<Brush> = Array(3) { index ->
    val color = palette.slotColor(index)
    Brush.radialGradient(
      0f to color.copy(alpha = 1f),
      0.35f to color.copy(alpha = 0.55f),
      1f to color.copy(alpha = 0f),
      center = Offset.Zero,
      radius = 1f
    )
  }
}

/** Bright-pass + glow: everything emissive is drawn again, wider and dimmer, under the core pass. */
private fun DrawScope.drawBloomPass(
  scene: AmbientScene,
  palette: AmbientPalette,
  brushes: AmbientBrushes,
  clock: Float
) {
  val field = scene.field
  val halo = scene.halo
  val canvas = drawContext.canvas
  val minDim = min(size.width, size.height)
  val centre = Offset(size.width / 2f, size.height / 2f)
  val blend = palette.blendMode
  val breath = 0.92f + 0.08f * sin(clock * 0.9f)
  val glow = (0.25f + 0.75f * scene.energy) * breath * palette.bloomAlpha

  // Lamp: one big soft wash behind the dial, read from the shared primary brush.
  val washRadius = minDim * 0.62f
  canvas.save()
  canvas.translate(centre.x, centre.y)
  canvas.scale(washRadius, washRadius)
  drawCircle(brush = brushes.slots[0], radius = 1f, center = Offset.Zero, alpha = 0.08f * glow, blendMode = blend)
  canvas.restore()

  // Halo glow: soft primary-coloured blobs on every second node overlap into a smooth luminous
  // ring — a single colour so the glow does not break into coloured patches.
  val blobRadius = halo.radius * minDim * 0.22f
  var i = 0
  while (i < halo.nodeCount) {
    canvas.save()
    canvas.translate(centre.x + halo.x[i] * minDim, centre.y + halo.y[i] * minDim)
    canvas.scale(blobRadius, blobRadius)
    drawCircle(
      brush = brushes.slots[0],
      radius = 1f,
      center = Offset.Zero,
      alpha = 0.11f * glow,
      blendMode = blend
    )
    canvas.restore()
    i += 2
  }

  // Instanced sparks: each instance is one extra soft disc, scaled from its spark size.
  for (index in 0 until field.count) {
    val alpha = field.alpha[index] * glow
    if (alpha <= 0.01f) continue
    val px = centre.x + field.x[index] * minDim
    val py = centre.y + field.y[index] * minDim
    val radius = field.size[index] * minDim * 3.4f
    canvas.save()
    canvas.translate(px, py)
    canvas.scale(radius, radius)
    drawCircle(
      brush = brushes.slots[field.paletteSlot[index]],
      radius = 1f,
      center = Offset.Zero,
      alpha = alpha,
      blendMode = blend
    )
    canvas.restore()
  }
}

/** The sharp pass: rope, beads, charge comet and the instanced sparks themselves. */
private fun DrawScope.drawCorePass(
  scene: AmbientScene,
  palette: AmbientPalette,
  shapes: AmbientShapes,
  brushes: AmbientBrushes,
  clock: Float
) {
  val field = scene.field
  val halo = scene.halo
  val canvas = drawContext.canvas
  val minDim = min(size.width, size.height)
  val centre = Offset(size.width / 2f, size.height / 2f)
  val centreX = centre.x
  val centreY = centre.y
  val blend = palette.blendMode
  val core = palette.coreAlpha
  val breath = 0.92f + 0.08f * sin(clock * 0.9f)
  val energy = scene.energy

  // 1. Verlet halo: a smoothed closed path through the simulated nodes.
  buildHaloPath(halo, shapes.halo, centreX, centreY, minDim)
  drawPath(
    path = shapes.halo,
    color = palette.primary,
    alpha = (0.20f + 0.42f * energy) * core,
    style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round),
    blendMode = blend
  )

  // 2. Emissive beads riding the rope, cycling the accent ramp.
  val beadRadius = 1.4.dp.toPx() * (0.7f + 0.5f * energy)
  val beadAlpha = (0.30f + 0.70f * energy) * core * breath
  for (i in 0 until halo.nodeCount step 3) {
    drawCircle(
      color = palette.slotColor(i / 3),
      radius = beadRadius,
      center = Offset(centreX + halo.x[i] * minDim, centreY + halo.y[i] * minDim),
      alpha = beadAlpha,
      blendMode = blend
    )
  }

  // 3. Charge comet: only a session with real energy carries a comet around the rope, so a paused
  // or idle timer leaves the ring still. Its position is interpolated between nodes.
  val cometIntensity = ((energy - 0.45f) / 0.45f).coerceIn(0f, 1f)
  if (cometIntensity > 0.02f) {
    val travel = (scene.time * (0.35f + 0.5f * scene.flow)).mod(halo.nodeCount.toFloat())
    val from = travel.toInt().coerceIn(0, halo.nodeCount - 1)
    val to = (from + 1) % halo.nodeCount
    val fraction = travel - travel.toInt()
    val fromX = centreX + halo.x[from] * minDim
    val fromY = centreY + halo.y[from] * minDim
    val toX = centreX + halo.x[to] * minDim
    val toY = centreY + halo.y[to] * minDim
    val cometX = fromX + (toX - fromX) * fraction
    val cometY = fromY + (toY - fromY) * fraction
    val cometRadius = halo.radius * minDim * 0.12f
    canvas.save()
    canvas.translate(cometX, cometY)
    canvas.scale(cometRadius, cometRadius)
    drawCircle(
      brush = brushes.slots[0],
      radius = 1f,
      center = Offset.Zero,
      alpha = 0.80f * cometIntensity * core,
      blendMode = blend
    )
    canvas.restore()
    drawCircle(
      color = palette.primary,
      radius = beadRadius * 1.5f,
      center = Offset(cometX, cometY),
      alpha = cometIntensity * core,
      blendMode = blend
    )
  }

  // 4. Instanced sparks: one shared geometry, one transform per instance.
  for (index in 0 until field.count) {
    val alpha = field.alpha[index] * core
    if (alpha <= 0.01f) continue
    val px = centre.x + field.x[index] * minDim
    val py = centre.y + field.y[index] * minDim
    val radius = field.size[index] * minDim * 1.25f
    canvas.save()
    canvas.translate(px, py)
    canvas.rotate(field.rotation[index] * RAD_TO_DEG)
    canvas.scale(radius, radius)
    drawPath(
      path = shapes.spark,
      color = palette.slotColor(field.paletteSlot[index]),
      alpha = alpha,
      blendMode = blend
    )
    canvas.restore()
  }
}

/** Traces a smooth closed curve through the rope's nodes using midpoint quadratics. */
private fun buildHaloPath(
  halo: VerletHalo,
  path: Path,
  centreX: Float,
  centreY: Float,
  minDim: Float
) {
  val count = halo.nodeCount
  path.reset()
  var currentX = centreX + halo.x[0] * minDim
  var currentY = centreY + halo.y[0] * minDim
  val lastX = centreX + halo.x[count - 1] * minDim
  val lastY = centreY + halo.y[count - 1] * minDim
  path.moveTo((lastX + currentX) * 0.5f, (lastY + currentY) * 0.5f)
  for (i in 0 until count) {
    val next = if (i + 1 == count) 0 else i + 1
    val nextX = centreX + halo.x[next] * minDim
    val nextY = centreY + halo.y[next] * minDim
    path.quadraticTo(currentX, currentY, (currentX + nextX) * 0.5f, (currentY + nextY) * 0.5f)
    currentX = nextX
    currentY = nextY
  }
  path.close()
}

private const val RAD_TO_DEG = 180f / PI.toFloat()

/**
 * Below this emissive energy the ambient field has nothing to animate.
 *
 * [AmbientSession]'s mapping floors at PAUSED (0.18) and IDLE is 0.38, so a threshold of 0.0 —
 * literally "no energy" — would never be reached. At or under a quarter the layer renders one
 * still frame instead of holding an infinite frame loop (a `saveLayer` plus a 14dp blur, the most
 * expensive composite on the screen) open for a picture that is not changing.
 */
private const val STATIC_SCENE_ENERGY = 0.25f
