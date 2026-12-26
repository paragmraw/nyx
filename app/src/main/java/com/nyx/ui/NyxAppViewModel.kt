package com.nyx.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.core.database.dao.TaskDao
import com.nyx.core.database.mapper.toDomain
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.OllamaSettingsSummary
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.domain.repository.BackupRepository
import com.nyx.core.domain.repository.PreferencesRepository
import com.nyx.core.network.assistant.OllamaCredentialsStore
import com.nyx.core.network.auth.AuthRepository
import com.nyx.core.network.auth.AuthState
import com.nyx.core.sync.CloudSyncState
import com.nyx.core.sync.SyncEngine
import com.nyx.core.sync.SyncScheduler
import com.nyx.feature.focus.FocusTimerController
import com.nyx.system.ReminderScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
  private val syncScheduler: SyncScheduler,
  private val ollamaCredentialsStore: OllamaCredentialsStore
) : ViewModel() {

  val authState: StateFlow<AuthState> = authRepository.state
  val recoveryCode: StateFlow<String?> = authRepository.recoveryCode
  val cloudSyncState: StateFlow<CloudSyncState> = syncEngine.state
  val ollamaSettings: StateFlow<OllamaSettingsSummary> = ollamaCredentialsStore.settings

  private val _ollamaStatus = MutableStateFlow<String?>(null)
  val ollamaStatus: StateFlow<String?> = _ollamaStatus.asStateFlow()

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

  @OptIn(ExperimentalCoroutinesApi::class)
  val searchResults: StateFlow<List<TaskItem>> = _searchQuery
    .flatMapLatest { raw ->
      val cleaned = raw.trim().replace("\"", "")
      if (cleaned.isEmpty()) {
        flowOf(emptyList())
      } else {
        taskDao.searchTasksFts("$cleaned*").map { list -> list.map { it.toDomain() } }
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

  fun signIn(username: String, password: String) {
    viewModelScope.launch {
      authRepository.signIn(username, password).onSuccess { syncScheduler.requestImmediate() }
    }
  }

  fun registerCloudAccount(username: String, password: String) {
    viewModelScope.launch {
      authRepository.register(username, password).onSuccess { syncScheduler.requestImmediate() }
    }
  }

  fun signOutOfCloud() {
    viewModelScope.launch { authRepository.signOut() }
  }

  fun recoverPassword(username: String, recoveryCode: String, newPassword: String) {
    viewModelScope.launch {
      authRepository.recover(username, recoveryCode, newPassword)
        .onSuccess { syncScheduler.requestImmediate() }
    }
  }

  fun changeCloudPassword(currentPassword: String, newPassword: String) {
    viewModelScope.launch { authRepository.changePassword(currentPassword, newPassword) }
  }

  fun reissueRecoveryCode() {
    viewModelScope.launch { authRepository.rotateRecoveryCode() }
  }

  fun dismissRecoveryCode() {
    authRepository.clearRecoveryCode()
  }

  fun syncCloudNow() {
    viewModelScope.launch { syncEngine.syncNow() }
  }

  fun saveOllamaSettings(apiKey: String?, baseUrl: String, model: String) {
    viewModelScope.launch {
      runCatching {
        ollamaCredentialsStore.save(apiKey, baseUrl, model)
      }.onSuccess {
        val current = ollamaCredentialsStore.settings.value
        _ollamaStatus.value = if (current.hasApiKey) {
          "Saved Ollama settings (${current.model}). API key: ${current.maskedKey}"
        } else {
          "Saved Ollama settings (${current.model})."
        }
      }.onFailure { error ->
        _ollamaStatus.value = "Could not save Ollama settings: ${error.message}"
      }
    }
  }

  fun clearOllamaApiKey() {
    viewModelScope.launch {
      runCatching {
        ollamaCredentialsStore.clearApiKey()
      }.onSuccess {
        _ollamaStatus.value = "Ollama API key cleared. Assistant will use offline fallback unless cloud signed in."
      }.onFailure { error ->
        _ollamaStatus.value = "Could not clear Ollama API key: ${error.message}"
      }
    }
  }

  fun exportBackupJson(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportJson()
        .onSuccess { payload ->
          onPayloadReady(payload)
          _backupStatus.value = "Exported full Nyx JSON backup (${payload.length} bytes)."
        }
        .onFailure { err -> _backupStatus.value = "Export failed: ${err.message}" }
    }
  }

  fun exportBackupCsv(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportCsv()
        .onSuccess { payload ->
          onPayloadReady(payload)
          _backupStatus.value = "Exported tasks CSV (${payload.lines().size} rows)."
        }
        .onFailure { err -> _backupStatus.value = "CSV export failed: ${err.message}" }
    }
  }

  fun exportBackupICal(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportICal()
        .onSuccess { payload ->
          onPayloadReady(payload)
          _backupStatus.value = "Exported iCalendar (.ics) schedule."
        }
        .onFailure { err -> _backupStatus.value = "iCal export failed: ${err.message}" }
    }
  }

  fun importBackupJson(jsonPayload: String) {
    viewModelScope.launch {
      backupRepository.importJson(jsonPayload)
        .onSuccess { _backupStatus.value = "Backup restored successfully." }
        .onFailure { err -> _backupStatus.value = "Import failed: ${err.message}" }
    }
  }
}
