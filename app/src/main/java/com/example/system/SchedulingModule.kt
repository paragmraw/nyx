package com.example.system

import com.example.core.domain.scheduling.AlarmScheduling
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Binds the Android implementation of [AlarmScheduling] for the whole app graph, which is what
 * lets `:core:database` repositories arm reminders without depending on this module.
 */
@Module
@InstallIn(SingletonComponent::class)
abstract class SchedulingModule {
  @Binds
  @Singleton
  abstract fun bindAlarmScheduling(impl: ReminderScheduler): AlarmScheduling
}
