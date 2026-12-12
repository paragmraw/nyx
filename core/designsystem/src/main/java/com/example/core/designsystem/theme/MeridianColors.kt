package com.example.core.designsystem.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.example.core.domain.model.AccentPalette

@Immutable
data class MeridianSemanticColors(
  val priorityHigh: Color = Color(0xFFEF4444),
  val priorityMedium: Color = Color(0xFFF59E0B),
  val priorityLow: Color = Color(0xFF3B82F6),
  val priorityNone: Color = Color(0xFF94A3B8),
  val quadrantUrgentImportant: Color = Color(0xFFEF4444),
  val quadrantNotUrgentImportant: Color = Color(0xFFF59E0B),
  val quadrantUrgentUnimportant: Color = Color(0xFF3B82F6),
  val quadrantNotUrgentUnimportant: Color = Color(0xFF10B981),
  val surfaceTranslucent: Color = Color(0xCCFFFFFF),
  val surfaceTranslucentBorder: Color = Color(0x330F172A),
  val accentGlow: Color = Color(0x26D97706),
  val isAmoled: Boolean = false,
  val isTranslucentEnabled: Boolean = true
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
    darkPrimaryContainer = Color(0xFF451A03),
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
    darkPrimaryContainer = Color(0xFF1E3A8A),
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
    darkPrimaryContainer = Color(0xFF064E3B),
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
    darkPrimaryContainer = Color(0xFF881337),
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
    darkPrimaryContainer = Color(0xFF4C1D95),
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
    darkPrimaryContainer = Color(0xFF334155),
    darkOnPrimaryContainer = Color(0xFFF8FAFC),
    secondary = Color(0xFF64748B),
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
    secondary = ramp.secondary,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = ramp.tertiary,
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F5F0),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF6F5F0),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFECEAE2),
    onSurfaceVariant = Color(0xFF475569),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBFAF7),
    surfaceContainer = Color(0xFFF2F0E8),
    surfaceContainerHigh = Color(0xFFE9E6DC),
    surfaceContainerHighest = Color(0xFFE0DCD0),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E0D6),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF)
  )
}

fun meridianDarkColorScheme(palette: AccentPalette, amoled: Boolean): ColorScheme {
  val ramp = accentRampFor(palette)
  val bg = if (amoled) Color(0xFF000000) else Color(0xFF0B1120)
  val surfLow = if (amoled) Color(0xFF080B12) else Color(0xFF111827)
  val surf = if (amoled) Color(0xFF0E131F) else Color(0xFF162033)
  val surfHigh = if (amoled) Color(0xFF141B2B) else Color(0xFF1E2B44)
  val surfHighest = if (amoled) Color(0xFF1C2538) else Color(0xFF283857)
  return darkColorScheme(
    primary = ramp.darkPrimary,
    onPrimary = ramp.darkOnPrimary,
    primaryContainer = ramp.darkPrimaryContainer,
    onPrimaryContainer = ramp.darkOnPrimaryContainer,
    secondary = ramp.secondary,
    onSecondary = Color(0xFF082F49),
    secondaryContainer = Color(0xFF0F2942),
    onSecondaryContainer = Color(0xFFBAE6FD),
    tertiary = ramp.tertiary,
    onTertiary = Color(0xFF022C22),
    background = bg,
    onBackground = Color(0xFFF8FAFC),
    surface = bg,
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = surfHigh,
    onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = if (amoled) Color(0xFF000000) else Color(0xFF070C17),
    surfaceContainerLow = surfLow,
    surfaceContainer = surf,
    surfaceContainerHigh = surfHigh,
    surfaceContainerHighest = surfHighest,
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF1E293B),
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A)
  )
}

fun meridianSemanticColors(
  isDark: Boolean,
  isAmoled: Boolean,
  palette: AccentPalette,
  translucentEnabled: Boolean
): MeridianSemanticColors {
  val accentColor = Color(palette.primaryHex)
  return MeridianSemanticColors(
    surfaceTranslucent = when {
      !translucentEnabled && isAmoled -> Color(0xFF0E131F)
      !translucentEnabled && isDark -> Color(0xFF162033)
      !translucentEnabled -> Color(0xFFFFFFFF)
      isAmoled -> Color(0xB80D121E)
      isDark -> Color(0xB818243A)
      else -> Color(0xD9FFFFFF)
    },
    surfaceTranslucentBorder = when {
      isDark -> Color(0x2EFFFFFF)
      else -> Color(0x1F0F172A)
    },
    accentGlow = accentColor.copy(alpha = if (isDark) 0.22f else 0.14f),
    isAmoled = isAmoled,
    isTranslucentEnabled = translucentEnabled
  )
}
