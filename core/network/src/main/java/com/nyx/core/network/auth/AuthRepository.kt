package com.nyx.core.network.auth

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.CloudApi
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingApproveResponse
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class AuthState(
  val isSignedIn: Boolean = false,
  val accountId: String? = null,
  val username: String? = null,
  val displayName: String? = null,
  val isBusy: Boolean = false,
  val error: String? = null,
  /** Neutral, non-error feedback such as "Passkey prompt was cancelled." */
  val notice: String? = null,
  val configurationMessage: String? = null
)

internal enum class AuthAttempt {
  SIGN_IN,
  REGISTER,
  ADD_PASSKEY,
  PAIRING_CREATE,
  PAIRING_POLL,
  PAIRING_LOOKUP,
  PAIRING_APPROVE,
  MANAGE
}

/**
 * Owns passwordless authentication against the Nyx backend via WebAuthn/FIDO2 passkeys and
 * short-lived QR/code device-to-device linking.
 */
@Singleton
class AuthRepository @Inject constructor(
  private val api: CloudApi,
  private val sessionStore: SessionStore,
  private val config: CloudConfig
) {
  private data class Operation(
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val operation = MutableStateFlow(Operation())

  val state: StateFlow<AuthState> = combine(sessionStore.session, operation) { session, op ->
    AuthState(
      isSignedIn = session != null,
      accountId = session?.user?.id,
      username = session?.user?.username,
      displayName = session?.user?.displayName,
      isBusy = op.busy,
      error = op.error,
      notice = op.notice,
      configurationMessage = config.validationError()
    )
  }.stateIn(
    scope,
    SharingStarted.Eagerly,
    AuthState(configurationMessage = config.validationError())
  )

  /**
   * Unified passwordless entry point: signs in if the account exists (or [username] is blank),
   * or creates a new account with a passkey if [username] does not exist yet.
   */
  suspend fun continueWithPasskey(
    passkeyClient: PasskeyCredentialClient,
    deviceLabel: String,
    username: String? = null
  ): Result<Unit> {
    val cleanedUsername = username?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanedUsername != null) {
      registrationError(cleanedUsername)?.let { return reject(it) }
    }
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Sign-in is already in progress."))
    }
    operation.value = Operation(busy = true)
    var flowAttempt = AuthAttempt.SIGN_IN
    return try {
      config.requireApiBaseUrl()
      val cleanedLabel = cleanDeviceLabel(deviceLabel)
      val begin = api.beginPasskeyFlow(
        username = cleanedUsername,
        deviceLabel = cleanedLabel
      )
      when (begin.flow) {
        "register" -> {
          flowAttempt = AuthAttempt.REGISTER
          val credentialJson = passkeyClient.createPasskey(begin.optionsJson).getOrThrow()
          val response = api.completePasskeyRegistration(
            challengeId = begin.challengeId,
            credentialJson = credentialJson,
            deviceLabel = cleanedLabel,
            authenticated = false
          )
          sessionStore.save(response.toAuthResponse())
          operation.value = Operation()
          Result.success(Unit)
        }
        "authenticate" -> {
          flowAttempt = AuthAttempt.SIGN_IN
          val credentialJson = passkeyClient.getPasskey(begin.optionsJson).getOrThrow()
          val response = api.completePasskeyAuthentication(
            challengeId = begin.challengeId,
            credentialJson = credentialJson,
            deviceLabel = cleanedLabel
          )
          sessionStore.save(response)
          operation.value = Operation()
          Result.success(Unit)
        }
        else -> {
          val msg = "Unexpected passkey response from server. Please try again."
          operation.value = Operation(error = msg)
          Result.failure(IllegalStateException(msg))
        }
      }
    } catch (cancelled: PasskeyCancelledException) {
      val notice = if (flowAttempt == AuthAttempt.REGISTER) {
        "Account creation was cancelled."
      } else {
        "Passkey sign-in was cancelled."
      }
      operation.value = Operation(notice = notice)
      Result.failure(cancelled)
    } catch (noCred: PasskeyNoCredentialException) {
      val msg = if (cleanedUsername != null) {
        "Account \"$cleanedUsername\" exists, but no passkey for it was found on this device. " +
          "Tap \"Link via QR or Code\" below to sign in from a signed-in device."
      } else {
        "No saved passkey found on this device. Enter a username above to create an account, " +
          "or tap \"Link via QR or Code\"."
      }
      operation.value = Operation(error = msg)
      Result.failure(noCred)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(flowAttempt, error)
    }
  }

  /** Signs in to an existing account with a device passkey via [PasskeyCredentialClient]. */
  suspend fun signInWithPasskey(
    passkeyClient: PasskeyCredentialClient,
    deviceLabel: String,
    usernameHint: String? = null
  ): Result<Unit> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Sign-in is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val cleanedHint = usernameHint?.trim()?.takeIf { it.isNotEmpty() }
      val cleanedLabel = cleanDeviceLabel(deviceLabel)
      val options = api.beginPasskeyAuthentication(cleanedHint)
      val credentialJson = passkeyClient.getPasskey(options.optionsJson).getOrThrow()
      val response = api.completePasskeyAuthentication(
        challengeId = options.challengeId,
        credentialJson = credentialJson,
        deviceLabel = cleanedLabel
      )
      sessionStore.save(response)
      operation.value = Operation()
      Result.success(Unit)
    } catch (cancelled: PasskeyCancelledException) {
      operation.value = Operation(notice = "Passkey sign-in was cancelled.")
      Result.failure(cancelled)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.SIGN_IN, error)
    }
  }

  /** Creates a new account with a passkey and establishes a signed-in session. */
  suspend fun registerWithPasskey(
    passkeyClient: PasskeyCredentialClient,
    username: String,
    deviceLabel: String
  ): Result<Unit> {
    val cleanedUsername = username.trim()
    registrationError(cleanedUsername)?.let { return reject(it) }
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Sign-in is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val cleanedLabel = cleanDeviceLabel(deviceLabel)
      val options = api.beginPasskeyRegistration(
        username = cleanedUsername,
        displayName = cleanedUsername,
        deviceLabel = cleanedLabel
      )
      val credentialJson = passkeyClient.createPasskey(options.optionsJson).getOrThrow()
      val response = api.completePasskeyRegistration(
        challengeId = options.challengeId,
        credentialJson = credentialJson,
        deviceLabel = cleanedLabel,
        authenticated = false
      )
      sessionStore.save(response.toAuthResponse())
      operation.value = Operation()
      Result.success(Unit)
    } catch (cancelled: PasskeyCancelledException) {
      operation.value = Operation(notice = "Passkey creation was cancelled.")
      Result.failure(cancelled)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.REGISTER, error)
    }
  }

  /** Enrolls an additional passkey onto the currently signed-in account. */
  suspend fun addPasskey(
    passkeyClient: PasskeyCredentialClient,
    deviceLabel: String
  ): Result<PasskeyCredentialSummary> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another auth action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val cleanedLabel = cleanDeviceLabel(deviceLabel)
      val options = api.beginPasskeyRegistration(
        username = null,
        displayName = null,
        deviceLabel = cleanedLabel
      )
      val credentialJson = passkeyClient.createPasskey(options.optionsJson).getOrThrow()
      val response = api.completePasskeyRegistration(
        challengeId = options.challengeId,
        credentialJson = credentialJson,
        deviceLabel = cleanedLabel,
        authenticated = true
      )
      val summary = response.passkey
        ?: api.listPasskeys().firstOrNull()
        ?: PasskeyCredentialSummary(
          id = options.challengeId,
          credentialId = "",
          deviceLabel = cleanedLabel,
          createdAt = ""
        )
      operation.value = Operation(notice = "Passkey added for $cleanedLabel.")
      Result.success(summary)
    } catch (cancelled: PasskeyCancelledException) {
      operation.value = Operation(notice = "Passkey creation was cancelled.")
      Result.failure(cancelled)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.ADD_PASSKEY, error)
    }
  }

  /** Opens a short-lived QR/code pairing request on an unauthenticated device. */
  suspend fun startPairing(deviceLabel: String): Result<PairingCreateResponse> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another auth action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val created = api.createPairing(cleanDeviceLabel(deviceLabel))
      operation.value = Operation()
      Result.success(created)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.PAIRING_CREATE, error)
    }
  }

  /**
   * Polls [pairingId] until an already signed-in device approves it, a terminal HTTP status occurs,
   * [expiresAtMillis] elapses, or the coroutine is cancelled (which notifies the server to cancel).
   */
  suspend fun pollPairingUntilCompleted(
    pairingId: String,
    pollToken: String,
    expiresAtMillis: Long
  ): Result<Unit> {
    operation.update { it.copy(error = null, notice = null) }
    try {
      config.requireApiBaseUrl()
      while (System.currentTimeMillis() < expiresAtMillis) {
        val outcome = try {
          api.pollPairingStatus(pairingId, pollToken)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: CloudApiException) {
          when (error.httpStatus) {
            in TERMINAL_POLLING_STATUSES -> return fail(AuthAttempt.PAIRING_POLL, error)
            in TRANSIENT_POLLING_STATUSES -> null
            else -> return fail(AuthAttempt.PAIRING_POLL, error)
          }
        } catch (_: IOException) {
          null
        } catch (error: Throwable) {
          return fail(AuthAttempt.PAIRING_POLL, error)
        }

        if (outcome != null) {
          when (outcome.status.lowercase()) {
            "approved" -> {
              val tokens = outcome.tokens
                ?: return fail(
                  AuthAttempt.PAIRING_POLL,
                  IllegalStateException("Pairing approved without session tokens.")
                )
              sessionStore.save(tokens)
              operation.value = Operation(notice = "Device linked and signed in.")
              return Result.success(Unit)
            }
            "expired" -> {
              val msg = "Pairing code expired. Generate a new one."
              operation.value = Operation(error = msg)
              return Result.failure(IllegalStateException(msg))
            }
            "cancelled" -> {
              val msg = "Pairing was cancelled."
              operation.value = Operation(error = msg)
              return Result.failure(IllegalStateException(msg))
            }
            "consumed" -> {
              val msg = "Pairing code has already been used."
              operation.value = Operation(error = msg)
              return Result.failure(IllegalStateException(msg))
            }
          }
        }

        val remainingMillis = expiresAtMillis - System.currentTimeMillis()
        if (remainingMillis <= 0L) break
        delay(minOf(PAIRING_POLL_INTERVAL_MS, remainingMillis))
      }

      withContext(NonCancellable) {
        runCatching { api.cancelPairing(pairingId, pollToken) }
      }
      val msg = "Pairing code expired. Generate a new one."
      operation.value = Operation(error = msg)
      return Result.failure(IllegalStateException(msg))
    } catch (cancelled: CancellationException) {
      withContext(NonCancellable) {
        runCatching { api.cancelPairing(pairingId, pollToken) }
      }
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      return fail(AuthAttempt.PAIRING_POLL, error)
    }
  }

  /** Looks up a pending pairing request from either a `nyx://pair?...` QR payload or raw short code. */
  suspend fun lookupPairing(qrPayloadOrCode: String): Result<PairingLookupResponse> {
    val trimmed = qrPayloadOrCode.trim()
    if (trimmed.isEmpty()) {
      return reject("Enter a pairing code or scan a QR code.")
    }
    val params = parseLookupParams(trimmed)
      ?: return reject(
        if (trimmed.startsWith("nyx://", ignoreCase = true)) {
          "Invalid pairing QR code."
        } else {
          "Enter the full pairing code."
        }
      )

    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another auth action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val lookup = api.lookupPairing(
        pairingId = params.pairingId,
        qrToken = params.qrToken,
        shortCode = params.shortCode
      )
      operation.value = Operation()
      Result.success(lookup)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.PAIRING_LOOKUP, error)
    }
  }

  /** Approves a previously looked-up pairing request on the already signed-in device. */
  suspend fun approvePairing(lookup: PairingLookupResponse): Result<PairingApproveResponse> {
    val normalizedCode = normalizeShortCode(lookup.shortCode)
    if (normalizedCode.isEmpty()) {
      return reject("Invalid pairing code.")
    }
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another auth action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val approved = api.approvePairing(
        pairingId = null,
        qrToken = null,
        shortCode = normalizedCode
      )
      operation.value = Operation(notice = "Approved linking for ${approved.deviceLabel}.")
      Result.success(approved)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.PAIRING_APPROVE, error)
    }
  }

  /** Loads the signed-in user's registered passkeys and active linked device sessions. */
  suspend fun loadPasskeysAndDevices():
    Result<Pair<List<PasskeyCredentialSummary>, List<LinkedDeviceSummary>>> {
    return try {
      config.requireApiBaseUrl()
      val result = coroutineScope {
        val passkeysDeferred = async { api.listPasskeys() }
        val devicesDeferred = async { api.listDevices() }
        passkeysDeferred.await() to devicesDeferred.await()
      }
      Result.success(result)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Throwable) {
      Result.failure(error)
    }
  }

  suspend fun deletePasskey(id: String): Result<Unit> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another auth action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      api.deletePasskey(id)
      operation.value = Operation(notice = "Passkey removed.")
      Result.success(Unit)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.MANAGE, error)
    }
  }

  suspend fun revokeDevice(familyId: String): Result<Unit> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another auth action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      api.revokeDevice(familyId)
      operation.value = Operation(notice = "Device session revoked.")
      Result.success(Unit)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.MANAGE, error)
    }
  }

  fun clearMessages() {
    operation.update { it.copy(error = null, notice = null) }
  }

  private fun <T> reject(message: String): Result<T> {
    operation.value = Operation(error = message)
    return Result.failure(IllegalArgumentException(message))
  }

  private fun <T> fail(attempt: AuthAttempt, error: Throwable): Result<T> {
    operation.value = Operation(error = failureMessage(error, attempt))
    return Result.failure(error)
  }

  internal fun registrationError(username: String): String? = when {
    username.isBlank() -> "Enter a username."
    !USERNAME_PATTERN.matches(username) ->
      "Usernames are 3-32 characters: letters, numbers, dot, dash or underscore."
    else -> null
  }

  private data class ParsedLookupParams(
    val pairingId: String? = null,
    val qrToken: String? = null,
    val shortCode: String? = null
  )

  private fun parseLookupParams(trimmed: String): ParsedLookupParams? {
    if (trimmed.startsWith("nyx://", ignoreCase = true)) {
      val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
      if (!uri.scheme.equals("nyx", ignoreCase = true) ||
        !uri.host.equals("pair", ignoreCase = true)
      ) {
        return null
      }
      val queryParams = parseQueryParams(uri.rawQuery.orEmpty())
      val id = queryParams["id"]?.trim()?.takeIf { it.isNotEmpty() }
      val token = queryParams["token"]?.trim()?.takeIf { it.isNotEmpty() }
      if (id != null && token != null) {
        return ParsedLookupParams(pairingId = id, qrToken = token)
      }
      val code = queryParams["code"]?.let(::normalizeShortCode)?.takeIf { it.length >= 4 }
      return code?.let { ParsedLookupParams(shortCode = it) }
    }
    val normalized = normalizeShortCode(trimmed)
    return if (normalized.length >= 4) ParsedLookupParams(shortCode = normalized) else null
  }

  private fun parseQueryParams(rawQuery: String): Map<String, String> {
    if (rawQuery.isBlank()) return emptyMap()
    return rawQuery.split("&")
      .mapNotNull { part ->
        val idx = part.indexOf('=')
        if (idx <= 0) return@mapNotNull null
        val key = runCatching {
          URLDecoder.decode(part.substring(0, idx), Charsets.UTF_8.name())
        }.getOrNull() ?: return@mapNotNull null
        val value = runCatching {
          URLDecoder.decode(part.substring(idx + 1), Charsets.UTF_8.name())
        }.getOrNull() ?: return@mapNotNull null
        key to value
      }
      .toMap()
  }

  private fun normalizeShortCode(raw: String): String =
    raw.uppercase().filter { it.isLetterOrDigit() }

  private fun cleanDeviceLabel(raw: String): String =
    raw.trim().ifEmpty { DEFAULT_DEVICE_LABEL }.take(128)

  internal fun failureMessage(error: Throwable, attempt: AuthAttempt): String = when (error) {
    is PasskeyCancelledException -> error.message ?: "Passkey prompt was cancelled."
    is CloudApiException -> when (error.detail) {
      "account_has_no_passkeys" ->
        "This account has no passkeys registered yet. Use a different username or contact the app owner."
      "registration_closed" ->
        "No account found with that username, and new account creation is closed. Double-check your username or link via QR."
      "username_taken" ->
        "That username was just registered. Tap Continue with Passkey again to sign in."
      "invalid_passkey" ->
        "Passkey verification failed. Try again or link this device via QR/code."
      "invalid_passkey_registration" ->
        "Passkey registration could not be verified. Try again."
      "challenge_expired" -> "Passkey prompt timed out. Try again."
      "challenge_already_used" -> "Passkey challenge was already used. Try again."
      "pairing_expired" -> "Pairing code expired. Generate a new one."
      "pairing_cancelled" -> "Pairing was cancelled."
      "pairing_already_used" -> "Pairing code has already been used."
      "pairing_not_found" -> "Pairing code not found. Check the code and try again."
      "too_many_pairing_attempts" -> "Too many attempts. Wait a moment and try again."
      "rate_limited" -> "Too many attempts. Wait a minute and try again."
      "pairing_busy" -> "Too many pending pairing requests right now. Try again shortly."
      "invalid_poll_token" -> "Pairing session is invalid. Generate a new code."
      else -> when (error.httpStatus) {
        401 -> when (attempt) {
          AuthAttempt.SIGN_IN ->
            "Passkey verification failed. Try again or link this device via QR/code."
          else -> "Sign in again to continue."
        }
        403 -> when (attempt) {
          AuthAttempt.REGISTER -> "Account registration is closed on this server."
          else -> "You do not have permission to perform this action."
        }
        404 -> when (attempt) {
          AuthAttempt.PAIRING_LOOKUP,
          AuthAttempt.PAIRING_APPROVE,
          AuthAttempt.PAIRING_POLL -> "Pairing code not found. Check the code and try again."
          else -> "Requested item was not found."
        }
        409 -> when (attempt) {
          AuthAttempt.REGISTER -> "That username is already taken. Choose another one."
          AuthAttempt.PAIRING_LOOKUP,
          AuthAttempt.PAIRING_APPROVE,
          AuthAttempt.PAIRING_POLL -> "Pairing code has already been used."
          else -> "This request conflicts with the current state. Refresh and try again."
        }
        410 -> when (attempt) {
          AuthAttempt.PAIRING_LOOKUP,
          AuthAttempt.PAIRING_APPROVE,
          AuthAttempt.PAIRING_POLL -> "Pairing code expired. Generate a new one."
          else -> "This request has expired. Try again."
        }
        422 -> "Check the details you entered and try again."
        429 -> "Too many attempts. Wait a moment and try again."
        else -> "Nyx cloud rejected the request (HTTP ${error.httpStatus}). Try again shortly."
      }
    }
    is IOException -> "Cannot reach Nyx cloud. Check your connection and try again."
    else -> error.message?.takeUnless { it.isBlank() } ?: "That did not work. Try again."
  }

  /** Signs out locally even if the network is unavailable; Room data is never cleared. */
  suspend fun signOut(): Result<Unit> = withContext(Dispatchers.IO) {
    operation.update { it.copy(busy = true, error = null, notice = null) }
    var failure: Throwable? = null
    try {
      if (sessionStore.session.value != null && config.apiBaseUrl.isNotBlank()) api.logout()
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      failure = error
    }
    sessionStore.clear()
    operation.value = Operation(
      busy = false,
      error = failure?.let { "Signed out on this device. Server sign-out can be retried next time." }
    )
    failure?.let { Result.failure(it) } ?: Result.success(Unit)
  }

  private companion object {
    const val DEFAULT_DEVICE_LABEL = "Android device"
    const val PAIRING_POLL_INTERVAL_MS = 2_000L
    val USERNAME_PATTERN = Regex("^[A-Za-z0-9._-]{3,32}$")
    val TERMINAL_POLLING_STATUSES = setOf(400, 401, 403, 404, 409, 410)
    val TRANSIENT_POLLING_STATUSES = setOf(429, 502, 503, 504)
  }
}
