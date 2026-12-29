package com.nyx.feature.focus.ambient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Procedural instancing for the Focus ambient layer.
 *
 * One geometry (a four-point spark, owned by the renderer) is drawn [count] times. Nothing is
 * stored per instance except what a GPU would hold in an instance buffer — base angle, orbital
 * radius, angular speed, wobble, size, twinkle phase and palette slot — all derived from a hash of
 * the instance index. [sample] writes the per-frame transforms into reusable arrays, so sampling a
 * frame never allocates.
 *
 * Positions are offsets from the layer centre in units of the layer's *shortest* side, which keeps
 * the field circular on any aspect ratio. Instances orbit *outside* the dial so the timer digits
 * stay legible.
 */
class ProceduralInstanceField(
  val count: Int = 56,
  private val seed: Int = DEFAULT_SEED
) {
  private val baseAngle = FloatArray(count)
  private val orbitRadius = FloatArray(count)
  private val angularSpeed = FloatArray(count)
  private val wobbleRadius = FloatArray(count)
  private val wobbleSpeed = FloatArray(count)
  private val phase = FloatArray(count)
  private val baseSize = FloatArray(count)
  private val twinkleSpeed = FloatArray(count)
  private val depth = FloatArray(count)
  private val slot = IntArray(count)

  /** Per-frame transforms, in layer-short-side units. */
  val x = FloatArray(count)
  val y = FloatArray(count)
  val size = FloatArray(count)
  val alpha = FloatArray(count)
  val rotation = FloatArray(count)
  val paletteSlot = IntArray(count)

  init {
    for (i in 0 until count) {
      // Stratified around the circle so the field reads as a ring of sparks rather than uniform
      // noise, then jittered by the hash so no two instances line up.
      val stratum = (i + 0.5f) / count
      val jitter = (unit(i, 0) - 0.5f) * (TWO_PI / count) * 1.8f
      baseAngle[i] = stratum * TWO_PI + jitter
      // Radial band around the halo (0.43): everything orbits between ~0.385 and ~0.465 of the
      // short side, so the sparks sit in the gap between the dial and the vignette and the centre
      // stays clear for the timer digits.
      orbitRadius[i] = 0.385f + 0.08f * unit(i, 1)
      // Alternating direction at different speeds keeps the field from reading as one rigid spin.
      angularSpeed[i] = (0.25f + 0.75f * unit(i, 2)) * (if (i % 2 == 0) 1f else -1f)
      wobbleRadius[i] = 0.006f + 0.022f * unit(i, 3)
      wobbleSpeed[i] = 0.35f + 1.15f * unit(i, 4)
      phase[i] = unit(i, 5) * TWO_PI
      baseSize[i] = 0.0038f + 0.0058f * unit(i, 6)
      twinkleSpeed[i] = 0.7f + 2.2f * unit(i, 7)
      depth[i] = unit(i, 8)
      // Weighted palette: mostly the accent, with secondary and tertiary as accents.
      val roll = unit(i, 9)
      slot[i] = when {
        roll < 0.55f -> 0
        roll < 0.82f -> 1
        else -> 2
      }
    }
  }

  /**
   * Samples every instance at [time] seconds. [flow] scales angular motion (0 freezes the field)
   * and [energy] scales size and brightness. Writes only to the preallocated arrays.
   */
  fun sample(time: Float, flow: Float, energy: Float) {
    val f = flow.coerceAtLeast(0f)
    val e = energy.coerceIn(0f, 1f)
    for (i in 0 until count) {
      val angle = baseAngle[i] + angularSpeed[i] * f * time
      val radius = orbitRadius[i] + wobbleRadius[i] * sin(time * wobbleSpeed[i] + phase[i])
      x[i] = cos(angle) * radius
      y[i] = sin(angle) * radius
      val twinkle = 0.5f + 0.5f * sin(time * twinkleSpeed[i] + phase[i] * 1.7f)
      // Instances near the dial read as brighter; the far ones recede into the vignette.
      val proximity = 1f - (abs(radius - HALO_RADIUS) / 0.20f).coerceIn(0f, 1f)
      size[i] = baseSize[i] * (0.70f + 0.55f * e) * (0.80f + 0.40f * depth[i])
      alpha[i] = (0.18f + 0.72f * twinkle) *
        (0.35f + 0.65f * depth[i]) *
        (0.30f + 0.70f * e) *
        (0.40f + 0.60f * proximity)
      rotation[i] = angle + phase[i]
      paletteSlot[i] = slot[i]
    }
  }

  private fun unit(index: Int, channel: Int): Float = AmbientHash.unit(seed, index, channel)

  companion object {
    const val DEFAULT_SEED = 0x4E5958 // "NYX"
    const val HALO_RADIUS = 0.43f
    private const val TWO_PI = (2.0 * PI).toFloat()
  }
}
