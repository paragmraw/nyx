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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.nyx.core.sync.calendar.CalendarSyncStage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** How long the finished-sync summary stays visible before it clears itself. */
private const val SYNC_SUMMARY_VISIBLE_MILLIS = 8_000L

/**
 * How many task/event rows a multi-day column renders before collapsing into "+n more".
 * NyxSurfaceCard clips to its shape, so anything past this was cut off with no affordance.
 */
private const val MULTI_DAY_COLUMN_ITEMS = 4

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

  // Which sheet or dialog is open is a plain flag, so it survives an activity recreation —
  // rotating the device used to close whatever the user had open. The two model objects below
  // stay in `remember`: MergedCalendarEvent and TaskItem are neither Parcelable nor
  // Serializable, so there is nothing for the saveable registry to write, and they carry live
  // data that the ViewModel re-emits anyway.
  var showArrangeDrawer by rememberSaveable { mutableStateOf(false) }
  var showSourcesSheet by rememberSaveable { mutableStateOf(false) }
  var showAddIcsDialog by rememberSaveable { mutableStateOf(false) }
  var showDedupSheet by rememberSaveable { mutableStateOf(false) }
  var showCreateEventDialog by rememberSaveable { mutableStateOf(false) }
  var askedOptionalSyncPerms by rememberSaveable { mutableStateOf(false) }
  var pendingForceRestart by rememberSaveable { mutableStateOf(false) }
  var selectedEvent by remember { mutableStateOf<MergedCalendarEvent?>(null) }
  var taskToTimeBlock by remember { mutableStateOf<TaskItem?>(null) }

  val calendarPermLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
  ) { results ->
    val restart = pendingForceRestart
    pendingForceRestart = false
    val readGranted = results[Manifest.permission.READ_CALENDAR] == true ||
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CALENDAR
      ) == PackageManager.PERMISSION_GRANTED
    if (readGranted) {
      if (restart) viewModel.retrySync(context)
      else viewModel.syncFromAndroidCalendarProvider(context, forceRestart = false)
    } else {
      viewModel.onCalendarPermissionDenied()
    }
  }

  fun requestSync(forceRestart: Boolean = false) {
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
    if (readGranted && ((writeGranted && notificationsGranted) || askedOptionalSyncPerms)) {
      if (forceRestart) viewModel.retrySync(context)
      else viewModel.syncFromAndroidCalendarProvider(context, forceRestart = false)
    } else {
      askedOptionalSyncPerms = true
      pendingForceRestart = forceRestart
      // Ask for write access at the same time: rescheduling a device event now writes back to
      // CalendarContract and silently fails with read-only access. Notifications are requested too
      // on API 33+ so a sync that keeps running in the background can still show its stage and percent.
      val permissions = buildList {
        add(Manifest.permission.READ_CALENDAR)
        add(Manifest.permission.WRITE_CALENDAR)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
          add(Manifest.permission.POST_NOTIFICATIONS)
        }
      }.toTypedArray()
      calendarPermLauncher.launch(permissions)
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

  // Only clean completions auto-dismiss like a snackbar; failures and warnings stay visible
  // until the user dismisses or retries them.
  val finishedSyncAt = state.syncProgress
    ?.takeIf { !it.isRunning && it.stage == CalendarSyncStage.COMPLETED && it.errorCount == 0 }
    ?.updatedAtMillis
  LaunchedEffect(finishedSyncAt) {
    if (finishedSyncAt != null) {
      delay(SYNC_SUMMARY_VISIBLE_MILLIS)
      viewModel.dismissSyncProgress()
    }
  }

  // Sorted agenda rows for AGENDA mode. Keyed on the view mode too so the sort is skipped in
  // every other view; it used to be computed inside the nested LazyColumn builder.
  val agendaEntries = remember(state.viewMode, state.tasks, state.mergedEvents) {
    if (state.viewMode != CalendarViewMode.AGENDA) {
      emptyList()
    } else {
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
  }

  // One scroll container for the entire screen. The root used to be a non-scrolling Column
  // holding ~990dp of fixed siblings (mode chips, navigator, actions, banners, sync card, the
  // ~330dp month grid and the free-slot bar) next to a LazyColumn. At fontScale 2.0 the agenda
  // got 0px and the month grid was clipped after week two, so every section is now an item of
  // this single LazyColumn and measures its own height. Every item also carries an explicit
  // key, because the view-mode branches below emit items into the same list.
  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .testTag("calendar_agenda_list")
  ) {
    item(key = "calendar_mode_selector") {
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
    }

    // Period navigator row
    item(key = "calendar_period_navigator") {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        IconButton(onClick = { viewModel.shiftPeriod(-1) }) {
          Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "Previous")
        }
        Text(
          text = if (state.viewMode == CalendarViewMode.DAILY) dayTitleFmt.format(Date(selectedDayStart))
          else headerFmt.format(Date(selectedDayStart)),
          style = MaterialTheme.typography.titleMedium,
          // weight(1f) plus a single line: the title was measured at its full intrinsic width
          // inside an unweighted Row, so at 200% text the two trailing icon buttons were
          // squeezed to ~0 width and painted off the right edge. They now live in the action
          // bar below, where a FlowRow can wrap them onto their own line.
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
        IconButton(onClick = { viewModel.shiftPeriod(1) }) {
          Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = "Next")
        }
      }
    }

    // Compact, non-overlapping action bar
    item(key = "calendar_action_bar") {
      FlowRow(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically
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
        // Add and Sync moved here from the navigator row: they were the two controls that lost
        // their width whenever the period title was long, and a FlowRow lets them wrap.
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
            CircularProgressIndicator(
              // While syncing, the labelled Sync icon was swapped for a bare spinner, so the
              // button announced nothing at all. The label rides on the indicator itself.
              modifier = Modifier
                .size(18.dp)
                .semantics { contentDescription = "Syncing…" },
              strokeWidth = 2.dp
            )
          } else {
            Icon(Icons.Outlined.Sync, contentDescription = "Sync device calendar")
          }
        }
      }
    }

    state.syncBanner?.let { banner ->
      item(key = "calendar_sync_banner") {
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
    }

    item(key = "calendar_conflict_banner") {
      ConflictAlertBanner(conflicts = state.conflictsForSelectedDay)
    }

    state.syncProgress?.let { progress ->
      item(key = "calendar_sync_progress") {
        CalendarSyncProgressCard(
          progress = progress,
          onDismiss = viewModel::dismissSyncProgress,
          onCancel = viewModel::cancelSync,
          onRetry = { requestSync(forceRestart = true) },
          // The card no longer bakes the screen's 16dp gutter into itself, so the sources
          // sheet — which insets its own rows — can reuse the exact same card.
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
      }
    }

    when (state.viewMode) {
      CalendarViewMode.MONTHLY -> {
        item(key = "monthly_grid") {
          MonthlyCalendarSection(
            selectedDayStart = selectedDayStart,
            tasks = state.tasks,
            events = state.mergedEvents,
            onSelectDay = viewModel::selectDate
          )
        }
        item(key = "monthly_free_slots") {
          FreeSlotsBar(slots = state.freeSlotsForSelectedDay, timeFmt = timeFmt)
        }
        item(key = "monthly_divider") {
          HorizontalDivider(Modifier.padding(vertical = 6.dp))
        }
        // The agenda rows are emitted straight into this LazyColumn instead of into a nested
        // one: a LazyColumn inside a fixed-height parent is what gave the feed 0px at 200%.
        dayAgendaFeedItems(
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          habits = state.habits,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.WEEKLY -> {
        item(key = "weekly_strip") {
          WeeklyStripSection(
            selectedDayStart = selectedDayStart,
            tasks = state.tasks,
            events = state.mergedEvents,
            onSelectDay = viewModel::selectDate
          )
        }
        item(key = "weekly_free_slots") {
          FreeSlotsBar(slots = state.freeSlotsForSelectedDay, timeFmt = timeFmt)
        }
        dayAgendaFeedItems(
          dayTasks = dayTasks,
          dayEvents = dayEvents,
          habits = state.habits,
          timeFmt = timeFmt,
          onAdjustDuration = viewModel::adjustTaskDuration,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.MULTI_DAY -> {
        item(key = "multi_day_columns") {
          MultiDayColumnsView(
            startDayMillis = selectedDayStart,
            tasks = state.tasks,
            events = state.mergedEvents,
            onSelectDay = viewModel::selectDate,
            onEventClick = { selectedEvent = it }
          )
        }
      }

      CalendarViewMode.DAILY -> {
        dailyHourlyTimelineItems(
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
        agendaItems(
          entries = agendaEntries,
          dayTitleFmt = dayTitleFmt,
          timeFmt = timeFmt,
          onEventClick = { selectedEvent = it }
        )
      }

      CalendarViewMode.YEARLY -> {
        yearlyOverviewItems(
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

    // Stands in for the 16dp bottom inset the old per-section LazyColumns got from
    // contentPadding; the fixed gutter now lives on each item.
    item(key = "calendar_bottom_spacer") { Spacer(Modifier.height(16.dp)) }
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
      // The sheet renders the shared CalendarSyncProgressCard now, so it needs the same
      // dismiss action the calendar screen gives it.
      onDismissSyncProgress = viewModel::dismissSyncProgress,
      onCancelSync = viewModel::cancelSync,
      onRetrySync = { requestSync(forceRestart = true) },
      onRemoveUnavailableAccounts = viewModel::removeUnavailableDeviceAccounts,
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
    // rememberSaveable for the two pickers: they are plain Ints, and the hour/duration the user
    // had chosen used to be lost to an activity recreation.
    var pickedHour by rememberSaveable { mutableIntStateOf(9) }
    var pickedDuration by rememberSaveable { mutableIntStateOf(60) }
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
          // FlowRow: four chips in a plain Row overflowed the dialog at 200% text.
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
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

  val fontScale = LocalDensity.current.fontScale

  // Row height used to be derived from the cell width via aspectRatio(1.1f). Because `weight`
  // sizes the width, wide windows produced 130-165dp tall cells, so the week rows overflowed the
  // container and painted over each other (reproduced on tablets and in landscape). Cap the grid
  // width and drive the row height explicitly so the month always fits, at any aspect ratio.
  BoxWithConstraints(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    contentAlignment = Alignment.TopCenter
  ) {
    val gridWidth = minOf(maxWidth, 420.dp)
    // The row height was frozen at width/1.1 — 47.6dp on a 411dp phone, under the 48dp
    // touch-target minimum and unable to grow with text, so at 200% the day number was clipped.
    // Scale the base with the user's font size (the screen scrolls now, so tall rows cost
    // nothing) and keep a 48dp floor on the row itself.
    val cellHeight = (((gridWidth - 12.dp) / 7) / 1.1f) * fontScale.coerceAtLeast(1f)

    Column(modifier = Modifier.width(gridWidth)) {
      Row(modifier = Modifier.fillMaxWidth()) {
        // Bare single letters read as "M T W T F S S" to TalkBack, so each header carries the
        // full weekday name as its content description.
        listOf(
          "M" to "Mon", "T" to "Tue", "W" to "Wed", "T" to "Thu",
          "F" to "Fri", "S" to "Sat", "S" to "Sun"
        ).forEach { (letter, name) ->
          Text(
            text = letter,
            modifier = Modifier.weight(1f).semantics { contentDescription = name },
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
          // 48dp is the platform touch-target minimum; cellHeight above can only grow from here.
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).height(cellHeight),
          horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          week.forEach { cellIdx ->
            val dom = cellIdx - firstOffset + 1
            if (dom in 1..daysInMonth) {
              val dayStart = (cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dom) }.timeInMillis
              val dayEnd = FilterEvaluator.endOfDay(dayStart)
              val taskCount = tasks.count { (it.startMillis ?: it.dueMillis) in dayStart..dayEnd }
              val eventCount = events.count {
                it.primary.startMillis <= dayEnd &&
                  (it.primary.endMillis > dayStart || it.primary.startMillis == it.primary.endMillis)
              }
              val hasTasks = taskCount > 0
              val hasEvents = eventCount > 0
              val isSelected = dom == selectedDom
              Box(
                modifier = Modifier
                  .weight(1f)
                  .fillMaxHeight()
                  .clip(pillShape)
                  .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                  .clickable { onSelectDay(dayStart) }
                  // The task/event dots are colour-only and the cell had no role, so a screen
                  // reader announced a bare number. The counts say the same thing as the dots.
                  .semantics {
                    role = Role.Button
                    selected = isSelected
                    stateDescription = "$taskCount tasks, $eventCount events"
                  },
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
  // Seven weighted cards came out 49dp wide on a 411dp phone, so "EEE\nd" broke mid-word at
  // 200% text. A LazyRow with a 64dp floor lets the strip scroll sideways instead of crushing
  // each card below its own label.
  LazyRow(
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
    horizontalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    items((0..6).toList(), key = { offset -> "weekly_strip_$offset" }) { offset ->
      val dayMs = startOfWeek + offset * 86_400_000L
      val dayEnd = FilterEvaluator.endOfDay(dayMs)
      val count = tasks.count { (it.startMillis ?: it.dueMillis) in dayMs..dayEnd } +
        events.count {
          it.primary.startMillis <= dayEnd &&
            (it.primary.endMillis > dayMs || it.primary.startMillis == it.primary.endMillis)
        }
      val selected = dayMs == selectedDayStart
      NyxSurfaceCard(
        modifier = Modifier.widthIn(min = 64.dp),
        contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
        onClick = { onSelectDay(dayMs) }
      ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
          Text(
            text = dayFmt.format(Date(dayMs)),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            // "EEE\nd" is exactly two lines; capping it stops a wide font scale from wrapping
            // the day letter into its own word.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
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
    // IntrinsicSize.Min gives the three columns the same height, so a light day does not float
    // short next to a busy one. fillMaxWidth, not fillMaxSize: the row is a LazyColumn item now,
    // so its height is unbounded and has to come from the content.
    modifier = Modifier.fillMaxWidth().padding(16.dp).height(IntrinsicSize.Min),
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
      // NyxSurfaceCard clips to its shape and the Column inside it did not scroll, so the 4th
      // item of a busy day was silently cut off. Render a fixed number of rows and count the
      // rest; the card itself opens the day, where the full agenda lists everything.
      val shownTasks = colTasks.take(MULTI_DAY_COLUMN_ITEMS)
      val shownEvents = colEvents.take((MULTI_DAY_COLUMN_ITEMS - shownTasks.size).coerceAtLeast(0))
      val hiddenCount = (colTasks.size - shownTasks.size) + (colEvents.size - shownEvents.size)
      NyxSurfaceCard(
        modifier = Modifier.weight(1f).fillMaxHeight(),
        contentPadding = PaddingValues(10.dp),
        onClick = { onSelectDay(dayStart) }
      ) {
        Text(fmt.format(Date(dayStart)), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(8.dp))
        shownTasks.forEach { t ->
          Text("• ${t.title}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
          Spacer(Modifier.height(4.dp))
        }
        shownEvents.forEach { e ->
          val stripe = parseCalendarColor(
            e.sources.firstOrNull()?.colorHex ?: e.primary.colorHex,
            MaterialTheme.colorScheme.secondary
          )
          Surface(
            onClick = { onEventClick(e) },
            shape = RoundedCornerShape(NyxRadius.cell),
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
        if (hiddenCount > 0) {
          Text(
            text = "+$hiddenCount more",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        if (colTasks.isEmpty() && colEvents.isEmpty()) {
          Text("Open day", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    }
  }
}

/**
 * Hourly rows for DAILY mode, emitted into the screen's single LazyColumn. It used to be its own
 * LazyColumn inside a fixed-height parent, which is what gave the timeline zero pixels at
 * fontScale 2.0.
 */
private fun LazyListScope.dailyHourlyTimelineItems(
  dayStartMillis: Long,
  dayTasks: List<TaskItem>,
  dayEvents: List<MergedCalendarEvent>,
  freeSlots: List<com.nyx.core.domain.model.FreeTimeSlot>,
  timeFmt: SimpleDateFormat,
  onAdjustDuration: (TaskItem, Int) -> Unit,
  onEventClick: (MergedCalendarEvent) -> Unit
) {
  // Recomputed on each composition instead of remembered once: the "now" rule stayed frozen at
  // whatever hour the screen first composed, so it was wrong after a resume and wrong again
  // after midnight.
  val currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
  val allDayTasks = dayTasks.filter { it.isAllDay }
  val allDayEvents = dayEvents.filter { it.primary.isAllDay }
  // Replaces the 16dp gutter and 8dp row gap the old contentPadding/verticalArrangement gave.
  val rowPadding = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)

  item(key = "daily_top_spacer") { Spacer(Modifier.height(16.dp)) }
  if (freeSlots.isNotEmpty()) {
    item(key = "daily_free_slots") {
      FreeSlotsBar(slots = freeSlots, timeFmt = timeFmt, modifier = Modifier.padding(horizontal = 0.dp))
    }
  }
  if (allDayTasks.isNotEmpty() || allDayEvents.isNotEmpty()) {
    item(key = "daily_all_day_strip") {
      Column(modifier = rowPadding, verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

  items((6..22).toList(), key = { hour -> "daily_hour_$hour" }) { hour ->
    val slotStart = dayStartMillis + hour * 3_600_000L
    val slotEnd = slotStart + 3_599_999L
    val slotTasks = dayTasks.filter { !it.isAllDay && (it.startMillis ?: it.dueMillis) in slotStart..slotEnd }
    val slotEvents = dayEvents.filter { !it.primary.isAllDay && it.primary.startMillis in slotStart..slotEnd }

    Row(modifier = rowPadding, verticalAlignment = Alignment.Top) {
      Text(
        text = "${hour.toString().padStart(2, '0')}:00",
        style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
        color = if (hour == currentHour) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        // widthIn(min = 52.dp) rather than width(52.dp): at 200% text "06:00" needs ~69dp and
        // the fixed gutter clipped it.
        maxLines = 1,
        modifier = Modifier.widthIn(min = 52.dp).padding(top = 6.dp)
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

/**
 * The selected day's agenda rows, emitted into the screen's single LazyColumn. As its own
 * LazyColumn inside a fixed-height parent this feed got 0px once the fixed sections above it
 * grew with the font scale.
 */
private fun LazyListScope.dayAgendaFeedItems(
  dayTasks: List<TaskItem>,
  dayEvents: List<MergedCalendarEvent>,
  habits: List<Habit>,
  timeFmt: SimpleDateFormat,
  onAdjustDuration: (TaskItem, Int) -> Unit,
  onEventClick: (MergedCalendarEvent) -> Unit
) {
  // Replaces the 16dp gutter and 10dp row gap the old contentPadding/verticalArrangement gave.
  val rowPadding = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)

  item(key = "day_agenda_top_spacer") { Spacer(Modifier.height(16.dp)) }
  if (dayTasks.isEmpty() && dayEvents.isEmpty() && habits.isEmpty()) {
    item(key = "day_agenda_empty") {
      NyxEmptyState(
        icon = Icons.Outlined.CalendarMonth,
        title = "Open day",
        subtitle = "Tap Arrange to drag tasks onto hourly slots or sync your Google & Outlook calendars.",
        modifier = rowPadding
      )
    }
  }
  items(dayEvents, key = { "evt_${it.primary.id}" }) { event ->
    CalendarEventCard(
      merged = event,
      timeFmt = timeFmt,
      onClick = { onEventClick(event) },
      modifier = rowPadding
    )
  }
  items(dayTasks, key = { "task_${it.id}" }) { task ->
    NyxSurfaceCard(modifier = rowPadding.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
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

/**
 * The twelve-month overview rows, emitted into the screen's single LazyColumn.
 */
private fun LazyListScope.yearlyOverviewItems(
  selectedDateMillis: Long,
  tasks: List<TaskItem>,
  events: List<MergedCalendarEvent>,
  onSelectMonth: (Int) -> Unit
) {
  val monthNames = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
  val targetYear = Calendar.getInstance().apply { timeInMillis = selectedDateMillis }.get(Calendar.YEAR)
  // Replaces the 16dp gutter and 10dp row gap the old contentPadding/verticalArrangement gave.
  val rowPadding = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)

  item(key = "yearly_top_spacer") { Spacer(Modifier.height(16.dp)) }
  items(
    items = monthNames.chunked(3),
    key = { rowMonths -> "yearly_row_${rowMonths.first()}" }
  ) { rowMonths ->
    Row(
      // IntrinsicSize.Min keeps the three cards in a row the same height when one of the count
      // labels wraps.
      modifier = rowPadding.fillMaxWidth().height(IntrinsicSize.Min),
      horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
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
          // 16dp of padding left ~87dp for the label inside a three-up card; 12dp buys back
          // 8dp of label width at every font scale.
          contentPadding = PaddingValues(12.dp),
          onClick = { onSelectMonth(mIdx) }
        ) {
          Text(mName, style = MaterialTheme.typography.titleMedium)
          Spacer(Modifier.height(4.dp))
          Text(
            text = if (eventCount > 0) "$taskCount tasks • $eventCount evt" else "$taskCount tasks",
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
            color = if (taskCount + eventCount > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            // One line: the count is a summary, not a sentence to wrap inside an 87dp card.
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
          )
        }
      }
    }
  }
}

/**
 * The flat agenda feed (AGENDA mode), emitted into the screen's single LazyColumn.
 */
private fun LazyListScope.agendaItems(
  entries: List<AgendaEntry>,
  dayTitleFmt: SimpleDateFormat,
  timeFmt: SimpleDateFormat,
  onEventClick: (MergedCalendarEvent) -> Unit
) {
  // Replaces the 16dp gutter and 10dp row gap the old contentPadding/verticalArrangement gave.
  val rowPadding = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)

  item(key = "agenda_top_spacer") { Spacer(Modifier.height(16.dp)) }
  if (entries.isEmpty()) {
    item(key = "agenda_empty") {
      NyxEmptyState(
        icon = Icons.Outlined.CalendarMonth,
        title = "No upcoming agenda items",
        subtitle = "Schedule tasks, tap + to add an event, or connect Google & Outlook calendars.",
        modifier = rowPadding
      )
    }
  }
  items(entries, key = { it.key }) { entry ->
    when (entry) {
      is AgendaEntry.TaskEntry -> {
        val task = entry.task
        NyxSurfaceCard(modifier = rowPadding.fillMaxWidth()) {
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
        Column(modifier = rowPadding, verticalArrangement = Arrangement.spacedBy(3.dp)) {
          Text(
            text = dayTitleFmt.format(Date(entry.sortMillis)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp)
          )
          CalendarEventCard(
            merged = entry.merged,
            timeFmt = timeFmt,
            onClick = { onEventClick(entry.merged) }
          )
        }
      }
    }
  }
}
