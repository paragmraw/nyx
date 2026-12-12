package com.example.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.core.network.auth.SessionStore
import com.example.core.network.realtime.DaycraftRealtimeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** Process-lifecycle WS coordination; background reconciliation is delegated to WorkManager. */
@Singleton
class CloudSyncLifecycle @Inject constructor(
  private val sessionStore: SessionStore,
  private val realtimeClient: DaycraftRealtimeClient,
  private val identityStore: SyncIdentityStore,
  private val syncEngine: SyncEngine,
  private val scheduler: SyncScheduler
) : DefaultLifecycleObserver {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var realtimeJob: kotlinx.coroutines.Job? = null

  fun initialize() {
    scheduler.schedulePeriodic()
    ProcessLifecycleOwner.get().lifecycle.addObserver(this)
  }

  override fun onStart(owner: LifecycleOwner) {
    if (realtimeJob?.isActive == true) return
    realtimeJob = scope.launch {
      sessionStore.session
        .map { it?.user?.id }
        .distinctUntilChanged()
        .collectLatest { accountId ->
          if (accountId == null) return@collectLatest
          // Covers cold app open, returning foreground, and first sign-in on this account.
          syncEngine.syncNow()
          var reconnectDelay = 1_000L
          while (currentCoroutineContext().isActive) {
            try {
              realtimeClient.listen { event ->
                if (event.originClientId != identityStore.clientId) {
                  scope.launch { syncEngine.syncNow() }
                }
              }
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (_: Throwable) {
              // Realtime is an optimization. WorkManager remains the durable fallback.
            }
            if (!currentCoroutineContext().isActive) break
            delay(reconnectDelay)
            reconnectDelay = (reconnectDelay * 2).coerceAtMost(60_000L)
          }
        }
    }
  }

  override fun onStop(owner: LifecycleOwner) {
    realtimeJob?.cancel()
    realtimeJob = null
  }
}
