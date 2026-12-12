package com.example.core.domain.scheduling

import com.example.core.domain.model.TaskItem

/**
 * Platform-agnostic contract for turning a task's reminder definitions into real OS alarms.
 *
 * It lives in `:core:domain` so the Room repositories can arm and disarm reminders without
 * depending on Android's `AlarmManager`, and so `:feature:*` modules never need to know that
 * alarms exist. The single implementation is bound in `:app`.
 */
interface AlarmScheduling {

  /**
   * Cancels any alarm previously registered for this task, then arms every enabled reminder.
   * Idempotent: safe to call on every task save.
   */
  suspend fun scheduleTaskReminders(task: TaskItem)

  /** Disarms the given reminders (task completed, trashed or deleted). */
  suspend fun cancelReminders(reminderIds: Collection<String>)

  /**
   * Re-arms every enabled future reminder already in storage. Called once per process start
   * so reminders survive reboots, clock changes and app updates.
   */
  suspend fun reconcileAll()
}
