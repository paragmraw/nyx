package com.nyx.core.designsystem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Devices
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode

/**
 * Proof sheet for the curated accent families.
 *
 * Every role that carries the user's hue is printed in context — fill with its on-colour,
 * the container pair, the secondary and the tertiary — so a palette can be judged and
 * contrast-checked without walking the whole app.
 */
@Composable
private fun PaletteRow(palette: AccentPalette, scheme: ColorScheme) {
  Column(modifier = Modifier.fillMaxWidth()) {
    Text(
      text = palette.displayName,
      style = MaterialTheme.typography.titleSmall,
      color = scheme.onBackground
    )
    Spacer(Modifier.height(6.dp))
    // FlowRow, not Row: four unweighted chips at 200% text ran past 411dp and cut the last one off.
    FlowRow(
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      RoleChip("Primary", scheme.primary, scheme.onPrimary)
      RoleChip("Container", scheme.primaryContainer, scheme.onPrimaryContainer)
      RoleChip("Secondary", scheme.secondary, scheme.onSecondary)
      RoleChip("Tertiary", scheme.tertiary, scheme.onTertiary)
    }
    Spacer(Modifier.height(16.dp))
  }
}

@Composable
private fun RoleChip(label: String, background: Color, content: Color) {
  Column(
    modifier = Modifier
      .clip(RoundedCornerShape(NyxRadius.control))
      .background(background)
      .padding(horizontal = 12.dp, vertical = 10.dp)
  ) {
    // One line so every chip in a row is the same height — unequal heights made the contrast
    // comparison the sheet exists for unreliable.
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      color = content,
      maxLines = 1,
      softWrap = false
    )
    Text(text = "Aa", style = MaterialTheme.typography.titleMedium, color = content)
  }
}

@Composable
private fun ProofSheet(isDark: Boolean) {
  Column(
    modifier = Modifier
      .fillMaxWidth()
      // Five palettes overflow a phone at 200% text with no way to reach the last two.
      .verticalScroll(rememberScrollState())
      .padding(16.dp)
  ) {
    AccentPalette.entries.forEach { palette ->
      val rowScheme = if (isDark) nyxDarkColorScheme(palette) else nyxLightColorScheme(palette)
      PaletteRow(palette, rowScheme)
    }
  }
}

@Preview(name = "Curated palettes (Light)", device = Devices.PIXEL_9, showBackground = true)
@Preview(
  name = "Curated palettes (Light, 200% text)",
  device = Devices.PIXEL_9,
  fontScale = 2.0f,
  showBackground = true
)
@Composable
fun NyxPaletteProofLight() {
  NyxTheme(themeMode = AppThemeMode.LIGHT) {
    Surface(color = MaterialTheme.colorScheme.background) { ProofSheet(isDark = false) }
  }
}

@Preview(name = "Curated palettes (Dark)", device = Devices.PIXEL_9, showBackground = true)
@Preview(
  name = "Curated palettes (Dark, 200% text)",
  device = Devices.PIXEL_9,
  fontScale = 2.0f,
  showBackground = true
)
@Composable
fun NyxPaletteProofDark() {
  NyxTheme(themeMode = AppThemeMode.DARK) {
    Surface(color = MaterialTheme.colorScheme.background) { ProofSheet(isDark = true) }
  }
}
