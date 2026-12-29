package com.nyx.feature.focus.ambient

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Verlet-integrated elastic halo around the timer dial.
 *
 * A closed rope of [nodeCount] mass points. Each node is integrated with position-Verlet (its
 * previous position is its velocity), pulled back onto a target circle by a soft radial spring,
 * pushed around that circle by a tangential current, kicked by low-frequency turbulence, and then
 * settled by [solverIterations] passes of neighbour distance constraints. The constraints are what
 * make it read as one continuous elastic ring: the perimeter stays constant while the shape is
 * free to breathe and wobble.
 *
 * Everything is simulated in the layer's normalised space — offsets from the centre in units of
 * the layer's shortest side, the same units [ProceduralInstanceField] uses — so the physics is
 * identical at any size and density, and a preview or reduced-motion frame can be warmed up before
 * layout knows the pixel size. [radius] is the target radius in those units.
 */
class VerletHalo(
  val nodeCount: Int = 44,
  val solverIterations: Int = 6,
  val radius: Float = ProceduralInstanceField.HALO_RADIUS
) {
  val x = FloatArray(nodeCount)
  val y = FloatArray(nodeCount)
  private val previousX = FloatArray(nodeCount)
  private val previousY = FloatArray(nodeCount)

  /** Length of each neighbour constraint, in normalised units. */
  val restLength: Float = TWO_PI * radius / nodeCount

  init {
    resetShape()
  }

  /** Places every node on the target circle at rest. */
  fun resetShape() {
    for (i in 0 until nodeCount) {
      val angle = TWO_PI * i / nodeCount
      x[i] = cos(angle) * radius
      y[i] = sin(angle) * radius
      previousX[i] = x[i]
      previousY[i] = y[i]
    }
  }

  /**
   * Advances the simulation by [dt] seconds. Long frames are split into substeps so the spring and
   * the distance solver stay stable at any frame rate, and the step is clamped so a resumed frame
   * clock cannot explode the rope.
   */
  fun step(dt: Float, time: Float, flow: Float, energy: Float) {
    val clamped = dt.coerceIn(0f, MAX_FRAME)
    if (clamped <= 0f) return
    val substeps = ceil(clamped / MAX_SUBSTEP).toInt().coerceIn(1, MAX_SUBSTEPS)
    val h = clamped / substeps
    for (s in 0 until substeps) {
      integrate(h, time + h * s, flow, energy)
    }
  }

  private fun integrate(h: Float, time: Float, flow: Float, energy: Float) {
    val e = energy.coerceIn(0f, 1.5f)
    val f = flow.coerceAtLeast(0f)
    val tether = TETHER_STIFFNESS * (0.75f + 0.25f * e)
    val turbulence = TURBULENCE_BASE + TURBULENCE_ENERGY * e
    val current = CURRENT_BASE + CURRENT_FLOW * f
    // Time-based damping so the rope settles the same at 60, 90 or 120 Hz; a fixed per-substep
    // factor would make the dynamics depend on the display's refresh rate.
    val damping = exp(-DAMP_PER_SECOND * h)
    val hh = h * h

    for (i in 0 until nodeCount) {
      val velocityX = (x[i] - previousX[i]) * damping
      val velocityY = (y[i] - previousY[i]) * damping
      val distance = sqrt(x[i] * x[i] + y[i] * y[i]) + 1e-6f
      val normalX = x[i] / distance
      val normalY = y[i] / distance

      // Radial tether: a spring towards the target radius that keeps the ring from collapsing or
      // flying apart without pinning any node.
      var accelerationX = normalX * (radius - distance) * tether
      var accelerationY = normalY * (radius - distance) * tether

      // Tangential current: circles the ring, faster with the session's flow.
      accelerationX += -normalY * current
      accelerationY += normalX * current

      // Procedural turbulence: slow waves travelling around the ring so it breathes organically.
      val jitter = i * 0.71f
      accelerationX += sin(time * 1.63f + jitter) * turbulence
      accelerationY += cos(time * 1.31f + jitter * 1.37f) * turbulence

      val nextX = x[i] + velocityX + accelerationX * hh
      val nextY = y[i] + velocityY + accelerationY * hh
      previousX[i] = x[i]
      previousY[i] = y[i]
      x[i] = nextX
      y[i] = nextY
    }

    repeat(solverIterations) {
      // Distance constraints: keep every neighbour pair at the rest length (half the error each).
      for (i in 0 until nodeCount) {
        val j = if (i + 1 == nodeCount) 0 else i + 1
        val dx = x[j] - x[i]
        val dy = y[j] - y[i]
        val distance = sqrt(dx * dx + dy * dy)
        if (distance < 1e-6f) continue
        val error = (distance - restLength) / distance * 0.5f
        x[i] += dx * error
        y[i] += dy * error
        x[j] -= dx * error
        y[j] -= dy * error
      }
      // Shape matching, global only: correct the ring's centroid and mean radius. Correcting every
      // node individually would hold the circle rigid and erase the turbulence; correcting these
      // two global quantities keeps the ring centred and on-scale while leaving its lobes free.
      var sumX = 0f
      var sumY = 0f
      for (i in 0 until nodeCount) {
        sumX += x[i]
        sumY += y[i]
      }
      val centroidX = sumX / nodeCount
      val centroidY = sumY / nodeCount
      var sumRadius = 0f
      for (i in 0 until nodeCount) {
        val offsetX = x[i] - centroidX
        val offsetY = y[i] - centroidY
        sumRadius += sqrt(offsetX * offsetX + offsetY * offsetY)
      }
      val meanRadius = sumRadius / nodeCount + 1e-6f
      val scale = 1f + (radius / meanRadius - 1f) * SHAPE_MATCH
      for (i in 0 until nodeCount) {
        x[i] = (x[i] - centroidX) * scale
        y[i] = (y[i] - centroidY) * scale
      }
    }
  }

  /** Mean node distance from the centre; used by tests to assert the ring holds its radius. */
  fun meanRadius(): Float {
    var sum = 0f
    for (i in 0 until nodeCount) {
      sum += sqrt(x[i] * x[i] + y[i] * y[i])
    }
    return sum / nodeCount
  }

  /** Largest absolute deviation of a neighbour distance from [restLength]; used by tests. */
  fun maxNeighbourLengthError(): Float {
    var worst = 0f
    for (i in 0 until nodeCount) {
      val j = if (i + 1 == nodeCount) 0 else i + 1
      val dx = x[j] - x[i]
      val dy = y[j] - y[i]
      val distance = sqrt(dx * dx + dy * dy)
      worst = maxOf(worst, abs(distance - restLength))
    }
    return worst
  }

  companion object {
    private const val TWO_PI = (2.0 * PI).toFloat()
    private const val MAX_FRAME = 0.05f
    private const val MAX_SUBSTEP = 0.012f
    private const val MAX_SUBSTEPS = 8
    private const val DAMP_PER_SECOND = 12.6f
    private const val TETHER_STIFFNESS = 5.0f
    private const val SHAPE_MATCH = 0.10f
    // Calibrated so turbulence displaces the ring by roughly 6-12% of its radius at full energy.
    private const val TURBULENCE_BASE = 0.05f
    private const val TURBULENCE_ENERGY = 0.12f
    // Calibrated so the ring completes a revolution in ~37s at full flow and ~64s at idle.
    private const val CURRENT_BASE = 0.245f
    private const val CURRENT_FLOW = 0.595f
  }
}
