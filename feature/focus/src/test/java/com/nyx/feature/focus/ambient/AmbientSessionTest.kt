package com.nyx.feature.focus.ambient

import com.nyx.core.domain.model.FocusMode
import com.nyx.feature.focus.LiveFocusState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientSessionTest {

  @Test
  fun `an idle timer maps to the idle mood`() {
    val session = LiveFocusState().toAmbientSession()
    assertEquals(AmbientMood.IDLE, session.mood)
    assertEquals(0f, session.progress, 0f)
    assertEquals(0.38f, session.energy, 1e-4f)
    assertEquals(0.42f, session.flow, 1e-4f)
  }

  @Test
  fun `a running pomodoro reports its progress fraction`() {
    val session = LiveFocusState(
      isRunning = true,
      mode = FocusMode.POMODORO,
      plannedSeconds = 1500,
      elapsedSeconds = 300
    ).toAmbientSession()
    assertEquals(AmbientMood.RUNNING, session.mood)
    assertEquals(0.2f, session.progress, 1e-4f)
    assertEquals(0.72f + 0.28f * 0.2f, session.energy, 1e-4f)
    assertEquals(0.85f + 0.55f * 0.2f, session.flow, 1e-4f)
  }

  @Test
  fun `a paused session holds its progress but drops its energy`() {
    val session = LiveFocusState(
      isRunning = true,
      isPaused = true,
      mode = FocusMode.POMODORO,
      plannedSeconds = 1500,
      elapsedSeconds = 800
    ).toAmbientSession()
    assertEquals(AmbientMood.PAUSED, session.mood)
    assertEquals(0.18f, session.energy, 1e-4f)
    assertEquals(0.08f, session.flow, 1e-4f)
    assertTrue(session.progress > 0.5f)
  }

  @Test
  fun `a break phase is distinguishable from work`() {
    val session = LiveFocusState(
      isRunning = true,
      isBreakPhase = true,
      mode = FocusMode.POMODORO,
      plannedSeconds = 300,
      elapsedSeconds = 60
    ).toAmbientSession()
    assertEquals(AmbientMood.BREAK, session.mood)
    assertEquals(0.55f, session.energy, 1e-4f)
    assertEquals(0.6f, session.flow, 1e-4f)
  }

  @Test
  fun `a stopwatch has no progress proportion`() {
    val session = LiveFocusState(
      isRunning = true,
      mode = FocusMode.STOPWATCH,
      plannedSeconds = 1500,
      elapsedSeconds = 900
    ).toAmbientSession()
    assertEquals(AmbientMood.RUNNING, session.mood)
    assertEquals(0f, session.progress, 0f)
  }

  @Test
  fun `progress clamps when a session runs into overtime`() {
    val session = LiveFocusState(
      isRunning = true,
      mode = FocusMode.POMODORO,
      plannedSeconds = 60,
      elapsedSeconds = 600
    ).toAmbientSession()
    assertEquals(1f, session.progress, 0f)
    assertTrue(session.energy <= 1f)
  }

  @Test
  fun `energy and flow rise with progress while running`() {
    val early = LiveFocusState(
      isRunning = true,
      plannedSeconds = 1500,
      elapsedSeconds = 10
    ).toAmbientSession()
    val late = LiveFocusState(
      isRunning = true,
      plannedSeconds = 1500,
      elapsedSeconds = 1400
    ).toAmbientSession()
    assertTrue(late.energy > early.energy)
    assertTrue(late.flow > early.flow)
  }
}
