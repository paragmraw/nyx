package com.nyx.feature.focus.ambient

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Devices
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.NyxTheme
import com.nyx.core.designsystem.theme.rememberPaperShape
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode

/**
 * Proof sheet for the Focus ambient layer in each session mood and both themes.
 *
 * The frame mirrors the hero timer card the layer actually lives in: same paper shape, same card
 * fill, same 296dp stage. The layer is animated at runtime; a preview shows the static snapshot
 * frame it renders under reduced motion.
 */

@Composable
private fun AmbientPreviewFrame(session: AmbientSession) {
  NyxSurfaceCard(
    modifier = Modifier.fillMaxWidth().height(296.dp),
    shape = rememberPaperShape(NyxRadius.hero),
    contentPadding = PaddingValues(0.dp)
  ) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      FocusAmbientLayer(session = session, modifier = Modifier.matchParentSize())
    }
  }
}

@Composable
private fun AmbientPreviewScaffold(
  session: AmbientSession,
  themeMode: AppThemeMode,
  accent: AccentPalette = AccentPalette.AMBER
) {
  NyxTheme(themeMode = themeMode, accentPalette = accent) {
    Surface(color = MaterialTheme.colorScheme.background) {
      Box(modifier = Modifier.padding(16.dp)) {
        AmbientPreviewFrame(session)
      }
    }
  }
}

@Preview(name = "Ambient · Running (Dark)", device = Devices.PIXEL_7, showBackground = true)
@Composable
private fun FocusAmbientRunningDarkPreview() {
  AmbientPreviewScaffold(
    session = AmbientSession(AmbientMood.RUNNING, progress = 0.6f, energy = 0.9f, flow = 1.18f),
    themeMode = AppThemeMode.DARK
  )
}

@Preview(name = "Ambient · Running (Light)", device = Devices.PIXEL_7, showBackground = true)
@Composable
private fun FocusAmbientRunningLightPreview() {
  AmbientPreviewScaffold(
    session = AmbientSession(AmbientMood.RUNNING, progress = 0.6f, energy = 0.9f, flow = 1.18f),
    themeMode = AppThemeMode.LIGHT
  )
}

@Preview(name = "Ambient · Break (Dark)", device = Devices.PIXEL_7, showBackground = true)
@Composable
private fun FocusAmbientBreakDarkPreview() {
  AmbientPreviewScaffold(
    session = AmbientSession(AmbientMood.BREAK, progress = 0.4f, energy = 0.55f, flow = 0.6f),
    themeMode = AppThemeMode.DARK
  )
}

@Preview(name = "Ambient · Paused (Dark)", device = Devices.PIXEL_7, showBackground = true)
@Composable
private fun FocusAmbientPausedDarkPreview() {
  AmbientPreviewScaffold(
    session = AmbientSession(AmbientMood.PAUSED, progress = 0.4f, energy = 0.18f, flow = 0.08f),
    themeMode = AppThemeMode.DARK
  )
}

@Preview(name = "Ambient · Idle (Garnet, Dark)", device = Devices.PIXEL_7, showBackground = true)
@Composable
private fun FocusAmbientIdleGarnetPreview() {
  AmbientPreviewScaffold(
    session = AmbientSession(AmbientMood.IDLE),
    themeMode = AppThemeMode.DARK,
    accent = AccentPalette.GARNET
  )
}
