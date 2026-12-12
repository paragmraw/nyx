package com.example.core.network.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class GoogleAuthRequest(val idToken: String)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class LogoutRequest(val refreshToken: String)

@Serializable
data class CloudUser(
  val id: String,
  val email: String,
  val displayName: String = "",
  val avatarUrl: String? = null
)

@Serializable
data class AuthResponse(
  val accessToken: String,
  val refreshToken: String,
  val tokenType: String = "bearer",
  val expiresIn: Long,
  val user: CloudUser
)

@Serializable
data class RemoteChange(
  val entityType: String,
  val entityId: String,
  val version: Long,
  val updatedAtMillis: Long,
  val deleted: Boolean = false,
  val payload: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class PullResponse(
  val changes: List<RemoteChange> = emptyList(),
  val nextCursor: Long = 0,
  val hasMore: Boolean = false
)

@Serializable
data class PushChange(
  val entityType: String,
  val entityId: String,
  val baseVersion: Long,
  val updatedAtMillis: Long,
  val deleted: Boolean = false,
  val payload: JsonObject = JsonObject(emptyMap())
)

@Serializable
data class PushRequest(
  val clientId: String,
  val changes: List<PushChange>
)

@Serializable
enum class PushStatus {
  @SerialName("applied") APPLIED,
  @SerialName("conflict") CONFLICT
}

@Serializable
data class PushResult(
  val entityType: String,
  val entityId: String,
  val status: PushStatus,
  val version: Long,
  val change: RemoteChange? = null
)

@Serializable
data class PushResponse(
  val results: List<PushResult> = emptyList(),
  val nextCursor: Long = 0
)

@Serializable
data class RealtimeSyncEvent(
  val type: String,
  val cursor: Long? = null,
  val originClientId: String? = null
)
