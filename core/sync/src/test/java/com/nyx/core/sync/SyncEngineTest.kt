package com.nyx.core.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.repository.WidgetRefreshNotifier
import com.nyx.core.domain.scheduling.AlarmScheduling
import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudApi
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
import com.nyx.core.network.api.PushChange
import com.nyx.core.network.api.PushRequest
import com.nyx.core.network.api.PushResponse
import com.nyx.core.network.api.PushResult
import com.nyx.core.network.api.PushStatus
import com.nyx.core.network.api.RemoteChange
import com.nyx.core.network.auth.CloudSession
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.auth.StoredTokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SyncEngineTest {
  private val user = CloudUser("account-1", "nyx-user")

  @Test
  fun `first sign in pushes local rows before pulling and ignores push cursor`() = runTest {
    val local = localChange()
    val store = FakeLocalStore(mutableListOf(local))
    val api = FakeCloudApi()
    val pullCursors = mutableListOf<Long>()
    api.pushHandler = { request ->
      assertEquals("tasks", request.changes.single().entityType)
      PushResponse(listOf(PushResult("tasks", "task-1", PushStatus.APPLIED, 1)), nextCursor = 999)
    }
    api.pullHandler = { cursor ->
      pullCursors += cursor
      PullResponse(emptyList(), nextCursor = 0, hasMore = false)
    }
    val engine = engine(api, store)

    val result = engine.syncNow()

    assertTrue(result is SyncResult.Success)
    assertEquals(listOf("push", "pull"), api.calls)
    assertEquals(listOf(0L), pullCursors)
    assertTrue(store.pending.isEmpty())
  }

  @Test
  fun `newer local conflict retries with returned server version`() = runTest {
    val local = localChange(updatedAt = 2_000)
    val store = FakeLocalStore(mutableListOf(local))
    store.conflictHandler = { changed, _ ->
      ConflictDecision.RetryLocal(changed.copy(change = changed.change.copy(baseVersion = 5)))
    }
    val api = FakeCloudApi()
    val baseVersions = mutableListOf<Long>()
    var pushes = 0
    api.pushHandler = { request ->
      pushes++
      baseVersions += request.changes.single().baseVersion
      if (pushes == 1) {
        PushResponse(
          listOf(
            PushResult(
              "tasks", "task-1", PushStatus.CONFLICT, 5,
              RemoteChange("tasks", "task-1", 5, 1_000, payload = local.change.payload)
            )
          )
        )
      } else {
        PushResponse(listOf(PushResult("tasks", "task-1", PushStatus.APPLIED, 6)))
      }
    }

    val result = engine(api, store).syncNow()

    assertTrue(result is SyncResult.Success)
    assertEquals(listOf(0L, 5L), baseVersions)
    assertEquals(2, pushes)
  }

  @Test
  fun `offline state is observable without clearing local pending changes`() = runTest {
    val store = FakeLocalStore(mutableListOf(localChange()))
    val engine = engine(FakeCloudApi(), store, online = false)

    assertEquals(SyncResult.Offline, engine.syncNow())
    val state = withTimeout(2_000) { engine.state.first { it.status == CloudSyncStatus.OFFLINE } }
    assertTrue(state.isSignedIn)
    assertEquals("nyx-user", state.username)
    assertEquals(1, store.pending.size)
  }

  @Test
  fun `large pending set is pushed in API compatible batches of one hundred`() = runTest {
    val changes = (1..205).map { index ->
      val id = "task-$index"
      val change = localChange().change.copy(
        entityId = id,
        payload = JsonObject(mapOf("id" to JsonPrimitive(id), "title" to JsonPrimitive("Task $index")))
      )
      LocalChange(change, "hash-$index")
    }
    val store = FakeLocalStore(changes.toMutableList())
    val api = FakeCloudApi()
    val batchSizes = mutableListOf<Int>()
    api.pushHandler = { request ->
      batchSizes += request.changes.size
      PushResponse(
        request.changes.map { change ->
          PushResult(change.entityType, change.entityId, PushStatus.APPLIED, change.entityId.removePrefix("task-").toLong())
        }
      )
    }

    val result = engine(api, store).syncNow()

    assertTrue(result is SyncResult.Success)
    assertEquals(listOf(100, 100, 5), batchSizes)
    assertTrue(store.pending.isEmpty())
  }

  @Test
  fun `a different account cannot merge this installation local data`() = runTest {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val identity = SyncIdentityStore(context)
    val api = FakeCloudApi()
    val store = FakeLocalStore(mutableListOf(localChange()))
    api.pushHandler = { request ->
      PushResponse(request.changes.map { PushResult(it.entityType, it.entityId, PushStatus.APPLIED, 1) })
    }
    assertTrue(engine(api, store, identityStore = identity).syncNow() is SyncResult.Success)
    api.calls.clear()

    val otherAccount = FakeSessionStore(CloudUser("account-2", "other-user"))
    val result = engine(
      api,
      store,
      sessionStore = otherAccount,
      identityStore = identity
    ).syncNow()

    assertTrue(result is SyncResult.Failure)
    assertTrue((result as SyncResult.Failure).message.contains("different cloud account"))
    assertTrue(api.calls.isEmpty())
  }

  private fun engine(
    api: CloudApi,
    store: SyncLocalStore,
    online: Boolean = true,
    sessionStore: SessionStore = FakeSessionStore(),
    identityStore: SyncIdentityStore? = null
  ): SyncEngine {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return SyncEngine(
      api = api,
      config = CloudConfig("https://cloud.example.com"),
      sessionStore = sessionStore,
      localStore = store,
      identityStore = identityStore ?: SyncIdentityStore(context),
      networkMonitor = object : NetworkMonitor { override fun isOnline() = online },
      alarmScheduling = NoOpAlarms,
      widgetRefreshNotifier = NoOpWidgets
    )
  }

  private fun localChange(updatedAt: Long = 1_000): LocalChange = LocalChange(
    PushChange(
      "tasks", "task-1", 0, updatedAt, false,
      JsonObject(mapOf("id" to JsonPrimitive("task-1"), "title" to JsonPrimitive("Local")))
    ),
    "hash-1"
  )
}

