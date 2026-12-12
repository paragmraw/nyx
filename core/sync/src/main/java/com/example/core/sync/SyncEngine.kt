package com.example.core.sync

import com.example.core.domain.repository.WidgetRefreshNotifier
import com.example.core.domain.scheduling.AlarmScheduling
import com.example.core.network.CloudConfig
import com.example.core.network.CloudConfigurationException
import com.example.core.network.api.AuthenticationRequiredException
import com.example.core.network.api.CloudApi
import com.example.core.network.api.PushRequest
import com.example.core.network.api.PushStatus
import com.example.core.network.api.SessionExpiredException
import com.example.core.network.auth.SessionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

enum class CloudSyncStatus { IDLE, SYNCING, SUCCESS, ERROR, OFFLINE }

data class CloudSyncState(
  val isSignedIn: Boolean = false,
  val email: String? = null,
  val status: CloudSyncStatus = CloudSyncStatus.IDLE,
  val lastSyncAtMillis: Long? = null,
  val error: String? = null,
  val conflicts: List<SyncConflict> = emptyList()
)

sealed interface SyncResult {
  data class Success(val pushedChanges: Int, val pulledChanges: Int) : SyncResult
  data object Offline : SyncResult
  data object NotAuthenticated : SyncResult
  data object AlreadyRunning : SyncResult
  data class Failure(val message: String) : SyncResult
}

