package com.nyx.feature.focus.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientGradeTest {

  @Test
  fun `a neutral grade is the identity matrix`() {
    val m = AmbientGrade().toColorMatrix()
    val identity = floatArrayOf(
      1f, 0f, 0f, 0f, 0f,
      0f, 1f, 0f, 0f, 0f,
      0f, 0f, 1f, 0f, 0f,
      0f, 0f, 0f, 1f, 0f
    )
    assertEquals(identity.size, m.size)
    for (i in m.indices) assertEquals("index $i", identity[i], m[i], 1e-6f)
  }

  @Test
  fun `zero saturation collapses every channel to luma`() {
    val grade = AmbientGrade(saturation = 0f)
    val r = grade.grade(0.8f, 0.2f, 0.1f)
    val expected = 0.2126f * 0.8f + 0.7152f * 0.2f + 0.0722f * 0.1f
    assertEquals(expected, r[0], 1e-4f)
    assertEquals(r[0], r[1], 1e-4f)
    assertEquals(r[0], r[2], 1e-4f)
  }

  @Test
  fun `exposure doubles the channel gains`() {
    val m = AmbientGrade(exposure = 2f).toColorMatrix()
    assertEquals(2f, m[0], 1e-5f)
    assertEquals(2f, m[6], 1e-5f)
    assertEquals(2f, m[12], 1e-5f)
    assertEquals(0f, m[4], 1e-5f)
  }

  @Test
  fun `contrast scales gains and biases around mid grey`() {
    val m = AmbientGrade(contrast = 2f).toColorMatrix()
    assertEquals(2f, m[0], 1e-5f)
    assertEquals(-127.5f, m[4], 1e-3f)
  }

  @Test
  fun `lift adds a pedestal in 0 to 255 units`() {
    val m = AmbientGrade(lift = 0.1f).toColorMatrix()
    assertEquals(25.5f, m[4], 1e-3f)
    assertEquals(25.5f, m[9], 1e-3f)
    assertEquals(25.5f, m[14], 1e-3f)
  }

  @Test
  fun `warm temperature lifts red and drops blue`() {
    val m = AmbientGrade(temperature = 1f).toColorMatrix()
    assertEquals(1.16f, m[0], 1e-4f)
    assertEquals(1f, m[6], 1e-4f)
    assertEquals(0.84f, m[12], 1e-4f)
  }

  @Test
  fun `cool temperature does the opposite`() {
    val m = AmbientGrade(temperature = -1f).toColorMatrix()
    assertEquals(0.84f, m[0], 1e-4f)
    assertEquals(1.16f, m[12], 1e-4f)
  }

  @Test
  fun `hot grade produces the hand-computed colour triple`() {
    // Guards the matrix row order, channel gains and 0..255 bias against a self-referential test.
    val out = AmbientGrade(
      exposure = 1.4f,
      contrast = 1.2f,
      saturation = 0.7f,
      lift = 0.02f,
      temperature = 0.5f
    ).grade(0.3f, 0.6f, 0.9f)
    assertEquals(0.6047f, out[0], 2e-3f)
    assertEquals(0.9068f, out[1], 2e-3f)
    assertEquals(1f, out[2], 2e-3f)
  }

  @Test
  fun `kotlin grade matches the colour matrix and clamps`() {
    val grade = AmbientGrade(exposure = 1.4f, contrast = 1.2f, saturation = 0.7f, lift = 0.02f, temperature = 0.5f)
    val m = grade.toColorMatrix()
    val r = 0.3f
    val g = 0.6f
    val b = 0.9f
    val out = grade.grade(r, g, b)
    assertEquals((m[0] * r + m[1] * g + m[2] * b + m[4] / 255f).coerceIn(0f, 1f), out[0], 1e-4f)
    assertEquals((m[5] * r + m[6] * g + m[7] * b + m[9] / 255f).coerceIn(0f, 1f), out[1], 1e-4f)
    assertEquals((m[10] * r + m[11] * g + m[12] * b + m[14] / 255f).coerceIn(0f, 1f), out[2], 1e-4f)
    val blown = grade.grade(1f, 1f, 1f)
    for (channel in blown) assertTrue(channel in 0f..1f)
  }

  @Test
  fun `every mood has a distinct grade`() {
    val matrices = AmbientMood.entries.map { AmbientGrade.forMood(it, isDark = true).toColorMatrix().toList() }
    assertEquals(matrices.size, matrices.distinct().size)
  }

  @Test
  fun `running is more saturated than paused`() {
    val running = AmbientGrade.forMood(AmbientMood.RUNNING, isDark = true)
    val paused = AmbientGrade.forMood(AmbientMood.PAUSED, isDark = true)
    assertTrue(running.saturation > paused.saturation)
    assertTrue(running.exposure > paused.exposure)
    assertTrue(running.temperature > paused.temperature)
  }

  @Test
  fun `light theme uses a gentler grade than dark`() {
    for (mood in AmbientMood.entries) {
      val dark = AmbientGrade.forMood(mood, isDark = true)
      val light = AmbientGrade.forMood(mood, isDark = false)
      assertTrue(light.vignette < dark.vignette)
      assertTrue(light.saturation < dark.saturation)
      assertTrue(light.exposure < dark.exposure)
      assertNotEquals(dark, light)
    }
  }
}
