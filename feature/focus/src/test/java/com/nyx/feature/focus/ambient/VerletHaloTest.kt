package com.nyx.feature.focus.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

class VerletHaloTest {

  @Test
  fun `starts as a regular ring at the target radius`() {
    val halo = VerletHalo()
    assertEquals(halo.radius, halo.meanRadius(), 1e-4f)
    assertEquals(2f * PI.toFloat() * halo.radius / halo.nodeCount, halo.restLength, 1e-6f)
    assertTrue(halo.maxNeighbourLengthError() < 0.05f * halo.restLength)
  }

  @Test
  fun `turbulence deforms the ring while its perimeter holds`() {
    val halo = VerletHalo()
    repeat(180) { frame ->
      halo.step(dt = 1f / 60f, time = frame / 60f, flow = 1.2f, energy = 1f)
    }
    val radii = FloatArray(halo.nodeCount) { sqrt(halo.x[it] * halo.x[it] + halo.y[it] * halo.y[it]) }
    val spread = radii.max() - radii.min()
    assertTrue("ring should visibly deform, spread=$spread", spread > 0.02f * halo.radius)
    assertTrue("deformation should stay bounded, spread=$spread", spread < 0.40f * halo.radius)
    assertTrue(abs(halo.meanRadius() - halo.radius) < 0.08f * halo.radius)
    assertTrue(halo.maxNeighbourLengthError() < 0.15f * halo.restLength)
  }

  @Test
  fun `distance constraints hold while the ring swirls at full energy`() {
    val halo = VerletHalo()
    repeat(240) { frame ->
      halo.step(dt = 1f / 60f, time = frame / 60f, flow = 1.4f, energy = 1f)
    }
    for (i in 0 until halo.nodeCount) {
      assertTrue(halo.x[i].isFinite())
      assertTrue(halo.y[i].isFinite())
    }
    val mean = halo.meanRadius()
    assertTrue("mean radius $mean should stay near ${halo.radius}", abs(mean - halo.radius) < 0.15f * halo.radius)
    val error = halo.maxNeighbourLengthError()
    assertTrue("neighbour error $error vs rest ${halo.restLength}", error < 0.15f * halo.restLength)
  }

  @Test
  fun `pausing lets the halo settle back onto the target circle`() {
    val halo = VerletHalo()
    repeat(120) { frame ->
      halo.step(dt = 1f / 60f, time = frame / 60f, flow = 1.4f, energy = 1f)
    }
    val excited = halo.meanRadius()
    repeat(240) { frame ->
      halo.step(dt = 1f / 60f, time = 10f + frame / 60f, flow = 0.08f, energy = 0.18f)
    }
    val settled = halo.meanRadius()
    assertTrue(
      "settled $settled should be closer to target than excited $excited",
      abs(settled - halo.radius) <= abs(excited - halo.radius) + 1e-3f
    )
    assertTrue(abs(settled - halo.radius) < 0.10f * halo.radius)
    assertTrue(halo.maxNeighbourLengthError() < 0.15f * halo.restLength)
  }

  @Test
  fun `a very long frame is clamped and stays finite`() {
    val halo = VerletHalo()
    halo.step(dt = 10f, time = 3f, flow = 1.4f, energy = 1f)
    for (i in 0 until halo.nodeCount) {
      assertTrue(halo.x[i].isFinite())
      assertTrue(halo.y[i].isFinite())
      val distance = sqrt(halo.x[i] * halo.x[i] + halo.y[i] * halo.y[i])
      assertTrue("node $i inside layer", distance < halo.radius * 2.5f)
    }
    assertTrue(halo.meanRadius().isFinite())
  }

  @Test
  fun `settling is independent of frame rate`() {
    // Two simulated seconds of the same session at 30 Hz and at 120 Hz must end up in the same
    // place: damping is time-based, not per-substep.
    val slow = VerletHalo()
    repeat(60) { frame -> slow.step(dt = 1f / 30f, time = frame / 30f, flow = 1f, energy = 0.8f) }
    val fast = VerletHalo()
    repeat(240) { frame -> fast.step(dt = 1f / 120f, time = frame / 120f, flow = 1f, energy = 0.8f) }
    assertEquals(slow.meanRadius(), fast.meanRadius(), 0.02f * slow.radius)
    val slowRadii = FloatArray(slow.nodeCount) { sqrt(slow.x[it] * slow.x[it] + slow.y[it] * slow.y[it]) }
    val fastRadii = FloatArray(fast.nodeCount) { sqrt(fast.x[it] * fast.x[it] + fast.y[it] * fast.y[it]) }
    val slowSpread = slowRadii.max() - slowRadii.min()
    val fastSpread = fastRadii.max() - fastRadii.min()
    assertEquals(slowSpread, fastSpread, 0.04f * slow.radius)
  }

  @Test
  fun `zero or negative dt does not move the ring`() {
    val halo = VerletHalo()
    val before = halo.x.copyOf()
    halo.step(dt = 0f, time = 1f, flow = 1f, energy = 1f)
    halo.step(dt = -0.5f, time = 1f, flow = 1f, energy = 1f)
    for (i in 0 until halo.nodeCount) {
      assertEquals(before[i], halo.x[i], 0f)
    }
  }

  @Test
  fun `resetShape returns every node to the target circle`() {
    val halo = VerletHalo()
    repeat(120) { frame ->
      halo.step(dt = 1f / 60f, time = frame / 60f, flow = 1.4f, energy = 1f)
    }
    halo.resetShape()
    assertEquals(halo.radius, halo.meanRadius(), 1e-4f)
    assertTrue(halo.maxNeighbourLengthError() < 0.05f * halo.restLength)
  }
}
