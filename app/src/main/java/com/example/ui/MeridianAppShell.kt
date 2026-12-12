package com.example.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.core.designsystem.components.MeridianAmbientBackground
import com.example.core.domain.model.AppModuleTab
import com.example.feature.calendar.CalendarFeatureRoute
import com.example.feature.countdown.CountdownFeatureRoute
import com.example.feature.focus.FocusFeatureRoute
import com.example.feature.habits.HabitsFeatureRoute
import com.example.feature.matrix.MatrixFeatureRoute
import com.example.feature.tasks.TasksFeatureRoute
import com.example.feature.widgets.WidgetsFeatureRoute
import com.example.navigation.AnalyticsRoute
import com.example.navigation.AssistantRoute
import com.example.navigation.CalendarRoute
import com.example.navigation.CountdownRoute
import com.example.navigation.FocusRoute
import com.example.navigation.HabitsRoute
import com.example.navigation.MatrixRoute
import com.example.navigation.SearchRoute
import com.example.navigation.SettingsRoute
import com.example.navigation.TasksRoute
import com.example.navigation.WidgetsRoute

private data class TabNavMeta(
  val tab: AppModuleTab,
  val route: Any,
  val selectedIcon: ImageVector,
  val unselectedIcon: ImageVector
)

private val allTabMetas = listOf(
  TabNavMeta(AppModuleTab.TASKS, TasksRoute, Icons.Filled.CheckCircle, Icons.Outlined.CheckCircle),
  TabNavMeta(AppModuleTab.CALENDAR, CalendarRoute, Icons.Filled.CalendarMonth, Icons.Outlined.CalendarMonth),
  TabNavMeta(AppModuleTab.MATRIX, MatrixRoute, Icons.Filled.GridView, Icons.Outlined.GridView),
  TabNavMeta(AppModuleTab.FOCUS, FocusRoute, Icons.Filled.Timer, Icons.Outlined.Timer),
  TabNavMeta(AppModuleTab.HABITS, HabitsRoute, Icons.Filled.LocalFireDepartment, Icons.Outlined.LocalFireDepartment),
  TabNavMeta(AppModuleTab.COUNTDOWN, CountdownRoute, Icons.Filled.HourglassTop, Icons.Outlined.HourglassTop),
  TabNavMeta(AppModuleTab.SEARCH, SearchRoute, Icons.Filled.Search, Icons.Outlined.Search)
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeridianAppShell(
  viewModel: MeridianAppViewModel,
  deepLinkRoute: String? = null,
  onDeepLinkConsumed: () -> Unit = {}
) {
  val preferences by viewModel.preferences.collectAsStateWithLifecycle()
  val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
  val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
  val backupStatus by viewModel.backupStatus.collectAsStateWithLifecycle()
  val navController = rememberNavController()
  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = backStackEntry?.destination

  val visibleTabs = allTabMetas.filter { it.tab in preferences.enabledTabs }
  val isSecondaryScreen = currentDestination?.hasRoute(SettingsRoute::class) == true ||
    currentDestination?.hasRoute(WidgetsRoute::class) == true ||
    currentDestination?.hasRoute(AnalyticsRoute::class) == true ||
    currentDestination?.hasRoute(AssistantRoute::class) == true

  val screenTitle = when {
    currentDestination?.hasRoute(CalendarRoute::class) == true -> "Calendar"
    currentDestination?.hasRoute(MatrixRoute::class) == true -> "Eisenhower Matrix"
    currentDestination?.hasRoute(FocusRoute::class) == true -> "Focus Timer"
    currentDestination?.hasRoute(HabitsRoute::class) == true -> "Habits"
    currentDestination?.hasRoute(CountdownRoute::class) == true -> "Countdowns"
    currentDestination?.hasRoute(SearchRoute::class) == true -> "Search"
    currentDestination?.hasRoute(WidgetsRoute::class) == true -> "Widget Studio"
    currentDestination?.hasRoute(AnalyticsRoute::class) == true -> "Insights"
    currentDestination?.hasRoute(AssistantRoute::class) == true -> "Assistant"
    currentDestination?.hasRoute(SettingsRoute::class) == true -> "Settings"
    else -> "Daycraft"
  }

  fun navigateToTab(route: Any) {
    navController.navigate(route) {
      popUpTo(navController.graph.findStartDestination().id) {
        saveState = true
      }
      launchSingleTop = true
      restoreState = true
    }
  }

  LaunchedEffect(deepLinkRoute) {
    if (deepLinkRoute != null) {
      when (deepLinkRoute.uppercase()) {
        "TASKS" -> navigateToTab(TasksRoute)
        "CALENDAR" -> navigateToTab(CalendarRoute)
        "MATRIX" -> navigateToTab(MatrixRoute)
        "FOCUS" -> navigateToTab(FocusRoute)
        "HABITS" -> navigateToTab(HabitsRoute)
        "COUNTDOWN" -> navigateToTab(CountdownRoute)
        "SEARCH" -> navigateToTab(SearchRoute)
        "WIDGETS" -> navController.navigate(WidgetsRoute)
        "ANALYTICS" -> navController.navigate(AnalyticsRoute)
        "ASSISTANT" -> navController.navigate(AssistantRoute)
        "SETTINGS" -> navController.navigate(SettingsRoute)
      }
      onDeepLinkConsumed()
    }
  }

  MeridianAmbientBackground(modifier = Modifier.fillMaxSize()) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val useNavigationRail = maxWidth >= 600.dp

      Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
          TopAppBar(
            title = {
              Text(
                text = screenTitle,
                style = MaterialTheme.typography.headlineSmall
              )
            },
            navigationIcon = {
              if (isSecondaryScreen) {
                IconButton(
                  onClick = { navController.popBackStack() },
                  modifier = Modifier.testTag("nav_back_button")
                ) {
                  Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Navigate back"
                  )
                }
              }
            },
            actions = {
              if (!isSecondaryScreen) {
                IconButton(
                  onClick = { navController.navigate(AssistantRoute) },
                  modifier = Modifier.testTag("topbar_assistant_button")
                ) {
                  Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = "Open productivity assistant"
                  )
                }
                IconButton(
                  onClick = { navController.navigate(AnalyticsRoute) },
                  modifier = Modifier.testTag("topbar_analytics_button")
                ) {
                  Icon(
                    imageVector = Icons.Outlined.Analytics,
                    contentDescription = "Open productivity insights"
                  )
                }
                IconButton(
                  onClick = { navController.navigate(WidgetsRoute) },
                  modifier = Modifier.testTag("topbar_widgets_button")
                ) {
                  Icon(
                    imageVector = Icons.Outlined.Widgets,
                    contentDescription = "Open widgets studio"
                  )
                }
                IconButton(
                  onClick = { navController.navigate(SettingsRoute) },
                  modifier = Modifier.testTag("topbar_settings_button")
                ) {
                  Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = "Open settings"
                  )
                }
              }
            },
            colors = TopAppBarDefaults.topAppBarColors(
              containerColor = Color.Transparent,
              scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.92f)
            )
          )
        },
        bottomBar = {
          if (!useNavigationRail && !isSecondaryScreen) {
            NavigationBar(
              containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f)
            ) {
              visibleTabs.forEach { meta ->
                val selected = currentDestination?.hasRoute(meta.route::class) == true
                NavigationBarItem(
                  selected = selected,
                  onClick = { navigateToTab(meta.route) },
                  icon = {
                    Icon(
                      imageVector = if (selected) meta.selectedIcon else meta.unselectedIcon,
                      contentDescription = meta.tab.label
                    )
                  },
                  label = { Text(meta.tab.label, maxLines = 1) },
                  modifier = Modifier.testTag("bottom_tab_${meta.tab.name.lowercase()}")
                )
              }
            }
          }
        }
      ) { innerPadding ->
        Row(
          modifier = Modifier
            .fillMaxSize()
            .padding(innerPadding)
        ) {
          if (useNavigationRail && !isSecondaryScreen) {
            NavigationRail(
              containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.9f)
            ) {
              visibleTabs.forEach { meta ->
                val selected = currentDestination?.hasRoute(meta.route::class) == true
                NavigationRailItem(
                  selected = selected,
                  onClick = { navigateToTab(meta.route) },
                  icon = {
                    Icon(
                      imageVector = if (selected) meta.selectedIcon else meta.unselectedIcon,
                      contentDescription = meta.tab.label
                    )
                  },
                  label = { Text(meta.tab.label, maxLines = 1) },
                  modifier = Modifier.testTag("rail_tab_${meta.tab.name.lowercase()}")
                )
              }
            }
          }

          NavHost(
            navController = navController,
            startDestination = TasksRoute,
            modifier = Modifier.weight(1f)
          ) {
            composable<TasksRoute> {
              TasksFeatureRoute(
                onLaunchFocusForTask = { taskId ->
                  viewModel.launchFocusForTask(taskId)
                  navigateToTab(FocusRoute)
                }
              )
            }
            composable<CalendarRoute> { CalendarFeatureRoute() }
            composable<MatrixRoute> { MatrixFeatureRoute() }
            composable<FocusRoute> { FocusFeatureRoute() }
            composable<HabitsRoute> { HabitsFeatureRoute() }
            composable<CountdownRoute> { CountdownFeatureRoute() }
            composable<SearchRoute> {
              SearchScreen(
                query = searchQuery,
                results = searchResults,
                onQueryChange = viewModel::updateSearchQuery
              )
            }
            composable<WidgetsRoute> { WidgetsFeatureRoute() }
            composable<AnalyticsRoute> { AnalyticsScreen() }
            composable<AssistantRoute> { AssistantScreen() }
            composable<SettingsRoute> {
              SettingsScreen(
                preferences = preferences,
                backupStatus = backupStatus,
                onSelectThemeMode = viewModel::setThemeMode,
                onSelectAccent = viewModel::setAccentPalette,
                onToggleDynamicColor = viewModel::setUseDynamicColor,
                onToggleTranslucent = viewModel::setTranslucentSurfaces,
                onToggleBiometricLock = viewModel::setBiometricLock,
                onSelectStartOfWeek = viewModel::setStartOfWeek,
                onToggle24HourFormat = viewModel::set24HourFormat,
                onToggleDailyBriefings = viewModel::setDailyBriefingsEnabled,
                onToggleQuickAddNotification = viewModel::setQuickAddNotification,
                onToggleTab = viewModel::toggleModuleTab,
                onExportJson = viewModel::exportBackupJson,
                onExportCsv = viewModel::exportBackupCsv,
                onExportICal = viewModel::exportBackupICal,
                onImportJson = viewModel::importBackupJson,
                onOpenAnalytics = { navController.navigate(AnalyticsRoute) },
                onOpenAssistant = { navController.navigate(AssistantRoute) },
                onOpenWidgetsStudio = { navController.navigate(WidgetsRoute) }
              )
            }
          }
        }
      }
    }
  }
}