@Singleton
class SyncEngine @Inject constructor(
  private val api: CloudApi,
  private val config: CloudConfig,
  private val sessionStore: SessionStore,
  private val localStore: SyncLocalStore,
  private val identityStore: SyncIdentityStore,
  private val networkMonitor: NetworkMonitor,
  private val alarmScheduling: AlarmScheduling,
  private val widgetRefreshNotifier: WidgetRefreshNotifier
) {
  private data class Progress(
    val accountId: String? = null,
    val status: CloudSyncStatus = CloudSyncStatus.IDLE,
    val lastSyncAtMillis: Long? = null,
    val error: String? = null,
    val conflicts: List<SyncConflict> = emptyList()
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val progress = MutableStateFlow(Progress())
  private val mutex = Mutex()
  private val rerunRequested = AtomicBoolean(false)

  val state: StateFlow<CloudSyncState> = combine(sessionStore.session, progress) { session, value ->
    CloudSyncState(
      isSignedIn = session != null,
      email = session?.user?.email,
      status = value.status,
      lastSyncAtMillis = value.lastSyncAtMillis,
      error = value.error,
      conflicts = value.conflicts.takeIf { value.accountId == session?.user?.id }.orEmpty()
    )
  }.stateIn(scope, SharingStarted.Eagerly, CloudSyncState())

  /** Push-then-pull transaction-safe sync. Concurrent callers coalesce into one follow-up pass. */
  suspend fun syncNow(): SyncResult {
    if (!mutex.tryLock()) {
      rerunRequested.set(true)
      return SyncResult.AlreadyRunning
    }
    try {
      var result: SyncResult
      do {
        rerunRequested.set(false)
        result = performSync()
      } while (rerunRequested.get() && result is SyncResult.Success)
      return result
    } finally {
      mutex.unlock()
    }
  }

  private suspend fun performSync(): SyncResult {
    val tokens = sessionStore.readTokens()
    if (tokens == null) return SyncResult.NotAuthenticated
    val accountId = tokens.user.id
    try {
      configValidation()
      if (!identityStore.claimAccount(accountId)) {
        val message = "This installation is linked to a different cloud account. Sign back into the " +
          "original account, or export a backup and clear app data before switching accounts."
        progress.value = Progress(accountId = accountId, status = CloudSyncStatus.ERROR, error = message)
        return SyncResult.Failure(message)
      }
      if (!networkMonitor.isOnline()) {
        progress.value = Progress(accountId, CloudSyncStatus.OFFLINE)
        return SyncResult.Offline
      }
      progress.value = Progress(
        accountId = accountId,
        status = CloudSyncStatus.SYNCING,
        conflicts = localStore.conflicts(accountId)
      )

      val pushed = pushPending(accountId)
      var remoteWrites = pushed.remoteWrites
      var cursor = localStore.cursor(accountId)
      val remoteChanges = mutableListOf<com.example.core.network.api.RemoteChange>()
      var pageCount = 0
      do {
        val page = api.pull(cursor = cursor, limit = 200)
        remoteChanges += page.changes
        if (page.hasMore && page.nextCursor <= cursor) {
          throw IOException("Server pull cursor did not advance.")
        }
        cursor = page.nextCursor
        pageCount++
        if (pageCount > 10_000) throw IOException("Server returned too many pull pages.")
      } while (page.hasMore)

      // Apply only after all pages are present so parent/child ordering works across page boundaries.
      val applied = localStore.applyRemoteChanges(accountId, remoteChanges, cursor)
      remoteWrites += applied.appliedRemoteChanges
      if (applied.localWinners.isNotEmpty()) {
        val retryStats = pushBatch(accountId, applied.localWinners, attempt = 0)
        remoteWrites += retryStats.remoteWrites
      }

      if (remoteWrites > 0) {
        alarmScheduling.reconcileAll()
        widgetRefreshNotifier.notifyDataChanged("ALL")
      }
      val now = System.currentTimeMillis()
      progress.value = Progress(
        accountId = accountId,
        status = CloudSyncStatus.SUCCESS,
        lastSyncAtMillis = now,
        error = null,
        conflicts = localStore.conflicts(accountId)
      )
      return SyncResult.Success(
        pushedChanges = pushed.appliedChanges + applied.localWinners.size,
        pulledChanges = applied.appliedRemoteChanges
      )
    } catch (cancelled: CancellationException) {
      progress.value = progress.value.copy(status = CloudSyncStatus.IDLE)
      throw cancelled
    } catch (error: Throwable) {
      val offline = error is IOException
      val message = when (error) {
        is CloudConfigurationException -> error.message.orEmpty()
        is AuthenticationRequiredException, is SessionExpiredException -> error.message.orEmpty()
        is IOException -> "You appear to be offline. Sync will retry when a connection is available."
        else -> error.message?.take(300)?.takeUnless { it.isBlank() }
          ?: "Cloud sync failed. It will be retried automatically."
      }
      progress.value = Progress(
        accountId = accountId,
        status = if (offline) CloudSyncStatus.OFFLINE else CloudSyncStatus.ERROR,
        lastSyncAtMillis = progress.value.lastSyncAtMillis,
        error = message,
        conflicts = progress.value.conflicts
      )
      return if (offline) SyncResult.Offline else SyncResult.Failure(message)
    }
  }

  private fun configValidation() {
    config.requireApiBaseUrl()
  }

  private data class PushStats(val appliedChanges: Int = 0, val remoteWrites: Int = 0)

  private suspend fun pushPending(accountId: String): PushStats {
    var applied = 0
    var remoteWrites = 0
    val pending = localStore.pendingChanges(accountId)
    // The API accepts at most 100 changes per atomic push transaction.
    for (batch in pending.chunked(100)) {
      val stats = pushBatch(accountId, batch, attempt = 0)
      applied += stats.appliedChanges
      remoteWrites += stats.remoteWrites
    }
    return PushStats(applied, remoteWrites)
  }

  private suspend fun pushBatch(
    accountId: String,
    changes: List<LocalChange>,
    attempt: Int
  ): PushStats {
    if (changes.isEmpty()) return PushStats()
    val response = api.push(PushRequest(identityStore.clientId, changes.map(LocalChange::change)))
    val results = response.results.associateBy { it.entityType to it.entityId }
    val retries = mutableListOf<LocalChange>()
    var applied = 0
    var remoteWrites = 0

    for (local in changes) {
      val result = results[local.change.entityType to local.change.entityId]
        ?: throw IOException("Server omitted a sync result for ${local.change.entityType}.")
      when (result.status) {
        PushStatus.APPLIED -> {
          localStore.markApplied(accountId, local, result.version)
          applied++
        }
        PushStatus.CONFLICT -> {
          val remote = result.change
            ?: throw IOException("Server conflict did not include the current remote row.")
          when (val decision = localStore.resolveConflict(accountId, local, remote)) {
            is ConflictDecision.RetryLocal -> retries += decision.change
            ConflictDecision.RemoteApplied -> remoteWrites++
          }
        }
      }
    }

    // Do not adopt response.nextCursor here: on a first sign-in it could skip pre-existing server
    // rows. Pulling our own applied changes is idempotent and cannot lose another device's data.
    if (retries.isNotEmpty()) {
      if (attempt >= 2) throw IOException("Sync conflicts did not converge; local edits remain pending.")
      val retryStats = pushBatch(accountId, retries, attempt + 1)
      applied += retryStats.appliedChanges
      remoteWrites += retryStats.remoteWrites
    }
    return PushStats(applied, remoteWrites)
  }
}
