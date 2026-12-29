package com.nyx.core.network.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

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
  val user: CloudUser
)

@Serializable
data class PasskeyBeginRequest(
  val username: String? = null,
  val deviceLabel: String
)

@Serializable
data class PasskeyBeginResponse(
  val flow: String,
  val challengeId: String,
  val optionsJson: String,
  val expiresIn: Long
)

@Serializable
data class PasskeyRegisterOptionsRequest(
  val username: String? = null,
  val displayName: String? = null,
  val deviceLabel: String
)

@Serializable
data class PasskeyAuthenticateOptionsRequest(
  val username: String? = null
)

@Serializable
data class PasskeyOptionsResponse(
  val challengeId: String,
  val optionsJson: String,
  val expiresIn: Long
)

@Serializable
data class PasskeyVerifyRequest(
  val challengeId: String,
  val credentialJson: String,
  val deviceLabel: String
)

@Serializable
data class PasskeyCredentialSummary(
  val id: String,
  val credentialId: String,
  val deviceLabel: String,
  val transports: List<String> = emptyList(),
  val createdAt: String,
  val lastUsedAt: String? = null
)

@Serializable
data class PasskeyRegistrationResponse(
  val accessToken: String,
  val refreshToken: String,
  val tokenType: String = "bearer",
  val expiresIn: Long,
  val user: CloudUser,
  val passkey: PasskeyCredentialSummary? = null
) {
  fun toAuthResponse(): AuthResponse = AuthResponse(
    accessToken = accessToken,
    refreshToken = refreshToken,
    tokenType = tokenType,
    expiresIn = expiresIn,
    user = user
  )
}

@Serializable
data class LinkedDeviceSummary(
  val id: String,
  val deviceLabel: String? = null,
  val createdAt: String,
  val lastUsedAt: String? = null
)

@Serializable
data class PairingCreateRequest(val deviceLabel: String)

@Serializable
data class PairingCreateResponse(
  val pairingId: String,
  val shortCode: String,
  val qrPayload: String,
  val pollToken: String,
  val expiresAt: String,
  val expiresIn: Long
)

@Serializable
data class PairingLookupRequest(
  val pairingId: String? = null,
  val qrToken: String? = null,
  val shortCode: String? = null
)

@Serializable
data class PairingLookupResponse(
  val pairingId: String,
  val deviceLabel: String,
  val shortCode: String,
  val expiresAt: String,
  val expiresIn: Long,
  // Address the requesting device paired from; shown to the approver as a phishing signal.
  val requesterIp: String? = null
)

@Serializable
data class PairingApproveResponse(
  val pairingId: String,
  val status: String,
  val deviceLabel: String,
  val familyId: String
)

@Serializable
data class PairingStatusResponse(
  val status: String,
  val expiresIn: Long = 0,
  val tokens: AuthResponse? = null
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
