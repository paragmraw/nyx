package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.database.dao.TaskDao
import com.example.core.database.mapper.toDomain
import com.example.core.domain.model.AccentPalette
import com.example.core.domain.model.AppModuleTab
import com.example.core.domain.model.AppThemeMode
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.UserPreferences
import com.example.core.domain.repository.BackupRepository
import com.example.core.domain.repository.PreferencesRepository
import com.example.feature.focus.FocusTimerController
import com.example.system.ReminderScheduler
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
class MeridianAppViewModel @Inject constructor(
  private val preferencesRepository: PreferencesRepository,
  private val taskDao: TaskDao,
  private val backupRepository: BackupRepository,
  private val reminderScheduler: ReminderScheduler,
  private val focusTimerController: FocusTimerController
) : ViewModel() {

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

  fun setStartOfWeek(isoDay: Int) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(startOfWeek = isoDay) }
    }
  }

  fun set24HourFormat(enabled: Boolean) {
    viewModelScope.launch {
      preferencesRepository.updatePreferences { it.copy(use24HourFormat = enabled) }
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

  fun toggleModuleTab(tab: AppModuleTab) {
    if (tab == AppModuleTab.TASKS) return
    viewModelScope.launch {
      preferencesRepository.updatePreferences { prefs ->
        val current = prefs.enabledTabs.toMutableList()
        if (current.contains(tab)) {
          if (current.size > 2) current.remove(tab)
        } else {
          current.add(tab)
        }
        val ordered = AppModuleTab.entries.filter { it in current }
        prefs.copy(enabledTabs = ordered)
      }
    }
  }

  fun launchFocusForTask(taskId: String, taskTitle: String = "") {
    focusTimerController.configure(taskId = taskId, taskTitle = taskTitle.ifBlank { "Task Focus" })
  }

  fun exportBackupJson(onPayloadReady: (String) -> Unit) {
    viewModelScope.launch {
      backupRepository.exportJson()
        .onSuccess { payload ->
          onPayloadReady(payload)
          _backupStatus.value = "Exported full Daycraft JSON backup (${payload.length} bytes)."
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
