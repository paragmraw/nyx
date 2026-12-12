package com.example.core.database.di

import com.example.core.database.repository.BackupRepositoryImpl
import com.example.core.database.repository.CalendarRepositoryImpl
import com.example.core.database.repository.CountdownRepositoryImpl
import com.example.core.database.repository.FilterAndMatrixRepositoryImpl
import com.example.core.database.repository.FocusRepositoryImpl
import com.example.core.database.repository.HabitRepositoryImpl
import com.example.core.database.repository.LocalProductivityAssistant
import com.example.core.database.repository.TaskRepositoryImpl
import com.example.core.database.repository.WidgetConfigRepositoryImpl
import com.example.core.domain.repository.AiProductivityAssistant
import com.example.core.domain.repository.BackupRepository
import com.example.core.domain.repository.CalendarRepository
import com.example.core.domain.repository.CountdownRepository
import com.example.core.domain.repository.FilterAndMatrixRepository
import com.example.core.domain.repository.FocusRepository
import com.example.core.domain.repository.HabitRepository
import com.example.core.domain.repository.TaskRepository
import com.example.core.domain.repository.WidgetConfigRepository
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
