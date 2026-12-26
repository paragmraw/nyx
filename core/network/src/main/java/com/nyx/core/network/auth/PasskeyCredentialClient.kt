package com.nyx.core.network.auth

/**
 * Abstracts Android Credential Manager passkey creation and assertion so `:core:network`
 * stays decoupled from Android `Activity` and unit tests can supply deterministic responses.
 */
interface PasskeyCredentialClient {
  suspend fun createPasskey(requestJson: String): Result<String>
  suspend fun getPasskey(requestJson: String): Result<String>
}

/**
 * Signals that the user dismissed or cancelled the system passkey sheet without error.
 */
class PasskeyCancelledException(
  message: String = "Passkey prompt was cancelled."
) : Exception(message)

/**
 * Signals that no matching passkey credential was found on the device.
 */
class PasskeyNoCredentialException(
  message: String = "No passkey found on this device."
) : IllegalStateException(message)
