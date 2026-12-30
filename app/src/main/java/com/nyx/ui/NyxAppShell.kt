package com.nyx.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nyx.auth.AndroidCredentialManagerPasskeyClient
import com.nyx.auth.findFragmentActivity
import com.nyx.core.designsystem.components.NyxAmbientBackground
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.designsystem.theme.NyxMotion
import com.nyx.feature.calendar.CalendarFeatureRoute
import com.nyx.feature.countdown.CountdownFeatureRoute
import com.nyx.feature.focus.FocusFeatureRoute
import com.nyx.feature.habits.HabitsFeatureRoute
import com.nyx.feature.matrix.MatrixFeatureRoute
import com.nyx.feature.tasks.TasksFeatureRoute
import com.nyx.feature.widgets.WidgetsFeatureRoute
import com.nyx.navigation.AnalyticsRoute
import com.nyx.navigation.AssistantRoute
import com.nyx.navigation.CountdownRoute
import com.nyx.navigation.FocusRoute
import com.nyx.navigation.HabitsRoute
import com.nyx.navigation.PlanRoute
import com.nyx.navigation.SearchRoute
import com.nyx.navigation.SettingsRoute
import com.nyx.navigation.WidgetsRoute
import com.nyx.update.AppUpdateViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NyxAppShell(
  viewModel: NyxAppViewModel,
  deepLinkRoute: String? = null,
  deepLinkAction: String? = null,
  onDeepLinkConsumed: () -> Unit = {},
  onDeepLinkActionConsumed: () -> Unit = {}
) {
  val preferences by viewModel.preferences.collectAsStateWithLifecycle()
  val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
  val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
  val backupStatus by viewModel.backupStatus.collectAsStateWithLifecycle()
  val authState by viewModel.authState.collectAsStateWithLifecycle()
  val cloudSyncState by viewModel.cloudSyncState.collectAsStateWithLifecycle()
  val activePairing by viewModel.activePairing.collectAsStateWithLifecycle()
  val pairingSecondsRemaining by viewModel.pairingSecondsRemaining.collectAsStateWithLifecycle()
  val pairingLookup by viewModel.pairingLookup.collectAsStateWithLifecycle()
  val approvedDeviceLabel by viewModel.approvedDeviceLabel.collectAsStateWithLifecycle()
  val passkeys by viewModel.passkeys.collectAsStateWithLifecycle()
  val linkedDevices by viewModel.linkedDevices.collectAsStateWithLifecycle()
  val isLoadingDevices by viewModel.isLoadingDevices.collectAsStateWithLifecycle()
  val deviceManagementError by viewModel.deviceManagementError.collectAsStateWithLifecycle()
  // Hoisted out of the Settings destination so the top bar can flag an available build. An
  // updater nobody notices is not much better than a manual APK: the check already runs on
  // launch, but the only place it surfaced was the Settings card.
  val appUpdateViewModel: AppUpdateViewModel = hiltViewModel()
  val appUpdateState by appUpdateViewModel.state.collectAsStateWithLifecycle()
  val pendingAppRelease by appUpdateViewModel.pendingRelease.collectAsStateWithLifecycle()
  val remoteConfigVersion by appUpdateViewModel.configVersion.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val passkeyClient = remember(context) {
    AndroidCredentialManagerPasskeyClient(context.findFragmentActivity())
  }
  val navController = rememberNavController()
  // Wired so TopAppBar can actually collapse on scroll. The bar's `scrolledContainerColor` was
  // dead configuration before this existed: with no scroll connection the bar never entered its
  // scrolled state, so the colour set for it never applied.
  val appBarScrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()
  val backStackEntry by navController.currentBackStackEntryAsState()
  val currentDestination = backStackEntry?.destination

  var showOverflowMenu by remember { mutableStateOf(false) }
  var planView by rememberSaveable { mutableStateOf(PlanView.TASKS) }
  // Set when a search result is tapped so the task can open once the list is on screen.
  var pendingOpenTaskId by rememberSaveable { mutableStateOf<String?>(null) }
  // Set by a widget / notification action (QUICK_ADD, VOICE_ADD) once we reach the task list.
  var pendingTaskAction by rememberSaveable { mutableStateOf<String?>(null) }
  var focusAutoStart by rememberSaveable { mutableStateOf(false) }

  val onPrimaryTab = primaryTabs.any { currentDestination?.hasRoute(it.route::class) == true }
  val isSecondaryScreen = !onPrimaryTab

  val screenTitle = when {
    currentDestination?.hasRoute(PlanRoute::class) == true -> planView.label
    currentDestination?.hasRoute(FocusRoute::class) == true -> "Focus"
    currentDestination?.hasRoute(HabitsRoute::class) == true -> "Habits"
    currentDestination?.hasRoute(SearchRoute::class) == true -> "Search"
    currentDestination?.hasRoute(CountdownRoute::class) == true -> "Countdowns"
    currentDestination?.hasRoute(WidgetsRoute::class) == true -> "Widgets"
    currentDestination?.hasRoute(AnalyticsRoute::class) == true -> "Insights"
    currentDestination?.hasRoute(AssistantRoute::class) == true -> "Nyx AI"
    currentDestination?.hasRoute(SettingsRoute::class) == true -> "Settings"
    else -> "Nyx"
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

  /**
   * Push a secondary destination without stacking duplicates.
   *
   * The toolbar Search action and the overflow menu used to call navigate() unconditionally, so
   * tapping Search while already on Search pushed a second Search entry and Back appeared to do
   * nothing. Bail out when the destination is already the current one, and keep launchSingleTop
   * as a second line of defence for rapid double taps.
   */
  fun navigateTo(route: Any) {
    if (currentDestination?.hasRoute(route::class) == true) return
    navController.navigate(route) { launchSingleTop = true }
  }

  fun openTaskFromSearch(taskId: String) {
    pendingOpenTaskId = taskId
    planView = PlanView.TASKS
    navController.navigate(PlanRoute) {
      popUpTo(navController.graph.findStartDestination().id) { saveState = true }
      launchSingleTop = true
      restoreState = true
    }
  }

  LaunchedEffect(deepLinkRoute) {
    if (deepLinkRoute != null) {
      when (deepLinkRoute.uppercase()) {
        "TASKS" -> { planView = PlanView.TASKS; navigateToTab(PlanRoute) }
        "CALENDAR" -> { planView = PlanView.CALENDAR; navigateToTab(PlanRoute) }
        "MATRIX" -> { planView = PlanView.MATRIX; navigateToTab(PlanRoute) }
        "FOCUS" -> navigateToTab(FocusRoute)
        "HABITS" -> navigateToTab(HabitsRoute)
        "COUNTDOWN" -> navigateTo(CountdownRoute)
        "SEARCH" -> navigateTo(SearchRoute)
        "WIDGETS" -> navigateTo(WidgetsRoute)
        "ANALYTICS" -> navigateTo(AnalyticsRoute)
        "ASSISTANT" -> navigateToTab(AssistantRoute)
        "SETTINGS" -> navigateTo(SettingsRoute)
      }
      onDeepLinkConsumed()
    }
  }

  LaunchedEffect(deepLinkAction) {
    when (deepLinkAction?.uppercase()) {
      "QUICK_ADD", "VOICE_ADD" -> {
        pendingTaskAction = deepLinkAction.uppercase()
        planView = PlanView.TASKS
        navigateToTab(PlanRoute)
      }
      "START_FOCUS" -> {
        focusAutoStart = true
        navigateToTab(FocusRoute)
      }
    }
    if (deepLinkAction != null) onDeepLinkActionConsumed()
  }

  // The launch check only fires on a cold start, and a daily-driver app can stay warm for days.
  // Re-running the same throttled check on resume is what lets an available build surface
  // without the process ever restarting. Inside the interval it is a no-op.
  LifecycleResumeEffect(Unit) {
    appUpdateViewModel.checkIfStale()
    onPauseOrDispose { }
  }

  NyxAmbientBackground(modifier = Modifier.fillMaxSize()) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
      val useNavigationRail = maxWidth >= 600.dp

      Scaffold(
        modifier = Modifier
          .fillMaxSize()
          .nestedScroll(appBarScrollBehavior.nestedScrollConnection),
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
          TopAppBar(
            title = {
              Text(
                text = screenTitle,
                style = MaterialTheme.typography.headlineSmall,
                // headlineSmall is 19sp → 38sp at 200% inside Material's fixed 64dp app bar, so
                // the title clipped vertically. One ellipsised line keeps the bar a bar.
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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
                    contentDescription = "Back"
                  )
                }
              }
            },
            actions = {
              IconButton(
                onClick = { navigateTo(SearchRoute) },
                modifier = Modifier.testTag("topbar_search_button")
              ) {
                Icon(Icons.Outlined.Search, contentDescription = "Search")
              }
              // One overflow instead of four unlabeled icons. Available on every
              // screen, so navigation never disappears on secondary destinations.
              IconButton(
                onClick = { showOverflowMenu = true },
                modifier = Modifier.testTag("topbar_overflow_button")
              ) {
                BadgedBox(
                  badge = {
                    if (pendingAppRelease != null) {
                      Badge(modifier = Modifier.testTag("update_available_badge"))
                    }
                  }
                ) {
                  Icon(
                    Icons.Rounded.MoreVert,
                    // The badge is a shape, so the state has to be in the label for TalkBack.
                    contentDescription =
                      if (pendingAppRelease != null) "More, update available" else "More"
                  )
                }
              }
              DropdownMenu(
                expanded = showOverflowMenu,
                onDismissRequest = { showOverflowMenu = false }
              ) {
                overflowEntries.forEach { entry ->
                  DropdownMenuItem(
                    text = { Text(entry.label) },
                    leadingIcon = { Icon(entry.icon, contentDescription = null) },
                    trailingIcon = {
                      if (entry.route == SettingsRoute && pendingAppRelease != null) {
                        Badge(modifier = Modifier.testTag("update_available_menu_badge"))
                      }
                    },
                    onClick = {
                      showOverflowMenu = false
                      navigateTo(entry.route)
                    },
                    modifier = Modifier.testTag(entry.testTag)
                  )
                }
              }
            },
            scrollBehavior = appBarScrollBehavior,
            colors = TopAppBarDefaults.topAppBarColors(
              // Was fully transparent with a scrolledContainerColor that never applied
              // (no scrollBehavior was wired), so titles sat on scrolling content. The 10% of
              // content that still bled through at alpha 0.90 was only wanted in glass mode.
              containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(
                alpha = if (LocalNyxColors.current.isTranslucentEnabled) 0.90f else 1f
              ),
              scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
          )
        },
        bottomBar = {
          if (!useNavigationRail && !isSecondaryScreen) {
            NavigationBar(
              containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.94f)
            ) {
              primaryTabs.forEach { meta ->
                val selected = currentDestination?.hasRoute(meta.route::class) == true
                NavigationBarItem(
                  selected = selected,
                  onClick = { navigateToTab(meta.route) },
                  icon = {
                    Icon(
                      imageVector = if (selected) meta.selectedIcon else meta.unselectedIcon,
                      // The label below already announces the name. Setting a
                      // contentDescription here made TalkBack say "Tasks, Tasks".
                      contentDescription = null
                    )
                  },
                  label = { Text(meta.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  modifier = Modifier.testTag(meta.testTag)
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
            // innerPadding already contains the bottom bar; consuming it makes the imePadding()
            // below apply only the part of the keyboard the bar does not already cover. Without
            // this the keyboard sat on top of the composer: a Scaffold with a bottomBar derives
            // innerPadding.bottom from the bar and drops the IME portion of safeDrawing.
            .consumeWindowInsets(innerPadding)
            .imePadding()
        ) {
          // The 600dp breakpoint used to swap bar for rail as an instant cut, which is jarring on a
          // foldable where the switch happens mid-interaction. Sliding the rail in keeps the
          // spatial model: it comes from, and returns to, the leading edge.
          AnimatedVisibility(
            visible = useNavigationRail && !isSecondaryScreen,
            enter = slideInHorizontally(animationSpec = NyxMotion.screenIn()) { -it } +
              fadeIn(NyxMotion.screenIn()),
            exit = slideOutHorizontally(animationSpec = NyxMotion.screenOut()) { -it } +
              fadeOut(NyxMotion.screenOut())
          ) {
            NavigationRail(
              containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.9f)
            ) {
              primaryTabs.forEach { meta ->
                val selected = currentDestination?.hasRoute(meta.route::class) == true
                NavigationRailItem(
                  selected = selected,
                  onClick = { navigateToTab(meta.route) },
                  icon = {
                    Icon(
                      imageVector = if (selected) meta.selectedIcon else meta.unselectedIcon,
                      contentDescription = null
                    )
                  },
                  label = { Text(meta.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                  modifier = Modifier.testTag(meta.testTag.replace("bottom_tab", "rail_tab"))
                )
              }
            }
          }

          NavHost(
            navController = navController,
            startDestination = AssistantRoute,
            modifier = Modifier.weight(1f),
            // Replaces Navigation's stock 700ms cross-fade. Tab switches slide laterally in tab
            // order; secondary screens scale in on top. See NyxNavTransitions.
            enterTransition = NyxNavTransitions.enter,
            exitTransition = NyxNavTransitions.exit,
            popEnterTransition = NyxNavTransitions.popEnter,
            popExitTransition = NyxNavTransitions.popExit
          ) {
            composable<PlanRoute> {
              PlanScreen(
                selectedView = planView,
                onSelectView = { planView = it },
                pendingOpenTaskId = pendingOpenTaskId,
                onPendingTaskHandled = { pendingOpenTaskId = null },
                onLaunchFocusForTask = { taskId ->
                  viewModel.launchFocusForTask(taskId)
                  navigateToTab(FocusRoute)
                },
                pendingAction = pendingTaskAction,
                onPendingActionHandled = { pendingTaskAction = null }
              )
            }
            composable<FocusRoute> {
              FocusFeatureRoute(
                startOnOpen = focusAutoStart,
                onStartHandled = { focusAutoStart = false }
              )
            }
            composable<HabitsRoute> { HabitsFeatureRoute() }
            composable<CountdownRoute> { CountdownFeatureRoute() }
            composable<SearchRoute> {
              SearchScreen(
                query = searchQuery,
                results = searchResults,
                onQueryChange = viewModel::updateSearchQuery,
                onOpenTask = { taskId -> openTaskFromSearch(taskId) }
              )
            }
            composable<WidgetsRoute> { WidgetsFeatureRoute() }
            composable<AnalyticsRoute> { AnalyticsScreen() }
            composable<AssistantRoute> {
              AssistantScreen(
                onQuickAddTask = {
                  pendingTaskAction = "QUICK_ADD"
                  planView = PlanView.TASKS
                  navigateToTab(PlanRoute)
                },
                onNavigateToPlan = { view ->
                  planView = view
                  navigateToTab(PlanRoute)
                },
                onNavigateToFocus = { autoStart ->
                  focusAutoStart = autoStart
                  navigateToTab(FocusRoute)
                },
                onNavigateToHabits = { navigateToTab(HabitsRoute) },
                onNavigateToCountdown = { navigateTo(CountdownRoute) },
                onNavigateToAnalytics = { navigateTo(AnalyticsRoute) },
                onNavigateToSearch = { query ->
                  if (!query.isNullOrBlank()) viewModel.updateSearchQuery(query)
                  navigateTo(SearchRoute)
                },
                onNavigateToWidgets = { navigateTo(WidgetsRoute) },
                onOpenSettings = { navigateTo(SettingsRoute) }
              )
            }
            composable<SettingsRoute> {
              SettingsScreen(
                preferences = preferences,
                backupStatus = backupStatus,
                authState = authState,
                cloudSyncState = cloudSyncState,
                activePairing = activePairing,
                pairingSecondsRemaining = pairingSecondsRemaining,
                pairingLookup = pairingLookup,
                approvedDeviceLabel = approvedDeviceLabel,
                passkeys = passkeys,
                linkedDevices = linkedDevices,
                isLoadingDevices = isLoadingDevices,
                deviceManagementError = deviceManagementError,
                appUpdateState = appUpdateState,
                pendingAppRelease = pendingAppRelease,
                installedVersionName = appUpdateViewModel.currentVersionName,
                installedVersionCode = appUpdateViewModel.currentVersionCode,
                remoteConfigVersion = remoteConfigVersion,
                onCheckForAppUpdate = appUpdateViewModel::checkForUpdates,
                onDownloadAndInstallUpdate = appUpdateViewModel::downloadAndInstall,
                onContinueWithPasskey = { username ->
                  viewModel.continueWithPasskey(passkeyClient, username)
                },
                onSignInWithPasskey = { viewModel.signInWithPasskey(passkeyClient) },
                onRegisterWithPasskey = { username ->
                  viewModel.registerWithPasskey(passkeyClient, username)
                },
                onAddPasskey = { viewModel.addPasskeyToCurrentDevice(passkeyClient) },
                onStartPairing = viewModel::startDevicePairing,
                onCancelPairing = viewModel::cancelDevicePairing,
                onLookupPairing = viewModel::lookupPairingCode,
                onClearPairingLookup = viewModel::clearPairingLookup,
                onApprovePairing = viewModel::approveDevicePairing,
                onLoadPasskeysAndDevices = viewModel::loadPasskeysAndDevices,
                onDeletePasskey = viewModel::deletePasskey,
                onRevokeDevice = viewModel::revokeDevice,
                onClearAuthMessages = viewModel::clearAuthMessages,
                onSignOut = viewModel::signOutOfCloud,
                onSyncNow = viewModel::syncCloudNow,
                onSelectThemeMode = viewModel::setThemeMode,
                onSelectAccent = viewModel::setAccentPalette,
                onToggleDynamicColor = viewModel::setUseDynamicColor,
                onToggleTranslucent = viewModel::setTranslucentSurfaces,
                onToggleBiometricLock = viewModel::setBiometricLock,
                onToggleDailyBriefings = viewModel::setDailyBriefingsEnabled,
                onToggleQuickAddNotification = viewModel::setQuickAddNotification,
                onExportJson = viewModel::exportBackupJson,
                onExportCsv = viewModel::exportBackupCsv,
                onExportICal = viewModel::exportBackupICal,
                onImportJson = viewModel::importBackupJson,
                onBackupMessage = viewModel::reportBackupStatus,
                onOpenCalendar = {
                  planView = PlanView.CALENDAR
                  navigateToTab(PlanRoute)
                }
              )
            }
          }
        }
      }
    }
  }
}


