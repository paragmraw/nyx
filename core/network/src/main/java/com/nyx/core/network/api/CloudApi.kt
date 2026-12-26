package com.nyx.core.network.api

interface CloudApi {
  /** Unified entry point: returns authenticate options if account exists (or username omitted), or register options if new. */
  suspend fun beginPasskeyFlow(
    username: String?,
    deviceLabel: String
  ): PasskeyBeginResponse

  /** Requests WebAuthn registration options (new account if [username] is non-null, or add passkey if signed in). */
  suspend fun beginPasskeyRegistration(
    username: String?,
    displayName: String?,
    deviceLabel: String
  ): PasskeyOptionsResponse

  /** Completes WebAuthn registration and returns tokens plus the persisted passkey summary. */
  suspend fun completePasskeyRegistration(
    challengeId: String,
    credentialJson: String,
    deviceLabel: String,
    authenticated: Boolean
  ): PasskeyRegistrationResponse

  /** Requests WebAuthn assertion options for discoverable or username-hinted passkey sign-in. */
  suspend fun beginPasskeyAuthentication(username: String?): PasskeyOptionsResponse

  /** Verifies a WebAuthn assertion and issues a new RefreshTokenFamily session. */
  suspend fun completePasskeyAuthentication(
    challengeId: String,
    credentialJson: String,
    deviceLabel: String
  ): AuthResponse

  suspend fun listPasskeys(): List<PasskeyCredentialSummary>
  suspend fun deletePasskey(passkeyId: String)
  suspend fun listDevices(): List<LinkedDeviceSummary>
  suspend fun revokeDevice(familyId: String)

  /** Creates a short-lived QR/code pairing request on an unauthenticated device. */
  suspend fun createPairing(deviceLabel: String): PairingCreateResponse

  /** Looks up a pending pairing request by QR token or short code on a signed-in device. */
  suspend fun lookupPairing(
    pairingId: String?,
    qrToken: String?,
    shortCode: String?
  ): PairingLookupResponse

  /** Approves a pending pairing request and issues an independent RefreshTokenFamily for the new device. */
  suspend fun approvePairing(
    pairingId: String?,
    qrToken: String?,
    shortCode: String?
  ): PairingApproveResponse

  /** Polls pairing status using the creator's secret [pollToken]. */
  suspend fun pollPairingStatus(pairingId: String, pollToken: String): PairingStatusResponse

  /** Cancels a pending pairing request using the creator's secret [pollToken]. */
  suspend fun cancelPairing(pairingId: String, pollToken: String)

  suspend fun logout()
  suspend fun pull(cursor: Long, limit: Int = 200): PullResponse
  suspend fun push(request: PushRequest): PushResponse
}

open class CloudApiException(
  val httpStatus: Int,
  message: String,
  val detail: String? = null
) : Exception(message)

class AuthenticationRequiredException : CloudApiException(401, "Sign in to use cloud sync.")

class SessionExpiredException : CloudApiException(
  401,
  "Your cloud session expired and could not be refreshed. Sign in again; local data is unchanged."
)
