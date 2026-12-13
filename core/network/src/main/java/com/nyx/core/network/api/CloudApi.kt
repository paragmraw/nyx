package com.nyx.core.network.api

interface CloudApi {
  /** Creates an account and returns its first token pair. Fails with 409 on a taken username. */
  suspend fun register(username: String, password: String): AuthResponse

  /** Exchanges a username and password for a token pair. Fails with 401 on bad credentials. */
  suspend fun login(username: String, password: String): AuthResponse

  /**
   * Resets a forgotten password with the account's recovery code. Fails with 401 when the username
   * and code do not match. The response carries a freshly rotated code.
   */
  suspend fun recover(username: String, recoveryCode: String, newPassword: String): AuthResponse

  /** Changes the password of the signed-in account; every device is signed out as a result. */
  suspend fun changePassword(currentPassword: String, newPassword: String)

  /** Issues a new recovery code for the signed-in account, replacing any previous one. */
  suspend fun rotateRecoveryCode(): String

  suspend fun logout()
  suspend fun pull(cursor: Long, limit: Int = 200): PullResponse
  suspend fun push(request: PushRequest): PushResponse
}

open class CloudApiException(val httpStatus: Int, message: String) : Exception(message)

class AuthenticationRequiredException : CloudApiException(401, "Sign in to use cloud sync.")

class SessionExpiredException : CloudApiException(
  401,
  "Your cloud session expired and could not be refreshed. Sign in again; local data is unchanged."
)
