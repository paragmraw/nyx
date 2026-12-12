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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: CalendarViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current
  var showArrangeDrawer by remember { mutableStateOf(false) }
  var taskToTimeBlock by remember { mutableStateOf<TaskItem?>(null) }

  val calendarPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) viewModel.syncFromAndroidCalendarProvider(context)
  }

  val headerFmt = remember { SimpleDateFormat("MMMM yyyy", Locale.getDefault()) }
  val dayTitleFmt = remember { SimpleDateFormat("EEE, MMM d", Locale.getDefault()) }
  val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

  val selectedDayStart = state.selectedDateMillis
  val selectedDayEnd = FilterEvaluator.endOfDay(selectedDayStart)
  val dayTasks = state.tasks.filter { t ->
    val d = t.startMillis ?: t.dueMillis
    d != null && d in selectedDayStart..selectedDayEnd
  }
  val dayEvents = state.externalEvents.filter { it.startMillis <= selectedDayEnd && it.endMillis >= selectedDayStart }

  Column(modifier = modifier.fillMaxSize()) {
    // View Mode Chips
    LazyRow(
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      items(CalendarViewMode.entries) { mode ->
        FilterChip(
          selected = state.viewMode == mode,
          onClick = { viewModel.setViewMode(mode) },
          label = { Text(mode.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }) },
          modifier = Modifier.testTag("calendar_mode_${mode.name.lowercase()}")
        )
      }
    }

    // Period Navigator + Arrange Tasks + Sync Device Calendar
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { viewModel.shiftPeriod(-1) }) {
          Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Previous")
        }
        Text(
          text = if (state.viewMode == CalendarViewMode.DAILY) dayTitleFmt.format(Date(selectedDayStart))
          else headerFmt.format(Date(selectedDayStart)),
          style = MaterialTheme.typography.titleMedium
        )
        IconButton(onClick = { viewModel.shiftPeriod(1) }) {
          Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Next")
        }
      }
      Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AssistChip(
          onClick = { showArrangeDrawer = true },
          label = { Text("Arrange (${state.unscheduledTasks.size})") },
          leadingIcon = { Icon(Icons.Outlined.DragIndicator, null, Modifier.size(16.dp)) },
          modifier = Modifier.testTag("calendar_arrange_button")
        )
        IconButton(
          onClick = {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
              viewModel.syncFromAndroidCalendarProvider(context)
            } else {
              calendarPermLauncher.launch(Manifest.permission.READ_CALENDAR)
            }
          },
          modifier = Modifier.testTag("calendar_sync_button")
        ) {
          Icon(Icons.Outlined.Sync, contentDescription = "Sync device calendar")
        }
      }
    }

    state.syncBanner?.let { banner ->
      Text(
        text = banner,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
      )
    }

    when (state.viewMode) {
      CalendarViewMode.MONTHLY -> {
        MonthlyCalendarSection(
          selectedDayStart = selectedDayStart,
          tasks = state.tasks,
          events = state.externalEvents,
          onSelectDay = viewModel::selectDate
        )
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        DayAgendaFeed(
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          habits = state.habits,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration
        )
      }

      CalendarViewMode.WEEKLY -> {
        WeeklyStripSection(selectedDayStart = selectedDayStart, tasks = state.tasks, onSelectDay = viewModel::selectDate)
        DayAgendaFeed(
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          habits = state.habits,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration
        )
      }

      CalendarViewMode.MULTI_DAY -> {
        MultiDayColumnsView(
          startDayMillis = selectedDayStart,
          tasks = state.tasks,
          events = state.externalEvents,
          onSelectDay = viewModel::selectDate
        )
      }

      CalendarViewMode.DAILY -> {
        DailyHourlyTimelineView(
          dayStartMillis = selectedDayStart,
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          onAdjustDuration = viewModel::adjustTaskDuration
        )
      }

      CalendarViewMode.AGENDA -> {
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          val upcoming = state.tasks.filter { it.dueMillis != null }.sortedBy { it.dueMillis }
          if (upcoming.isEmpty() && state.externalEvents.isEmpty()) {
            item {
              MeridianEmptyState(
                icon = Icons.Outlined.CalendarMonth,
                title = "No upcoming agenda items",
                subtitle = "Schedule tasks or tap Arrange to time-block your day."
              )
            }
          }
          items(upcoming, key = { it.id }) { task ->
            MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(task.title, style = MaterialTheme.typography.titleSmall)
                  Text(
                    text = dayTitleFmt.format(Date(task.dueMillis!!)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
                PriorityBadge(priority = task.priority)
              }
            }
          }
        }
      }

      CalendarViewMode.YEARLY -> {
        YearlyOverviewGrid(selectedDateMillis = selectedDayStart, tasks = state.tasks, onSelectMonth = { monthIndex ->
          val cal = Calendar.getInstance().apply {
            timeInMillis = selectedDayStart
            set(Calendar.MONTH, monthIndex)
            set(Calendar.DAY_OF_MONTH, 1)
          }
          viewModel.selectDate(cal.timeInMillis)
          viewModel.setViewMode(CalendarViewMode.MONTHLY)
        })
      }
    }
  }

  // "Arrange Tasks" Time-Blocking Drawer
  if (showArrangeDrawer) {
    ModalBottomSheet(onDismissRequest = { showArrangeDrawer = false }) {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Text("Arrange Tasks onto ${dayTitleFmt.format(Date(selectedDayStart))}", style = MaterialTheme.typography.titleLarge)
        if (state.unscheduledTasks.isEmpty()) {
          Text("All active tasks are already time-blocked!", style = MaterialTheme.typography.bodyMedium)
        } else {
          state.unscheduledTasks.take(12).forEach { task ->
            MeridianSurfaceCard(
              modifier = Modifier.fillMaxWidth(),
              onClick = { taskToTimeBlock = task }
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(task.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text("Schedule →", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
              }
            }
          }
        }
        Spacer(Modifier.height(24.dp))
      }
    }
  }

  taskToTimeBlock?.let { task ->
    var pickedHour by remember { mutableIntStateOf(9) }
    var pickedDuration by remember { mutableIntStateOf(60) }
    AlertDialog(
      onDismissRequest = { taskToTimeBlock = null },
      title = { Text("Time-Block: ${task.title}") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text("Start Hour: ${pickedHour.toString().padStart(2, '0')}:00", style = MaterialTheme.typography.titleSmall)
          LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items((7..21).toList()) { h ->
              FilterChip(selected = pickedHour == h, onClick = { pickedHour = h }, label = { Text("${h}:00") })
            }
          }
          Text("Duration: ${pickedDuration}m", style = MaterialTheme.typography.titleSmall)
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(30, 60, 90, 120).forEach { dur ->
              FilterChip(selected = pickedDuration == dur, onClick = { pickedDuration = dur }, label = { Text("${dur}m") })
            }
          }
        }
      },
      confirmButton = {
        Button(onClick = {
          viewModel.timeBlockTask(task, selectedDayStart, pickedHour, pickedDuration)
          taskToTimeBlock = null
          showArrangeDrawer = false
        }) { Text("Place on Timeline") }
      },
      dismissButton = { TextButton(onClick = { taskToTimeBlock = null }) { Text("Cancel") } }
    )
  }
}

