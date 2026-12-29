package com.nyx.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.LocalContentColor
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
      shapes = NyxShapes
    ) {
      // Establish a theme-aware content colour at the very root of the tree.
      //
      // The app shell paints the page with NyxAmbientBackground (a Box, not a Surface) and
      // hosts its Scaffold with `containerColor = Color.Transparent`. Material derives a
      // Scaffold's content colour from its container colour, but `contentColorFor(Transparent)`
      // is Unspecified, so it falls back to `LocalContentColor` — whose framework default is
      // `Color.Black`. Nothing between here and the Scaffold ever set it.
      //
      // In light theme that went unnoticed: black on white reads fine. In dark theme every
      // Text and Icon that relied on the inherited colour — the calendar's ‹ › arrows and
      // month title, the add-event "+" and the device-sync button — was drawn black on black.
      // Providing it once here makes the inherited colour theme-aware for every destination,
      // dialog and semi-transparent Surface (whose own contentColorFor is also Unspecified).
      CompositionLocalProvider(
        LocalContentColor provides colorScheme.onBackground,
        content = content
      )
    }
  }
}
