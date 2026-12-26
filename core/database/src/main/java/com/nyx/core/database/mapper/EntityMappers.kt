package com.nyx.core.database.mapper

import com.nyx.core.database.entity.CalendarDedupOverrideEntity
import com.nyx.core.database.entity.ChecklistItemEntity
import com.nyx.core.database.entity.CountdownEntity
import com.nyx.core.database.entity.CustomFilterEntity
import com.nyx.core.database.entity.EisenhowerMatrixViewEntity
import com.nyx.core.database.entity.ExternalCalendarAccountEntity
import com.nyx.core.database.entity.ExternalCalendarEventEntity
import com.nyx.core.database.entity.FocusSessionEntity
import com.nyx.core.database.entity.FolderEntity
import com.nyx.core.database.entity.HabitEntity
import com.nyx.core.database.entity.HabitLogEntity
import com.nyx.core.database.entity.MatrixQuadrantConfigEntity
import com.nyx.core.database.entity.MatrixViewWithQuadrants
import com.nyx.core.database.entity.SyncColumns
import com.nyx.core.database.entity.TagEntity
import com.nyx.core.database.entity.TaskAttachmentEntity
import com.nyx.core.database.entity.TaskEntity
import com.nyx.core.database.entity.TaskListEntity
import com.nyx.core.database.entity.TaskReminderEntity
import com.nyx.core.database.entity.TaskSectionEntity
import com.nyx.core.database.entity.TaskTemplateEntity
import com.nyx.core.database.entity.TaskWithRelations
import com.nyx.core.database.entity.WidgetConfigEntity
import com.nyx.core.domain.model.CalendarDedupOverride
import com.nyx.core.domain.model.ChecklistItem
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.CustomFilter
import com.nyx.core.domain.model.EisenhowerMatrixView
import com.nyx.core.domain.model.ExternalCalendarAccount
import com.nyx.core.domain.model.ExternalCalendarEvent
import com.nyx.core.domain.model.FocusSession
import com.nyx.core.domain.model.Folder
import com.nyx.core.domain.model.Habit
import com.nyx.core.domain.model.HabitLog
import com.nyx.core.domain.model.MatrixQuadrantConfig
import com.nyx.core.domain.model.Tag
import com.nyx.core.domain.model.TaskAttachment
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskList
import com.nyx.core.domain.model.TaskReminder
import com.nyx.core.domain.model.TaskSection
import com.nyx.core.domain.model.TaskTemplate
import com.nyx.core.domain.model.WidgetConfig

fun FolderEntity.toDomain() = Folder(
  id = id, name = name, colorHex = colorHex, iconName = iconName,
  isCollapsed = isCollapsed, sortOrder = sortOrder, sync = sync.toDomain()
)

fun Folder.toEntity() = FolderEntity(
  id = id, name = name, colorHex = colorHex, iconName = iconName,
  isCollapsed = isCollapsed, sortOrder = sortOrder, sync = SyncColumns.fromDomain(sync)
)

fun TaskListEntity.toDomain() = TaskList(
  id = id, folderId = folderId, name = name, kind = kind, viewMode = viewMode,
  colorHex = colorHex, iconName = iconName, isPinned = isPinned, isShared = isShared,
  shareInviteCode = shareInviteCode, sortOrder = sortOrder, sync = sync.toDomain()
)

fun TaskList.toEntity() = TaskListEntity(
  id = id, folderId = folderId, name = name, kind = kind, viewMode = viewMode,
  colorHex = colorHex, iconName = iconName, isPinned = isPinned, isShared = isShared,
  shareInviteCode = shareInviteCode, sortOrder = sortOrder, sync = SyncColumns.fromDomain(sync)
)

fun TaskSectionEntity.toDomain() = TaskSection(
  id = id, listId = listId, title = title, isCollapsed = isCollapsed,
  sortOrder = sortOrder, sync = sync.toDomain()
)

fun TagEntity.toDomain() = Tag(
  id = id, name = name, parentTagId = parentTagId, colorHex = colorHex,
  sortOrder = sortOrder, sync = sync.toDomain()
)

fun ChecklistItemEntity.toDomain() = ChecklistItem(
  id = id, taskId = taskId, title = title, isChecked = isChecked, sortOrder = sortOrder
)

fun TaskReminderEntity.toDomain() = TaskReminder(
  id = id, taskId = taskId, type = type, triggerAtMillis = triggerAtMillis,
  offsetMinutes = offsetMinutes, isConstantNagging = isConstantNagging,
  naggingIntervalMinutes = naggingIntervalMinutes, isFullScreenAlarm = isFullScreenAlarm,
  geofenceLatitude = geofenceLatitude, geofenceLongitude = geofenceLongitude,
  geofenceRadiusMeters = geofenceRadiusMeters, geofenceLocationName = geofenceLocationName,
  geofenceTransition = geofenceTransition, isEnabled = isEnabled
)

fun TaskAttachmentEntity.toDomain() = TaskAttachment(
  id = id, taskId = taskId, type = type, displayName = displayName,
  localUri = localUri, mimeType = mimeType, sizeBytes = sizeBytes,
  durationMillis = durationMillis, createdAtMillis = createdAtMillis
)