@Composable
private fun MonthlyCalendarSection(
  selectedDayStart: Long,
  tasks: List<TaskItem>,
  events: List<ExternalCalendarEvent>,
  onSelectDay: (Long) -> Unit
) {
  val cal = remember(selectedDayStart) {
    Calendar.getInstance().apply {
      timeInMillis = selectedDayStart
      set(Calendar.DAY_OF_MONTH, 1)
    }
  }
  val daysInMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
  val firstOffset = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
  val selectedDom = Calendar.getInstance().apply { timeInMillis = selectedDayStart }.get(Calendar.DAY_OF_MONTH)

  Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
    Row(modifier = Modifier.fillMaxWidth()) {
      listOf("M", "T", "W", "T", "F", "S", "S").forEach { d ->
        Text(
          text = d,
          modifier = Modifier.weight(1f),
          textAlign = TextAlign.Center,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
    Spacer(Modifier.height(6.dp))
    val totalCells = ((firstOffset + daysInMonth + 6) / 7) * 7
    val rows = (0 until totalCells).chunked(7)
    rows.forEach { week ->
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        week.forEach { cellIdx ->
          val dom = cellIdx - firstOffset + 1
          if (dom in 1..daysInMonth) {
            val dayStart = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dom) }.timeInMillis
            val dayEnd = FilterEvaluator.endOfDay(dayStart)
            val hasItems = tasks.any { (it.startMillis ?: it.dueMillis) in dayStart..dayEnd } ||
              events.any { it.startMillis <= dayEnd && it.endMillis >= dayStart }
            val isSelected = dom == selectedDom
            Box(
              modifier = Modifier
                .weight(1f)
                .aspectRatio(1.1f)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                .clickable { onSelectDay(dayStart) },
              contentAlignment = Alignment.Center
            ) {
              Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                  text = dom.toString(),
                  style = MaterialTheme.typography.bodySmall.copy(fontFamily = MeridianMonoFont),
                  color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                )
                if (hasItems) {
                  Box(
                    modifier = Modifier
                      .size(5.dp)
                      .clip(CircleShape)
                      .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
                  )
                }
              }
            }
          } else {
            Spacer(Modifier.weight(1f))
          }
        }
      }
    }
  }
}

