package com.nyx.core.sync

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.realtime.NyxRealtimeClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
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
  private val realtimeClient: NyxRealtimeClient,
  private val identityStore: SyncIdentityStore,
  private val syncEngine: SyncEngine,
  private val scheduler: SyncScheduler
) : DefaultLifecycleObserver {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var realtimeJob: kotlinx.coroutines.Job? = null
  private var remoteSyncJob: kotlinx.coroutines.Job? = null

  /** Conflated request signal for peer edits; bursts collapse into one sync pass. */
  private val remoteChangeSignal = MutableSharedFlow<Unit>(
    extraBufferCapacity = 1,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )

  fun initialize() {
    scheduler.schedulePeriodic()
    ProcessLifecycleOwner.get().lifecycle.addObserver(this)
  }

  @OptIn(FlowPreview::class)
  override fun onStart(owner: LifecycleOwner) {
    if (realtimeJob?.isActive == true) return
    remoteSyncJob = scope.launch {
      // A peer editing 50 rows used to launch 50 concurrent full sync passes.
      remoteChangeSignal.debounce(1_500).collect { syncEngine.syncNow() }
    }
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
                  remoteChangeSignal.tryEmit(Unit)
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
    remoteSyncJob?.cancel()
    remoteSyncJob = null
  }
}
