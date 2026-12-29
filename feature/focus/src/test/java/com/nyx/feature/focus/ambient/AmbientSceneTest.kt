package com.nyx.feature.focus.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AmbientSceneTest {

  private val running = AmbientSession(
    mood = AmbientMood.RUNNING,
    progress = 0.5f,
    energy = 1f,
    flow = 1.2f
  )

  @Test
  fun `zero or negative dt does not advance the scene`() {
    val scene = AmbientScene()
    scene.advance(0f, running)
    assertEquals(0f, scene.time, 0f)
    scene.advance(-1f, running)
    assertEquals(0f, scene.time, 0f)
    assertEquals(0.38f, scene.energy, 1e-5f)
  }

  @Test
  fun `advance eases towards the session targets instead of snapping`() {
    val scene = AmbientScene()
    scene.advance(1f / 60f, running)
    assertTrue(scene.energy > 0.38f)
    assertTrue(scene.energy < running.energy)
    assertTrue(scene.flow < running.flow)

    repeat(360) { scene.advance(1f / 60f, running) }
    assertEquals(running.energy, scene.energy, 0.01f)
    assertEquals(running.flow, scene.flow, 0.01f)
  }

  @Test
  fun `a huge frame is clamped and leaves the simulation finite`() {
    val scene = AmbientScene()
    scene.advance(5f, running)
    assertTrue(scene.time <= 0.05f + 1e-5f)
    for (i in 0 until scene.field.count) {
      assertTrue(scene.field.x[i].isFinite())
      assertTrue(scene.field.y[i].isFinite())
    }
    for (i in 0 until scene.halo.nodeCount) {
      assertTrue(scene.halo.x[i].isFinite())
      assertTrue(scene.halo.y[i].isFinite())
    }
  }

  @Test
  fun `snapshot snaps to the target state and warms up an organic halo`() {
    val session = AmbientSession(mood = AmbientMood.PAUSED, progress = 0.4f, energy = 0.18f, flow = 0.08f)
    val scene = AmbientScene()
    repeat(120) { scene.advance(1f / 60f, running) }
    scene.snapshot(session)
    assertEquals(session.energy, scene.energy, 1e-5f)
    assertEquals(session.flow, scene.flow, 1e-5f)
    val mean = scene.halo.meanRadius()
    assertTrue("halo warmed up but still on the dial: $mean", abs(mean - scene.halo.radius) < 0.10f * scene.halo.radius)
    assertTrue(scene.halo.maxNeighbourLengthError() < 0.15f * scene.halo.restLength)
    // The warm-up must actually deform the rope, otherwise reduced motion shows a perfect circle.
    val perfectlyCircular = (0 until scene.halo.nodeCount).all {
      abs(scene.halo.x[it] * scene.halo.x[it] + scene.halo.y[it] * scene.halo.y[it] - scene.halo.radius * scene.halo.radius) < 1e-6f
    }
    assertTrue("warm-up should produce an organic silhouette", !perfectlyCircular)
    val brightness = (0 until scene.field.count).sumOf { scene.field.alpha[it].toDouble() }
    assertTrue("snapshot must sample the field", brightness > 0.0)
  }

  @Test
  fun `a repeated snapshot at the same mood skips the warm-up`() {
    val scene = AmbientScene()
    val early = AmbientSession(AmbientMood.RUNNING, progress = 0.2f, energy = 0.76f, flow = 0.96f)
    scene.snapshot(early)
    val haloBefore = scene.halo.x.copyOf()
    val later = AmbientSession(AmbientMood.RUNNING, progress = 0.8f, energy = 0.94f, flow = 1.29f)
    scene.snapshot(later)
    for (i in 0 until scene.halo.nodeCount) {
      assertEquals(haloBefore[i], scene.halo.x[i], 0f)
    }
    assertEquals(later.energy, scene.energy, 1e-5f)
    assertEquals(later.flow, scene.flow, 1e-5f)
  }

  @Test
  fun `snapshot clamps an out-of-range session`() {
    val scene = AmbientScene()
    scene.snapshot(AmbientSession(AmbientMood.RUNNING, energy = 2f, flow = -1f))
    assertEquals(1f, scene.energy, 1e-5f)
    assertEquals(0f, scene.flow, 1e-5f)
    for (i in 0 until scene.field.count) {
      assertTrue(scene.field.alpha[i] in 0f..1f)
    }
  }

  @Test
  fun `snapshot is deterministic for the same session`() {
    val session = AmbientSession(mood = AmbientMood.RUNNING, progress = 0.6f, energy = 0.9f, flow = 1.18f)
    val a = AmbientScene().apply { snapshot(session) }
    val b = AmbientScene().apply { repeat(90) { advance(1f / 60f, session) }; snapshot(session) }
    for (i in 0 until a.halo.nodeCount) {
      assertEquals(a.halo.x[i], b.halo.x[i], 1e-6f)
      assertEquals(a.halo.y[i], b.halo.y[i], 1e-6f)
    }
    for (i in 0 until a.field.count) {
      assertEquals(a.field.x[i], b.field.x[i], 1e-6f)
      assertEquals(a.field.alpha[i], b.field.alpha[i], 1e-6f)
    }
  }
}
