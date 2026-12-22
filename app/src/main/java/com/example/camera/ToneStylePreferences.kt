package com.example.camera

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.toneStylePrefsDataStore by preferencesDataStore(name = "tone_style_prefs")

object ToneStylePreferences {
  private val KEY_PRESET = stringPreferencesKey("tone_preset")
  private val KEY_COLOR_SHIFT = floatPreferencesKey("tone_color_shift")
  private val KEY_TONE_SHIFT = floatPreferencesKey("tone_tone_shift")
  private val KEY_INTENSITY = floatPreferencesKey("tone_intensity")

  fun toneStyleFlow(context: Context): Flow<ToneStyleParams> =
    context.applicationContext.toneStylePrefsDataStore.data.map { prefs ->
      val preset = FilterPreset.entries.firstOrNull { it.name == prefs[KEY_PRESET] } ?: FilterPreset.NATURAL
      ToneStyleParams(
        preset = preset,
        colorShift = (prefs[KEY_COLOR_SHIFT] ?: preset.defaultColor).coerceIn(-1f, 1f),
        toneShift = (prefs[KEY_TONE_SHIFT] ?: preset.defaultTone).coerceIn(-1f, 1f),
        intensity = (prefs[KEY_INTENSITY] ?: preset.defaultIntensity).coerceIn(0f, 100f),
      )
    }

  suspend fun loadToneStyle(context: Context): ToneStyleParams =
    toneStyleFlow(context).first()

  suspend fun saveToneStyle(context: Context, params: ToneStyleParams) {
    context.applicationContext.toneStylePrefsDataStore.edit { prefs ->
      prefs[KEY_PRESET] = params.preset.name
      prefs[KEY_COLOR_SHIFT] = params.colorShift.coerceIn(-1f, 1f)
      prefs[KEY_TONE_SHIFT] = params.toneShift.coerceIn(-1f, 1f)
      prefs[KEY_INTENSITY] = params.intensity.coerceIn(0f, 100f)
    }
  }
}
