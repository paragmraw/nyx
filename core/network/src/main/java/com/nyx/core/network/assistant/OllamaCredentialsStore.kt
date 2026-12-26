package com.nyx.core.network.assistant

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nyx.core.domain.model.OllamaSettingsSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

interface OllamaCredentialsStore {
  val settings: StateFlow<OllamaSettingsSummary>
  suspend fun readApiKey(): String?
  /**
   * Saves Ollama endpoint/model configuration and optionally updates the stored API key.
   * When [apiKey] is null or blank, any existing saved API key is preserved; call [clearApiKey]
   * to explicitly remove it. Blank [baseUrl] or [model] values fall back to defaults.
   */
  suspend fun save(apiKey: String?, baseUrl: String, model: String)
  suspend fun clearApiKey()
}

/** Masks an API key so at most its trailing 4 characters are shown and never the full key. */
fun maskApiKey(key: String): String {
  val trimmed = key.trim()
  if (trimmed.isEmpty()) return ""
  if (trimmed.length <= 4) return "••••"
  return "••••${trimmed.takeLast(4)}"
}

/**
 * EncryptedSharedPreferences backed by an Android Keystore AES256-GCM master key.
 * There is intentionally no plaintext fallback if secure storage is unavailable.
 */
@Singleton
class EncryptedOllamaCredentialsStore @Inject constructor(
  @ApplicationContext private val context: Context
) : OllamaCredentialsStore {
  private val mutableSettings = MutableStateFlow(OllamaSettingsSummary())
  override val settings: StateFlow<OllamaSettingsSummary> = mutableSettings.asStateFlow()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val preferences: SharedPreferences by lazy {
    val masterKey = MasterKey.Builder(context)
      .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
      .build()
    EncryptedSharedPreferences.create(
      context,
      FILE_NAME,
      masterKey,
      EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
      EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
  }

  init {
    scope.launch {
      try {
        mutableSettings.value = readSummaryLocked()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // A corrupted/unavailable Keystore must not crash startup or fall back to plaintext.
        mutableSettings.value = OllamaSettingsSummary()
      }
    }
  }

  override suspend fun readApiKey(): String? = withContext(Dispatchers.IO) {
    preferences.getString(KEY_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
  }

  override suspend fun save(apiKey: String?, baseUrl: String, model: String) {
    val normalizedBaseUrl = baseUrl.trim().ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL }
    val normalizedModel = model.trim().ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL }
    val newSummary = withContext(Dispatchers.IO) {
      val editor = preferences.edit()
        .putString(KEY_BASE_URL, normalizedBaseUrl)
        .putString(KEY_MODEL, normalizedModel)
      val trimmedKey = apiKey?.trim()?.takeIf { it.isNotEmpty() }
      val effectiveKey = if (trimmedKey != null) {
        editor.putString(KEY_API_KEY, trimmedKey)
        trimmedKey
      } else {
        preferences.getString(KEY_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
      }
      val success = editor.commit()
      if (!success) {
        throw SecurityException("Secure Ollama credentials storage could not be written.")
      }
      OllamaSettingsSummary(
        baseUrl = normalizedBaseUrl,
        model = normalizedModel,
        hasApiKey = effectiveKey != null,
        maskedKey = effectiveKey?.let(::maskApiKey).orEmpty()
      )
    }
    mutableSettings.value = newSummary
  }

  override suspend fun clearApiKey() {
    val newSummary = withContext(Dispatchers.IO) {
      val baseUrl = preferences.getString(KEY_BASE_URL, null)
        ?.trim()
        ?.ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL }
        ?: OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL
      val model = preferences.getString(KEY_MODEL, null)
        ?.trim()
        ?.ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL }
        ?: OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL
      val success = preferences.edit()
        .remove(KEY_API_KEY)
        .commit()
      if (!success) {
        throw SecurityException("Secure Ollama credentials storage could not be cleared.")
      }
      OllamaSettingsSummary(
        baseUrl = baseUrl,
        model = model,
        hasApiKey = false,
        maskedKey = ""
      )
    }
    mutableSettings.value = newSummary
  }

  private fun readSummaryLocked(): OllamaSettingsSummary {
    val baseUrl = preferences.getString(KEY_BASE_URL, null)
      ?.trim()
      ?.ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL }
      ?: OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL
    val model = preferences.getString(KEY_MODEL, null)
      ?.trim()
      ?.ifBlank { OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL }
      ?: OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL
    val apiKey = preferences.getString(KEY_API_KEY, null)?.trim()?.takeIf { it.isNotEmpty() }
    return OllamaSettingsSummary(
      baseUrl = baseUrl,
      model = model,
      hasApiKey = apiKey != null,
      maskedKey = apiKey?.let(::maskApiKey).orEmpty()
    )
  }

  override fun toString(): String {
    val current = mutableSettings.value
    return "EncryptedOllamaCredentialsStore(baseUrl=${current.baseUrl}, model=${current.model}, hasApiKey=${current.hasApiKey}, apiKey=[REDACTED])"
  }

  private companion object {
    const val FILE_NAME = "nyx_secure_ollama"
    const val KEY_API_KEY = "api_key"
    const val KEY_BASE_URL = "base_url"
    const val KEY_MODEL = "model"
  }
}
