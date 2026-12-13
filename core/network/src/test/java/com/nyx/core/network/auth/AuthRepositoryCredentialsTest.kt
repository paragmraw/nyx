package com.nyx.core.network.auth

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudApi
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.CloudUser
import com.nyx.core.network.api.PullResponse
import com.nyx.core.network.api.PushRequest
import com.nyx.core.network.api.PushResponse
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers username/password validation, failure messages, session persistence and the recovery-code
 * flow. Nothing here touches the network: the API is a fake, so the tests stay hermetic and instant.
 */
class AuthRepositoryCredentialsTest {

  private val user = CloudUser("user-1", "nyx-user", "Nyx User")
  private val success = AuthResponse("access", "refresh", "bearer", 3_600, user)
  private val withCode = success.copy(recoveryCode = "K7QM-3ZP4-AAAA-BBBB")

  private open class FakeApi(
    var loginResult: () -> AuthResponse = { error("unexpected login") },
    var registerResult: () -> AuthResponse = { error("unexpected register") },
    var recoverResult: () -> AuthResponse = { error("unexpected recover") },
    var changePasswordResult: () -> Unit = { error("unexpected change password") },
    var rotateCodeResult: () -> String = { error("unexpected recovery-code rotation") }
  ) : CloudApi {
    override suspend fun register(username: String, password: String): AuthResponse = registerResult()

    override suspend fun login(username: String, password: String): AuthResponse = loginResult()

    override suspend fun recover(
      username: String,
      recoveryCode: String,
      newPassword: String
    ): AuthResponse = recoverResult()

    override suspend fun changePassword(currentPassword: String, newPassword: String) =
      changePasswordResult()

    override suspend fun rotateRecoveryCode(): String = rotateCodeResult()

    override suspend fun logout() = Unit

    override suspend fun pull(cursor: Long, limit: Int): PullResponse = error("never called")

    override suspend fun push(request: PushRequest): PushResponse = error("never called")
  }

  private class FakeStore : SessionStore {
    private val mutable = MutableStateFlow<CloudSession?>(null)
    override val session: StateFlow<CloudSession?> = mutable
    var saved: AuthResponse? = null

    override suspend fun readTokens(): StoredTokens? = saved?.let {
      StoredTokens(it.accessToken, it.refreshToken, Long.MAX_VALUE, it.user)
    }

    override suspend fun save(response: AuthResponse) {
      saved = response
      mutable.value = CloudSession(response.user, Long.MAX_VALUE)
    }

    override suspend fun clear() {
      saved = null
      mutable.value = null
    }
  }

  private fun repository(
    api: FakeApi = FakeApi(),
    store: SessionStore = FakeStore()
  ) = AuthRepository(api, store, CloudConfig("https://nyx.test"))

  @Test
  fun `sign in stores the session and exposes the username`() = runBlocking {
    // runBlocking, not runTest: the repository publishes state from its own Dispatchers.Default
    // scope, and runTest's virtual clock would fast-forward past the timeout before that real
    // thread emitted. Here the timeout is wall-clock time, so the wait is deterministic.
    val store = FakeStore()
    val repository = repository(FakeApi(loginResult = { success }), store)

    val result = repository.signIn("  nyx-user  ", "correct horse battery")

    assertTrue(result.isSuccess)
    assertEquals(success, store.saved)
    val state = withTimeout(5_000) { repository.state.first { it.isSignedIn } }
    assertEquals("nyx-user", state.username)
    assertNull(state.error)
  }

  @Test
  fun `register exposes the recovery code once and forgets it on request`() = runTest {
    val repository = repository(FakeApi(registerResult = { withCode }))

    val result = repository.register("nyx-user", "correct horse battery")

    assertTrue(result.isSuccess)
    assertEquals("K7QM-3ZP4-AAAA-BBBB", repository.recoveryCode.value)
    repository.clearRecoveryCode()
    assertNull(repository.recoveryCode.value)
  }

  @Test
  fun `login never shows a recovery code`() = runTest {
    val repository = repository(FakeApi(loginResult = { success }))

    repository.signIn("nyx-user", "correct horse battery")

    assertNull(repository.recoveryCode.value)
  }

  @Test
  fun `recover signs in with the rotated code`() = runTest {
    val store = FakeStore()
    val repository = repository(FakeApi(recoverResult = { withCode }), store)

    val result = repository.recover("nyx-user", " k7qm 3zp4 aaaa bbbb ", "brand new password")

    assertTrue(result.isSuccess)
    assertNotNull(store.saved)
    assertEquals("K7QM-3ZP4-AAAA-BBBB", repository.recoveryCode.value)
  }

  @Test
  fun `blank fields are rejected locally with a field specific message`() = runTest {
    val repository = repository(FakeApi(loginResult = { error("the network must not be used") }))

    assertEquals("Enter a username.", repository.signIn("   ", "correct horse battery").exceptionOrNull()?.message)
    assertEquals("Enter a password.", repository.signIn("nyx-user", "").exceptionOrNull()?.message)
    assertEquals(
      "Enter your recovery code.",
      repository.recover("nyx-user", "  ", "correct horse battery").exceptionOrNull()?.message
    )
    assertEquals(
      "Enter your current password.",
      repository.changePassword("", "brand new password").exceptionOrNull()?.message
    )
  }

