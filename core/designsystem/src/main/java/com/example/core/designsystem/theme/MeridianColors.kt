package com.example.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.core.domain.model.AccentPalette

/**
 * Semantic colours that fall outside the Material colour scheme.
 *
 * The accent tokens are theme-aware on purpose: a single "red" cannot be legible on both a
 * white card and a near-black one. Each token therefore carries a darker variant for light
 * theme and a lighter variant for dark theme, so that it can be used for both fills and text.
 */
@Immutable
data class MeridianSemanticColors(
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
  val isAmoled: Boolean = false,
  val isTranslucentEnabled: Boolean = false
)

val LocalMeridianColors = staticCompositionLocalOf { MeridianSemanticColors() }

private data class AccentRamp(
  val lightPrimary: Color,
  val lightOnPrimary: Color,
  val lightPrimaryContainer: Color,
  val lightOnPrimaryContainer: Color,
  val darkPrimary: Color,
  val darkOnPrimary: Color,
  val darkPrimaryContainer: Color,
  val darkOnPrimaryContainer: Color,
  val secondary: Color,
  val tertiary: Color
)

private fun accentRampFor(palette: AccentPalette): AccentRamp = when (palette) {
  AccentPalette.AMBER_MERIDIAN -> AccentRamp(
    lightPrimary = Color(0xFFB45309),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFFEF3C7),
    lightOnPrimaryContainer = Color(0xFF451A03),
    darkPrimary = Color(0xFFFBBF24),
    darkOnPrimary = Color(0xFF1C1003),
    darkPrimaryContainer = Color(0xFF5A2606),
    darkOnPrimaryContainer = Color(0xFFFEF3C7),
    secondary = Color(0xFF0EA5E9),
    tertiary = Color(0xFF10B981)
  )
  AccentPalette.COBALT_FOCUS -> AccentRamp(
    lightPrimary = Color(0xFF1D4ED8),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFDBEAFE),
    lightOnPrimaryContainer = Color(0xFF1E3A8A),
    darkPrimary = Color(0xFF60A5FA),
    darkOnPrimary = Color(0xFF081B3A),
    darkPrimaryContainer = Color(0xFF203A73),
    darkOnPrimaryContainer = Color(0xFFDBEAFE),
    secondary = Color(0xFF06B6D4),
    tertiary = Color(0xFFF59E0B)
  )
  AccentPalette.EMERALD_FLOW -> AccentRamp(
    lightPrimary = Color(0xFF047857),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFD1FAE5),
    lightOnPrimaryContainer = Color(0xFF064E3B),
    darkPrimary = Color(0xFF34D399),
    darkOnPrimary = Color(0xFF022C22),
    darkPrimaryContainer = Color(0xFF0B4F3D),
    darkOnPrimaryContainer = Color(0xFFD1FAE5),
    secondary = Color(0xFF14B8A6),
    tertiary = Color(0xFFF59E0B)
  )
  AccentPalette.CORAL_PULSE -> AccentRamp(
    lightPrimary = Color(0xFFBE123C),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFFFE4E6),
    lightOnPrimaryContainer = Color(0xFF4C0519),
    darkPrimary = Color(0xFFFB7185),
    darkOnPrimary = Color(0xFF3B0615),
    darkPrimaryContainer = Color(0xFF8C1B3D),
    darkOnPrimaryContainer = Color(0xFFFFE4E6),
    secondary = Color(0xFFF97316),
    tertiary = Color(0xFF38BDF8)
  )
  AccentPalette.VIOLET_DUSK -> AccentRamp(
    lightPrimary = Color(0xFF6D28D9),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFEDE9FE),
    lightOnPrimaryContainer = Color(0xFF2E1065),
    darkPrimary = Color(0xFFA78BFA),
    darkOnPrimary = Color(0xFF1E0B4B),
    darkPrimaryContainer = Color(0xFF5230A0),
    darkOnPrimaryContainer = Color(0xFFEDE9FE),
    secondary = Color(0xFFEC4899),
    tertiary = Color(0xFF22D3EE)
  )
  AccentPalette.SLATE_MONO -> AccentRamp(
    lightPrimary = Color(0xFF1E293B),
    lightOnPrimary = Color(0xFFFFFFFF),
    lightPrimaryContainer = Color(0xFFE2E8F0),
    lightOnPrimaryContainer = Color(0xFF0F172A),
    darkPrimary = Color(0xFFE2E8F0),
    darkOnPrimary = Color(0xFF0F172A),
    darkPrimaryContainer = Color(0xFF3B4B63),
    darkOnPrimaryContainer = Color(0xFFF8FAFC),
    secondary = Color(0xFF7C8CA3),
    tertiary = Color(0xFFF59E0B)
  )
}

