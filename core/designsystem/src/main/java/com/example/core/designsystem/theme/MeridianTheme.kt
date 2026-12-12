package com.example.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.core.domain.model.AccentPalette
import com.example.core.domain.model.AppThemeMode

val MeridianShapes = Shapes(
  extraSmall = RoundedCornerShape(8.dp),
  small = RoundedCornerShape(12.dp),
  medium = RoundedCornerShape(18.dp),
  large = RoundedCornerShape(24.dp),
  extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun MeridianTheme(
  themeMode: AppThemeMode = AppThemeMode.SYSTEM,
  accentPalette: AccentPalette = AccentPalette.AMBER_MERIDIAN,
  useDynamicColor: Boolean = false,
  translucentSurfaces: Boolean = true,
  content: @Composable () -> Unit
) {
  val systemDark = isSystemInDarkTheme()
  val isDark = when (themeMode) {
    AppThemeMode.LIGHT -> false
    AppThemeMode.DARK, AppThemeMode.AMOLED_DARK -> true
    AppThemeMode.SYSTEM -> systemDark
  }
  val isAmoled = themeMode == AppThemeMode.AMOLED_DARK

  val context = LocalContext.current
  val colorScheme = when {
    useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
      val base = if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
      if (isAmoled) base.copy(background = Color.Black, surface = Color.Black) else base
    }
    isDark -> meridianDarkColorScheme(palette = accentPalette, amoled = isAmoled)
    else -> meridianLightColorScheme(palette = accentPalette)
  }

  val semanticColors = meridianSemanticColors(
    isDark = isDark,
    isAmoled = isAmoled,
    palette = accentPalette,
    translucentEnabled = translucentSurfaces
  )

  CompositionLocalProvider(LocalMeridianColors provides semanticColors) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = MeridianTypography,
      shapes = MeridianShapes,
      content = content
    )
  }
}