  @Test
  fun `registration enforces the server rules before sending`() = runTest {
    val repository = repository(FakeApi(registerResult = { error("the network must not be used") }))

    val shortName = repository.register("ab", "correct horse battery").exceptionOrNull()?.message
    val shortPassword = repository.register("nyx-user", "short").exceptionOrNull()?.message
    val illegalName = repository.register("bad name", "correct horse battery").exceptionOrNull()?.message

    assertTrue(shortName.orEmpty(), shortName.orEmpty().contains("3-32"))
    assertTrue(shortPassword.orEmpty(), shortPassword.orEmpty().contains("at least 8"))
    assertTrue(illegalName.orEmpty(), illegalName.orEmpty().contains("3-32"))
  }

  @Test
  fun `a new password must meet the length rule when recovering or changing`() = runTest {
    val repository = repository()

    assertTrue(
      repository.recover("nyx-user", "K7QM-3ZP4-AAAA-BBBB", "short")
        .exceptionOrNull()?.message.orEmpty().contains("at least 8")
    )
    assertTrue(
      repository.changePassword("correct horse battery", "short")
        .exceptionOrNull()?.message.orEmpty().contains("at least 8")
    )
  }

  @Test
  fun `change password drops the local session and reports what happened`() = runBlocking {
    val store = FakeStore()
    store.save(success)
    val repository = repository(FakeApi(changePasswordResult = { Unit }), store)

    val result = repository.changePassword("correct horse battery", "brand new password")

    assertTrue(result.isSuccess)
    assertNull(store.saved)
    val state = withTimeout(5_000) { repository.state.first { !it.isSignedIn && it.notice != null } }
    assertTrue(state.notice.orEmpty().contains("Sign in again"))
    assertNull(state.error)
  }

  @Test
  fun `recovery code can be reissued from settings`() = runTest {
    val store = FakeStore()
    store.save(success)
    val repository = repository(FakeApi(rotateCodeResult = { "ZZZZ-YYYY-XXXX-WWWW" }), store)

    val result = repository.rotateRecoveryCode()

    assertTrue(result.isSuccess)
    assertEquals("ZZZZ-YYYY-XXXX-WWWW", repository.recoveryCode.value)
    // Reissuing a code must not sign the device out.
    assertNotNull(store.saved)
  }

  @Test
  fun `sign out forgets a pending recovery code`() = runTest {
    val store = FakeStore()
    store.save(withCode)
    val repository = repository(FakeApi(), store)
    repository.register("nyx-user", "correct horse battery")
    repository.clearRecoveryCode()

    repository.signOut()

    assertNull(store.saved)
    assertNull(repository.recoveryCode.value)
  }

  @Test
  fun `wrong password reports one generic credential message`() {
    // The backend answers an unknown username and a bad password identically; the client must not
    // reintroduce the distinction.
    val message = repository().failureMessage(
      CloudApiException(401, "invalid_credentials"),
      AuthAttempt.SIGN_IN
    )

    assertEquals("Incorrect username or password.", message)
  }

  @Test
  fun `wrong recovery code names the code, not the password`() {
    val message = repository().failureMessage(
      CloudApiException(401, "invalid_recovery_code"),
      AuthAttempt.RECOVER
    )

    assertTrue(message, message.contains("recovery code"))
  }

  @Test
  fun `taken username explains what to do next`() {
    val message = repository().failureMessage(CloudApiException(409, "username_taken"), AuthAttempt.REGISTER)

    assertTrue(message, message.contains("already taken"))
  }

  @Test
  fun `validation failure asks the user to check the details`() {
    val message = repository().failureMessage(CloudApiException(422, "invalid"), AuthAttempt.REGISTER)

    assertTrue(message, message.contains("Check the details"))
  }

  @Test
  fun `unreachable server blames the connection`() {
    val message = repository().failureMessage(IOException("no route to host"), AuthAttempt.SIGN_IN)

    assertTrue(message, message.contains("Cannot reach Nyx cloud"))
  }

  @Test
  fun `unexpected http status keeps the status for debugging`() {
    val message = repository().failureMessage(CloudApiException(500, "boom"), AuthAttempt.CHANGE_PASSWORD)

    assertTrue(message, message.contains("500"))
  }

  @Test
  fun `sign out clears the session even when the server call fails`() = runBlocking {
    val store = FakeStore()
    store.save(success)
    val api = object : FakeApi() {
      override suspend fun logout() = throw IOException("offline")
    }
    val repository = repository(api, store)

    val result = repository.signOut()

    assertTrue(result.isFailure)
    assertNull(store.saved)
    // signOut clears the session store before it publishes the error, so wait for the state that
    // carries the message rather than for the first signed-out emission.
    val state = withTimeout(5_000) { repository.state.first { !it.isSignedIn && it.error != null } }
    assertNull(state.username)
    assertTrue(state.error.orEmpty().contains("Signed out on this device"))
  }
}
