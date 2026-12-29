package com.nyx

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxTheme
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.feature.focus.ambient.AmbientMood
import com.nyx.feature.focus.ambient.AmbientSession
import com.nyx.feature.focus.ambient.FocusAmbientLayer
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Smoke test for the Focus ambient layer's render pipeline.
 *
 * The JVM tests in `:feature:focus` cover the simulation maths; this exercises the Canvas side —
 * instanced sparks, the Verlet halo path, the bloom pass and the colour-grade layer — by stepping
 * real frames for every session mood in both themes, and checks that the decorative layer stays
 * invisible to accessibility.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1000dp")
class FocusAmbientLayerUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun `every mood renders in both themes and the layer exposes no semantics`() {
    var dark by mutableStateOf(true)
    var session by mutableStateOf(AmbientSession(AmbientMood.IDLE))
    composeRule.setContent {
      NyxTheme(themeMode = if (dark) AppThemeMode.DARK else AppThemeMode.LIGHT) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
          Box(modifier = Modifier.size(296.dp)) {
            FocusAmbientLayer(
              session = session,
              modifier = Modifier.matchParentSize()
            )
          }
        }
      }
    }
    composeRule.waitForIdle()

    // Step real frames instead of letting the clock auto-advance: this drives the animated branch
    // (scene.advance + both Canvas passes) rather than only the initial snapshot.
    composeRule.mainClock.autoAdvance = false
    for (themeDark in listOf(true, false)) {
      for (mood in AmbientMood.entries) {
        composeRule.runOnUiThread {
          dark = themeDark
          session = AmbientSession(
            mood = mood,
            progress = 0.5f,
            energy = if (mood == AmbientMood.RUNNING) 0.9f else 0.5f,
            flow = if (mood == AmbientMood.PAUSED) 0.08f else 1.1f
          )
        }
        repeat(4) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
      }
    }
    composeRule.mainClock.autoAdvance = true

    composeRule.onRoot().assertIsDisplayed()
    // The layer clears its own semantics, so nothing inside it is exposed to accessibility.
    composeRule
      .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
      .assertCountEquals(0)
    composeRule
      .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
      .assertCountEquals(0)
  }
}
