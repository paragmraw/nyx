package com.example.feature.calendar

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.DragIndicator
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.core.designsystem.components.MeridianEmptyState
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.designsystem.components.PriorityBadge
import com.example.core.designsystem.theme.MeridianMonoFont
import com.example.core.domain.engine.FilterEvaluator
import com.example.core.domain.model.CalendarProviderType
import com.example.core.domain.model.CalendarViewMode
import com.example.core.domain.model.CountdownItem
import com.example.core.domain.model.ExternalCalendarAccount
import com.example.core.domain.model.ExternalCalendarEvent
import com.example.core.domain.model.Habit
import com.example.core.domain.model.SmartListType
import com.example.core.domain.model.TaskItem
import com.example.core.domain.repository.CalendarRepository
import com.example.core.domain.repository.CountdownRepository
import com.example.core.domain.repository.HabitRepository
import com.example.core.domain.repository.TaskRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

data class CalendarUiState(
  val viewMode: CalendarViewMode = CalendarViewMode.MONTHLY,
  val selectedDateMillis: Long = FilterEvaluator.startOfDay(System.currentTimeMillis()),
  val tasks: List<TaskItem> = emptyList(),
  val unscheduledTasks: List<TaskItem> = emptyList(),
  val habits: List<Habit> = emptyList(),
  val countdowns: List<CountdownItem> = emptyList(),
  val externalEvents: List<ExternalCalendarEvent> = emptyList(),
  val syncedAccountCount: Int = 0,
  val syncBanner: String? = null
)

