package com.nyx.core.database.di

import com.nyx.core.database.repository.BackupRepositoryImpl
import com.nyx.core.database.repository.CalendarRepositoryImpl
import com.nyx.core.database.repository.CountdownRepositoryImpl
import com.nyx.core.database.repository.FilterAndMatrixRepositoryImpl
import com.nyx.core.database.repository.FocusRepositoryImpl
import com.nyx.core.database.repository.HabitRepositoryImpl
import com.nyx.core.database.repository.LocalProductivityAssistant
import com.nyx.core.database.repository.TaskRepositoryImpl
import com.nyx.core.database.repository.WidgetConfigRepositoryImpl
import com.nyx.core.domain.repository.AiProductivityAssistant
import com.nyx.core.domain.repository.BackupRepository
import com.nyx.core.domain.repository.CalendarRepository
import com.nyx.core.domain.repository.CountdownRepository
import com.nyx.core.domain.repository.FilterAndMatrixRepository
import com.nyx.core.domain.repository.FocusRepository
import com.nyx.core.domain.repository.HabitRepository
import com.nyx.core.domain.repository.TaskRepository
import com.nyx.core.domain.repository.WidgetConfigRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryBindingsModule {
  @Binds @Singleton abstract fun bindTaskRepository(impl: TaskRepositoryImpl): TaskRepository
  @Binds @Singleton abstract fun bindFilterMatrixRepository(impl: FilterAndMatrixRepositoryImpl): FilterAndMatrixRepository
  @Binds @Singleton abstract fun bindHabitRepository(impl: HabitRepositoryImpl): HabitRepository
  @Binds @Singleton abstract fun bindFocusRepository(impl: FocusRepositoryImpl): FocusRepository
  @Binds @Singleton abstract fun bindCountdownRepository(impl: CountdownRepositoryImpl): CountdownRepository
  @Binds @Singleton abstract fun bindCalendarRepository(impl: CalendarRepositoryImpl): CalendarRepository
  @Binds @Singleton abstract fun bindWidgetConfigRepository(impl: WidgetConfigRepositoryImpl): WidgetConfigRepository
  @Binds @Singleton abstract fun bindBackupRepository(impl: BackupRepositoryImpl): BackupRepository
  @Binds @Singleton abstract fun bindAiAssistant(impl: LocalProductivityAssistant): AiProductivityAssistant
}
