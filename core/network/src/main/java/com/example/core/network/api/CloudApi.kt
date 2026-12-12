package com.example.core.network.api

interface CloudApi {
  suspend fun authenticateGoogle(idToken: String): AuthResponse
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
