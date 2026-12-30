package com.nyx.feature.calendar

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.CallSplit
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.rounded.AddTask
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.model.CalendarConflict
import com.nyx.core.domain.model.CalendarEventCategory
import com.nyx.core.domain.model.CalendarProviderType
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.FreeTimeSlot
import com.nyx.core.domain.model.MergedCalendarEvent
import com.nyx.core.sync.calendar.CalendarSyncProgress
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun parseCalendarColor(hex: String?, fallback: Color): Color {
  if (hex.isNullOrBlank()) return fallback
  return runCatching {
    Color(android.graphics.Color.parseColor(hex.trim()))
  }.getOrDefault(fallback)
}

internal fun formatEventTimeRange(
  startMillis: Long,
  endMillis: Long,
  isAllDay: Boolean,
  timeFmt: SimpleDateFormat
): String = if (isAllDay) {
  "All day"
} else {
  "${timeFmt.format(Date(startMillis))}–${timeFmt.format(Date(endMillis))}"
}

@Composable
internal fun ConflictAlertBanner(
  conflicts: List<CalendarConflict>,
  modifier: Modifier = Modifier
) {
  if (conflicts.isEmpty()) return
  val first = conflicts.first()
  Surface(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 4.dp)
      .testTag("calendar_conflict_banner"),
    shape = RoundedCornerShape(NyxRadius.control),
    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.72f),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f))
  ) {
    Row(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Icon(
        imageVector = Icons.Rounded.WarningAmber,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.error,
        modifier = Modifier.size(18.dp)
      )
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = if (conflicts.size == 1) {
            "1 schedule overlap today"
          } else {
            "${conflicts.size} schedule overlaps today"
          },
          style = MaterialTheme.typography.labelLarge,
          color = MaterialTheme.colorScheme.onErrorContainer
        )
        Text(
          text = "${first.eventA.primary.title} overlaps with ${first.eventB.primary.title}",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
    }
  }
}

