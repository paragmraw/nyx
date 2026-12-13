package com.nyx.core.network.auth

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudApi
import com.nyx.core.network.api.CloudApiException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
  /** Neutral, non-error feedback such as "password changed, sign in again". */
  val notice: String? = null,
  val configurationMessage: String? = null
)

/** Which credential operation failed; it selects the wording of the failure message. */
internal enum class AuthAttempt { SIGN_IN, REGISTER, RECOVER, CHANGE_PASSWORD }

/**
 * Owns username/password authentication against the Nyx backend. Credentials are sent only to
 * the configured API origin over the app's Ktor client and are never persisted: the encrypted
 * [SessionStore] keeps the issued tokens and public account metadata only.
 *
 * A forgotten password is reset with the account's recovery code rather than an email link,
 * because this service has no email provider. A code is minted at registration, can be re-issued
 * from Settings, and is rotated every time it is used.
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

  /**
   * The recovery code to display once. It is held only in memory: showing it a single time is the
   * whole point, and it must never be written to preferences or saved instance state.
   */
  private val mutableRecoveryCode = MutableStateFlow<String?>(null)
  val recoveryCode: StateFlow<String?> = mutableRecoveryCode.asStateFlow()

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

  /** Signs in to an existing account with a username and password. */
  suspend fun signIn(username: String, password: String): Result<Unit> {
    val cleanedUsername = username.trim()
    signInError(cleanedUsername, password)?.let { return reject(it) }
    return perform(AuthAttempt.SIGN_IN) { api.login(cleanedUsername, password) }
  }

  /** Creates an account, signs in to it, and exposes the new recovery code. */
  suspend fun register(username: String, password: String): Result<Unit> {
    val cleanedUsername = username.trim()
    registrationError(cleanedUsername, password)?.let { return reject(it) }
    return perform(AuthAttempt.REGISTER) { api.register(cleanedUsername, password) }
  }

  /** Resets a forgotten password with the account's recovery code, then signs in. */
  suspend fun recover(username: String, recoveryCode: String, newPassword: String): Result<Unit> {
    val cleanedUsername = username.trim()
    val cleanedCode = recoveryCode.trim()
    recoveryError(cleanedUsername, cleanedCode, newPassword)?.let { return reject(it) }
    return perform(AuthAttempt.RECOVER) { api.recover(cleanedUsername, cleanedCode, newPassword) }
  }

  /**
   * Changes the password of the signed-in account. The backend revokes every refresh family, so
   * the local session is dropped afterwards and the user signs in again with the new password.
   */
  suspend fun changePassword(currentPassword: String, newPassword: String): Result<Unit> {
    changePasswordError(currentPassword, newPassword)?.let { return reject(it) }
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another sign-in action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      api.changePassword(currentPassword, newPassword)
      // The refresh family is gone server-side; drop the local copy instead of failing later.
      sessionStore.clear()
      mutableRecoveryCode.value = null
      operation.value = Operation(notice = "Password changed. Sign in again with the new password.")
      Result.success(Unit)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.CHANGE_PASSWORD, error)
    }
  }

  /** Issues a fresh recovery code for the signed-in account and exposes it once. */
  suspend fun rotateRecoveryCode(): Result<Unit> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Another sign-in action is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      mutableRecoveryCode.value = api.rotateRecoveryCode()
      operation.value = Operation()
      Result.success(Unit)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(AuthAttempt.CHANGE_PASSWORD, error)
    }
  }

  fun clearRecoveryCode() {
    mutableRecoveryCode.value = null
  }

  fun clearMessages() {
    operation.update { it.copy(error = null, notice = null) }
  }

  private suspend fun perform(
    attempt: AuthAttempt,
    request: suspend () -> AuthResponse
  ): Result<Unit> {
    if (operation.value.busy) {
      return Result.failure(IllegalStateException("Sign-in is already in progress."))
    }
    operation.value = Operation(busy = true)
    return try {
      config.requireApiBaseUrl()
      val response = request()
      sessionStore.save(response)
      response.recoveryCode?.let { mutableRecoveryCode.value = it }
      operation.value = Operation()
      Result.success(Unit)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      fail(attempt, error)
    }
  }

  private fun reject(message: String): Result<Unit> {
    // Answer obvious typos locally: nothing that fails these rules can succeed server-side.
    operation.value = Operation(error = message)
    return Result.failure(IllegalArgumentException(message))
  }

  private fun fail(attempt: AuthAttempt, error: Throwable): Result<Unit> {
    operation.value = Operation(error = failureMessage(error, attempt))
    return Result.failure(error)
  }

  /** Mirrors the backend rules so the message names the field instead of a bare HTTP 422. */
  internal fun signInError(username: String, password: String): String? = when {
    username.isBlank() -> "Enter a username."
    password.isEmpty() -> "Enter a password."
    else -> null
  }

  internal fun registrationError(username: String, password: String): String? = when {
    username.isBlank() -> "Enter a username."
    !USERNAME_PATTERN.matches(username) ->
      "Usernames are 3-32 characters: letters, numbers, dot, dash or underscore."
    else -> passwordLengthError(password)
  }

  internal fun recoveryError(
    username: String,
    recoveryCode: String,
    newPassword: String
  ): String? = when {
    username.isBlank() -> "Enter a username."
    recoveryCode.isBlank() -> "Enter your recovery code."
    else -> passwordLengthError(newPassword)
  }

  internal fun changePasswordError(currentPassword: String, newPassword: String): String? = when {
    currentPassword.isEmpty() -> "Enter your current password."
    else -> passwordLengthError(newPassword)
  }

  private fun passwordLengthError(password: String): String? =
    if (password.length < MIN_PASSWORD_LENGTH) {
      "Passwords must be at least $MIN_PASSWORD_LENGTH characters."
    } else {
      null
    }

  /**
   * Turns a transport or HTTP failure into one actionable sentence. The backend answers a wrong
   * password and an unknown username with the same 401 so the client cannot become a username
   * oracle, and a wrong recovery code with the same shape, so the messages stay generic.
   *
   * Exposed to the module's test source set so the mapping is covered without a live server.
   */
  internal fun failureMessage(error: Throwable, attempt: AuthAttempt): String = when (error) {
    is CloudApiException -> when {
      error.httpStatus == 401 && attempt == AuthAttempt.RECOVER ->
        "That username and recovery code do not match."
      error.httpStatus == 401 -> "Incorrect username or password."
      error.httpStatus == 409 -> "That username is already taken. Choose another one."
      error.httpStatus == 429 -> "Too many attempts. Wait a moment and try again."
      error.httpStatus == 422 -> "Check the details you entered and try again."
      else -> "Nyx cloud rejected the request (HTTP ${error.httpStatus}). Try again shortly."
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
    mutableRecoveryCode.value = null
    operation.value = Operation(
      busy = false,
      error = failure?.let { "Signed out on this device. Server sign-out can be retried next time." }
    )
    failure?.let { Result.failure(it) } ?: Result.success(Unit)
  }

  private companion object {
    const val MIN_PASSWORD_LENGTH = 8
    val USERNAME_PATTERN = Regex("^[A-Za-z0-9._-]{3,32}$")
  }
}