fun TaskWithRelations.toDomain() = TaskItem(
  id = task.id,
  listId = task.listId,
  sectionId = task.sectionId,
  parentTaskId = task.parentTaskId,
  title = task.title,
  markdownBody = task.markdownBody,
  isNote = task.isNote,
  priority = task.priority,
  status = task.status,
  isPinned = task.isPinned,
  startMillis = task.startMillis,
  dueMillis = task.dueMillis,
  durationMinutes = task.durationMinutes,
  isAllDay = task.isAllDay,
  completedAtMillis = task.completedAtMillis,
  recurrenceRule = task.recurrenceRule,
  estimatedPomodoros = task.estimatedPomodoros,
  actualPomodoros = task.actualPomodoros,
  assigneeId = task.assigneeId,
  assigneeName = task.assigneeName,
  sortOrder = task.sortOrder,
  createdAtMillis = task.createdAtMillis,
  tags = tags.map { it.toDomain() },
  checklist = checklist.sortedBy { it.sortOrder }.map { it.toDomain() },
  reminders = reminders.map { it.toDomain() },
  attachments = attachments.map { it.toDomain() },
  sync = task.sync.toDomain()
)

fun TaskItem.toEntity() = TaskEntity(
  id = id,
  listId = listId,
  sectionId = sectionId,
  parentTaskId = parentTaskId,
  title = title,
  markdownBody = markdownBody,
  isNote = isNote,
  priority = priority,
  status = status,
  isPinned = isPinned,
  startMillis = startMillis,
  dueMillis = dueMillis,
  durationMinutes = durationMinutes,
  isAllDay = isAllDay,
  completedAtMillis = completedAtMillis,
  recurrenceRule = recurrenceRule,
  estimatedPomodoros = estimatedPomodoros,
  actualPomodoros = actualPomodoros,
  assigneeId = assigneeId,
  assigneeName = assigneeName,
  sortOrder = sortOrder,
  createdAtMillis = createdAtMillis,
  sync = SyncColumns.fromDomain(sync)
)

fun TaskTemplateEntity.toDomain() = TaskTemplate(
  id = id, name = name, description = description, isNoteTemplate = isNoteTemplate,
  payloadJson = payloadJson, createdAtMillis = createdAtMillis
)

fun CustomFilterEntity.toDomain() = CustomFilter(
  id = id, name = name, iconName = iconName, colorHex = colorHex,
  ruleSet = ruleSet, sortOrder = sortOrder, sync = sync.toDomain()
)

fun MatrixQuadrantConfigEntity.toDomain() = MatrixQuadrantConfig(
  id = id, matrixViewId = matrixViewId, quadrant = quadrant, title = title,
  subtitle = subtitle, accentColorHex = accentColorHex, ruleSet = ruleSet,
  autoAssignPriority = autoAssignPriority, autoAssignDueOffsetDays = autoAssignDueOffsetDays,
  autoAssignListId = autoAssignListId, autoAssignTagIds = autoAssignTagIds
)

fun MatrixViewWithQuadrants.toDomain() = EisenhowerMatrixView(
  id = view.id,
  name = view.name,
  isDefault = view.isDefault,
  quadrants = quadrants.sortedBy { it.quadrant.position }.map { it.toDomain() },
  sortOrder = view.sortOrder,
  sync = view.sync.toDomain()
)

fun HabitEntity.toDomain() = Habit(
  id = id, name = name, iconName = iconName, colorHex = colorHex,
  motivationalQuote = motivationalQuote, section = section, frequencyType = frequencyType,
  daysOfWeekMask = daysOfWeekMask, targetTimesPerPeriod = targetTimesPerPeriod,
  goalType = goalType, numericTarget = numericTarget, numericUnit = numericUnit,
  reminderMinutesOfDay = reminderMinutesOfDay, showInToday = showInToday,
  showInCalendar = showInCalendar, currentStreak = currentStreak, bestStreak = bestStreak,
  isArchived = isArchived, sortOrder = sortOrder, createdAtMillis = createdAtMillis,
  sync = sync.toDomain()
)

fun HabitLogEntity.toDomain() = HabitLog(
  id = id, habitId = habitId, epochDay = epochDay, value = value,
  targetValue = targetValue, isCompleted = isCompleted, journalNote = journalNote,
  mood = mood, loggedAtMillis = loggedAtMillis
)

fun FocusSessionEntity.toDomain() = FocusSession(
  id = id, mode = mode, taskId = taskId, habitId = habitId, titleSnapshot = titleSnapshot,
  startMillis = startMillis, endMillis = endMillis, plannedDurationSeconds = plannedDurationSeconds,
  actualDurationSeconds = actualDurationSeconds, overtimeSeconds = overtimeSeconds,
  soundscape = soundscape, strictModeEnabled = strictModeEnabled, distractionCount = distractionCount,
  wasCompleted = wasCompleted, note = note, sync = sync.toDomain()
)

