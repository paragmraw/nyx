package com.nyx.core.network.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** Response of `GET /v1/app/latest`. All fields default so an older server still parses. */
@Serializable
data class AppReleaseInfo(
  val channel: String = "main",
  val versionCode: Int = 0,
  val versionName: String = "",
  val downloadUrl: String? = null,
  val sha256: String? = null,
  val sizeBytes: Long? = null,
  val commit: String? = null,
  val builtAt: String? = null
) {
  /**
   * `versionCode` 0 is the server's "no published manifest" sentinel. It must never be read as
   * an older build, otherwise an unreachable manifest would look like a downgrade.
   */
  val isKnown: Boolean get() = versionCode > 0
}

/** Response of `GET /v1/app/config`. */
@Serializable
data class RemoteAppConfig(
  val configVersion: Int = 0,
  val flags: Map<String, JsonElement> = emptyMap(),
  val values: Map<String, JsonElement> = emptyMap()
) {
  /** Missing keys and wrong-typed values both fall back to [default] rather than throwing. */
  fun flag(name: String, default: Boolean): Boolean =
    (flags[name] as? JsonPrimitive)?.booleanOrNull ?: default

  fun intValue(name: String, default: Int): Int =
    (values[name] as? JsonPrimitive)?.doubleOrNull?.toInt() ?: default
}