@Composable
internal fun FreeSlotsBar(
  slots: List<FreeTimeSlot>,
  timeFmt: SimpleDateFormat,
  modifier: Modifier = Modifier
) {
  if (slots.isEmpty()) return
  Row(
    modifier = modifier
      .fillMaxWidth()
      .horizontalScroll(rememberScrollState())
      .padding(horizontal = 16.dp, vertical = 4.dp)
      .testTag("calendar_free_slots_bar"),
    horizontalArrangement = Arrangement.spacedBy(6.dp),
    verticalAlignment = Alignment.CenterVertically
  ) {
    slots.take(3).forEachIndexed { idx, slot ->
      val label = if (idx == 0) {
        "Free: ${timeFmt.format(Date(slot.startMillis))}–${timeFmt.format(Date(slot.endMillis))} (${slot.durationMinutes}m)"
      } else {
        "${timeFmt.format(Date(slot.startMillis))}–${timeFmt.format(Date(slot.endMillis))} (${slot.durationMinutes}m)"
      }
      Surface(
        shape = RoundedCornerShape(NyxRadius.chip),
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f))
      ) {
        Row(
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
          Icon(
            imageVector = Icons.Outlined.Schedule,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.size(13.dp)
          )
          Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            maxLines = 1
          )
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarEventCard(
  merged: MergedCalendarEvent,
  timeFmt: SimpleDateFormat,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  compact: Boolean = false
) {
  val event = merged.primary
  val fallbackColor = MaterialTheme.colorScheme.secondary
  val stripeHex = merged.sources.firstOrNull()?.colorHex ?: event.colorHex
  val stripeColor = parseCalendarColor(stripeHex, fallbackColor)
  val timeLabel = formatEventTimeRange(event.startMillis, event.endMillis, event.isAllDay, timeFmt)
  val hasLocation = merged.effectiveLocation.isNotBlank()
  val hasConference = !merged.effectiveConferenceUrl.isNullOrBlank()
  val mergedProvidersLabel = remember(merged.sources) {
    merged.sources
      .map { CalendarViewModel.shortProviderLabel(it.providerType) }
      .distinct()
      .joinToString(" + ")
  }

  Surface(
    onClick = onClick,
    modifier = modifier
      .fillMaxWidth()
      .testTag("calendar_event_card_${event.id}"),
    shape = RoundedCornerShape(NyxRadius.control),
    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
    border = BorderStroke(1.dp, stripeColor.copy(alpha = 0.35f))
  ) {
    Row(modifier = Modifier.height(IntrinsicSize.Min)) {
      Box(
        modifier = Modifier
          .width(4.dp)
          .fillMaxHeight()
          .background(stripeColor)
      )
      Column(
        modifier = Modifier
          .weight(1f)
          .padding(horizontal = 12.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Text(
            text = event.title,
            style = if (compact) MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
            else MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
          )
          if (hasConference || hasLocation) {
            Spacer(Modifier.width(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              if (hasConference) {
                Icon(
                  imageVector = Icons.Outlined.Videocam,
                  contentDescription = "Video meeting",
                  tint = stripeColor,
                  modifier = Modifier.size(16.dp)
                )
              }
              if (hasLocation) {
                Icon(
                  imageVector = Icons.Outlined.LocationOn,
                  contentDescription = "Has location",
                  tint = MaterialTheme.colorScheme.onSurfaceVariant,
                  modifier = Modifier.size(16.dp)
                )
              }
            }
          }
        }

        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp),
          itemVerticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = timeLabel,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          SmallPill(
            text = event.category.displayName,
            color = stripeColor
          )
          if (merged.sources.size > 1) {
            SmallPill(
              text = mergedProvidersLabel,
              color = MaterialTheme.colorScheme.primary
            )
          }
          if (event.linkedTaskId != null) {
            SmallPill(
              text = "Task linked",
              color = MaterialTheme.colorScheme.tertiary
            )
          }
        }
      }
    }
  }
}

@Composable
private fun SmallPill(
  text: String,
  color: Color
) {
  Box(
    modifier = Modifier
      .clip(RoundedCornerShape(NyxRadius.chip))
      .background(color.copy(alpha = 0.14f))
      .padding(horizontal = 7.dp, vertical = 2.dp)
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall,
      color = color,
      maxLines = 1
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun EventDetailSheet(
  merged: MergedCalendarEvent,
  timeFmt: SimpleDateFormat,
  dateFmt: SimpleDateFormat,
  onDismiss: () -> Unit,
  onPromoteToTask: (MergedCalendarEvent) -> Unit,
  onKeepSeparate: (String, String) -> Unit,
  onReschedule: ((MergedCalendarEvent, Long, Int, Int, Boolean) -> Unit)? = null
) {
  val context = LocalContext.current
  val event = merged.primary
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val fallbackColor = MaterialTheme.colorScheme.secondary
  var showRescheduleDialog by remember { mutableStateOf(false) }

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 8.dp)
        .testTag("calendar_event_detail_sheet"),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Text(
        text = event.title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface
      )
      FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        SmallPill(
          text = event.category.displayName,
          color = parseCalendarColor(merged.sources.firstOrNull()?.colorHex ?: event.colorHex, fallbackColor)
        )
        SmallPill(
          text = event.availability.name.replace('_', ' ').lowercase(Locale.US)
            .replaceFirstChar { it.titlecase(Locale.US) },
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (event.linkedTaskId != null) {
          SmallPill(text = "Task linked", color = MaterialTheme.colorScheme.tertiary)
        }
      }

      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
          text = "${dateFmt.format(Date(event.startMillis))} • ${
            formatEventTimeRange(event.startMillis, event.endMillis, event.isAllDay, timeFmt)
          }",
          style = MaterialTheme.typography.bodyMedium
        )
      }

      if (!event.organizerEmail.isNullOrBlank()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Icon(Icons.Outlined.Person, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
          Text(
            text = "Organizer: ${event.organizerEmail}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }

      if (event.attendeeCount > 0) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Icon(Icons.Outlined.Group, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
          Text(
            text = "${event.attendeeCount} attendee(s)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }

      if (merged.effectiveLocation.isNotBlank()) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Icon(Icons.Outlined.LocationOn, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
          Text(
            text = merged.effectiveLocation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
          )
        }
      }

      if (merged.effectiveDescription.isNotBlank()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
          text = merged.effectiveDescription,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 8,
          overflow = TextOverflow.Ellipsis
        )
      }

      if (merged.sources.isNotEmpty()) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
          text = if (merged.sources.size > 1) "Merged Sources (${merged.sources.size})" else "Source",
          style = MaterialTheme.typography.labelLarge
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          merged.sources.forEach { source ->
            val srcColor = parseCalendarColor(source.colorHex, fallbackColor)
            Surface(
              shape = RoundedCornerShape(NyxRadius.chip),
              color = MaterialTheme.colorScheme.surfaceContainerHigh,
              border = BorderStroke(1.dp, srcColor.copy(alpha = 0.5f))
            ) {
              Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                Box(
                  modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(srcColor)
                )
                Text(
                  text = "${CalendarViewModel.providerLabel(source.providerType)} · ${source.displayName}",
                  style = MaterialTheme.typography.labelSmall,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }
      }

      FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        if (event.linkedTaskId == null) {
          Button(onClick = {
            onPromoteToTask(merged)
            onDismiss()
          }) {
            Icon(Icons.Rounded.AddTask, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Promote to Task")
          }
        } else {
          OutlinedButton(onClick = {}, enabled = false) {
            Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Already linked to Task")
          }
        }

        merged.effectiveConferenceUrl?.takeIf { it.isNotBlank() }?.let { url ->
          OutlinedButton(onClick = {
            runCatching {
              context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
          }) {
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Join Meeting")
          }
        }

        if (onReschedule != null) {
          OutlinedButton(
            onClick = { showRescheduleDialog = true },
            modifier = Modifier.testTag("calendar_event_reschedule_button")
          ) {
            Icon(Icons.Outlined.Schedule, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Reschedule")
          }
        }

        if (merged.duplicates.isNotEmpty()) {
          val dup = merged.duplicates.first()
          TextButton(onClick = {
            onKeepSeparate(event.id, dup.id)
            onDismiss()
          }) {
            Icon(Icons.AutoMirrored.Rounded.CallSplit, null, Modifier.size(18.dp))
            Spacer(Modifier.width(4.dp))
            Text("Keep Separate")
          }
        }
      }

      Spacer(Modifier.height(12.dp))
    }
  }

  if (showRescheduleDialog && onReschedule != null) {
    val initialCal = remember(event.startMillis) {
      java.util.Calendar.getInstance().apply { timeInMillis = event.startMillis }
    }
    var dayOffset by remember { mutableIntStateOf(0) }
    var isAllDay by remember { mutableStateOf(event.isAllDay) }
    var pickedHour by remember { mutableIntStateOf(initialCal.get(java.util.Calendar.HOUR_OF_DAY).coerceIn(6, 22)) }
    val initialDur = ((event.endMillis - event.startMillis) / 60_000L).toInt().coerceIn(30, 120)
    var pickedDuration by remember { mutableIntStateOf(listOf(30, 60, 90, 120).minByOrNull { kotlin.math.abs(it - initialDur) } ?: 60) }

    AlertDialog(
      onDismissRequest = { showRescheduleDialog = false },
      title = { Text("Reschedule Event") },
      text = {
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Text("Day", style = MaterialTheme.typography.titleSmall)
          Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(-1 to "-1d", 0 to "Same", 1 to "+1d").forEach { (off, label) ->
              FilterChip(
                selected = dayOffset == off,
                onClick = { dayOffset = off },
                label = { Text(label) }
              )
            }
          }
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text("All day", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = isAllDay, onCheckedChange = { isAllDay = it })
          }
          if (!isAllDay) {
            Text("Start: ${pickedHour.toString().padStart(2, '0')}:00", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              items((6..22).toList()) { h ->
                FilterChip(
                  selected = pickedHour == h,
                  onClick = { pickedHour = h },
                  label = { Text("$h:00") }
                )
              }
            }
            Text("Duration: ${pickedDuration}m", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              listOf(30, 60, 90, 120).forEach { dur ->
                FilterChip(
                  selected = pickedDuration == dur,
                  onClick = { pickedDuration = dur },
                  label = { Text("${dur}m") }
                )
              }
            }
          }
        }
      },
      confirmButton = {
        Button(onClick = {
          // Local-calendar arithmetic: +24h per day landed on 23:00/01:00 across DST changes.
          val targetDay = com.nyx.core.domain.engine.DayMath.startOfEpochDay(
            com.nyx.core.domain.engine.DayMath.plusDays(
              com.nyx.core.domain.engine.DayMath.epochDay(event.startMillis),
              dayOffset
            )
          )
          onReschedule(merged, targetDay, pickedHour, pickedDuration, isAllDay)
          showRescheduleDialog = false
          onDismiss()
        }) { Text("Save") }
      },
      dismissButton = {
        TextButton(onClick = { showRescheduleDialog = false }) { Text("Cancel") }
      }
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun CalendarSourcesSheet(
  accounts: List<ExternalCalendarAccount>,
  hideDeclinedEvents: Boolean,
  isSyncing: Boolean,
  syncProgress: CalendarSyncProgress? = null,
  onToggleHideDeclined: () -> Unit,
  onToggleAccountEnabled: (String, Boolean) -> Unit,
  onDeleteAccount: (String) -> Unit,
  onSyncDevice: () -> Unit,
  onAddIcsClick: () -> Unit,
  onDismiss: () -> Unit
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val fallbackColor = MaterialTheme.colorScheme.secondary

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
  ) {
    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 540.dp)
        .navigationBarsPadding()
        .testTag("calendar_sources_sheet"),
      contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      item {
        Text("Calendar Sources", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text(
          text = "Connect Google Calendar, Outlook, or private ICS links. Duplicates across accounts are merged automatically.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }

      item {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(onClick = onSyncDevice, enabled = !isSyncing) {
            Icon(Icons.Outlined.Sync, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (isSyncing) "Syncing…" else "Sync Device Google & Outlook")
          }
          OutlinedButton(onClick = onAddIcsClick) {
            Icon(Icons.Outlined.AddLink, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add ICS Link")
          }
        }
      }

      if (syncProgress != null) {
        item {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("calendar_sources_sync_progress"),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = syncProgress.headline,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f)
              )
              Text(
                text = "${syncProgress.percent}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            if (syncProgress.isRunning) {
              LinearProgressIndicator(
                progress = { syncProgress.fraction },
                modifier = Modifier
                  .fillMaxWidth()
                  .height(4.dp)
                  .clip(RoundedCornerShape(2.dp))
              )
            }
            if (syncProgress.detail.isNotBlank()) {
              Text(
                text = syncProgress.detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }

      item {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Column(modifier = Modifier.weight(1f)) {
            Text("Hide declined events", style = MaterialTheme.typography.titleSmall)
            Text(
              text = "Exclude declined invites from views and conflict checks",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          Switch(
            checked = hideDeclinedEvents,
            onCheckedChange = { onToggleHideDeclined() }
          )
        }
      }

      if (accounts.isEmpty()) {
        item {
          Text(
            text = "No calendars connected yet. Tap Sync Device Google & Outlook or Add ICS Link above.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp)
          )
        }
      } else {
        items(accounts, key = { it.id }) { account ->
          val dotColor = parseCalendarColor(account.colorHex, fallbackColor)
          NyxSurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
              Box(
                modifier = Modifier
                  .size(12.dp)
                  .clip(CircleShape)
                  .background(dotColor)
              )
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                  Text(
                    text = account.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                  )
                  SmallPill(
                    text = CalendarViewModel.providerLabel(account.providerType),
                    color = dotColor
                  )
                }
                Text(
                  text = account.accountEmail ?: account.accountIdentifier,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                account.lastSyncedMillis?.let { ts ->
                  Text(
                    text = "Synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ts))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
              Switch(
                checked = account.isEnabled,
                onCheckedChange = { enabled -> onToggleAccountEnabled(account.id, enabled) }
              )
              IconButton(onClick = { onDeleteAccount(account.id) }) {
                Icon(
                  imageVector = Icons.Outlined.DeleteOutline,
                  contentDescription = "Remove ${account.displayName}",
                  tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            }
          }
        }
      }

      item { Spacer(Modifier.height(12.dp)) }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AddIcsAccountDialog(
  onDismiss: () -> Unit,
  onSave: (displayName: String, providerType: CalendarProviderType, icsUrl: String, colorHex: String) -> String?
) {
  var displayName by remember { mutableStateOf("") }
  var icsUrl by remember { mutableStateOf("") }
  var providerType by remember { mutableStateOf(CalendarProviderType.GOOGLE_CALENDAR) }
  val colorChoices = listOf("#4285F4", "#0078D4", "#8B5CF6", "#10B981", "#F59E0B", "#E11D48")
  var colorHex by remember { mutableStateOf(colorChoices.first()) }
  var errorMessage by remember { mutableStateOf<String?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Add ICS Calendar Link") },
    text = {
      Column(
        modifier = Modifier.testTag("calendar_add_ics_dialog"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        OutlinedTextField(
          value = displayName,
          onValueChange = {
            displayName = it
            errorMessage = null
          },
          label = { Text("Calendar name") },
          placeholder = { Text("e.g. Work Outlook") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth()
        )
        Text("Provider", style = MaterialTheme.typography.labelLarge)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          listOf(
            CalendarProviderType.GOOGLE_CALENDAR,
            CalendarProviderType.OUTLOOK,
            CalendarProviderType.ICAL_SUBSCRIPTION
          ).forEach { type ->
            FilterChip(
              selected = providerType == type,
              onClick = {
                providerType = type
                colorHex = CalendarViewModel.defaultProviderColor(type)
              },
              label = { Text(CalendarViewModel.providerLabel(type)) }
            )
          }
        }
        OutlinedTextField(
          value = icsUrl,
          onValueChange = {
            icsUrl = it
            errorMessage = null
          },
          label = { Text("Private .ics URL (https://)") },
          placeholder = { Text("https://calendar.google.com/calendar/ical/...") },
          singleLine = true,
          isError = errorMessage != null,
          supportingText = {
            errorMessage?.let { Text(it) }
          },
          modifier = Modifier.fillMaxWidth()
        )
        Text("Color", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
          colorChoices.forEach { hex ->
            val selected = colorHex == hex
            Box(
              modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(parseCalendarColor(hex, MaterialTheme.colorScheme.primary))
                .then(
                  if (selected) Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                  else Modifier
                )
                .clickable { colorHex = hex }
            )
          }
        }
      }
    },
    confirmButton = {
      Button(onClick = {
        val err = onSave(displayName, providerType, icsUrl, colorHex)
        if (err != null) {
          errorMessage = err
        } else {
          onDismiss()
        }
      }) {
        Icon(Icons.Rounded.Link, null, Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text("Add Calendar")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    }
  )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DeduplicationInspectorSheet(
  duplicateGroups: List<MergedCalendarEvent>,
  accountsById: Map<String, ExternalCalendarAccount>,
  timeFmt: SimpleDateFormat,
  dateFmt: SimpleDateFormat,
  onKeepSeparate: (eventAId: String, eventBId: String) -> Unit,
  onDismiss: () -> Unit
) {
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = sheetState,
    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
  ) {
    LazyColumn(
      modifier = Modifier
        .fillMaxWidth()
        .heightIn(max = 520.dp)
        .navigationBarsPadding()
        .testTag("calendar_dedup_sheet"),
      contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
      item {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Icon(Icons.Rounded.Layers, null, tint = MaterialTheme.colorScheme.primary)
          Text("Merged Duplicates", style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(4.dp))
        Text(
          text = "These events appeared on multiple calendars and were merged into a single entry. Tap Keep Separate if two events are distinct.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }

      if (duplicateGroups.isEmpty()) {
        item {
          Text(
            text = "No duplicate events merged right now.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 12.dp)
          )
        }
      } else {
        items(duplicateGroups, key = { it.primary.id }) { group ->
          val survivorProvider = accountsById[group.primary.accountId]
            ?.providerType?.let(CalendarViewModel::shortProviderLabel) ?: "Calendar"
          NyxSurfaceCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(12.dp)
          ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
              Text(
                text = "Kept: ${group.primary.title} ($survivorProvider)",
                style = MaterialTheme.typography.titleSmall
              )
              Text(
                text = "${dateFmt.format(Date(group.primary.startMillis))} • ${
                  formatEventTimeRange(group.primary.startMillis, group.primary.endMillis, group.primary.isAllDay, timeFmt)
                }",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = NyxMonoFont),
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
              group.duplicates.forEach { dup ->
                val dupProvider = accountsById[dup.accountId]
                  ?.providerType?.let(CalendarViewModel::shortProviderLabel) ?: "Calendar"
                Text(
                  text = "Merged: ${dup.title} ($dupProvider)",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
              FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically
              ) {
                group.matchReason?.let { reason ->
                  SmallPill(text = reason.displayName, color = MaterialTheme.colorScheme.primary)
                }
                SmallPill(
                  text = "${(group.confidence * 100).toInt()}% match",
                  color = MaterialTheme.colorScheme.secondary
                )
              }
              val firstDup = group.duplicates.firstOrNull()
              if (firstDup != null) {
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.End
                ) {
                  TextButton(
                    onClick = { onKeepSeparate(group.primary.id, firstDup.id) },
                    modifier = Modifier.testTag("keep_separate_${group.primary.id}")
                  ) {
                    Icon(Icons.AutoMirrored.Rounded.CallSplit, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Keep Separate")
                  }
                }
              }
            }
          }
        }
      }
      item { Spacer(Modifier.height(12.dp)) }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CreateCalendarEventDialog(
  selectedDayLabel: String,
  onDismiss: () -> Unit,
  onSave: (
    title: String,
    startHour: Int,
    durationMinutes: Int,
    isAllDay: Boolean,
    category: CalendarEventCategory,
    location: String,
    notes: String
  ) -> Unit
) {
  var title by remember { mutableStateOf("") }
  var isAllDay by remember { mutableStateOf(false) }
  var pickedHour by remember { mutableIntStateOf(10) }
  var pickedDuration by remember { mutableIntStateOf(60) }
  var category by remember { mutableStateOf(CalendarEventCategory.MEETING) }
  var location by remember { mutableStateOf("") }
  var notes by remember { mutableStateOf("") }

  val categoryOptions = listOf(
    CalendarEventCategory.MEETING to "Meeting",
    CalendarEventCategory.FOCUS_BLOCK to "Focus Block",
    CalendarEventCategory.APPOINTMENT to "Appointment",
    CalendarEventCategory.PERSONAL_EVENT to "Personal",
    CalendarEventCategory.REMINDER_OR_DEADLINE to "Actionable"
  )

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("New Event • $selectedDayLabel") },
    text = {
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .testTag("calendar_create_event_dialog"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        OutlinedTextField(
          value = title,
          onValueChange = { title = it },
          label = { Text("Event title") },
          singleLine = true,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("create_event_title_input")
        )
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text("All day", style = MaterialTheme.typography.titleSmall)
          Switch(checked = isAllDay, onCheckedChange = { isAllDay = it })
        }
        if (!isAllDay) {
          Text(
            text = "Start: ${pickedHour.toString().padStart(2, '0')}:00",
            style = MaterialTheme.typography.labelLarge
          )
          LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items((6..22).toList()) { h ->
              FilterChip(
                selected = pickedHour == h,
                onClick = { pickedHour = h },
                label = { Text("${h}:00") }
              )
            }
          }
          Text("Duration", style = MaterialTheme.typography.labelLarge)
          FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(30, 60, 90, 120).forEach { dur ->
              FilterChip(
                selected = pickedDuration == dur,
                onClick = { pickedDuration = dur },
                label = { Text("${dur}m") }
              )
            }
          }
        }
        Text("Category", style = MaterialTheme.typography.labelLarge)
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          categoryOptions.forEach { (cat, label) ->
            FilterChip(
              selected = category == cat,
              onClick = { category = cat },
              label = { Text(label) }
            )
          }
        }
        OutlinedTextField(
          value = location,
          onValueChange = { location = it },
          label = { Text("Location or video link") },
          singleLine = true,
          modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
          value = notes,
          onValueChange = { notes = it },
          label = { Text("Notes") },
          maxLines = 2,
          modifier = Modifier.fillMaxWidth()
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          onSave(title, pickedHour, pickedDuration, isAllDay, category, location, notes)
          onDismiss()
        },
        enabled = title.isNotBlank(),
        modifier = Modifier.testTag("create_event_save_button")
      ) {
        Text("Save")
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) { Text("Cancel") }
    }
  )
}
