package com.nyx.feature.calendar

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.core.designsystem.components.NyxEmptyState
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.components.PriorityBadge
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.pillShape
import com.nyx.core.domain.engine.FilterEvaluator
import com.nyx.core.domain.model.CalendarViewMode
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.MergedCalendarEvent
import com.nyx.core.domain.model.TaskItem
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** How long the finished-sync summary stays visible before it clears itself. */
private const val SYNC_SUMMARY_VISIBLE_MILLIS = 8_000L

private sealed interface AgendaEntry {
  val sortMillis: Long
  val key: String

  data class TaskEntry(val task: TaskItem, override val sortMillis: Long) : AgendaEntry {
    override val key: String = "task_${task.id}"
  }

  data class EventEntry(val merged: MergedCalendarEvent, override val sortMillis: Long) : AgendaEntry {
    override val key: String = "event_${merged.primary.id}"
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CalendarFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: CalendarViewModel = hiltViewModel()
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val context = LocalContext.current

  var showArrangeDrawer by remember { mutableStateOf(false) }
  var showSourcesSheet by remember { mutableStateOf(false) }
  var showAddIcsDialog by remember { mutableStateOf(false) }
  var showDedupSheet by remember { mutableStateOf(false) }
  var showCreateEventDialog by remember { mutableStateOf(false) }
  var selectedEvent by remember { mutableStateOf<MergedCalendarEvent?>(null) }
  var taskToTimeBlock by remember { mutableStateOf<TaskItem?>(null) }

  val calendarPermLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
  ) { results ->
    if (results[Manifest.permission.READ_CALENDAR] == true) {
      viewModel.syncFromAndroidCalendarProvider(context)
    }
  }

