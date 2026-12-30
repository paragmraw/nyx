package com.nyx.core.designsystem.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.core.designsystem.theme.cappedFontScale

/**
 * Numeric text whose digits roll into place instead of being swapped.
 *
 * A countdown that re-renders its whole string every tick reads as a static label that
 * occasionally changes. Animating each digit only when *it* changes turns the timer into a
 * mechanism you can watch — and it is cheap, because at one tick per second at most two digits
 * differ.
 *
 * Intended for monospaced styles: every glyph in `NyxMonoFont` shares one advance width, so
 * each character can be laid out and measured independently without the line shifting as digits
 * animate. With a proportional font the total width would jitter on every tick.
 *
 * Semantics are collapsed with [clearAndSetSemantics] so a screen reader announces "24:59"
 * rather than reading the digits one by one.
 */
@Composable
fun NyxRollingDigits(
  text: String,
  style: TextStyle,
  color: Color,
  modifier: Modifier = Modifier,
  /**
   * Clamps how far the system font scale may stretch these glyphs, for values that live inside
   * fixed geometry (the focus dial). Leave null everywhere else — text must scale.
   */
  maxFontScale: Float? = null
) {
  val fontScale = LocalDensity.current.fontScale
  // Expressed as a fraction of the style rather than a capped Density: the sp value itself is
  // what Compose multiplies by fontScale, so shrinking the style by (cap / fontScale) lands on
  // exactly the capped size regardless of which density is in scope.
  val fraction = remember(maxFontScale, fontScale) {
    if (maxFontScale == null) 1f else cappedFontScale(fontScale, maxFontScale) / fontScale
  }
  val effectiveStyle = remember(style, fraction) {
    if (fraction == 1f) {
      style
    } else {
      style.copy(
        fontSize = style.fontSize * fraction,
        lineHeight = if (style.lineHeight.isSpecified) style.lineHeight * fraction else style.lineHeight
      )
    }
  }

  Row(
    modifier = modifier.clearAndSetSemantics { contentDescription = text },
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(0.dp)
  ) {
    text.forEach { character ->
      AnimatedContent(
        targetState = character,
        // A glyph measured in a narrow remainder of the row could wrap and change the row
        // height mid-roll; clipping to the digit's own bounds keeps the slide inside it.
        modifier = Modifier.clipToBounds(),
        transitionSpec = {
          (
            slideInVertically(NyxMotion.fastSpatial()) { height -> height } +
              fadeIn(NyxMotion.fastEffects())
            ).togetherWith(
            slideOutVertically(NyxMotion.fastSpatial()) { height -> -height } +
              fadeOut(NyxMotion.fastEffects())
          )
        },
        contentAlignment = Alignment.Center,
        label = "rollingDigit"
      ) { glyph ->
        Text(
          text = glyph.toString(),
          style = effectiveStyle,
          color = color,
          maxLines = 1,
          softWrap = false
        )
      }
    }
  }
}
