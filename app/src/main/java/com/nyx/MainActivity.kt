package com.nyx

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.designsystem.theme.NyxTheme
import com.nyx.ui.BiometricLockGate
import com.nyx.ui.NyxAppShell
import com.nyx.ui.NyxAppViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

  private val pendingDeepLinkRoute = mutableStateOf<String?>(null)
  private val pendingDeepLinkAction = mutableStateOf<String?>(null)

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    // Extras live on the same Intent for the Activity's whole life, so applying them on every
    // recreation made rotation re-run the last deep link / widget action.
    if (savedInstanceState == null) {
      handleDeepLinkIntent(intent)
    }

    setContent {
      val appViewModel: NyxAppViewModel = hiltViewModel()
      val preferencesSnapshot by appViewModel.preferencesSnapshot.collectAsStateWithLifecycle()
      val preferences = preferencesSnapshot.preferences

      NyxTheme(
        themeMode = preferences.themeMode,
        accentPalette = preferences.accentPalette,
        useDynamicColor = preferences.useDynamicColor,
        translucentSurfaces = preferences.translucentSurfaces
      ) {
        // enableEdgeToEdge() only follows the *system* dark-mode flag. When the user picks
        // an in-app theme that disagrees with the system (e.g. Light mode on a dark device),
        // the status bar kept its light icons and became invisible on a light background.
        val isDark = LocalNyxColors.current.isDark
        val view = LocalView.current
        SideEffect {
          val window = (view.context as? Activity)?.window ?: return@SideEffect
          WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !isDark
            isAppearanceLightNavigationBars = !isDark
          }
        }

        if (!preferencesSnapshot.loaded) {
          // Hold an empty surface until DataStore has emitted, so the app lock's real setting is
          // known before anything (including the workspace) can paint.
          Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
        } else {
          BiometricLockGate(isLockEnabled = preferences.biometricLockEnabled) {
            NyxAppShell(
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
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleDeepLinkIntent(intent)
  }

  private fun handleDeepLinkIntent(intent: Intent?) {
    val route = intent?.getStringExtra("nyx_route")
    if (!route.isNullOrBlank()) {
      pendingDeepLinkRoute.value = route
    }
    // Widgets and reminder notifications both attach `nyx_action`; nothing used to read it,
    // so every widget button and notification action was silently dropped.
    val action = intent?.getStringExtra("nyx_action")
    if (!action.isNullOrBlank()) {
      pendingDeepLinkAction.value = action
    }
  }
}
