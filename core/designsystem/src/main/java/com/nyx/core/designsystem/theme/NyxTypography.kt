package com.nyx.core.designsystem.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.nyx.core.designsystem.R

val NyxDisplayFont = FontFamily(
  Font(R.font.outfit, FontWeight.Normal),
  Font(R.font.outfit, FontWeight.Medium),
  Font(R.font.outfit, FontWeight.SemiBold),
  Font(R.font.outfit, FontWeight.Bold)
)

val NyxBodyFont = FontFamily(
  Font(R.font.plus_jakarta_sans, FontWeight.Normal),
  Font(R.font.plus_jakarta_sans, FontWeight.Medium),
  Font(R.font.plus_jakarta_sans, FontWeight.SemiBold),
  Font(R.font.plus_jakarta_sans, FontWeight.Bold)
)

val NyxMonoFont = FontFamily(
  Font(R.font.jetbrains_mono, FontWeight.Normal),
  Font(R.font.jetbrains_mono, FontWeight.Medium),
  Font(R.font.jetbrains_mono, FontWeight.Bold)
)

val NyxTypography = Typography(
  displayLarge = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.Bold,
    fontSize = 44.sp,
    lineHeight = 50.sp,
    letterSpacing = (-0.5).sp
  ),
  displayMedium = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 34.sp,
    lineHeight = 40.sp,
    letterSpacing = (-0.25).sp
  ),
  // Referenced by the analytics level score. It was missing here, so Material fell back to its
  // own default — Roboto 36sp — and the one place the product shouts its progress read off-brand.
  displaySmall = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.Bold,
    fontSize = 36.sp,
    lineHeight = 42.sp,
    letterSpacing = (-0.4).sp
  ),
  headlineLarge = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.Bold,
    fontSize = 28.sp,
    lineHeight = 34.sp,
    letterSpacing = (-0.2).sp
  ),
  headlineMedium = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 23.sp,
    lineHeight = 29.sp
  ),
  headlineSmall = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 19.sp,
    lineHeight = 25.sp
  ),
  titleLarge = TextStyle(
    fontFamily = NyxDisplayFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 18.sp,
    lineHeight = 24.sp
  ),
  titleMedium = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 15.sp,
    lineHeight = 21.sp,
    letterSpacing = 0.1.sp
  ),
  titleSmall = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 13.sp,
    lineHeight = 18.sp,
    letterSpacing = 0.1.sp
  ),
  bodyLarge = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = 24.sp
  ),
  bodyMedium = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.Normal,
    fontSize = 15.sp,
    lineHeight = 22.sp
  ),
  bodySmall = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.Normal,
    fontSize = 13.sp,
    lineHeight = 19.sp
  ),
  labelLarge = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.SemiBold,
    fontSize = 14.sp,
    lineHeight = 19.sp,
    letterSpacing = 0.15.sp
  ),
  labelMedium = TextStyle(
    fontFamily = NyxBodyFont,
    fontWeight = FontWeight.Medium,
    fontSize = 12.5.sp,
    lineHeight = 17.sp,
    letterSpacing = 0.3.sp
  ),
  labelSmall = TextStyle(
    fontFamily = NyxMonoFont,
    fontWeight = FontWeight.Medium,
    fontSize = 11.5.sp,
    lineHeight = 16.sp,
    letterSpacing = 0.3.sp
  )
)

/**
 * The hero numeral of a running timer.
 *
 * It used to be spelled `displayLarge.copy(fontFamily = NyxMonoFont, fontSize = 56.sp)` at the
 * call site — which inherited displayLarge's `lineHeight = 50.sp`. A 56sp glyph in a 50sp line
 * box is already clipped at fontScale 1.0 and badly clipped at 2.0. A named role keeps the line
 * box derived from the size it actually sets.
 */
val NyxTimerDisplay = TextStyle(
  fontFamily = NyxMonoFont,
  fontWeight = FontWeight.Bold,
  fontSize = 56.sp,
  lineHeight = 62.sp,
  letterSpacing = 0.sp
)

/**
 * Monospaced figures at body size: metric pill values, counters, durations.
 *
 * Replaces `titleMedium.copy(fontFamily = NyxMonoFont)`, which inherited titleMedium's
 * SemiBold — a weight [NyxMonoFont] does not ship, so the platform synthesised it.
 */
val NyxNumericMono = TextStyle(
  fontFamily = NyxMonoFont,
  fontWeight = FontWeight.Medium,
  fontSize = 15.sp,
  lineHeight = 21.sp,
  letterSpacing = 0.1.sp
)
