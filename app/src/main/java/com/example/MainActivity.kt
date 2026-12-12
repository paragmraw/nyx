package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.designsystem.theme.MeridianTheme
import com.example.ui.BiometricLockGate
import com.example.ui.MeridianAppShell
import com.example.ui.MeridianAppViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

  private val pendingDeepLinkRoute = mutableStateOf<String?>(null)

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
        BiometricLockGate(isLockEnabled = preferences.biometricLockEnabled) {
          MeridianAppShell(
            viewModel = appViewModel,
            deepLinkRoute = pendingDeepLinkRoute.value,
            onDeepLinkConsumed = { pendingDeepLinkRoute.value = null }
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
  }
}