@HiltViewModel
class CalendarViewModel @Inject constructor(
  private val taskRepository: TaskRepository,
  private val habitRepository: HabitRepository,
  private val countdownRepository: CountdownRepository,
  private val calendarRepository: CalendarRepository
) : ViewModel() {

  private val _viewMode = MutableStateFlow(CalendarViewMode.MONTHLY)
  private val _selectedDateMillis = MutableStateFlow(FilterEvaluator.startOfDay(System.currentTimeMillis()))
  private val _syncBanner = MutableStateFlow<String?>(null)

  private val coreDataFlow = combine(
    taskRepository.observeSmartList(SmartListType.ALL, System.currentTimeMillis()),
    habitRepository.observeActiveHabits(),
    countdownRepository.observeCountdowns(),
    calendarRepository.observeExternalEvents(0L, Long.MAX_VALUE),
    calendarRepository.observeExternalAccounts()
  ) { tasks, habits, countdowns, extEvents, accounts ->
    CalBundle(tasks, habits, countdowns, extEvents, accounts.size)
  }

  val uiState: StateFlow<CalendarUiState> = combine(
    _viewMode,
    _selectedDateMillis,
    coreDataFlow,
    _syncBanner
  ) { mode, selectedDate, bundle, banner ->
    CalendarUiState(
      viewMode = mode,
      selectedDateMillis = selectedDate,
      tasks = bundle.tasks.filter { !it.isNote },
      unscheduledTasks = bundle.tasks.filter { !it.isNote && (it.dueMillis == null || it.isAllDay) },
      habits = bundle.habits.filter { it.showInCalendar },
      countdowns = bundle.countdowns.filter { it.showInCalendar },
      externalEvents = bundle.extEvents,
      syncedAccountCount = bundle.accountCount,
      syncBanner = banner
    )
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CalendarUiState())

  fun setViewMode(mode: CalendarViewMode) { _viewMode.value = mode }
  fun selectDate(dayStartMillis: Long) { _selectedDateMillis.value = FilterEvaluator.startOfDay(dayStartMillis) }

  fun shiftPeriod(delta: Int) {
    val cal = Calendar.getInstance().apply { timeInMillis = _selectedDateMillis.value }
    when (_viewMode.value) {
      CalendarViewMode.MONTHLY -> cal.add(Calendar.MONTH, delta)
      CalendarViewMode.WEEKLY -> cal.add(Calendar.WEEK_OF_YEAR, delta)
      CalendarViewMode.MULTI_DAY -> cal.add(Calendar.DAY_OF_YEAR, delta * 3)
      CalendarViewMode.YEARLY -> cal.add(Calendar.YEAR, delta)
      else -> cal.add(Calendar.DAY_OF_YEAR, delta)
    }
    _selectedDateMillis.value = FilterEvaluator.startOfDay(cal.timeInMillis)
  }

  fun timeBlockTask(task: TaskItem, dayStartMillis: Long, hourOfDay: Int, durationMinutes: Int) {
    viewModelScope.launch {
      val cal = Calendar.getInstance().apply {
        timeInMillis = dayStartMillis
        set(Calendar.HOUR_OF_DAY, hourOfDay.coerceIn(0, 23))
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
      }
      val start = cal.timeInMillis
      val end = start + durationMinutes * 60_000L
      taskRepository.upsertTask(
        task.copy(
          startMillis = start,
          dueMillis = end,
          durationMinutes = durationMinutes,
          isAllDay = false
        )
      )
    }
  }

  fun adjustTaskDuration(task: TaskItem, deltaMinutes: Int) {
    val currentDur = task.durationMinutes ?: 30
    val nextDur = (currentDur + deltaMinutes).coerceIn(15, 480)
    val start = task.startMillis ?: task.dueMillis ?: return
    viewModelScope.launch {
      taskRepository.upsertTask(
        task.copy(
          durationMinutes = nextDur,
          dueMillis = start + nextDur * 60_000L,
          isAllDay = false
        )
      )
    }
  }

  fun syncFromAndroidCalendarProvider(context: Context) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
      _syncBanner.value = "Calendar permission required to sync device calendars"
      return
    }
    viewModelScope.launch {
      val syncedCount = withContext(Dispatchers.IO) {
        val accountId = "android_local_calendar"
        calendarRepository.upsertAccount(
          ExternalCalendarAccount(
            id = accountId,
            providerType = CalendarProviderType.LOCAL_ANDROID_PROVIDER,
            displayName = "Device Calendars",
            accountIdentifier = "android_provider",
            lastSyncedMillis = System.currentTimeMillis()
          )
        )
        val now = System.currentTimeMillis()
        val windowStart = now - 30L * 86_400_000L
        val windowEnd = now + 90L * 86_400_000L
        val imported = mutableListOf<ExternalCalendarEvent>()
        val projection = arrayOf(
          CalendarContract.Events._ID,
          CalendarContract.Events.TITLE,
          CalendarContract.Events.DESCRIPTION,
          CalendarContract.Events.EVENT_LOCATION,
          CalendarContract.Events.DTSTART,
          CalendarContract.Events.DTEND,
          CalendarContract.Events.ALL_DAY
        )
        runCatching {
          context.contentResolver.query(
            CalendarContract.Events.CONTENT_URI,
            projection,
            "${CalendarContract.Events.DTSTART} >= ? AND ${CalendarContract.Events.DTSTART} <= ?",
            arrayOf(windowStart.toString(), windowEnd.toString()),
            "${CalendarContract.Events.DTSTART} ASC"
          )?.use { cursor ->
            while (cursor.moveToNext() && imported.size < 150) {
              val extId = cursor.getString(0) ?: UUID.randomUUID().toString()
              val title = cursor.getString(1) ?: "(No title)"
              val desc = cursor.getString(2).orEmpty()
              val loc = cursor.getString(3).orEmpty()
              val start = cursor.getLong(4)
              val end = cursor.getLong(5).takeIf { it > start } ?: (start + 3_600_000L)
              val allDay = cursor.getInt(6) == 1
              imported.add(
                ExternalCalendarEvent(
                  id = "ext_$extId",
                  accountId = accountId,
                  externalEventId = extId,
                  title = title,
                  description = desc,
                  location = loc,
                  startMillis = start,
                  endMillis = end,
                  isAllDay = allDay
                )
              )
            }
          }
        }
        if (imported.isNotEmpty()) calendarRepository.upsertEvents(imported)
        imported.size
      }
      _syncBanner.value = "Synced $syncedCount events from device calendars"
    }
  }

  private data class CalBundle(
    val tasks: List<TaskItem>,
    val habits: List<Habit>,
    val countdowns: List<CountdownItem>,
    val extEvents: List<ExternalCalendarEvent>,
    val accountCount: Int
  )
}