private class FakeCloudApi : CloudApi {
  val calls = mutableListOf<String>()
  var pushHandler: (PushRequest) -> PushResponse = { PushResponse(emptyList()) }
  var pullHandler: (Long) -> PullResponse = { PullResponse(emptyList(), it, false) }

  override suspend fun beginPasskeyFlow(
    username: String?,
    deviceLabel: String
  ): PasskeyBeginResponse = throw UnsupportedOperationException()

  override suspend fun beginPasskeyRegistration(
    username: String?,
    displayName: String?,
    deviceLabel: String
  ): PasskeyOptionsResponse = throw UnsupportedOperationException()

  override suspend fun completePasskeyRegistration(
    challengeId: String,
    credentialJson: String,
    deviceLabel: String,
    authenticated: Boolean
  ): PasskeyRegistrationResponse = throw UnsupportedOperationException()

  override suspend fun beginPasskeyAuthentication(username: String?): PasskeyOptionsResponse =
    throw UnsupportedOperationException()

  override suspend fun completePasskeyAuthentication(
    challengeId: String,
    credentialJson: String,
    deviceLabel: String
  ): AuthResponse = throw UnsupportedOperationException()

  override suspend fun listPasskeys(): List<PasskeyCredentialSummary> =
    throw UnsupportedOperationException()

  override suspend fun deletePasskey(passkeyId: String) = throw UnsupportedOperationException()

  override suspend fun listDevices(): List<LinkedDeviceSummary> =
    throw UnsupportedOperationException()

  override suspend fun revokeDevice(familyId: String) = throw UnsupportedOperationException()

  override suspend fun createPairing(deviceLabel: String): PairingCreateResponse =
    throw UnsupportedOperationException()

  override suspend fun lookupPairing(
    pairingId: String?,
    qrToken: String?,
    shortCode: String?
  ): PairingLookupResponse = throw UnsupportedOperationException()

  override suspend fun approvePairing(
    pairingId: String?,
    qrToken: String?,
    shortCode: String?
  ): PairingApproveResponse = throw UnsupportedOperationException()

  override suspend fun pollPairingStatus(
    pairingId: String,
    pollToken: String
  ): PairingStatusResponse = throw UnsupportedOperationException()

  override suspend fun cancelPairing(pairingId: String, pollToken: String) =
    throw UnsupportedOperationException()

  override suspend fun logout() = Unit

  override suspend fun pull(cursor: Long, limit: Int): PullResponse {
    calls += "pull"
    return pullHandler(cursor)
  }

  override suspend fun push(request: PushRequest): PushResponse {
    calls += "push"
    return pushHandler(request)
  }
}

private class FakeLocalStore(
  val pending: MutableList<LocalChange>
) : SyncLocalStore {
  private var storedCursor = 0L
  var conflictHandler: (LocalChange, RemoteChange) -> ConflictDecision = { _, _ ->
    ConflictDecision.RemoteApplied
  }

  override suspend fun pendingChanges(accountId: String): List<LocalChange> = pending.toList()

  override suspend fun markApplied(accountId: String, change: LocalChange, serverVersion: Long) {
    pending.removeAll { it.change.entityType == change.change.entityType && it.change.entityId == change.change.entityId }
  }

  override suspend fun resolveConflict(
    accountId: String,
    local: LocalChange,
    remote: RemoteChange
  ): ConflictDecision = conflictHandler(local, remote)

  override suspend fun applyRemoteChanges(
    accountId: String,
    changes: List<RemoteChange>,
    nextCursor: Long
  ): ApplySummary {
    storedCursor = nextCursor
    return ApplySummary(changes.size)
  }

  override suspend fun cursor(accountId: String): Long = storedCursor
  override suspend fun conflicts(accountId: String): List<SyncConflict> = emptyList()
}

private class FakeSessionStore(
  private val user: CloudUser = CloudUser("account-1", "nyx-user")
) : SessionStore {
  private val tokens = StoredTokens("access", "refresh", System.currentTimeMillis() + 100_000, user)
  private val mutableSession = MutableStateFlow<CloudSession?>(CloudSession(user, tokens.expiresAtMillis))
  override val session: StateFlow<CloudSession?> = mutableSession
  override suspend fun readTokens(): StoredTokens = tokens
  override suspend fun save(response: AuthResponse) = Unit
  override suspend fun clear() { mutableSession.value = null }
}

private object NoOpAlarms : AlarmScheduling {
  override suspend fun scheduleTaskReminders(task: TaskItem) = Unit
  override suspend fun cancelReminders(reminderIds: Collection<String>) = Unit
  override suspend fun reconcileAll() = Unit
}

private object NoOpWidgets : WidgetRefreshNotifier {
  override fun notifyDataChanged(scope: String) = Unit
}
