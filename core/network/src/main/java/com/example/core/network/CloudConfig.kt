package com.example.core.network

import java.net.URI

/** Runtime cloud configuration supplied by the app's BuildConfig, never by source constants. */
data class CloudConfig(
  val apiBaseUrl: String = "",
  val googleWebClientId: String = ""
) {
  /** Returns an actionable setup message, or null when both values are usable. */
  fun validationError(): String? {
    val problems = buildList {
      if (apiBaseUrl.isBlank()) {
        add("Set API_BASE_URL in local.properties, Gradle properties, or the environment.")
      } else {
        runCatching { requireApiBaseUrl() }.exceptionOrNull()?.let { add(it.message.orEmpty()) }
      }
      if (googleWebClientId.isBlank()) {
        add("Set GOOGLE_WEB_CLIENT_ID to the OAuth Web client ID used by the backend.")
      }
    }
    return problems.takeIf { it.isNotEmpty() }?.joinToString(" ")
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

  fun requireGoogleWebClientId(): String {
    return googleWebClientId.trim().takeIf { it.isNotEmpty() }
      ?: throw CloudConfigurationException(
        "Google sign-in is not configured. Set GOOGLE_WEB_CLIENT_ID to the backend's OAuth Web " +
          "client ID in local.properties, a Gradle property, or the environment."
      )
  }

  fun endpoint(path: String): String = requireApiBaseUrl() + "/" + path.trimStart('/')
}

class CloudConfigurationException(message: String) : IllegalStateException(message)
