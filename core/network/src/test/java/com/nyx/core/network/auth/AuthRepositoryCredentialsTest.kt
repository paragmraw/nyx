package com.nyx.core.network.auth

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudApi
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.CloudUser
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingApproveResponse
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PairingStatusResponse
import com.nyx.core.network.api.PasskeyBeginResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import com.nyx.core.network.api.PasskeyOptionsResponse
import com.nyx.core.network.api.PasskeyRegistrationResponse
import com.nyx.core.network.api.PullResponse
import com.nyx.core.network.api.PushRequest
import com.nyx.core.network.api.PushResponse
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers passwordless [AuthRepository] flows (passkey registration/sign-in/addition, QR/code
 * device pairing & polling, passkey/device management, and failure mapping) using deterministic fakes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthRepositoryCredentialsTest {

  private val user = CloudUser("user-1", "nyx-user", "Nyx User")
  private val authSuccess = AuthResponse("access", "refresh", "bearer", 3_600, user)
  private val passkeySummary = PasskeyCredentialSummary(
    id = "pk-1",
    credentialId = "cred-id-1",
    deviceLabel = "Pixel 9",
    transports = listOf("internal"),
    createdAt = "2026-12-26T07:00:00Z"
  )
  private val registrationSuccess = PasskeyRegistrationResponse(
    accessToken = authSuccess.accessToken,
    refreshToken = authSuccess.refreshToken,
    tokenType = authSuccess.tokenType,
    expiresIn = authSuccess.expiresIn,
    user = user,
    passkey = passkeySummary
  )

  private class FakePasskeyClient(
    var createResult: (String) -> Result<String> = { Result.success("""{"id":"new-cred"}""") },
    var getResult: (String) -> Result<String> = { Result.success("""{"id":"asserted-cred"}""") }
  ) : PasskeyCredentialClient {
    val createdRequests = mutableListOf<String>()
    val getRequests = mutableListOf<String>()

    override suspend fun createPasskey(requestJson: String): Result<String> {
      createdRequests += requestJson
      return createResult(requestJson)
    }

    override suspend fun getPasskey(requestJson: String): Result<String> {
      getRequests += requestJson
      return getResult(requestJson)
    }
  }

  private open class FakeApi : CloudApi {
    var beginFlowHandler: (String?, String) -> PasskeyBeginResponse = { username, _ ->
      if (username == null) {
        PasskeyBeginResponse("authenticate", "auth-chal-1", """{"challenge":"auth"}""", 300)
      } else {
        PasskeyBeginResponse("register", "reg-chal-1", """{"challenge":"reg"}""", 300)
      }
    }
    var beginRegisterHandler: (String?, String?, String) -> PasskeyOptionsResponse = { _, _, _ ->
      PasskeyOptionsResponse("reg-chal-1", """{"challenge":"reg"}""", 300)
    }
    var completeRegisterHandler: (String, String, String, Boolean) -> PasskeyRegistrationResponse =
      { _, _, _, _ -> error("unexpected completePasskeyRegistration") }
    var beginAuthHandler: (String?) -> PasskeyOptionsResponse = { _ ->
      PasskeyOptionsResponse("auth-chal-1", """{"challenge":"auth"}""", 300)
    }
    var completeAuthHandler: (String, String, String) -> AuthResponse =
      { _, _, _ -> error("unexpected completePasskeyAuthentication") }
    var listPasskeysHandler: () -> List<PasskeyCredentialSummary> = { emptyList() }
    var deletePasskeyHandler: (String) -> Unit = {}
    var listDevicesHandler: () -> List<LinkedDeviceSummary> = { emptyList() }
    var revokeDeviceHandler: (String) -> Unit = {}
    var createPairingHandler: (String) -> PairingCreateResponse = { error("unexpected createPairing") }
    var lookupPairingHandler: (String?, String?, String?) -> PairingLookupResponse =
      { _, _, _ -> error("unexpected lookupPairing") }
    var approvePairingHandler: (String?, String?, String?) -> PairingApproveResponse =
      { _, _, _ -> error("unexpected approvePairing") }
    var pollPairingHandler: suspend (String, String) -> PairingStatusResponse =
      { _, _ -> error("unexpected pollPairingStatus") }
    var cancelPairingHandler: suspend (String, String) -> Unit = { _, _ -> }
    var logoutHandler: () -> Unit = {}

    val cancelledPairings = mutableListOf<Pair<String, String>>()

    override suspend fun beginPasskeyFlow(
      username: String?,
      deviceLabel: String
    ): PasskeyBeginResponse = beginFlowHandler(username, deviceLabel)

    override suspend fun beginPasskeyRegistration(
      username: String?,
      displayName: String?,
      deviceLabel: String
    ): PasskeyOptionsResponse = beginRegisterHandler(username, displayName, deviceLabel)

    override suspend fun completePasskeyRegistration(
      challengeId: String,
      credentialJson: String,
      deviceLabel: String,
      authenticated: Boolean
    ): PasskeyRegistrationResponse =
      completeRegisterHandler(challengeId, credentialJson, deviceLabel, authenticated)

    override suspend fun beginPasskeyAuthentication(username: String?): PasskeyOptionsResponse =
      beginAuthHandler(username)

    override suspend fun completePasskeyAuthentication(
      challengeId: String,
      credentialJson: String,
      deviceLabel: String
    ): AuthResponse = completeAuthHandler(challengeId, credentialJson, deviceLabel)

    override suspend fun listPasskeys(): List<PasskeyCredentialSummary> = listPasskeysHandler()
    override suspend fun deletePasskey(passkeyId: String) = deletePasskeyHandler(passkeyId)
    override suspend fun listDevices(): List<LinkedDeviceSummary> = listDevicesHandler()
    override suspend fun revokeDevice(familyId: String) = revokeDeviceHandler(familyId)

    override suspend fun createPairing(deviceLabel: String): PairingCreateResponse =
      createPairingHandler(deviceLabel)

    override suspend fun lookupPairing(
      pairingId: String?,
      qrToken: String?,
      shortCode: String?
    ): PairingLookupResponse = lookupPairingHandler(pairingId, qrToken, shortCode)

    override suspend fun approvePairing(
      pairingId: String?,
      qrToken: String?,
      shortCode: String?
    ): PairingApproveResponse = approvePairingHandler(pairingId, qrToken, shortCode)

    override suspend fun pollPairingStatus(
      pairingId: String,
      pollToken: String
    ): PairingStatusResponse = pollPairingHandler(pairingId, pollToken)

    override suspend fun cancelPairing(pairingId: String, pollToken: String) {
      cancelledPairings += pairingId to pollToken
      cancelPairingHandler(pairingId, pollToken)
    }

    override suspend fun logout() = logoutHandler()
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
  fun `registerWithPasskey validates username locally before calling API or CredentialManager`() = runTest {
    val api = FakeApi().apply {
      beginRegisterHandler = { _, _, _ -> error("network must not be called") }
    }
    val client = FakePasskeyClient()
    val repo = repository(api, FakeStore())

    assertEquals(
      "Enter a username.",
      repo.registerWithPasskey(client, "   ", "Pixel 9").exceptionOrNull()?.message
    )
    assertTrue(
      repo.registerWithPasskey(client, "ab", "Pixel 9").exceptionOrNull()?.message.orEmpty().contains("3-32")
    )
    assertTrue(
      repo.registerWithPasskey(client, "bad name", "Pixel 9").exceptionOrNull()?.message.orEmpty().contains("3-32")
    )
    assertTrue(client.createdRequests.isEmpty())
  }

  @Test
  fun `registerWithPasskey creates passkey, verifies and persists session`() = runBlocking {
    val store = FakeStore()
    val api = FakeApi().apply {
      completeRegisterHandler = { challengeId, credentialJson, deviceLabel, authenticated ->
        assertEquals("reg-chal-1", challengeId)
        assertEquals("""{"id":"new-cred"}""", credentialJson)
        assertEquals("Pixel 9", deviceLabel)
        assertFalse(authenticated)
        registrationSuccess
      }
    }
    val client = FakePasskeyClient()
    val repo = repository(api, store)

    val result = repo.registerWithPasskey(client, "  nyx-user  ", "Pixel 9")

    assertTrue(result.isSuccess)
    assertEquals(listOf("""{"challenge":"reg"}"""), client.createdRequests)
    assertEquals(authSuccess, store.saved)
    val state = withTimeout(5_000) { repo.state.first { it.isSignedIn } }
    assertEquals("nyx-user", state.username)
    assertNull(state.error)
  }

  @Test
  fun `registerWithPasskey cancellation reports neutral notice without corrupting state`() = runBlocking {
    val store = FakeStore()
    val api = FakeApi()
    val client = FakePasskeyClient(
      createResult = { Result.failure(PasskeyCancelledException("User cancelled passkey sheet")) }
    )
    val repo = repository(api, store)

    val result = repo.registerWithPasskey(client, "nyx-user", "Pixel 9")

    assertTrue(result.isFailure)
    assertTrue(result.exceptionOrNull() is PasskeyCancelledException)
    assertNull(store.saved)
    val state = withTimeout(5_000) { repo.state.first { it.notice != null && !it.isBusy } }
    assertFalse(state.isSignedIn)
    assertNull(state.error)
    assertTrue(state.notice.orEmpty().contains("cancelled"))
  }

  @Test
  fun `signInWithPasskey exchanges assertion for session and clears error`() = runBlocking {
    val store = FakeStore()
    val api = FakeApi().apply {
      beginAuthHandler = { hint ->
        assertEquals("nyx-user", hint)
        PasskeyOptionsResponse("auth-chal-1", """{"challenge":"auth"}""", 300)
      }
      completeAuthHandler = { challengeId, credentialJson, deviceLabel ->
        assertEquals("auth-chal-1", challengeId)
        assertEquals("""{"id":"asserted-cred"}""", credentialJson)
        assertEquals("Pixel 9", deviceLabel)
        authSuccess
      }
    }
    val client = FakePasskeyClient()
    val repo = repository(api, store)

    val result = repo.signInWithPasskey(client, "Pixel 9", usernameHint = " nyx-user ")

    assertTrue(result.isSuccess)
    assertEquals(authSuccess, store.saved)
    val state = withTimeout(5_000) { repo.state.first { it.isSignedIn } }
    assertEquals("nyx-user", state.username)
    assertNull(state.error)
  }

  @Test
  fun `signInWithPasskey cancellation preserves signed-out state with notice`() = runBlocking {
    val store = FakeStore()
    val repo = repository(FakeApi(), store)
    val client = FakePasskeyClient(
      getResult = { Result.failure(PasskeyCancelledException()) }
    )

    val result = repo.signInWithPasskey(client, "Pixel 9")

    assertTrue(result.isFailure)
    assertNull(store.saved)
    val state = withTimeout(5_000) { repo.state.first { it.notice != null && !it.isBusy } }
    assertEquals("Passkey sign-in was cancelled.", state.notice)
    assertNull(state.error)
  }

  @Test
  fun `addPasskey uses authenticated flow and handles cancellation without signing out`() = runBlocking {
    val store = FakeStore().apply { save(authSuccess) }
    val api = FakeApi().apply {
      beginRegisterHandler = { username, displayName, deviceLabel ->
        assertNull(username)
        assertNull(displayName)
        assertEquals("Pixel Tablet", deviceLabel)
        PasskeyOptionsResponse("add-chal", """{"challenge":"add"}""", 300)
      }
      completeRegisterHandler = { challengeId, _, deviceLabel, authenticated ->
        assertEquals("add-chal", challengeId)
        assertEquals("Pixel Tablet", deviceLabel)
        assertTrue(authenticated)
        registrationSuccess.copy(passkey = passkeySummary.copy(id = "pk-2", deviceLabel = "Pixel Tablet"))
      }
    }
    val repo = repository(api, store)

    val cancelled = repo.addPasskey(
      FakePasskeyClient(createResult = { Result.failure(PasskeyCancelledException()) }),
      "Pixel Tablet"
    )
    assertTrue(cancelled.isFailure)
    assertNotNull(store.saved)
    val cancelState = withTimeout(5_000) { repo.state.first { it.notice == "Passkey creation was cancelled." } }
    assertTrue(cancelState.isSignedIn)

    val added = repo.addPasskey(FakePasskeyClient(), "Pixel Tablet")
    assertTrue(added.isSuccess)
    assertEquals("pk-2", added.getOrNull()?.id)
    val addedState = withTimeout(5_000) { repo.state.first { it.notice == "Passkey added for Pixel Tablet." } }
    assertNull(addedState.error)
  }

  @Test
  fun `startPairing, lookupPairing and approvePairing handle QR URIs and normalized short codes`() = runTest {
    val store = FakeStore().apply { save(authSuccess) }
    val seenLookups = mutableListOf<Triple<String?, String?, String?>>()
    val seenApprovals = mutableListOf<Triple<String?, String?, String?>>()
    val api = FakeApi().apply {
      createPairingHandler = { label ->
        assertEquals("Pixel Tablet", label)
        PairingCreateResponse(
          pairingId = "pair-1",
          shortCode = "ABCD-EFGH",
          qrPayload = "nyx://pair?v=1&id=pair-1&token=qt-1&code=ABCDEFGH",
          pollToken = "pt-1",
          expiresAt = "2026-12-26T07:02:30Z",
          expiresIn = 150
        )
      }
      lookupPairingHandler = { pairingId, qrToken, shortCode ->
        seenLookups += Triple(pairingId, qrToken, shortCode)
        PairingLookupResponse("pair-1", "Pixel Tablet", "ABCD-EFGH", "2026-12-26T07:02:30Z", 140)
      }
      approvePairingHandler = { pairingId, qrToken, shortCode ->
        seenApprovals += Triple(pairingId, qrToken, shortCode)
        PairingApproveResponse("pair-1", "approved", "Pixel Tablet", "fam-2")
      }
    }
    val repo = repository(api, store)

    val created = repo.startPairing("Pixel Tablet").getOrThrow()
    assertEquals("pair-1", created.pairingId)

    // Full QR URI uses pairingId + qrToken
    val qrLookup = repo.lookupPairing("nyx://pair?v=1&id=pair-1&token=qt-1&code=ABCDEFGH").getOrThrow()
    assertEquals("Pixel Tablet", qrLookup.deviceLabel)

    // QR URI with only code falls back to normalized shortCode
    repo.lookupPairing("nyx://pair?code=abcd-efgh").getOrThrow()

    // Raw short code normalizes hyphens/spaces/case
    repo.lookupPairing(" abcd - efgh ").getOrThrow()

    assertEquals(
      listOf(
        Triple("pair-1", "qt-1", null),
        Triple(null, null, "ABCDEFGH"),
        Triple(null, null, "ABCDEFGH")
      ),
      seenLookups
    )

    // Invalid/blank lookup strings fail locally
    assertTrue(repo.lookupPairing("").isFailure)
    assertTrue(repo.lookupPairing("nyx://other?id=1").isFailure)
    assertTrue(repo.lookupPairing("AB").isFailure)

    val approved = repo.approvePairing(qrLookup).getOrThrow()
    assertEquals("fam-2", approved.familyId)
    assertEquals(listOf(Triple(null, null, "ABCDEFGH")), seenApprovals)
  }

  @Test
  fun `pollPairingUntilCompleted saves session on approval`() = runTest {
    val store = FakeStore()
    val polls = AtomicInteger(0)
    val api = FakeApi().apply {
      pollPairingHandler = { pairingId, pollToken ->
        assertEquals("pair-1", pairingId)
        assertEquals("pt-1", pollToken)
        if (polls.incrementAndGet() == 1) {
          PairingStatusResponse(status = "pending", expiresIn = 120)
        } else {
          PairingStatusResponse(status = "approved", expiresIn = 0, tokens = authSuccess)
        }
      }
    }
    val repo = repository(api, store)

    val result = repo.pollPairingUntilCompleted(
      pairingId = "pair-1",
      pollToken = "pt-1",
      expiresAtMillis = System.currentTimeMillis() + 30_000L
    )

    assertTrue(result.isSuccess)
    assertEquals(2, polls.get())
    assertEquals(authSuccess, store.saved)
  }

  @Test
  fun `pollPairingUntilCompleted stops immediately on terminal statuses`() = runTest {
    val terminalCases = listOf(
      410 to "pairing_expired",
      410 to "pairing_cancelled",
      410 to "pairing_already_used",
      401 to "invalid_poll_token",
      404 to "pairing_not_found"
    )

    for ((status, detail) in terminalCases) {
      val polls = AtomicInteger(0)
      val store = FakeStore()
      val api = FakeApi().apply {
        pollPairingHandler = { _, _ ->
          polls.incrementAndGet()
          throw CloudApiException(status, "failed ($detail)", detail)
        }
      }
      val repo = repository(api, store)

      val result = repo.pollPairingUntilCompleted(
        pairingId = "pair-1",
        pollToken = "pt-1",
        expiresAtMillis = System.currentTimeMillis() + 30_000L
      )

      assertTrue("Expected failure for $status $detail", result.isFailure)
      assertEquals("Should stop on first terminal status $status $detail", 1, polls.get())
      assertNull(store.saved)
    }
  }

  @Test
  fun `pollPairingUntilCompleted retries transient 503 and IOException until approved`() = runTest {
    val store = FakeStore()
    val attempt = AtomicInteger(0)
    val api = FakeApi().apply {
      pollPairingHandler = { _, _ ->
        when (attempt.incrementAndGet()) {
          1 -> throw CloudApiException(503, "Service Unavailable")
          2 -> throw IOException("Temporary network glitch")
          else -> PairingStatusResponse(status = "approved", expiresIn = 0, tokens = authSuccess)
        }
      }
    }
    val repo = repository(api, store)

    val result = repo.pollPairingUntilCompleted(
      pairingId = "pair-1",
      pollToken = "pt-1",
      expiresAtMillis = System.currentTimeMillis() + 30_000L
    )

    assertTrue(result.isSuccess)
    assertEquals(3, attempt.get())
    assertEquals(authSuccess, store.saved)
  }

  @Test
  fun `pollPairingUntilCompleted cancels server pairing when coroutine is cancelled`() = runBlocking {
    val firstPollReached = CompletableDeferred<Unit>()
    val api = FakeApi().apply {
      pollPairingHandler = { _, _ ->
        firstPollReached.complete(Unit)
        PairingStatusResponse(status = "pending", expiresIn = 120)
      }
    }
    val repo = repository(api, FakeStore())

    var caughtCancellation = false
    val job = launch {
      try {
        repo.pollPairingUntilCompleted(
          pairingId = "pair-cancel-1",
          pollToken = "pt-cancel-1",
          expiresAtMillis = System.currentTimeMillis() + 60_000L
        )
      } catch (_: CancellationException) {
        caughtCancellation = true
      }
    }

    withTimeout(5_000) { firstPollReached.await() }
    job.cancel()
    job.join()

    assertTrue(caughtCancellation)
    assertEquals(listOf("pair-cancel-1" to "pt-cancel-1"), api.cancelledPairings)
  }

  @Test
  fun `loadPasskeysAndDevices, deletePasskey, revokeDevice and signOut update state`() = runBlocking {
    val store = FakeStore().apply { save(authSuccess) }
    val deletedIds = mutableListOf<String>()
    val revokedIds = mutableListOf<String>()
    val api = FakeApi().apply {
      listPasskeysHandler = { listOf(passkeySummary) }
      listDevicesHandler = { listOf(LinkedDeviceSummary("fam-1", "Pixel 9", "2026-12-26T07:00:00Z")) }
      deletePasskeyHandler = { deletedIds += it }
      revokeDeviceHandler = { revokedIds += it }
    }
    val repo = repository(api, store)

    val loaded = repo.loadPasskeysAndDevices().getOrThrow()
    assertEquals(1, loaded.first.size)
    assertEquals("fam-1", loaded.second.single().id)

    assertTrue(repo.deletePasskey("pk-1").isSuccess)
    assertEquals(listOf("pk-1"), deletedIds)

    assertTrue(repo.revokeDevice("fam-1").isSuccess)
    assertEquals(listOf("fam-1"), revokedIds)

    assertTrue(repo.signOut().isSuccess)
    assertNull(store.saved)
    val signedOutState = withTimeout(5_000) { repo.state.first { !it.isSignedIn } }
    assertNull(signedOutState.username)
  }

  @Test
  fun `sign out clears the session even when the server call fails`() = runBlocking {
    val store = FakeStore().apply { save(authSuccess) }
    val api = FakeApi().apply {
      logoutHandler = { throw IOException("offline") }
    }
    val repo = repository(api, store)

    val result = repo.signOut()

    assertTrue(result.isFailure)
    assertNull(store.saved)
    val state = withTimeout(5_000) { repo.state.first { !it.isSignedIn && it.error != null } }
    assertNull(state.username)
    assertTrue(state.error.orEmpty().contains("Signed out on this device"))
  }

  @Test
  fun `failureMessage maps backend passkey and pairing details to actionable copy`() {
    val repo = repository()

    assertTrue(
      repo.failureMessage(CloudApiException(403, "closed", "registration_closed"), AuthAttempt.REGISTER)
        .contains("closed")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(409, "taken", "username_taken"), AuthAttempt.REGISTER)
        .contains("just registered")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(409, "nopk", "account_has_no_passkeys"), AuthAttempt.SIGN_IN)
        .contains("no passkeys")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(401, "bad", "invalid_passkey"), AuthAttempt.SIGN_IN)
        .contains("Passkey verification failed")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(410, "expired", "pairing_expired"), AuthAttempt.PAIRING_POLL)
        .contains("expired")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(410, "cancelled", "pairing_cancelled"), AuthAttempt.PAIRING_POLL)
        .contains("cancelled")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(410, "used", "pairing_already_used"), AuthAttempt.PAIRING_POLL)
        .contains("already been used")
    )
    assertTrue(
      repo.failureMessage(CloudApiException(429, "limit", "too_many_pairing_attempts"), AuthAttempt.PAIRING_LOOKUP)
        .contains("Too many attempts")
    )
    assertTrue(
      repo.failureMessage(IOException("no route"), AuthAttempt.SIGN_IN)
        .contains("Cannot reach Nyx cloud")
    )
  }

  @Test
  fun `continueWithPasskey registers when backend returns register flow`() = runBlocking {
    val api = FakeApi().apply {
      beginFlowHandler = { username, label ->
        assertEquals("new-user", username)
        assertEquals("Pixel 9", label)
        PasskeyBeginResponse("register", "reg-1", """{"rp":{"id":"nyx.parag.tech"}}""", 300)
      }
      completeRegisterHandler = { challengeId, credentialJson, label, authenticated ->
        assertEquals("reg-1", challengeId)
        assertEquals("""{"id":"new-cred"}""", credentialJson)
        assertEquals("Pixel 9", label)
        assertFalse(authenticated)
        registrationSuccess
      }
    }
    val passkeys = FakePasskeyClient()
    val store = FakeStore()
    val repo = repository(api = api, store = store)

    val result = repo.continueWithPasskey(passkeys, "Pixel 9", "  new-user  ")
    assertTrue(result.isSuccess)
    assertEquals(1, passkeys.createdRequests.size)
    assertTrue(passkeys.getRequests.isEmpty())
    val state = withTimeout(5_000) { repo.state.first { it.isSignedIn } }
    assertTrue(state.isSignedIn)
  }

  @Test
  fun `continueWithPasskey authenticates when backend returns authenticate flow`() = runBlocking {
    val api = FakeApi().apply {
      beginFlowHandler = { username, label ->
        assertEquals("alice", username)
        assertEquals("Pixel 9", label)
        PasskeyBeginResponse("authenticate", "auth-1", """{"challenge":"abc"}""", 300)
      }
      completeAuthHandler = { challengeId, credentialJson, label ->
        assertEquals("auth-1", challengeId)
        assertEquals("""{"id":"asserted-cred"}""", credentialJson)
        assertEquals("Pixel 9", label)
        authSuccess
      }
    }
    val passkeys = FakePasskeyClient()
    val repo = repository(api = api)

    val result = repo.continueWithPasskey(passkeys, "Pixel 9", "alice")
    assertTrue(result.isSuccess)
    assertEquals(1, passkeys.getRequests.size)
    assertTrue(passkeys.createdRequests.isEmpty())
    val state = withTimeout(5_000) { repo.state.first { it.isSignedIn } }
    assertTrue(state.isSignedIn)
  }

  @Test
  fun `continueWithPasskey shows actionable error on PasskeyNoCredentialException`() = runBlocking {
    val api = FakeApi().apply {
      beginFlowHandler = { _, _ ->
        PasskeyBeginResponse("authenticate", "auth-2", """{"challenge":"xyz"}""", 300)
      }
    }
    val passkeys = FakePasskeyClient(
      getResult = { Result.failure(PasskeyNoCredentialException("missing")) }
    )
    val repo = repository(api = api)

    val withUser = repo.continueWithPasskey(passkeys, "Pixel 9", "alice")
    assertTrue(withUser.isFailure)
    val withUserState = withTimeout(5_000) { repo.state.first { it.error?.contains("alice") == true } }
    assertTrue(withUserState.error!!.contains("Link via QR or Code"))

    val withoutUser = repo.continueWithPasskey(passkeys, "Pixel 9", "   ")
    assertTrue(withoutUser.isFailure)
    val withoutUserState = withTimeout(5_000) {
      repo.state.first { it.error?.contains("Enter a username") == true }
    }
    assertTrue(withoutUserState.error!!.contains("Link via QR or Code"))
  }

  @Test
  fun `continueWithPasskey rejects invalid username client-side without calling server`() = runBlocking {
    var called = false
    val api = FakeApi().apply {
      beginFlowHandler = { _, _ ->
        called = true
        PasskeyBeginResponse("register", "r", "{}", 300)
      }
    }
    val repo = repository(api = api)
    val result = repo.continueWithPasskey(FakePasskeyClient(), "Pixel 9", "ab")
    assertTrue(result.isFailure)
    assertFalse(called)
    val state = withTimeout(5_000) { repo.state.first { it.error != null } }
    assertNotNull(state.error)
  }
}
