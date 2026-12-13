package com.nyx.core.network.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

@Serializable
data class RegisterRequest(val username: String, val password: String)

@Serializable
data class LoginRequest(val username: String, val password: String)

@Serializable
data class RecoverRequest(
  val username: String,
  val recoveryCode: String,
  val newPassword: String
)

@Serializable
data class ChangePasswordRequest(
  val currentPassword: String,
  val newPassword: String
)

@Serializable
data class RecoveryCodeResponse(val recoveryCode: String)

@Serializable
data class RefreshRequest(val refreshToken: String)

@Serializable
data class LogoutRequest(val refreshToken: String)

@Serializable
data class CloudUser(
  val id: String,
  val username: String,
  val displayName: String = ""
)

@Serializable
data class AuthResponse(
  val accessToken: String,
  val refreshToken: String,
  val tokenType: String = "bearer",
  val expiresIn: Long,
  val user: CloudUser,
  /**
   * Present only on a response that minted a code: registration and password recovery. Every other
   * response omits it, so the field stays null and the UI shows no dialog.
   */
  val recoveryCode: String? = null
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
