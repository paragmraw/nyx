package com.nyx

import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.TaskRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

/**
 * Debug-only Hilt entry point used by instrumented E2E tests to seed and verify the live
 * Room-backed repositories without touching release builds.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface CalendarDebugEntryPoint {
  fun calendarRepository(): CalendarRepository
  fun taskRepository(): TaskRepository
}
