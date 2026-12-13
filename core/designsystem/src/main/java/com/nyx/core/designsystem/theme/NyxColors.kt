package com.nyx.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.nyx.core.domain.model.AccentPalette

/**
 * Semantic colours that fall outside the Material colour scheme.
 *
 * The accent tokens are theme-aware on purpose: a single "red" cannot be legible on both a
 * white card and a near-black one. Each token therefore carries a darker variant for light
 * theme and a lighter variant for dark theme, so that it can be used for both fills and text.
 */
@Immutable
data class NyxSemanticColors(
  // Theme-aware accents (safe as text on [cardSurface]).
  val priorityHigh: Color = Color(0xFFB91C1C),
  val priorityMedium: Color = Color(0xFFB45309),
  val priorityLow: Color = Color(0xFF1D4ED8),
  val priorityNone: Color = Color(0xFF64748B),
  val quadrantUrgentImportant: Color = Color(0xFFB91C1C),
  val quadrantNotUrgentImportant: Color = Color(0xFFB45309),
  val quadrantUrgentUnimportant: Color = Color(0xFF1D4ED8),
  val quadrantNotUrgentUnimportant: Color = Color(0xFF047857),

  /** Fill of a content card. Opaque unless the user opts into translucent glass. */
  val cardSurface: Color = Color(0xFFFFFFFF),
  /** Hairline border that defines a card's edge. */
  val cardBorder: Color = Color(0xFFDCD8CC),
  /** Soft atmospheric wash drawn behind everything. Kept very low to avoid muddying text. */
  val ambientGlow: Color = Color(0x0DD97706),

  val isDark: Boolean = false,
  val isTranslucentEnabled: Boolean = false
)

val LocalNyxColors = staticCompositionLocalOf { NyxSemanticColors() }

/**
 * A complete accent family: every role that carries the user's hue, hand-tuned for both themes.
 *
 * Light and dark are separate values rather than an inversion — dark mode needs lighter, less
 * saturated fills or the accent glares against true black. Secondary and tertiary are per
 * palette too: a blue "calendar" label or a green habit heatmap that stayed fixed while the
 * accent changed was the one thing that made the older palettes feel bolted on.
 *
 * Tertiary stays in the green family across all palettes on purpose. It paints completed habits
 * and the activity heatmap, so it has to keep meaning "done" no matter which accent is chosen.
 */
private data class AccentRamp(
  val lightPrimary: Color,
  val lightOnPrimary: Color,
  val lightPrimaryContainer: Color,
  val lightOnPrimaryContainer: Color,
  val lightSecondary: Color,
  val lightOnSecondary: Color,
  val lightTertiary: Color,
  val lightOnTertiary: Color,
  val darkPrimary: Color,
  val darkOnPrimary: Color,
  val darkPrimaryContainer: Color,
  val darkOnPrimaryContainer: Color,
  val darkSecondary: Color,
  val darkOnSecondary: Color,
  val darkTertiary: Color,
  val darkOnTertiary: Color
)

