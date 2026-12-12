package com.example.core.network.auth

import android.content.Context
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.core.network.CloudConfig
import com.example.core.network.api.CloudApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
  val email: String? = null,
  val displayName: String? = null,
  val avatarUrl: String? = null,
  val isBusy: Boolean = false,
  val error: String? = null,
  val configurationMessage: String? = null
)

@Singleton
class AuthRepository @Inject constructor(
  private val api: CloudApi,
  private val sessionStore: SessionStore,
  private val googleAuthenticator: GoogleAuthenticator,
  private val config: CloudConfig
) {
  private data class Operation(val busy: Boolean = false, val error: String? = null)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val operation = MutableStateFlow(Operation())

  val state: StateFlow<AuthState> = combine(sessionStore.session, operation) { session, op ->
    AuthState(
      isSignedIn = session != null,
      accountId = session?.user?.id,
      email = session?.user?.email,
      displayName = session?.user?.displayName,
      avatarUrl = session?.user?.avatarUrl,
      isBusy = op.busy,
      error = op.error,
      configurationMessage = config.validationError()
    )
  }.stateIn(
    scope,
    SharingStarted.Eagerly,
    AuthState(configurationMessage = config.validationError())
  )

  suspend fun signIn(activityContext: Context): Result<Unit> {
    if (operation.value.busy) return Result.failure(IllegalStateException("Sign-in is already in progress."))
    operation.update { it.copy(busy = true, error = null) }
    return try {
      config.requireApiBaseUrl()
      config.requireGoogleWebClientId()
      val idToken = googleAuthenticator.getIdToken(activityContext)
      val response = api.authenticateGoogle(idToken)
      sessionStore.save(response)
      operation.value = Operation()
      Result.success(Unit)
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      val message = when (error) {
        is GetCredentialCancellationException -> "Google sign-in was cancelled."
        is NoCredentialException -> "No Google account is available. Add an account and try again."
        else -> error.message?.takeUnless { it.isBlank() } ?: "Google sign-in failed. Try again."
      }
      operation.value = Operation(busy = false, error = message)
      Result.failure(error)
    }
  }

  /** Signs out locally even if the network is unavailable; Room data is never cleared. */
  suspend fun signOut(): Result<Unit> = withContext(Dispatchers.IO) {
    operation.update { it.copy(busy = true, error = null) }
    var failure: Throwable? = null
    try {
      if (sessionStore.session.value != null && config.apiBaseUrl.isNotBlank()) api.logout()
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      failure = error
    }
    try {
      googleAuthenticator.clearCredentialState()
    } catch (cancelled: CancellationException) {
      operation.update { it.copy(busy = false) }
      throw cancelled
    } catch (error: Throwable) {
      if (failure == null) failure = error
    }
    sessionStore.clear()
    operation.value = Operation(
      busy = false,
      error = failure?.let { "Signed out on this device. Server sign-out can be retried next time." }
    )
    failure?.let { Result.failure(it) } ?: Result.success(Unit)
  }
}
