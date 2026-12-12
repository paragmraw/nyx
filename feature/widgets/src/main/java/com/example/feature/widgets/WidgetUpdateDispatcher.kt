package com.example.feature.widgets

import android.content.Context
import androidx.glance.appwidget.updateAll
import com.example.core.domain.repository.WidgetRefreshNotifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reactive Room-to-Glance dispatcher updating active Daycraft home screen widgets
 * whenever Room entities change.
 */
@Singleton
class WidgetUpdateDispatcher @Inject constructor(
  @ApplicationContext private val context: Context
) : WidgetRefreshNotifier {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun notifyDataChanged(scopeName: String) {
    scope.launch {
      val widgets = listOf(
        TasksStandardListWidget(),
        TasksCompactMinimalWidget(),
        TasksQuickAddShortcutWidget(),
        TasksCompletionStatsWidget(),
        CalendarTodaySplitWidget(),
        CalendarTimelineWidget(),
        CalendarWeeklyWidget(),
        CalendarMonthlyGridWidget(),
        EisenhowerMatrixWidget(),
        HabitsTodayWidget(),
        HabitsWeeklyWidget(),
        HabitsMonthlyHeatmapWidget(),
        FocusLivePomodoroWidget(),
        FocusTodaySummaryWidget(),
        FocusWeeklyDistributionWidget(),
        CountdownWidget(),
        QuickActionsBarWidget()
      )
      widgets.forEach { widget ->
        runCatching { widget.updateAll(context) }
      }
    }
  }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class WidgetBindingsModule {
  @Binds
  @Singleton
  abstract fun bindWidgetRefreshNotifier(impl: WidgetUpdateDispatcher): WidgetRefreshNotifier
}