private fun accentRampFor(palette: AccentPalette): AccentRamp = when (palette) {
  // Candlelight, the signature hue. Amber-800 keeps it above 4.5:1 as text on white.
  AccentPalette.AMBER -> AccentRamp(
    lightPrimary = Color(0xFF92400E),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFFEF3C7),
    lightOnPrimaryContainer = Color(0xFF451A03),
    lightSecondary = Color(0xFF145C74),
    lightOnSecondary = Color(0xFFFFFFFF),
    lightTertiary = Color(0xFF047857),
    lightOnTertiary = Color(0xFFFFFFFF),
    darkPrimary = Color(0xFFFBBF24),
    darkOnPrimary = Color(0xFF1C1003),
    darkPrimaryContainer = Color(0xFF5A2606),
    darkOnPrimaryContainer = Color(0xFFFEF3C7),
    darkSecondary = Color(0xFF56C9DD),
    darkOnSecondary = Color(0xFF06282E),
    darkTertiary = Color(0xFF34D399),
    darkOnTertiary = Color(0xFF022C22)
  )
  // Muted growth green: at home next to habits, streaks and the activity heatmap.
  AccentPalette.SAGE -> AccentRamp(
    lightPrimary = Color(0xFF4A6C51),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFDDE8DD),
    lightOnPrimaryContainer = Color(0xFF152A19),
    lightSecondary = Color(0xFF7A6350),
    lightOnSecondary = Color(0xFFFFFFFF),
    lightTertiary = Color(0xFF2F6B62),
    lightOnTertiary = Color(0xFFFFFFFF),
    darkPrimary = Color(0xFFA9CFB0),
    darkOnPrimary = Color(0xFF102412),
    darkPrimaryContainer = Color(0xFF37543C),
    darkOnPrimaryContainer = Color(0xFFDDE8DD),
    darkSecondary = Color(0xFFD9BCA3),
    darkOnSecondary = Color(0xFF2A1D12),
    darkTertiary = Color(0xFF8FCBAF),
    darkOnTertiary = Color(0xFF0C2417)
  )
  // Bright red. Pulled towards rose so it never lands on the app's error crimson (#B91C1C).
  AccentPalette.CRIMSON -> AccentRamp(
    lightPrimary = Color(0xFFBE123C),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFFFE4E6),
    lightOnPrimaryContainer = Color(0xFF4C0519),
    lightSecondary = Color(0xFF0F5F6B),
    lightOnSecondary = Color(0xFFFFFFFF),
    lightTertiary = Color(0xFF37623F),
    lightOnTertiary = Color(0xFFFFFFFF),
    darkPrimary = Color(0xFFFB7185),
    darkOnPrimary = Color(0xFF3B0615),
    darkPrimaryContainer = Color(0xFF8C1B3D),
    darkOnPrimaryContainer = Color(0xFFFFE4E6),
    darkSecondary = Color(0xFF5FCBD3),
    darkOnSecondary = Color(0xFF06292D),
    darkTertiary = Color(0xFF86C79A),
    darkOnTertiary = Color(0xFF0C2414)
  )
  // Deep wine red: the same family at a lower volume, for people who want warmth without alarm.
  AccentPalette.GARNET -> AccentRamp(
    lightPrimary = Color(0xFF7A1F2B),
    lightOnPrimary = Color(0xFFFDF4F4),
    lightPrimaryContainer = Color(0xFFF7DDDF),
    lightOnPrimaryContainer = Color(0xFF43101A),
    lightSecondary = Color(0xFF5A4A63),
    lightOnSecondary = Color(0xFFFFFFFF),
    lightTertiary = Color(0xFF3F6B45),
    lightOnTertiary = Color(0xFFFFFFFF),
    darkPrimary = Color(0xFFE7A0A8),
    darkOnPrimary = Color(0xFF3A0D14),
    darkPrimaryContainer = Color(0xFF6B1A26),
    darkOnPrimaryContainer = Color(0xFFF8DCDC),
    darkSecondary = Color(0xFFBEA9CE),
    darkOnSecondary = Color(0xFF241733),
    darkTertiary = Color(0xFF9CC5A3),
    darkOnTertiary = Color(0xFF102412)
  )
  // The night sky Nyx is named after.
  AccentPalette.COBALT -> AccentRamp(
    lightPrimary = Color(0xFF1D4ED8),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFDBEAFE),
    lightOnPrimaryContainer = Color(0xFF1E3A8A),
    lightSecondary = Color(0xFF0E7490),
    lightOnSecondary = Color(0xFFFFFFFF),
    lightTertiary = Color(0xFF2F6B57),
    lightOnTertiary = Color(0xFFFFFFFF),
    darkPrimary = Color(0xFF60A5FA),
    darkOnPrimary = Color(0xFF08203F),
    darkPrimaryContainer = Color(0xFF1E3A8A),
    darkOnPrimaryContainer = Color(0xFFDBEAFE),
    darkSecondary = Color(0xFF5FC8DC),
    darkOnSecondary = Color(0xFF062A31),
    darkTertiary = Color(0xFF8FCBA3),
    darkOnTertiary = Color(0xFF0C2417)
  )
}

