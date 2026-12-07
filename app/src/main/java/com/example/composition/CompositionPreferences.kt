package com.example.composition

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.compositionPrefsDataStore by preferencesDataStore(name = "ai_composition_prefs")

object CompositionPreferences {
  private val KEY_AI_COMPOSITION_ENABLED = booleanPreferencesKey("ai_composition_enabled")

  /** Defaults strictly to OFF (false) for zero startup overhead. */
  fun isEnabledFlow(context: Context): Flow<Boolean> =
    context.applicationContext.compositionPrefsDataStore.data.map { prefs ->
      prefs[KEY_AI_COMPOSITION_ENABLED] ?: false
    }

  suspend fun setEnabled(context: Context, enabled: Boolean) {
    context.applicationContext.compositionPrefsDataStore.edit { prefs ->
      prefs[KEY_AI_COMPOSITION_ENABLED] = enabled
    }
  }
}
