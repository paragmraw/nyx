package com.example.feature.widgets

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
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
import kotlinx.coroutines.channels.Channel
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

  /** Conflated: a burst of Room writes collapses into one refresh pass instead of N. */
  private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

  private val allWidgets: List<GlanceAppWidget> = listOf(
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

  init {
    scope.launch {
      for (unused in refreshRequests) {
        runCatching { refreshBoundWidgets() }
      }
    }
  }

  override fun notifyDataChanged(scopeName: String) {
    refreshRequests.trySend(Unit)
  }

  /**
   * Only rebuilds widget classes that actually have bound instances.
   *
   * The previous implementation called `updateAll()` on all 17 classes for every Room write, so a
   * single task edit rebuilt up to 17 widget trees — each of which re-queried the database and
   * produced a RemoteViews — even for widget types the user had never placed.
   */
  private suspend fun refreshBoundWidgets() {
    val manager = GlanceAppWidgetManager(context)
    allWidgets.forEach { widget ->
      val hasInstances = runCatching {
        manager.getGlanceIds(widget.javaClass).isNotEmpty()
      }.getOrDefault(false)
      if (hasInstances) {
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