fun CountdownEntity.toDomain() = CountdownItem(
  id = id, title = title, targetEpochMillis = targetEpochMillis, mode = mode,
  displayUnit = displayUnit, themePreset = themePreset, accentColorHex = accentColorHex,
  coverImageUri = coverImageUri, isAnnualRecurring = isAnnualRecurring, isPinned = isPinned,
  showInSmartLists = showInSmartLists, showInCalendar = showInCalendar,
  reminderDaysBefore = reminderDaysBefore, notes = notes, sortOrder = sortOrder,
  sync = sync.toDomain()
)

fun ExternalCalendarAccountEntity.toDomain() = ExternalCalendarAccount(
  id = id,
  providerType = providerType,
  displayName = displayName,
  accountIdentifier = accountIdentifier,
  subscriptionUrl = subscriptionUrl,
  colorHex = colorHex,
  isTwoWaySync = isTwoWaySync,
  isEnabled = isEnabled,
  lastSyncedMillis = lastSyncedMillis,
  externalCalendarId = externalCalendarId,
  accountEmail = accountEmail,
  isPrimary = isPrimary,
  syncStatusMessage = syncStatusMessage
)

fun ExternalCalendarAccount.toEntity() = ExternalCalendarAccountEntity(
  id = id,
  providerType = providerType,
  displayName = displayName,
  accountIdentifier = accountIdentifier,
  subscriptionUrl = subscriptionUrl,
  colorHex = colorHex,
  isTwoWaySync = isTwoWaySync,
  isEnabled = isEnabled,
  lastSyncedMillis = lastSyncedMillis,
  externalCalendarId = externalCalendarId,
  accountEmail = accountEmail,
  isPrimary = isPrimary,
  syncStatusMessage = syncStatusMessage
)

fun ExternalCalendarEventEntity.toDomain() = ExternalCalendarEvent(
  id = id,
  accountId = accountId,
  externalEventId = externalEventId,
  title = title,
  description = description,
  location = location,
  startMillis = startMillis,
  endMillis = endMillis,
  isAllDay = isAllDay,
  colorHex = colorHex,
  isReadOnly = isReadOnly,
  iCalUid = iCalUid,
  organizerEmail = organizerEmail,
  attendeeCount = attendeeCount,
  conferenceUrl = conferenceUrl,
  category = category,
  responseStatus = responseStatus,
  availability = availability,
  isActionableCandidate = isActionableCandidate,
  linkedTaskId = linkedTaskId,
  dedupGroupId = dedupGroupId,
  isDuplicateSuppressed = isDuplicateSuppressed,
  updatedAtMillis = updatedAtMillis
)

fun ExternalCalendarEvent.toEntity() = ExternalCalendarEventEntity(
  id = id,
  accountId = accountId,
  externalEventId = externalEventId,
  title = title,
  description = description,
  location = location,
  startMillis = startMillis,
  endMillis = endMillis,
  isAllDay = isAllDay,
  colorHex = colorHex,
  isReadOnly = isReadOnly,
  iCalUid = iCalUid,
  organizerEmail = organizerEmail,
  attendeeCount = attendeeCount,
  conferenceUrl = conferenceUrl,
  category = category,
  responseStatus = responseStatus,
  availability = availability,
  isActionableCandidate = isActionableCandidate,
  linkedTaskId = linkedTaskId,
  dedupGroupId = dedupGroupId,
  isDuplicateSuppressed = isDuplicateSuppressed,
  updatedAtMillis = updatedAtMillis
)

fun CalendarDedupOverrideEntity.toDomain() = CalendarDedupOverride(
  id = id,
  eventKeyA = eventKeyA,
  eventKeyB = eventKeyB,
  createdAtMillis = createdAtMillis
)

fun CalendarDedupOverride.toEntity() = CalendarDedupOverrideEntity(
  id = id,
  eventKeyA = eventKeyA,
  eventKeyB = eventKeyB,
  createdAtMillis = createdAtMillis
)

fun WidgetConfigEntity.toDomain() = WidgetConfig(
  appWidgetId = appWidgetId, widgetType = widgetType, themeMode = themeMode,
  accentColorHex = accentColorHex, backgroundOpacity = backgroundOpacity,
  cornerRadiusDp = cornerRadiusDp, fontScale = fontScale, density = density,
  sourceKind = sourceKind, sourceId = sourceId, showCompleted = showCompleted,
  showOverdue = showOverdue, showDates = showDates, showChecklists = showChecklists,
  sortBy = sortBy, timelineDaysCount = timelineDaysCount, quickActions = quickActions,
  updatedAtMillis = updatedAtMillis
)

fun WidgetConfig.toEntity() = WidgetConfigEntity(
  appWidgetId = appWidgetId, widgetType = widgetType, themeMode = themeMode,
  accentColorHex = accentColorHex, backgroundOpacity = backgroundOpacity,
  cornerRadiusDp = cornerRadiusDp, fontScale = fontScale, density = density,
  sourceKind = sourceKind, sourceId = sourceId, showCompleted = showCompleted,
  showOverdue = showOverdue, showDates = showDates, showChecklists = showChecklists,
  sortBy = sortBy, timelineDaysCount = timelineDaysCount, quickActions = quickActions,
  updatedAtMillis = updatedAtMillis
)
