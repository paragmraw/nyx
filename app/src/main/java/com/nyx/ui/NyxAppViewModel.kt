package com.nyx.ui

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.domain.repository.BackupRepository
import com.nyx.core.domain.repository.PreferencesRepository
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import com.nyx.core.network.auth.AuthRepository
import com.nyx.core.network.auth.AuthState
import com.nyx.core.network.auth.PasskeyCredentialClient
import com.nyx.core.sync.CloudSyncState
import com.nyx.core.sync.SyncEngine
import com.nyx.core.sync.SyncScheduler
import com.nyx.feature.focus.FocusTimerController
import com.nyx.system.ReminderScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class NyxAppViewModel @Inject constructor(
  private val preferencesRepository: PreferencesRepository,
  private val taskDao: TaskDao,
  private val backupRepository: BackupRepository,
  private val reminderScheduler: ReminderScheduler,
  private val focusTimerController: FocusTimerController,
  private val authRepository: AuthRepository,
  private val syncEngine: SyncEngine,
  private val syncScheduler: SyncScheduler
) : ViewModel() {

  val authState: StateFlow<AuthState> = authRepository.state
  val cloudSyncState: StateFlow<CloudSyncState> = syncEngine.state

  private val _activePairing = MutableStateFlow<PairingCreateResponse?>(null)
  val activePairing: StateFlow<PairingCreateResponse?> = _activePairing.asStateFlow()

  private val _pairingSecondsRemaining = MutableStateFlow(0L)
  val pairingSecondsRemaining: StateFlow<Long> = _pairingSecondsRemaining.asStateFlow()

  private val _pairingLookup = MutableStateFlow<PairingLookupResponse?>(null)
  val pairingLookup: StateFlow<PairingLookupResponse?> = _pairingLookup.asStateFlow()

  private val _approvedDeviceLabel = MutableStateFlow<String?>(null)
  val approvedDeviceLabel: StateFlow<String?> = _approvedDeviceLabel.asStateFlow()

  private val _passkeys = MutableStateFlow<List<PasskeyCredentialSummary>>(emptyList())
  val passkeys: StateFlow<List<PasskeyCredentialSummary>> = _passkeys.asStateFlow()

  private val _linkedDevices = MutableStateFlow<List<LinkedDeviceSummary>>(emptyList())
  val linkedDevices: StateFlow<List<LinkedDeviceSummary>> = _linkedDevices.asStateFlow()

  private val _isLoadingDevices = MutableStateFlow(false)
  val isLoadingDevices: StateFlow<Boolean> = _isLoadingDevices.asStateFlow()

  private val _deviceManagementError = MutableStateFlow<String?>(null)
  val deviceManagementError: StateFlow<String?> = _deviceManagementError.asStateFlow()

  private var pairingPollJob: Job? = null
  private var pairingCountdownJob: Job? = null

  /**
   * Preferences plus a load flag. The opt-in app lock must not render the shell before DataStore
   * has emitted the persisted value: the default `biometricLockEnabled = false` otherwise lets the
   * whole unlocked workspace paint for a frame on every cold start.
   */
  data class PreferencesSnapshot(
    val loaded: Boolean = false,
    val preferences: UserPreferences = UserPreferences()
  )

  val preferencesSnapshot: StateFlow<PreferencesSnapshot> = preferencesRepository.preferences
    .map { PreferencesSnapshot(loaded = true, preferences = it) }
    .stateIn(
      scope = viewModelScope,
      started = SharingStarted.Eagerly,
      initialValue = PreferencesSnapshot()
    )

  val preferences: StateFlow<UserPreferences> = preferencesRepository.preferences
    .stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = UserPreferences()
    )

  private val _searchQuery = MutableStateFlow("")
  val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

  private val _backupStatus = MutableStateFlow<String?>(null)
  val backupStatus: StateFlow<String?> = _backupStatus.asStateFlow()

  @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
  val searchResults: StateFlow<List<TaskItem>> = _searchQuery
    // Wait for a pause in typing: without it every keystroke fired its own FTS query.
    .debounce(180)
    .flatMapLatest { raw ->
      // Quote each token: raw FTS4 MATCH syntax throws on a stray quote or trailing operator.
      val tokens = raw.trim()
        .split(Regex("\\s+"))
        .map { it.replace("\"", "").trim() }
        .filter { it.isNotEmpty() }
      if (tokens.isEmpty()) {
        flowOf(emptyList())
      } else {
        val match = tokens.joinToString(" ") { "\"$it\"*" }
        taskDao.searchTasksFts(match).map { list -> list.map { it.toDomain() } }
      }
    }
    .stateIn(
      scope = viewModelScope,
      started = SharingStarted.WhileSubscribed(5_000),
      initialValue = emptyList()
    )

  fun updateSearchQuery(query: String) {
    _searchQuery.value = query
  }

  fun setThemeMode(mode: AppThemeMode) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(themeMode = mode) }
    }
  }

  fun setAccentPalette(palette: AccentPalette) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(accentPalette = palette, useDynamicColor = false) }
    }
  }

  fun setUseDynamicColor(enabled: Boolean) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(useDynamicColor = enabled) }
    }
  }

  fun setTranslucentSurfaces(enabled: Boolean) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(translucentSurfaces = enabled) }
    }
  }

  fun setBiometricLock(enabled: Boolean) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(biometricLockEnabled = enabled) }
    }
  }

  fun setDailyBriefingsEnabled(enabled: Boolean) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences {
        it.copy(
          morningBriefingMinutes = if (enabled) 8 * 60 else null,
          eveningBriefingMinutes = if (enabled) 21 * 60 else null
        )
      }
      reminderScheduler.scheduleDailyBriefingWorker(enabled)
    }
  }

  fun setQuickAddNotification(enabled: Boolean) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(quickAddNotificationEnabled = enabled) }
      reminderScheduler.updatePersistentQuickAddNotification(enabled)
    }
  }

  fun launchFocusForTask(taskId: String, taskTitle: String = "") {
    focusTimerController.configure(taskId = taskId, taskTitle = taskTitle.ifBlank { "Task Focus" })
  }

  fun continueWithPasskey(passkeyClient: PasskeyCredentialClient, username: String?) {
    viewModelScope.launch {
      authRepository.continueWithPasskey(
        passkeyClient = passkeyClient,
        deviceLabel = currentDeviceLabel(),
        username = username
      ).onSuccess {
        syncScheduler.requestImmediate()
      }
    }
  }

  fun signInWithPasskey(passkeyClient: PasskeyCredentialClient, usernameHint: String? = null) {
    viewModelScope.launch {
      authRepository.signInWithPasskey(
        passkeyClient = passkeyClient,
        deviceLabel = currentDeviceLabel(),
        usernameHint = usernameHint
      ).onSuccess {
        syncScheduler.requestImmediate()
      }
    }
  }

  fun registerWithPasskey(passkeyClient: PasskeyCredentialClient, username: String) {
    viewModelScope.launch {
      authRepository.registerWithPasskey(
        passkeyClient = passkeyClient,
        username = username,
        deviceLabel = currentDeviceLabel()
      ).onSuccess {
        syncScheduler.requestImmediate()
      }
    }
  }

  fun addPasskeyToCurrentDevice(passkeyClient: PasskeyCredentialClient) {
    viewModelScope.launch {
      _deviceManagementError.value = null
      authRepository.addPasskey(
        passkeyClient = passkeyClient,
        deviceLabel = currentDeviceLabel()
      ).onSuccess {
        loadPasskeysAndDevices()
      }.onFailure { err ->
        _deviceManagementError.value = err.message
      }
    }
  }

  fun startDevicePairing() {
    pairingPollJob?.cancel()
    pairingCountdownJob?.cancel()
    authRepository.clearMessages()
    viewModelScope.launch {
      authRepository.startPairing(currentDeviceLabel())
        .onSuccess { created ->
          val expiresAtMillis = System.currentTimeMillis() + (created.expiresIn * 1_000L)
          _activePairing.value = created
          _pairingSecondsRemaining.value = created.expiresIn.coerceAtLeast(0L)
          pairingCountdownJob = viewModelScope.launch {
            while (true) {
              val remaining = ((expiresAtMillis - System.currentTimeMillis()) / 1_000L)
                .coerceAtLeast(0L)
              _pairingSecondsRemaining.value = remaining
              if (remaining <= 0L) break
              delay(1_000L)
            }
          }
          pairingPollJob = viewModelScope.launch {
            authRepository.pollPairingUntilCompleted(
              pairingId = created.pairingId,
              pollToken = created.pollToken,
              expiresAtMillis = expiresAtMillis
            ).onSuccess {
              pairingCountdownJob?.cancel()
              _activePairing.value = null
              _pairingSecondsRemaining.value = 0L
              syncScheduler.requestImmediate()
            }.onFailure {
              pairingCountdownJob?.cancel()
              _pairingSecondsRemaining.value = 0L
            }
          }
        }
    }
  }

  fun cancelDevicePairing() {
    pairingPollJob?.cancel()
    pairingPollJob = null
    pairingCountdownJob?.cancel()
    pairingCountdownJob = null
    _activePairing.value = null
    _pairingSecondsRemaining.value = 0L
    authRepository.clearMessages()
  }

  fun lookupPairingCode(qrPayloadOrCode: String) {
    _approvedDeviceLabel.value = null
    authRepository.clearMessages()
    viewModelScope.launch {
      authRepository.lookupPairing(qrPayloadOrCode)
        .onSuccess { _pairingLookup.value = it }
    }
  }

  fun clearPairingLookup() {
    _pairingLookup.value = null
    _approvedDeviceLabel.value = null
    authRepository.clearMessages()
  }

  fun approveDevicePairing(lookup: PairingLookupResponse) {
    viewModelScope.launch {
      authRepository.approvePairing(lookup)
        .onSuccess {
          _pairingLookup.value = null
          _approvedDeviceLabel.value = lookup.deviceLabel
          loadPasskeysAndDevices()
        }
    }
  }

  fun loadPasskeysAndDevices() {
    viewModelScope.launch {
      _isLoadingDevices.value = true
      _deviceManagementError.value = null
      try {
        authRepository.loadPasskeysAndDevices()
          .onSuccess { (keys, devices) ->
            _passkeys.value = keys
            _linkedDevices.value = devices
          }
          .onFailure { err ->
            _deviceManagementError.value = err.message ?: "Unable to load passkeys and devices."
          }
      } finally {
        // Without this a cancelled or throwing call left the dialog spinning forever.
        _isLoadingDevices.value = false
      }
    }
  }

  fun deletePasskey(id: String) {
    viewModelScope.launch {
      _deviceManagementError.value = null
      authRepository.deletePasskey(id)
        .onSuccess { loadPasskeysAndDevices() }
        .onFailure { err -> _deviceManagementError.value = err.message }
    }
  }

  fun revokeDevice(familyId: String) {
    viewModelScope.launch {
      _deviceManagementError.value = null
      authRepository.revokeDevice(familyId)
        .onSuccess { loadPasskeysAndDevices() }
        .onFailure { err -> _deviceManagementError.value = err.message }
    }
  }

  fun clearAuthMessages() {
    authRepository.clearMessages()
  }

  fun signOutOfCloud() {
    cancelDevicePairing()
    _pairingLookup.value = null
    _passkeys.value = emptyList()
    _linkedDevices.value = emptyList()
    _deviceManagementError.value = null
    viewModelScope.launch { authRepository.signOut() }
  }

  fun syncCloudNow() {
    viewModelScope.launch { syncEngine.syncNow() }
  }

  override fun onCleared() {
    pairingPollJob?.cancel()
    pairingCountdownJob?.cancel()
    super.onCleared()
  }

  /** Reports the outcome of a backup file write/read chosen in the system picker. */
  fun reportBackupStatus(message: String) {
    _backupStatus.value = message
  }

  fun exportBackupJson(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportJson()
        // Success is reported by the screen once the bytes actually land on disk; claiming it here
        // announced "Exported" even when the user cancelled the picker or the write failed.
        .onSuccess { payload -> onPayloadReady(payload) }
        .onFailure { err -> _backupStatus.value = "Export failed: ${err.userMessage()}" }
    }
  }

  fun exportBackupCsv(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportCsv()
        .onSuccess { payload -> onPayloadReady(payload) }
        .onFailure { err -> _backupStatus.value = "CSV export failed: ${err.userMessage()}" }
    }
  }

  fun exportBackupICal(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportICal()
        .onSuccess { payload -> onPayloadReady(payload) }
        .onFailure { err -> _backupStatus.value = "iCal export failed: ${err.userMessage()}" }
    }
  }

  private fun Throwable.userMessage(): String =
    message?.takeUnless { it.isBlank() } ?: "unexpected error"

  fun importBackupJson(jsonPayload: String) {
    viewModelScope.launch {
      backupRepository.importJson(jsonPayload)
        .onSuccess { _backupStatus.value = "Backup restored successfully." }
        .onFailure { err -> _backupStatus.value = "Import failed: ${err.message}" }
    }
  }

  private fun currentDeviceLabel(): String {
    val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
    val model = Build.MODEL?.trim().orEmpty()
    val combined = when {
      model.isEmpty() -> manufacturer
      manufacturer.isEmpty() -> model
      model.startsWith(manufacturer, ignoreCase = true) -> model
      else -> "$manufacturer $model"
    }
    return combined.ifBlank { "Android device" }.take(128)
  }
}
