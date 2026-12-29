package com.nyx.feature.focus.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ProceduralInstanceFieldTest {

  @Test
  fun `sampling is deterministic for the same inputs`() {
    val a = ProceduralInstanceField(count = 32, seed = 7)
    val b = ProceduralInstanceField(count = 32, seed = 7)
    a.sample(time = 4.25f, flow = 0.9f, energy = 0.8f)
    b.sample(time = 4.25f, flow = 0.9f, energy = 0.8f)
    for (i in 0 until a.count) {
      assertEquals(a.x[i], b.x[i], 0f)
      assertEquals(a.y[i], b.y[i], 0f)
      assertEquals(a.size[i], b.size[i], 0f)
      assertEquals(a.alpha[i], b.alpha[i], 0f)
      assertEquals(a.rotation[i], b.rotation[i], 0f)
      assertEquals(a.paletteSlot[i], b.paletteSlot[i])
    }
  }

  @Test
  fun `different seeds produce different fields`() {
    val a = ProceduralInstanceField(count = 16, seed = 1)
    val b = ProceduralInstanceField(count = 16, seed = 2)
    a.sample(time = 1f, flow = 1f, energy = 1f)
    b.sample(time = 1f, flow = 1f, energy = 1f)
    val anyDifferent = (0 until a.count).any { abs(a.x[it] - b.x[it]) > 1e-4f }
    assertTrue(anyDifferent)
  }

  @Test
  fun `transforms stay finite and inside the layer at every sampled time`() {
    val field = ProceduralInstanceField(count = 56)
    for (step in 0..400) {
      val time = step * 0.25f
      field.sample(time = time, flow = 1.4f, energy = 1f)
      for (i in 0 until field.count) {
        assertTrue("x finite", field.x[i].isFinite())
        assertTrue("y finite", field.y[i].isFinite())
        assertTrue("radius bounded", field.x[i] * field.x[i] + field.y[i] * field.y[i] <= 0.55f * 0.55f)
        assertTrue("size positive", field.size[i] > 0f && field.size[i] < 0.05f)
        assertTrue("alpha in range", field.alpha[i] in 0f..1f)
        assertTrue("slot in palette", field.paletteSlot[i] in 0..2)
      }
    }
  }

  @Test
  fun `flow freezes angular motion but not the twinkle`() {
    val field = ProceduralInstanceField(count = 24)
    field.sample(time = 0f, flow = 0f, energy = 1f)
    val startRotation = field.rotation.copyOf()
    val startX = field.x.copyOf()
    field.sample(time = 30f, flow = 0f, energy = 1f)
    for (i in 0 until field.count) {
      assertEquals(startRotation[i], field.rotation[i], 1e-5f)
      // Only the radial wobble (at most ~0.036 of the short side) may still move the instance.
      assertEquals(startX[i], field.x[i], 0.05f)
    }
    field.sample(time = 30f, flow = 1f, energy = 1f)
    val moved = (0 until field.count).any { abs(field.rotation[it] - startRotation[it]) > 1e-2f }
    assertTrue("positive flow must rotate instances", moved)
  }

  @Test
  fun `energy scales size and brightness`() {
    val low = ProceduralInstanceField(count = 40)
    low.sample(time = 2f, flow = 0.5f, energy = 0.15f)
    val lowSize = low.size.average()
    val lowAlpha = low.alpha.average()

    val high = ProceduralInstanceField(count = 40)
    high.sample(time = 2f, flow = 0.5f, energy = 1f)
    assertTrue(high.size.average() > lowSize)
    assertTrue(high.alpha.average() > lowAlpha)
  }

  @Test
  fun `an unseeded field is not trivially identical to a seeded one`() {
    val default = ProceduralInstanceField(count = 8)
    val other = ProceduralInstanceField(count = 8, seed = ProceduralInstanceField.DEFAULT_SEED + 1)
    default.sample(0f, 1f, 1f)
    other.sample(0f, 1f, 1f)
    assertNotEquals(default.x[0], other.x[0], 1e-6f)
  }
}
