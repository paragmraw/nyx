package com.nyx.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode

@Composable
fun NyxTheme(
  themeMode: AppThemeMode = AppThemeMode.SYSTEM,
  accentPalette: AccentPalette = AccentPalette.AMBER,
  useDynamicColor: Boolean = false,
  translucentSurfaces: Boolean = true,
  content: @Composable () -> Unit
) {
  val systemDark = isSystemInDarkTheme()
  val isDark = when (themeMode) {
    AppThemeMode.LIGHT -> false
    AppThemeMode.DARK -> true
    AppThemeMode.SYSTEM -> systemDark
  }

  val context = LocalContext.current
  val colorScheme = when {
    useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
      if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
    isDark -> nyxDarkColorScheme(palette = accentPalette)
    else -> nyxLightColorScheme(palette = accentPalette)
  }

  val semanticColors = nyxSemanticColors(
    isDark = isDark,
    palette = accentPalette,
    translucentEnabled = translucentSurfaces
  )

  CompositionLocalProvider(LocalNyxColors provides semanticColors) {
    MaterialTheme(
      colorScheme = colorScheme,
      typography = NyxTypography,
      shapes = NyxShapes,
      content = content
    )
  }
}
