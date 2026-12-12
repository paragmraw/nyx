package com.nyx.core.designsystem.theme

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
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode

val NyxShapes = Shapes(
  extraSmall = RoundedCornerShape(8.dp),
  small = RoundedCornerShape(10.dp),
  medium = RoundedCornerShape(14.dp),
  large = RoundedCornerShape(20.dp),
  extraLarge = RoundedCornerShape(26.dp)
)

@Composable
fun NyxTheme(
  themeMode: AppThemeMode = AppThemeMode.SYSTEM,
  accentPalette: AccentPalette = AccentPalette.AMBER_NYX,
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
    isDark -> nyxDarkColorScheme(palette = accentPalette, amoled = isAmoled)
    else -> nyxLightColorScheme(palette = accentPalette)
  }

  val semanticColors = nyxSemanticColors(
    isDark = isDark,
    isAmoled = isAmoled,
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
