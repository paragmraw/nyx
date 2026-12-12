package com.example

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.designsystem.theme.LocalMeridianColors
import com.example.core.designsystem.theme.MeridianTheme
import com.example.ui.BiometricLockGate
import com.example.ui.MeridianAppShell
import com.example.ui.MeridianAppViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

  private val pendingDeepLinkRoute = mutableStateOf<String?>(null)
  private val pendingDeepLinkAction = mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    handleDeepLinkIntent(intent)

    setContent {
      val appViewModel: MeridianAppViewModel = hiltViewModel()
      val preferences by appViewModel.preferences.collectAsStateWithLifecycle()

      MeridianTheme(
        themeMode = preferences.themeMode,
        accentPalette = preferences.accentPalette,
        useDynamicColor = preferences.useDynamicColor,
        translucentSurfaces = preferences.translucentSurfaces
      ) {
        // enableEdgeToEdge() only follows the *system* dark-mode flag. When the user picks
        // an in-app theme that disagrees with the system (e.g. Light mode on a dark device),
        // the status bar kept its light icons and became invisible on a light background.
        val isDark = LocalMeridianColors.current.isDark
        val view = LocalView.current
        SideEffect {
          val window = (view.context as? Activity)?.window ?: return@SideEffect
          WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
          }
        }

        BiometricLockGate(isLockEnabled = preferences.biometricLockEnabled) {
          MeridianAppShell(
            viewModel = appViewModel,
            deepLinkRoute = pendingDeepLinkRoute.value,
            deepLinkAction = pendingDeepLinkAction.value,
            onDeepLinkConsumed = { pendingDeepLinkRoute.value = null },
            onDeepLinkActionConsumed = { pendingDeepLinkAction.value = null }
          )
        }
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleDeepLinkIntent(intent)
  }

  private fun handleDeepLinkIntent(intent: Intent?) {
    val route = intent?.getStringExtra("daycraft_route")
    if (!route.isNullOrBlank()) {
      pendingDeepLinkRoute.value = route
    }
    // Widgets and reminder notifications both attach `daycraft_action`; nothing used to read it,
    // so every widget button and notification action was silently dropped.
    val action = intent?.getStringExtra("daycraft_action")
    if (!action.isNullOrBlank()) {
      pendingDeepLinkAction.value = action
    }
  }
}