fun nyxLightColorScheme(palette: AccentPalette): ColorScheme {
  val ramp = accentRampFor(palette)
  return lightColorScheme(
    primary = ramp.lightPrimary,
    onPrimary = ramp.lightOnPrimary,
    primaryContainer = ramp.lightPrimaryContainer,
    onPrimaryContainer = ramp.lightOnPrimaryContainer,
    // Secondary and tertiary come from the palette's own ramp. They used to be a fixed blue
    // and a fixed green, which meant a palette change left blue labels and a green heatmap
    // behind — the scheme never felt like one family.
    secondary = ramp.lightSecondary,
    onSecondary = ramp.lightOnSecondary,
    // Selection surfaces (chips, nav indicator) follow the accent, not a second hue.
    // Previously they were blue while the brand accent was amber, which read as unrelated.
    secondaryContainer = ramp.lightPrimaryContainer,
    onSecondaryContainer = ramp.lightOnPrimaryContainer,
    tertiary = ramp.lightTertiary,
    onTertiary = ramp.lightOnTertiary,
    tertiaryContainer = ramp.lightPrimaryContainer,
    onTertiaryContainer = ramp.lightOnPrimaryContainer,
    // Paper white. Cards stay pure white too and are separated by their hairline border and
    // a soft lift, which keeps the accent and the type as the only sources of colour.
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF15171B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF15171B),
    surfaceVariant = Color(0xFFECEBE6),
    onSurfaceVariant = Color(0xFF4C5058),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFAF7),
    surfaceContainer = Color(0xFFF4F3EF),
    surfaceContainerHigh = Color(0xFFECEBE6),
    surfaceContainerHighest = Color(0xFFE3E1DA),
    outline = Color(0xFFB3B1A8),
    outlineVariant = Color(0xFFE1DED4),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D)
  )
}

fun nyxDarkColorScheme(palette: AccentPalette): ColorScheme {
  val ramp = accentRampFor(palette)
  return darkColorScheme(
    primary = ramp.darkPrimary,
    onPrimary = ramp.darkOnPrimary,
    primaryContainer = ramp.darkPrimaryContainer,
    onPrimaryContainer = ramp.darkOnPrimaryContainer,
    secondary = ramp.darkSecondary,
    onSecondary = ramp.darkOnSecondary,
    secondaryContainer = ramp.darkPrimaryContainer,
    onSecondaryContainer = ramp.darkOnPrimaryContainer,
    tertiary = ramp.darkTertiary,
    onTertiary = ramp.darkOnTertiary,
    tertiaryContainer = ramp.darkPrimaryContainer,
    onTertiaryContainer = ramp.darkOnPrimaryContainer,
    // Pitch black. Surfaces step up in small warm-neutral increments so elevation still reads
    // without ever lifting the page off true black.
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F3),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFF5F5F3),
    surfaceVariant = Color(0xFF1A1A18),
    onSurfaceVariant = Color(0xFFA8A8A2),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF080807),
    surfaceContainer = Color(0xFF101010),
    surfaceContainerHigh = Color(0xFF181816),
    surfaceContainerHighest = Color(0xFF212120),
    outline = Color(0xFF444440),
    outlineVariant = Color(0xFF262624),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2)
  )
}

fun nyxSemanticColors(
  isDark: Boolean,
  palette: AccentPalette,
  translucentEnabled: Boolean
): NyxSemanticColors {
  val accentColor = Color(palette.primaryHex)

  // Accents are lightened for dark theme and darkened for light theme so that the same
  // token is legible whether it fills a dot or renders as a label.
  val high = if (isDark) Color(0xFFF87171) else Color(0xFFB91C1C)
  val medium = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
  val low = if (isDark) Color(0xFF60A5FA) else Color(0xFF1D4ED8)
  val none = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
  val green = if (isDark) Color(0xFF34D399) else Color(0xFF047857)

  val cardFill = when {
    !translucentEnabled && isDark -> Color(0xFF101010)
    !translucentEnabled -> Color(0xFFFFFFFF)
    isDark -> Color(0xE6101010)
    else -> Color(0xF2FFFFFF)
  }

  return NyxSemanticColors(
    priorityHigh = high,
    priorityMedium = medium,
    priorityLow = low,
    priorityNone = none,
    quadrantUrgentImportant = high,
    quadrantNotUrgentImportant = medium,
    quadrantUrgentUnimportant = low,
    quadrantNotUrgentUnimportant = green,
    cardSurface = cardFill,
    cardBorder = when {
      isDark -> Color(0x24FFFFFF)
      else -> Color(0xFFE1DED4)
    },
    // A faint wash anchored bottom-left, clear of all headers. On true black it reads as a
    // single lamp-lit corner rather than a gradient across the page.
    ambientGlow = accentColor.copy(alpha = if (isDark) 0.08f else 0.05f),
    isDark = isDark,
    isTranslucentEnabled = translucentEnabled
  )
}
