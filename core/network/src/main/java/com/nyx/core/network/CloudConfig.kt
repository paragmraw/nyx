package com.nyx.core.network

import java.net.URI

/** Runtime cloud configuration supplied by the app's BuildConfig, never by source constants. */
data class CloudConfig(
  val apiBaseUrl: String = ""
) {
  /** Returns an actionable setup message, or null when cloud sync is usable. */
  fun validationError(): String? {
    if (apiBaseUrl.isBlank()) {
      return "Set API_BASE_URL in local.properties, Gradle properties, or the environment."
    }
    return runCatching { requireApiBaseUrl() }.exceptionOrNull()?.message
  }

  fun requireApiBaseUrl(): String {
    val value = apiBaseUrl.trim().trimEnd('/')
    if (value.isEmpty()) {
      throw CloudConfigurationException(
        "Cloud sync is not configured. Set API_BASE_URL in local.properties, a Gradle property, " +
          "or the API_BASE_URL environment variable."
      )
    }
    val uri = runCatching { URI(value) }.getOrElse {
      throw CloudConfigurationException("API_BASE_URL must be an absolute http(s) URL.")
    }
    if ((uri.scheme != "https" && uri.scheme != "http") || uri.host.isNullOrBlank()) {
      throw CloudConfigurationException("API_BASE_URL must be an absolute http(s) URL.")
    }
    return value
  }

  fun endpoint(path: String): String = requireApiBaseUrl() + "/" + path.trimStart('/')
}

class CloudConfigurationException(message: String) : IllegalStateException(message)
