package com.nyx.auth

import android.content.Context
import android.content.ContextWrapper
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.fragment.app.FragmentActivity
import com.nyx.core.network.auth.PasskeyCancelledException
import com.nyx.core.network.auth.PasskeyCredentialClient
import com.nyx.core.network.auth.PasskeyNoCredentialException
import kotlinx.coroutines.CancellationException

/**
 * Unwraps Compose / Hilt [ContextWrapper] layers to locate the hosting [FragmentActivity].
 */
tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
  is FragmentActivity -> this
  is ContextWrapper -> baseContext.findFragmentActivity()
  else -> null
}

/**
 * [PasskeyCredentialClient] backed by Android's [CredentialManager] (FIDO2 / WebAuthn).
 */
class AndroidCredentialManagerPasskeyClient(
  private val activity: FragmentActivity?
) : PasskeyCredentialClient {

  override suspend fun createPasskey(requestJson: String): Result<String> {
    val host = activity
      ?: return Result.failure(
        IllegalStateException("An active screen is required to create a passkey.")
      )
    return try {
      val manager = CredentialManager.create(host)
      val response = manager.createCredential(
        context = host,
        request = CreatePublicKeyCredentialRequest(requestJson)
      )
      val publicKeyResponse = response as? CreatePublicKeyCredentialResponse
      val registrationJson = publicKeyResponse?.registrationResponseJson
      if (registrationJson.isNullOrBlank()) {
        Result.failure(
          IllegalStateException("Credential Manager returned an empty passkey registration payload.")
        )
      } else {
        Result.success(registrationJson)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (cancelled: CreateCredentialCancellationException) {
      Result.failure(
        PasskeyCancelledException(
          cancelled.errorMessage?.toString()?.takeIf { it.isNotBlank() }
            ?: "Passkey creation was cancelled."
        )
      )
    } catch (_: CreateCredentialNoCreateOptionException) {
      Result.failure(
        IllegalStateException(
          "No passkey provider is available on this device. Enable Google Password Manager or screen lock."
        )
      )
    } catch (configError: CreateCredentialProviderConfigurationException) {
      Result.failure(
        IllegalStateException(
          "Passkey provider is not configured on this device${detailSuffix(configError.errorMessage)}."
        )
      )
    } catch (domError: CreatePublicKeyCredentialDomException) {
      Result.failure(
        IllegalStateException(
          friendlyDomError(
            action = "creating a passkey",
            type = domError.domError.type,
            rawMessage = domError.errorMessage
          )
        )
      )
    } catch (error: CreateCredentialException) {
      Result.failure(
        IllegalStateException(
          "Passkey creation failed${detailSuffix(error.errorMessage)}."
        )
      )
    }
  }

  override suspend fun getPasskey(requestJson: String): Result<String> {
    val host = activity
      ?: return Result.failure(
        IllegalStateException("An active screen is required for passkey sign-in.")
      )
    return try {
      val manager = CredentialManager.create(host)
      val response = manager.getCredential(
        context = host,
        request = GetCredentialRequest(
          listOf(GetPublicKeyCredentialOption(requestJson))
        )
      )
      val credential = response.credential as? PublicKeyCredential
      val authJson = credential?.authenticationResponseJson
      if (authJson.isNullOrBlank()) {
        Result.failure(
          IllegalStateException("Credential Manager returned an empty passkey assertion payload.")
        )
      } else {
        Result.success(authJson)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (cancelled: GetCredentialCancellationException) {
      Result.failure(
        PasskeyCancelledException(
          cancelled.errorMessage?.toString()?.takeIf { it.isNotBlank() }
            ?: "Passkey sign-in was cancelled."
        )
      )
    } catch (_: NoCredentialException) {
      Result.failure(
        PasskeyNoCredentialException(
          "No passkey found for Nyx on this device. Link via QR/code or create an account."
        )
      )
    } catch (configError: GetCredentialProviderConfigurationException) {
      Result.failure(
        IllegalStateException(
          "Passkey provider is not configured on this device${detailSuffix(configError.errorMessage)}."
        )
      )
    } catch (domError: GetPublicKeyCredentialDomException) {
      Result.failure(
        IllegalStateException(
          friendlyDomError(
            action = "signing in with a passkey",
            type = domError.domError.type,
            rawMessage = domError.errorMessage
          )
        )
      )
    } catch (error: GetCredentialException) {
      Result.failure(
        IllegalStateException(
          "Passkey sign-in failed${detailSuffix(error.errorMessage)}."
        )
      )
    }
  }

  private fun friendlyDomError(action: String, type: String, rawMessage: CharSequence?): String {
    val normalized = type.lowercase()
    return when {
      "not_allowed" in normalized || "notallowed" in normalized ->
        "Passkey prompt was cancelled or timed out. Please try again."
      "invalid_state" in normalized || "invalidstate" in normalized ->
        "A passkey for this account is already saved on this device."
      "security" in normalized ->
        "Could not verify this app with the server domain. Make sure you're on the latest app version."
      "not_supported" in normalized || "notsupported" in normalized ->
        "Passkeys aren't supported by the selected provider on this device."
      "timeout" in normalized ->
        "The passkey request timed out. Please try again."
      else -> {
        val cleaned = rawMessage?.toString()?.trim().orEmpty()
        if (cleaned.isNotEmpty()) {
          "Something went wrong while $action: $cleaned"
        } else {
          "Something went wrong while $action. Please try again."
        }
      }
    }
  }

  private fun detailSuffix(raw: CharSequence?): String {
    val cleaned = raw?.toString()?.trim().orEmpty()
    return if (cleaned.isEmpty()) "" else ": $cleaned"
  }
}
