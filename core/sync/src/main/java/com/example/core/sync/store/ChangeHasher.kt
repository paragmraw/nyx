package com.example.core.sync.store

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/** Stable SHA-256 over recursively key-sorted JSON; JSON strings and numbers remain distinct. */
object ChangeHasher {
  fun hash(payload: JsonObject): String {
    val digest = MessageDigest.getInstance("SHA-256")
      .digest(canonical(payload).toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { byte -> "%02x".format(byte) }
  }

  fun canonical(element: JsonElement): String = when (element) {
    is JsonObject -> element.entries.sortedBy { it.key }.joinToString(",", "{", "}") {
      JsonPrimitive(it.key).toString() + ":" + canonical(it.value)
    }
    is JsonArray -> element.joinToString(",", "[", "]") { canonical(it) }
    is JsonPrimitive, JsonNull -> element.toString()
  }
}
