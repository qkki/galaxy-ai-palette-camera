package com.example.camera

import androidx.annotation.StringRes
import com.example.R

enum class FilterPreset(
  val shaderId: Int,
  @StringRes val nameRes: Int,
  @StringRes val categoryRes: Int,
  val defaultColor: Float = 0f,
  val defaultTone: Float = 0f,
  val defaultIntensity: Float = 75f,
) {
  NATURAL(0, R.string.filter_natural, R.string.category_natural, 0f, 0f, 75f),
  FUJI_PORTRAIT(1, R.string.filter_fuji_portrait, R.string.category_portrait, 0.14f, 0.22f, 80f),
  LEICA_CLASSIC(2, R.string.filter_leica_classic, R.string.category_classic, 0.06f, -0.32f, 82f),
  WARM_BRIGHT(3, R.string.filter_warm_bright, R.string.category_luminous, 0.36f, 0.35f, 78f),
  COOL_CINEMA(4, R.string.filter_cool_cinema, R.string.category_cinema, -0.34f, -0.22f, 80f),
  BW_CLASSIC(5, R.string.filter_bw_classic, R.string.category_monochrome, 0f, -0.18f, 85f),
}

data class ToneStyleParams(
  val preset: FilterPreset = FilterPreset.NATURAL,
  val colorShift: Float = 0f,
  val toneShift: Float = 0f,
  val intensity: Float = 75f,
) {
  val normalizedIntensity: Float
    get() = (intensity / 100f).coerceIn(0f, 1f)

  val isDefaultForPreset: Boolean
    get() =
      kotlin.math.abs(colorShift - preset.defaultColor) < 0.02f &&
        kotlin.math.abs(toneShift - preset.defaultTone) < 0.02f &&
        kotlin.math.abs(intensity - preset.defaultIntensity) < 1f

  companion object {
    fun fromPreset(preset: FilterPreset) =
      ToneStyleParams(
        preset = preset,
        colorShift = preset.defaultColor,
        toneShift = preset.defaultTone,
        intensity = preset.defaultIntensity,
      )
  }
}

enum class FocalLens(val ratio: Float, val label: String) {
  ULTRA_WIDE(0.6f, "0.6x"),
  WIDE(1.0f, "1x"),
  TELE_3X(3.0f, "3x"),
  TELE_5X(5.0f, "5x"),
}

enum class ResolutionTier(
  val targetMp: Int,
  val label: String,
  val minPx: Long,
  val maxPx: Long,
  val requiresMaxResMode: Boolean,
) {
  MP_12(12, "12MP", 11_900_000L, 18_000_000L, false),
  MP_24(24, "24MP", 20_000_000L, 32_000_000L, false),
  MP_50(50, "50MP", 44_000_000L, 64_000_000L, true),
  MP_200(200, "200MP", 170_000_000L, 230_000_000L, true),
}