fun meridianLightColorScheme(palette: AccentPalette): ColorScheme {
  val ramp = accentRampFor(palette)
  return lightColorScheme(
    primary = ramp.lightPrimary,
    onPrimary = ramp.lightOnPrimary,
    primaryContainer = ramp.lightPrimaryContainer,
    onPrimaryContainer = ramp.lightOnPrimaryContainer,
    secondary = Color(0xFF0369A1),
    onSecondary = Color(0xFFFFFFFF),
    // Selection surfaces (chips, nav indicator) follow the accent, not a second hue.
    // Previously they were blue while the brand accent was amber, which read as unrelated.
    secondaryContainer = ramp.lightPrimaryContainer,
    onSecondaryContainer = ramp.lightOnPrimaryContainer,
    tertiary = Color(0xFF047857),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD1FAE5),
    onTertiaryContainer = Color(0xFF02402F),
    // Deepened from #F6F5F0 so white cards actually read as separate surfaces.
    background = Color(0xFFEDEAE1),
    onBackground = Color(0xFF171A1F),
    surface = Color(0xFFEDEAE1),
    onSurface = Color(0xFF171A1F),
    surfaceVariant = Color(0xFFE4E0D4),
    onSurfaceVariant = Color(0xFF4A5160),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F5EF),
    surfaceContainer = Color(0xFFEDEAE1),
    surfaceContainerHigh = Color(0xFFE4E0D4),
    surfaceContainerHighest = Color(0xFFDAD5C7),
    outline = Color(0xFFB0AA99),
    outlineVariant = Color(0xFFDCD8CC),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D)
  )
}

fun meridianDarkColorScheme(palette: AccentPalette, amoled: Boolean): ColorScheme {
  val ramp = accentRampFor(palette)
  val bg = if (amoled) Color(0xFF000000) else Color(0xFF0B1120)
  val surfLow = if (amoled) Color(0xFF0C1018) else Color(0xFF111A2B)
  val surf = if (amoled) Color(0xFF141A28) else Color(0xFF1A2640)
  val surfHigh = if (amoled) Color(0xFF1B2334) else Color(0xFF23304C)
  val surfHighest = if (amoled) Color(0xFF232C3F) else Color(0xFF2C3A58)
  return darkColorScheme(
    primary = ramp.darkPrimary,
    onPrimary = ramp.darkOnPrimary,
    primaryContainer = ramp.darkPrimaryContainer,
    onPrimaryContainer = ramp.darkOnPrimaryContainer,
    secondary = ramp.secondary,
    onSecondary = Color(0xFF082F49),
    secondaryContainer = ramp.darkPrimaryContainer,
    onSecondaryContainer = ramp.darkOnPrimaryContainer,
    tertiary = ramp.tertiary,
    onTertiary = Color(0xFF022C22),
    tertiaryContainer = Color(0xFF0B4F3D),
    onTertiaryContainer = Color(0xFFD1FAE5),
    background = bg,
    onBackground = Color(0xFFF8FAFC),
    surface = bg,
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = surfHigh,
    onSurfaceVariant = Color(0xFFA3B0C2),
    surfaceContainerLowest = if (amoled) Color(0xFF000000) else Color(0xFF070C17),
    surfaceContainerLow = surfLow,
    surfaceContainer = surf,
    surfaceContainerHigh = surfHigh,
    surfaceContainerHighest = surfHighest,
    outline = Color(0xFF46536B),
    outlineVariant = Color(0xFF26334B),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF7F1D1D),
    onErrorContainer = Color(0xFFFEE2E2)
  )
}

fun meridianSemanticColors(
  isDark: Boolean,
  isAmoled: Boolean,
  palette: AccentPalette,
  translucentEnabled: Boolean
): MeridianSemanticColors {
  val accentColor = Color(palette.primaryHex)

  // Accents are lightened for dark theme and darkened for light theme so that the same
  // token is legible whether it fills a dot or renders as a label.
  val high = if (isDark) Color(0xFFF87171) else Color(0xFFB91C1C)
  val medium = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
  val low = if (isDark) Color(0xFF60A5FA) else Color(0xFF1D4ED8)
  val none = if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
  val green = if (isDark) Color(0xFF34D399) else Color(0xFF047857)

  val cardFill = when {
    !translucentEnabled && isAmoled -> Color(0xFF141A28)
    !translucentEnabled && isDark -> Color(0xFF1A2640)
    !translucentEnabled -> Color(0xFFFFFFFF)
    isAmoled -> Color(0xE0121826)
    isDark -> Color(0xE61D2B45)
    else -> Color(0xF2FFFFFF)
  }

  return MeridianSemanticColors(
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
      else -> Color(0xFFD5D1C4)
    },
    // Was alpha 0.22 at the top-right, which washed the app bar brown and dropped
    // title contrast. Now a faint wash anchored bottom-left, clear of all headers.
    ambientGlow = accentColor.copy(alpha = if (isDark) 0.07f else 0.05f),
    isDark = isDark,
    isAmoled = isAmoled,
    isTranslucentEnabled = translucentEnabled
  )
}
