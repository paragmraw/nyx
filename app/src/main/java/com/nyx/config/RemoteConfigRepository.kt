package com.nyx.config

import android.content.Context
import com.nyx.core.network.app.AppReleaseApi
import com.nyx.core.network.app.RemoteAppConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remote config served from `GET /v1/app/config`.
 *
 * The values live in a committed file in the backend, so pushing that file to main is the whole
 * release process for them — no APK. Cached on disk so a cold start with no network still sees
 * the last known values instead of defaults.
 */
@Singleton
class RemoteConfigRepository @Inject constructor(
  private val api: AppReleaseApi,
  @ApplicationContext private val context: Context
) {
  private val json = Json { ignoreUnknownKeys = true }
  private val cacheFile = File(context.filesDir, CACHE_FILE_NAME)

  private val _config = MutableStateFlow(RemoteAppConfig())
  val config: StateFlow<RemoteAppConfig> = _config.asStateFlow()

  /** Restores the cached config, then refreshes from the server. Never throws. */
  suspend fun refresh(): RemoteAppConfig {
    if (_config.value.configVersion == 0) {
      readCache()?.let { _config.value = it }
    }
    runCatching { api.appConfig() }.onSuccess { fresh ->
      _config.value = fresh
      writeCache(fresh)
    }
    return _config.value
  }

  private suspend fun readCache(): RemoteAppConfig? = withContext(Dispatchers.IO) {
    runCatching {
      if (cacheFile.isFile) json.decodeFromString<RemoteAppConfig>(cacheFile.readText()) else null
    }.getOrNull()
  }

  private suspend fun writeCache(config: RemoteAppConfig) {
    withContext(Dispatchers.IO) {
      runCatching { cacheFile.writeText(json.encodeToString(config)) }
    }
  }

  private companion object {
    const val CACHE_FILE_NAME = "remote_app_config.json"
  }
}
