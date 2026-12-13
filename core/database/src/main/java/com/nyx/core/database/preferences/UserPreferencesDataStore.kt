package com.nyx.core.database.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.domain.repository.PreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.nyxPrefsDataStore: DataStore<Preferences> by preferencesDataStore(
  name = "nyx_user_preferences"
)

@Singleton
class UserPreferencesDataStore @Inject constructor(
  @ApplicationContext private val context: Context
) : PreferencesRepository {

  private val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    // The palette list is curated, so a saved value can disappear between releases. Without
    // this, one retired palette would throw on decode and drop the user's entire preferences
    // payload (see the runCatching fallbacks below). Unknown enum values now reset to the
    // current default instead of nuking everything else.
    coerceInputValues = true
  }

  private val prefsKey = stringPreferencesKey("user_preferences_json")

  override val preferences: Flow<UserPreferences> = context.nyxPrefsDataStore.data.map { prefs ->
    val raw = prefs[prefsKey]
    if (raw.isNullOrBlank()) {
      UserPreferences()
    } else {
      runCatching { json.decodeFromString<UserPreferences>(raw) }.getOrDefault(UserPreferences())
    }
  }

  override suspend fun updatePreferences(transform: (UserPreferences) -> UserPreferences) {
    context.nyxPrefsDataStore.edit { prefs ->
      val current = prefs[prefsKey]?.let {
        runCatching { json.decodeFromString<UserPreferences>(it) }.getOrNull()
      } ?: UserPreferences()
      val updated = transform(current)
      prefs[prefsKey] = json.encodeToString(updated)
    }
  }
}
