package com.nyx.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.feature.calendar.CalendarFeatureRoute
import com.nyx.feature.matrix.MatrixFeatureRoute
import com.nyx.feature.tasks.TasksFeatureRoute
import com.nyx.navigation.AnalyticsRoute
import com.nyx.navigation.AssistantRoute
import com.nyx.navigation.CountdownRoute
import com.nyx.navigation.FocusRoute
import com.nyx.navigation.HabitsRoute
import com.nyx.navigation.PlanRoute
import com.nyx.navigation.SettingsRoute
import com.nyx.navigation.WidgetsRoute

/**
 * The three lenses over the task collection. Calendar and Matrix are views of the same
 * data as the task list, so they live inside one "Plan" destination instead of each
 * taking a top-level nav slot.
 */
internal enum class PlanView(val label: String, val icon: ImageVector) {
  TASKS("Tasks", Icons.Outlined.CheckCircle),
  CALENDAR("Calendar", Icons.Outlined.CalendarMonth),
  MATRIX("Matrix", Icons.Outlined.GridView)
}

internal data class PrimaryTabMeta(
  val label: String,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector,
  val route: Any,
  val testTag: String
)

internal val primaryTabs = listOf(
  PrimaryTabMeta("Nyx AI", Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome, AssistantRoute, "bottom_tab_assistant"),
  PrimaryTabMeta("Plan", Icons.Filled.CheckCircle, Icons.Outlined.CheckCircle, PlanRoute, "bottom_tab_plan"),
  PrimaryTabMeta("Focus", Icons.Filled.Timer, Icons.Outlined.Timer, FocusRoute, "bottom_tab_focus"),
  PrimaryTabMeta(
    "Habits",
    Icons.Filled.LocalFireDepartment,
    Icons.Outlined.LocalFireDepartment,
    HabitsRoute,
    "bottom_tab_habits"
  )
)

/** Utilities that used to be four unlabeled app-bar icons. */
internal data class OverflowEntry(
  val label: String,
  val icon: ImageVector,
  val route: Any,
  val testTag: String
)

internal val overflowEntries = listOf(
  OverflowEntry("Countdowns", Icons.Outlined.HourglassTop, CountdownRoute, "overflow_countdown"),
  OverflowEntry("Insights", Icons.Outlined.Analytics, AnalyticsRoute, "overflow_analytics"),
  OverflowEntry("Widgets", Icons.Outlined.Widgets, WidgetsRoute, "overflow_widgets"),
  OverflowEntry("Settings", Icons.Outlined.Settings, SettingsRoute, "overflow_settings")
)

/**
 * One destination that holds the three lenses over the task collection.
 * Switching views does not create new nav destinations, so the back stack stays shallow.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun PlanScreen(
  selectedView: PlanView,
  onSelectView: (PlanView) -> Unit,
  pendingOpenTaskId: String?,
  onPendingTaskHandled: () -> Unit,
  onLaunchFocusForTask: (String) -> Unit,
  pendingAction: String? = null,
  onPendingActionHandled: () -> Unit = {}
) {
  Column(modifier = Modifier.fillMaxSize()) {
    // FlowRow instead of a horizontal scroller: with more filters than fit on one line, a LazyRow
    // clipped the trailing chip mid-word with no affordance that more existed.
    FlowRow(
      modifier = Modifier
        .fillMaxWidth()
        // selectableGroup: the chips are one single-choice set, so a screen reader announces
        // "1 of 3, selected" instead of three unrelated toggles.
        .selectableGroup()
        .padding(horizontal = 16.dp, vertical = 8.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      PlanView.entries.forEach { view ->
        FilterChip(
          selected = view == selectedView,
          onClick = { onSelectView(view) },
          label = { Text(view.label) },
          leadingIcon = {
            Icon(view.icon, contentDescription = null, modifier = Modifier.padding(0.dp))
          },
          modifier = Modifier.testTag("plan_view_${view.name.lowercase()}")
        )
      }
    }

    // Tasks, Calendar and Matrix are three lenses over the same collection. Sliding between them
    // in their declared order (and mirroring when going back) gives the switch a direction, so the
    // three views sit in a stable relationship instead of replacing each other arbitrarily.
    AnimatedContent(
      targetState = selectedView,
      modifier = Modifier.fillMaxSize(),
      transitionSpec = {
        val direction = if (targetState.ordinal > initialState.ordinal) {
          AnimatedContentTransitionScope.SlideDirection.Left
        } else {
          AnimatedContentTransitionScope.SlideDirection.Right
        }
        (slideIntoContainer(direction, NyxMotion.screenIn()) + fadeIn(NyxMotion.screenIn()))
          .togetherWith(
            slideOutOfContainer(direction, NyxMotion.screenOut()) + fadeOut(NyxMotion.screenOut())
          )
      },
      label = "planView"
    ) { view ->
      when (view) {
        PlanView.TASKS -> TasksFeatureRoute(
          onLaunchFocusForTask = onLaunchFocusForTask,
          initialTaskId = pendingOpenTaskId,
          onInitialTaskHandled = onPendingTaskHandled,
          initialAction = pendingAction,
          onInitialActionHandled = onPendingActionHandled
        )
        PlanView.CALENDAR -> CalendarFeatureRoute()
        PlanView.MATRIX -> MatrixFeatureRoute()
      }
    }
  }
}