@Composable
private fun WeeklyStripSection(
  selectedDayStart: Long,
  tasks: List<TaskItem>,
  onSelectDay: (Long) -> Unit
) {
  val dayFmt = remember { SimpleDateFormat("EEE\nd", Locale.getDefault()) }
  val startOfWeek = remember(selectedDayStart) {
    Calendar.getInstance().apply {
      timeInMillis = selectedDayStart
      set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
    }.timeInMillis
  }
  Row(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    (0..6).forEach { offset ->
      val dayMs = startOfWeek + offset * 86_400_000L
      val dayEnd = FilterEvaluator.endOfDay(dayMs)
      val count = tasks.count { (it.startMillis ?: it.dueMillis) in dayMs..dayEnd }
      val selected = dayMs == selectedDayStart
      MeridianSurfaceCard(
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
        onClick = { onSelectDay(dayMs) }
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
          Text(
            text = dayFmt.format(Date(dayMs)),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
          )
          if (count > 0) {
            Text(
              text = "$count",
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = MeridianMonoFont),
              color = MaterialTheme.colorScheme.secondary
            )
          }
        }
      }
    }
  }
}

@Composable
private fun MultiDayColumnsView(
  startDayMillis: Long,
  tasks: List<TaskItem>,
  events: List<ExternalCalendarEvent>,
  onSelectDay: (Long) -> Unit
) {
  val fmt = remember { SimpleDateFormat("EEE d", Locale.getDefault()) }
  Row(
    modifier = Modifier.fillMaxSize().padding(16.dp),
    horizontalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    (0..2).forEach { offset ->
      val dayStart = startDayMillis + offset * 86_400_000L
      val dayEnd = FilterEvaluator.endOfDay(dayStart)
      val colTasks = tasks.filter { (it.startMillis ?: it.dueMillis) in dayStart..dayEnd }
      val colEvents = events.filter { it.startMillis <= dayEnd && it.endMillis >= dayStart }
      MeridianSurfaceCard(
        modifier = Modifier.weight(1f),
        contentPadding = PaddingValues(10.dp),
        onClick = { onSelectDay(dayStart) }
      ) {
        Text(fmt.format(Date(dayStart)), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        colTasks.forEach { t ->
          Text("• ${t.title}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
          Spacer(Modifier.height(4.dp))
        }
        colEvents.forEach { e ->
          Text("◦ ${e.title}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary, maxLines = 2)
          Spacer(Modifier.height(4.dp))
        }
        if (colTasks.isEmpty() && colEvents.isEmpty()) {
          Text("Open day", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

@Composable
private fun DailyHourlyTimelineView(
  dayStartMillis: Long,
  dayTasks: List<TaskItem>,
  dayEvents: List<ExternalCalendarEvent>,
  onAdjustDuration: (TaskItem, Int) -> Unit
) {
  val currentHour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    items((6..22).toList()) { hour ->
      val slotStart = dayStartMillis + hour * 3_600_000L
      val slotEnd = slotStart + 3_599_999L
      val slotTasks = dayTasks.filter { !it.isAllDay && (it.startMillis ?: it.dueMillis) in slotStart..slotEnd }
      val slotEvents = dayEvents.filter { !it.isAllDay && it.startMillis in slotStart..slotEnd }

      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
          text = "${hour.toString().padStart(2, '0')}:00",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = MeridianMonoFont),
          color = if (hour == currentHour) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.width(52.dp).padding(top = 6.dp)
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          if (hour == currentHour) {
            HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.error)
          } else {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
          }
          slotTasks.forEach { task ->
            MeridianSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(10.dp)) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f)) {
                  Text(task.title, style = MaterialTheme.typography.titleSmall)
                  Text("${task.durationMinutes ?: 30}m block", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
                Row {
                  TextButton(onClick = { onAdjustDuration(task, -15) }) { Text("-15m") }
                  TextButton(onClick = { onAdjustDuration(task, +15) }) { Text("+15m") }
                }
              }
            }
          }
          slotEvents.forEach { evt ->
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .padding(10.dp)
            ) {
              Text(evt.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun DayAgendaFeed(
  dayTasks: List<TaskItem>,
  dayEvents: List<ExternalCalendarEvent>,
  habits: List<Habit>,
  timeFmt: SimpleDateFormat,
  onAdjustDuration: (TaskItem, Int) -> Unit
) {
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    if (dayTasks.isEmpty() && dayEvents.isEmpty() && habits.isEmpty()) {
      item {
        MeridianEmptyState(
          icon = Icons.Outlined.CalendarMonth,
          title = "Open day",
          subtitle = "Tap Arrange to drag tasks onto hourly slots or sync your device calendars."
        )
      }
    }
    items(dayTasks, key = { it.id }) { task ->
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text(task.title, style = MaterialTheme.typography.titleSmall)
            val timeLabel = if (task.isAllDay) "All day" else "${timeFmt.format(Date(task.startMillis ?: task.dueMillis!!))} (${task.durationMinutes ?: 30}m)"
            Text(timeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          if (!task.isAllDay) {
            TextButton(onClick = { onAdjustDuration(task, 15) }) { Text("+15m") }
          }
          PriorityBadge(priority = task.priority)
        }
      }
    }
    items(dayEvents, key = { it.id }) { event ->
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
        Text(event.title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.secondary)
        Text("External Calendar Event", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun YearlyOverviewGrid(
  selectedDateMillis: Long,
  tasks: List<TaskItem>,
  onSelectMonth: (Int) -> Unit
) {
  val monthNames = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
  val targetYear = Calendar.getInstance().apply { timeInMillis = selectedDateMillis }.get(Calendar.YEAR)
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    items(monthNames.chunked(3)) { rowMonths ->
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        rowMonths.forEach { mName ->
          val mIdx = monthNames.indexOf(mName)
          val count = tasks.count { t ->
            val d = t.dueMillis ?: return@count false
            val c = Calendar.getInstance().apply { timeInMillis = d }
            c.get(Calendar.YEAR) == targetYear && c.get(Calendar.MONTH) == mIdx
          }
          MeridianSurfaceCard(
            modifier = Modifier.weight(1f),
            onClick = { onSelectMonth(mIdx) }
          ) {
            Text(mName, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
              text = "$count tasks",
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = MeridianMonoFont),
              color = if (count > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    }
  }
}
