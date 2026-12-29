package com.nyx.feature.focus.ambient

import kotlin.math.exp

/**
 * Owns the ambient simulation: the instanced particle field and the Verlet halo, plus the smoothed
 * energy and flow that ease between session moods instead of snapping.
 *
 * Pure Kotlin — no Compose or Android types — so the whole animation can be stepped
 * deterministically in JVM tests.
 */
class AmbientScene(
  val field: ProceduralInstanceField = ProceduralInstanceField(),
  val halo: VerletHalo = VerletHalo()
) {
  var time: Float = 0f
    private set
  var energy: Float = 0.38f
    private set
  var flow: Float = 0.42f
    private set
  private var lastSnapshotMood: AmbientMood? = null

  /**
   * Advances the scene by [dt] seconds towards [session]. Energy and flow approach their targets
   * exponentially, so starting, pausing or finishing a session fades in over roughly half a second
   * instead of popping.
   */
  fun advance(dt: Float, session: AmbientSession) {
    val step = dt.coerceIn(0f, MAX_STEP)
    if (step <= 0f) return
    val blend = 1f - exp(-step * EASE_PER_SECOND)
    energy += (session.energy.coerceIn(0f, 1f) - energy) * blend
    flow += (session.flow.coerceAtLeast(0f) - flow) * blend
    time += step
    field.sample(time, flow, energy)
    halo.step(step, time, flow, energy)
  }

  /**
   * Snaps to the session's target state and renders one deterministic static frame, for reduced
   * motion where the layer must not start a frame loop.
   *
   * The halo is re-seeded and then warmed up for a second and a half so the still frame has the
   * same organic silhouette the running simulation has, instead of a perfect circle.
   */
  fun snapshot(session: AmbientSession) {
    energy = session.energy.coerceIn(0f, 1f)
    flow = session.flow.coerceAtLeast(0f)
    time = SNAPSHOT_TIME
    field.sample(time, flow, energy)
    // The warm-up only runs when the mood changes: a still frame at the same mood just needs the
    // fresh field sample, so a once-per-second timer tick does not re-solve the rope every tick.
    if (lastSnapshotMood != session.mood) {
      halo.resetShape()
      val dt = 1f / 60f
      for (frame in 0 until WARMUP_FRAMES) {
        halo.step(dt, time + frame * dt, flow, energy)
      }
      lastSnapshotMood = session.mood
    }
  }

  companion object {
    private const val MAX_STEP = 0.05f
    private const val EASE_PER_SECOND = 2.2f
    private const val SNAPSHOT_TIME = 9f
    private const val WARMUP_FRAMES = 120
  }
}
