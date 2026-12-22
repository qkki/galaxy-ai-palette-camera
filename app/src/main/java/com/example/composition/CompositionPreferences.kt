package com.example.composition

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.compositionPrefsDataStore by preferencesDataStore(name = "ai_composition_prefs")

object CompositionPreferences {
  private val KEY_AI_COMPOSITION_ENABLED = booleanPreferencesKey("ai_composition_enabled")
  private val KEY_AI_VOICE_ENABLED = booleanPreferencesKey("ai_voice_coach_enabled")
  private val KEY_AUTO_LENS_ENABLED = booleanPreferencesKey("ai_auto_lens_enabled")
  private val KEY_AUTO_BEST_TAKE_ENABLED = booleanPreferencesKey("ai_auto_best_take_enabled")
  private val KEY_SELECTED_SCHEME = stringPreferencesKey("ai_composition_scheme")

  /** Defaults strictly to OFF (false) for zero startup overhead. */
  fun isEnabledFlow(context: Context): Flow<Boolean> =
    context.applicationContext.compositionPrefsDataStore.data.map { it[KEY_AI_COMPOSITION_ENABLED] ?: false }

  suspend fun setEnabled(context: Context, enabled: Boolean) {
    context.applicationContext.compositionPrefsDataStore.edit { it[KEY_AI_COMPOSITION_ENABLED] = enabled }
  }

  fun isVoiceEnabledFlow(context: Context): Flow<Boolean> =
    context.applicationContext.compositionPrefsDataStore.data.map { it[KEY_AI_VOICE_ENABLED] ?: false }

  suspend fun setVoiceEnabled(context: Context, enabled: Boolean) {
    context.applicationContext.compositionPrefsDataStore.edit { it[KEY_AI_VOICE_ENABLED] = enabled }
  }

  fun isAutoLensEnabledFlow(context: Context): Flow<Boolean> =
    context.applicationContext.compositionPrefsDataStore.data.map { it[KEY_AUTO_LENS_ENABLED] ?: true }

  suspend fun setAutoLensEnabled(context: Context, enabled: Boolean) {
    context.applicationContext.compositionPrefsDataStore.edit { it[KEY_AUTO_LENS_ENABLED] = enabled }
  }

  fun isAutoBestTakeEnabledFlow(context: Context): Flow<Boolean> =
    context.applicationContext.compositionPrefsDataStore.data.map { it[KEY_AUTO_BEST_TAKE_ENABLED] ?: false }

  suspend fun setAutoBestTakeEnabled(context: Context, enabled: Boolean) {
    context.applicationContext.compositionPrefsDataStore.edit { it[KEY_AUTO_BEST_TAKE_ENABLED] = enabled }
  }

  fun selectedSchemeFlow(context: Context): Flow<CompositionScheme> =
    context.applicationContext.compositionPrefsDataStore.data.map { prefs ->
      val raw = prefs[KEY_SELECTED_SCHEME]
      CompositionScheme.entries.firstOrNull { it.name == raw } ?: CompositionScheme.AUTO_SMART
    }

  suspend fun setSelectedScheme(context: Context, scheme: CompositionScheme) {
    context.applicationContext.compositionPrefsDataStore.edit { it[KEY_SELECTED_SCHEME] = scheme.name }
  }
}
