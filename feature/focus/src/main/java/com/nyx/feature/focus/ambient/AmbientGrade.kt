package com.nyx.feature.focus.ambient

/**
 * Post-process colour grade for the ambient layer, expressed the way a colourist would: exposure,
 * contrast, saturation, lift, temperature and vignette.
 *
 * [toColorMatrix] returns the standard 4x5 colour matrix (channel gains in 0..1, bias in 0..255
 * units) so the renderer can grade the finished layer in a single pass with
 * `ColorFilter.colorMatrix` rather than grading every element it draws.
 */
data class AmbientGrade(
  val exposure: Float = 1f,
  val contrast: Float = 1f,
  val saturation: Float = 1f,
  val lift: Float = 0f,
  val temperature: Float = 0f,
  val vignette: Float = 0f
) {

  /** The 4x5 colour matrix: RGB rows apply saturation, gain and bias; alpha is untouched. */
  fun toColorMatrix(): FloatArray {
    // Rec. 709 luma weights: saturation pivots around perceived brightness, not the channel mean.
    val lumaR = 0.2126f
    val lumaG = 0.7152f
    val lumaB = 0.0722f
    val inverse = 1f - saturation

    var rR = lumaR * inverse + saturation
    var rG = lumaG * inverse
    var rB = lumaB * inverse
    var gR = lumaR * inverse
    var gG = lumaG * inverse + saturation
    var gB = lumaB * inverse
    var bR = lumaR * inverse
    var bG = lumaG * inverse
    var bB = lumaB * inverse + saturation

    // Temperature is a red/blue balance: warm lifts red and drops blue, cool does the opposite.
    val gainR = exposure * (1f + TEMPERATURE_SHIFT * temperature)
    val gainG = exposure
    val gainB = exposure * (1f - TEMPERATURE_SHIFT * temperature)

    // Contrast pivots around mid grey: out = (in * gain - 0.5) * contrast + 0.5.
    rR *= gainR * contrast
    rG *= gainR * contrast
    rB *= gainR * contrast
    gR *= gainG * contrast
    gG *= gainG * contrast
    gB *= gainG * contrast
    bR *= gainB * contrast
    bG *= gainB * contrast
    bB *= gainB * contrast

    val bias = (1f - contrast) * 127.5f + lift * 255f

    return floatArrayOf(
      rR, rG, rB, 0f, bias,
      gR, gG, gB, 0f, bias,
      bR, bG, bB, 0f, bias,
      0f, 0f, 0f, 1f, 0f
    )
  }

  /**
   * Applies the same grade in Kotlin on 0..1 channels, for palette previews and unit tests. The
   * renderer uses [toColorMatrix] instead so the grade costs one layer composite.
   */
  fun grade(r: Float, g: Float, b: Float): FloatArray {
    val m = toColorMatrix()
    return floatArrayOf(
      (m[0] * r + m[1] * g + m[2] * b + m[4] / 255f).coerceIn(0f, 1f),
      (m[5] * r + m[6] * g + m[7] * b + m[9] / 255f).coerceIn(0f, 1f),
      (m[10] * r + m[11] * g + m[12] * b + m[14] / 255f).coerceIn(0f, 1f)
    )
  }

  companion object {
    private const val TEMPERATURE_SHIFT = 0.16f

    /** The look for each session state. Light theme gets the same grade at a gentler strength. */
    fun forMood(mood: AmbientMood, isDark: Boolean): AmbientGrade {
      val base = when (mood) {
        AmbientMood.IDLE -> AmbientGrade(
          exposure = 0.96f,
          contrast = 1.02f,
          saturation = 1.04f,
          temperature = -0.15f,
          vignette = 0.66f
        )
        AmbientMood.RUNNING -> AmbientGrade(
          exposure = 1.10f,
          contrast = 1.12f,
          saturation = 1.24f,
          lift = 0.01f,
          temperature = 0.30f,
          vignette = 0.62f
        )
        AmbientMood.PAUSED -> AmbientGrade(
          exposure = 0.80f,
          contrast = 0.94f,
          saturation = 0.55f,
          temperature = -0.25f,
          vignette = 0.72f
        )
        AmbientMood.BREAK -> AmbientGrade(
          exposure = 1.02f,
          contrast = 1.05f,
          saturation = 1.10f,
          temperature = -0.32f,
          vignette = 0.64f
        )
      }
      return if (isDark) {
        base
      } else {
        base.copy(
          exposure = base.exposure * 0.92f,
          saturation = base.saturation * 0.85f,
          vignette = base.vignette * 0.55f
        )
      }
    }
  }
}