  fun requestSync() {
    val readGranted = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED
    val writeGranted = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.WRITE_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED
    val notificationsGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
    if (readGranted && writeGranted && notificationsGranted) {
      viewModel.syncFromAndroidCalendarProvider(context)
    } else {
      // Ask for write access at the same time: rescheduling a device event now writes back to
      // CalendarContract and silently fails with read-only access. Notifications are requested too
      // so a sync that keeps running in the background can still show its stage and percent.
      calendarPermLauncher.launch(
        arrayOf(
          Manifest.permission.READ_CALENDAR,
          Manifest.permission.WRITE_CALENDAR,
          Manifest.permission.POST_NOTIFICATIONS
        )
      )
    }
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
  val dayEvents = state.mergedEvents.filter {
    it.primary.startMillis <= selectedDayEnd &&
      (it.primary.endMillis > selectedDayStart || it.primary.startMillis == it.primary.endMillis)
  }
  val accountsById = remember(state.accounts) { state.accounts.associateBy { it.id } }

  // Keep open detail sheet in sync when linkedTaskId or dedup changes
  val activeSelectedEvent = selectedEvent?.let { current ->
    state.mergedEvents.firstOrNull { it.primary.id == current.primary.id } ?: current
  }

  Column(modifier = modifier.fillMaxSize()) {
    // View mode selector
    FlowRow(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 6.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      CalendarViewMode.entries.forEach { mode ->
        FilterChip(
          selected = state.viewMode == mode,
          onClick = { viewModel.setViewMode(mode) },
          label = { Text(mode.displayName) },
          modifier = Modifier.testTag("calendar_mode_${mode.name.lowercase()}")
        )
      }
    }

    // Period navigator row
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 2.dp),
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
      Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(
          onClick = { showCreateEventDialog = true },
          modifier = Modifier.testTag("calendar_add_event_button")
        ) {
          Icon(Icons.Rounded.Add, contentDescription = "Add event")
        }
        IconButton(
          onClick = { requestSync() },
          enabled = !state.isSyncing,
          modifier = Modifier.testTag("calendar_sync_button")
        ) {
          if (state.isSyncing) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
          } else {
            Icon(Icons.Outlined.Sync, contentDescription = "Sync device calendar")
          }
        }
      }
    }

    // Compact, non-overlapping action bar
    FlowRow(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 2.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      AssistChip(
        onClick = { showSourcesSheet = true },
        label = { Text("Sources (${state.accounts.size})") },
        leadingIcon = { Icon(Icons.Outlined.Event, null, Modifier.size(16.dp)) },
        modifier = Modifier.testTag("calendar_sources_button")
      )
      if (state.duplicatesCancelledCount > 0) {
        AssistChip(
          onClick = { showDedupSheet = true },
          label = { Text("${state.duplicatesCancelledCount} merged") },
          leadingIcon = { Icon(Icons.Outlined.Layers, null, Modifier.size(16.dp)) },
          modifier = Modifier.testTag("calendar_dedup_badge")
        )
      }
      AssistChip(
        onClick = { showArrangeDrawer = true },
        label = { Text("Arrange (${state.unscheduledTasks.size})") },
        leadingIcon = { Icon(Icons.Outlined.DragIndicator, null, Modifier.size(16.dp)) },
        modifier = Modifier.testTag("calendar_arrange_button")
      )
    }

    state.syncBanner?.let { banner ->
      Surface(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(NyxRadius.chip),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
      ) {
        Row(
          // No vertical padding: the dismiss button below is a full 48dp touch target, which
          // sets the row height on its own.
          modifier = Modifier.padding(start = 12.dp, end = 4.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Text(
            text = banner,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.weight(1f)
          )
          IconButton(
            onClick = viewModel::dismissSyncBanner,
            // No .size() here: it overrode M3's 48dp minimum touch target down to 28dp,
            // making the dismiss control one of the smallest hit areas in the app.
            modifier = Modifier.testTag("calendar_banner_dismiss")
          ) {
            Icon(
              Icons.Rounded.Close,
              contentDescription = "Dismiss banner",
              tint = MaterialTheme.colorScheme.onPrimaryContainer,
              modifier = Modifier.size(14.dp)
            )
          }
        }
      }
    }

    ConflictAlertBanner(conflicts = state.conflictsForSelectedDay)

    state.syncProgress?.let { progress ->
      CalendarSyncProgressCard(progress = progress, onDismiss = viewModel::dismissSyncProgress)
    }

    // The finished summary behaves like a snackbar and clears itself; a running sync stays put.
    val finishedSyncAt = state.syncProgress?.takeIf { !it.isRunning }?.updatedAtMillis
    LaunchedEffect(finishedSyncAt) {
      if (finishedSyncAt != null) {
        delay(SYNC_SUMMARY_VISIBLE_MILLIS)
        viewModel.dismissSyncProgress()
      }
    }

    when (state.viewMode) {
      CalendarViewMode.MONTHLY -> {
        MonthlyCalendarSection(
          selectedDayStart = selectedDayStart,
          tasks = state.tasks,
          events = state.mergedEvents,
          onSelectDay = viewModel::selectDate
        )
        FreeSlotsBar(slots = state.freeSlotsForSelectedDay, timeFmt = timeFmt)
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        DayAgendaFeed(
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          habits = state.habits,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.WEEKLY -> {
        WeeklyStripSection(
          selectedDayStart = selectedDayStart,
          tasks = state.tasks,
          events = state.mergedEvents,
          onSelectDay = viewModel::selectDate
        )
        FreeSlotsBar(slots = state.freeSlotsForSelectedDay, timeFmt = timeFmt)
        DayAgendaFeed(
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          habits = state.habits,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.MULTI_DAY -> {
        MultiDayColumnsView(
          startDayMillis = selectedDayStart,
          tasks = state.tasks,
          events = state.mergedEvents,
          onSelectDay = viewModel::selectDate,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.DAILY -> {
        DailyHourlyTimelineView(
          dayStartMillis = selectedDayStart,
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          freeSlots = state.freeSlotsForSelectedDay,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.AGENDA -> {
        val entries = remember(state.tasks, state.mergedEvents) {
          val taskEntries = state.tasks
            .mapNotNull { t ->
              val ts = t.startMillis ?: t.dueMillis ?: return@mapNotNull null
              AgendaEntry.TaskEntry(t, ts)
            }
          val eventEntries = state.mergedEvents.map { e ->
            AgendaEntry.EventEntry(e, e.primary.startMillis)
          }
          (taskEntries + eventEntries).sortedBy { it.sortMillis }
        }
        LazyColumn(
          modifier = Modifier.fillMaxSize().testTag("calendar_agenda_list"),
          contentPadding = PaddingValues(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          if (entries.isEmpty()) {
            item {
              NyxEmptyState(
                icon = Icons.Outlined.CalendarMonth,
                title = "No upcoming agenda items",
                subtitle = "Schedule tasks, tap + to add an event, or connect Google & Outlook calendars."
              )
            }
          }
          items(entries, key = { it.key }) { entry ->
            when (entry) {
              is AgendaEntry.TaskEntry -> {
                val task = entry.task
                NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(task.title, style = MaterialTheme.typography.titleSmall)
                      Text(
                        text = buildString {
                          append(dayTitleFmt.format(Date(entry.sortMillis)))
                          if (!task.isAllDay) {
                            append(" • ${timeFmt.format(Date(entry.sortMillis))}")
                          }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                    PriorityBadge(priority = task.priority)
                  }
                }
              }

              is AgendaEntry.EventEntry -> {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                  Text(
                    text = dayTitleFmt.format(Date(entry.sortMillis)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                  )
                  CalendarEventCard(
                    merged = entry.merged,
                    timeFmt = timeFmt,
                    onClick = { selectedEvent = entry.merged }
                  )
                }
              }
            }
          }
        }
      }

      CalendarViewMode.YEARLY -> {
        YearlyOverviewGrid(
          selectedDateMillis = selectedDayStart,
          tasks = state.tasks,
          events = state.mergedEvents,
          onSelectMonth = { monthIndex ->
            val cal = Calendar.getInstance().apply {
              timeInMillis = selectedDayStart
              set(Calendar.MONTH, monthIndex)
              set(Calendar.DAY_OF_MONTH, 1)
            }
            viewModel.selectDate(cal.timeInMillis)
            viewModel.setViewMode(CalendarViewMode.MONTHLY)
          }
        )
      }
    }
  }

  // Event Detail Bottom Sheet
  activeSelectedEvent?.let { evt ->
    EventDetailSheet(
      merged = evt,
      timeFmt = timeFmt,
      dateFmt = dayTitleFmt,
      onDismiss = { selectedEvent = null },
      onPromoteToTask = viewModel::promoteEventToTask,
      onKeepSeparate = viewModel::keepDuplicatesSeparate,
      onReschedule = viewModel::rescheduleEvent
    )
  }

  // Calendar Sources Bottom Sheet
  if (showSourcesSheet) {
    CalendarSourcesSheet(
      accounts = state.accounts,
      hideDeclinedEvents = state.hideDeclinedEvents,
      isSyncing = state.isSyncing,
      syncProgress = state.syncProgress,
      onToggleHideDeclined = viewModel::toggleHideDeclined,
      onToggleAccountEnabled = viewModel::toggleAccountEnabled,
      onDeleteAccount = viewModel::deleteAccount,
      onSyncDevice = { requestSync() },
      onAddIcsClick = { showAddIcsDialog = true },
      onDismiss = { showSourcesSheet = false }
    )
  }

  if (showAddIcsDialog) {
    AddIcsAccountDialog(
      onDismiss = { showAddIcsDialog = false },
      onSave = { name, provider, url, color ->
        viewModel.addIcsCalendarAccount(name, provider, url, color)
      }
    )
  }

  // Duplicates Cancelled Inspector Sheet
  if (showDedupSheet) {
    DeduplicationInspectorSheet(
      duplicateGroups = state.duplicateGroups,
      accountsById = accountsById,
      timeFmt = timeFmt,
      dateFmt = dayTitleFmt,
      onKeepSeparate = viewModel::keepDuplicatesSeparate,
      onDismiss = { showDedupSheet = false }
    )
  }

  // Create Calendar Event Dialog
  if (showCreateEventDialog) {
    CreateCalendarEventDialog(
      selectedDayLabel = dayTitleFmt.format(Date(selectedDayStart)),
      onDismiss = { showCreateEventDialog = false },
      onSave = { title, startHour, durationMinutes, isAllDay, category, location, notes ->
        viewModel.createManualCalendarEvent(
          title = title,
          dayStartMillis = selectedDayStart,
          startHour = startHour,
          durationMinutes = durationMinutes,
          isAllDay = isAllDay,
          category = category,
          location = location,
          notes = notes
        )
      }
    )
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
            NyxSurfaceCard(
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
  events: List<MergedCalendarEvent>,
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

  // Row height used to be derived from the cell width via aspectRatio(1.1f). Because `weight`
  // sizes the width, wide windows produced 130-165dp tall cells, so the week rows overflowed the
  // container and painted over each other (reproduced on tablets and in landscape). Cap the grid
  // width and drive the row height explicitly so the month always fits, at any aspect ratio.
  BoxWithConstraints(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    contentAlignment = Alignment.TopCenter
  ) {
    val gridWidth = minOf(maxWidth, 420.dp)
    val cellHeight = ((gridWidth - 12.dp) / 7) / 1.1f

    Column(modifier = Modifier.width(gridWidth)) {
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
        Row(
          modifier = Modifier.fillMaxWidth().height(cellHeight),
          horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          week.forEach { cellIdx ->
            val dom = cellIdx - firstOffset + 1
            if (dom in 1..daysInMonth) {
              val dayStart = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dom) }.timeInMillis
              val dayEnd = FilterEvaluator.endOfDay(dayStart)
              val hasTasks = tasks.any { (it.startMillis ?: it.dueMillis) in dayStart..dayEnd }
              val hasEvents = events.any {
                it.primary.startMillis <= dayEnd &&
                  (it.primary.endMillis > dayStart || it.primary.startMillis == it.primary.endMillis)
              }
              val isSelected = dom == selectedDom
              Box(
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .clip(pillShape)
                  .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                  .clickable { onSelectDay(dayStart) },
                contentAlignment = Alignment.Center
              ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                  Text(
                    text = dom.toString(),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = NyxMonoFont),
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                  )
                  if (hasTasks || hasEvents) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                      if (hasTasks) {
                        Box(
                          modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
                        )
                      }
                      if (hasEvents) {
                        Box(
                          modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.secondary)
                        )
                      }
                    }
                  }
                }
              }
            } else {
              Spacer(Modifier.weight(1f).fillMaxHeight())
            }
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
  events: List<MergedCalendarEvent>,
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
      val count = tasks.count { (it.startMillis ?: it.dueMillis) in dayMs..dayEnd } +
        events.count {
          it.primary.startMillis <= dayEnd &&
            (it.primary.endMillis > dayMs || it.primary.startMillis == it.primary.endMillis)
        }
      val selected = dayMs == selectedDayStart
      NyxSurfaceCard(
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
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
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
  events: List<MergedCalendarEvent>,
  onSelectDay: (Long) -> Unit,
  onEventClick: (MergedCalendarEvent) -> Unit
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
      val colEvents = events.filter {
        it.primary.startMillis <= dayEnd &&
          (it.primary.endMillis > dayStart || it.primary.startMillis == it.primary.endMillis)
      }
      NyxSurfaceCard(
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
          val stripe = parseCalendarColor(
            e.sources.firstOrNull()?.colorHex ?: e.primary.colorHex,
            MaterialTheme.colorScheme.secondary
          )
          Surface(
            onClick = { onEventClick(e) },
            shape = RoundedCornerShape(6.dp),
            color = stripe.copy(alpha = 0.14f),
            modifier = Modifier.fillMaxWidth()
          ) {
            Text(
              text = "◦ ${e.primary.title}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
            )
          }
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
  dayEvents: List<MergedCalendarEvent>,
  freeSlots: List<com.nyx.core.domain.model.FreeTimeSlot>,
  timeFmt: SimpleDateFormat,
  onAdjustDuration: (TaskItem, Int) -> Unit,
  onEventClick: (MergedCalendarEvent) -> Unit
) {
  val currentHour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
  val allDayTasks = dayTasks.filter { it.isAllDay }
  val allDayEvents = dayEvents.filter { it.primary.isAllDay }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    if (freeSlots.isNotEmpty()) {
      item(key = "daily_free_slots") {
        FreeSlotsBar(slots = freeSlots, timeFmt = timeFmt, modifier = Modifier.padding(horizontal = 0.dp))
      }
    }
    if (allDayTasks.isNotEmpty() || allDayEvents.isNotEmpty()) {
      item(key = "daily_all_day_strip") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text(
            text = "All day",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          allDayEvents.forEach { evt ->
            CalendarEventCard(
              merged = evt,
              timeFmt = timeFmt,
              compact = true,
              onClick = { onEventClick(evt) }
            )
          }
          allDayTasks.forEach { task ->
            NyxSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(10.dp)) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(task.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                PriorityBadge(priority = task.priority)
              }
            }
          }
          HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
      }
    }

    items((6..22).toList()) { hour ->
      val slotStart = dayStartMillis + hour * 3_600_000L
      val slotEnd = slotStart + 3_599_999L
      val slotTasks = dayTasks.filter { !it.isAllDay && (it.startMillis ?: it.dueMillis) in slotStart..slotEnd }
      val slotEvents = dayEvents.filter { !it.primary.isAllDay && it.primary.startMillis in slotStart..slotEnd }

      Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
          text = "${hour.toString().padStart(2, '0')}:00",
          style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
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
            NyxSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(10.dp)) {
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
            CalendarEventCard(
              merged = evt,
              timeFmt = timeFmt,
              compact = true,
              onClick = { onEventClick(evt) }
            )
          }
        }
      }
    }
  }
}

@Composable
private fun DayAgendaFeed(
  dayTasks: List<TaskItem>,
  dayEvents: List<MergedCalendarEvent>,
  habits: List<Habit>,
  timeFmt: SimpleDateFormat,
  onAdjustDuration: (TaskItem, Int) -> Unit,
  onEventClick: (MergedCalendarEvent) -> Unit
) {
  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)
  ) {
    if (dayTasks.isEmpty() && dayEvents.isEmpty() && habits.isEmpty()) {
      item {
        NyxEmptyState(
          icon = Icons.Outlined.CalendarMonth,
          title = "Open day",
          subtitle = "Tap Arrange to drag tasks onto hourly slots or sync your Google & Outlook calendars."
        )
      }
    }
    items(dayEvents, key = { "evt_${it.primary.id}" }) { event ->
      CalendarEventCard(
        merged = event,
        timeFmt = timeFmt,
        onClick = { onEventClick(event) }
      )
    }
    items(dayTasks, key = { "task_${it.id}" }) { task ->
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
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
  }
}

@Composable
private fun YearlyOverviewGrid(
  selectedDateMillis: Long,
  tasks: List<TaskItem>,
  events: List<MergedCalendarEvent>,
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
          val taskCount = tasks.count { t ->
            val d = t.dueMillis ?: return@count false
            val c = Calendar.getInstance().apply { timeInMillis = d }
            c.get(Calendar.YEAR) == targetYear && c.get(Calendar.MONTH) == mIdx
          }
          val eventCount = events.count { e ->
            val c = Calendar.getInstance().apply { timeInMillis = e.primary.startMillis }
            c.get(Calendar.YEAR) == targetYear && c.get(Calendar.MONTH) == mIdx
          }
          NyxSurfaceCard(
            modifier = Modifier.weight(1f),
            onClick = { onSelectMonth(mIdx) }
          ) {
            Text(mName, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
              text = if (eventCount > 0) "$taskCount tasks • $eventCount evt" else "$taskCount tasks",
              style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
              color = if (taskCount + eventCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
        }
      }
    }
  }
}
