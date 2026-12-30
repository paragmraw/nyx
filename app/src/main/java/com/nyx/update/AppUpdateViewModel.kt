package com.nyx.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.BuildConfig
import com.nyx.config.RemoteConfigRepository
import com.nyx.core.network.app.AppReleaseInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Deliberately separate from NyxAppViewModel: the update card only needs the Settings screen,
 * and keeping it here avoids widening the shell's view model and every test that builds it.
 */
@HiltViewModel
class AppUpdateViewModel @Inject constructor(
  private val repository: AppUpdateRepository,
  remoteConfig: RemoteConfigRepository
) : ViewModel() {

  val state: StateFlow<AppUpdateState> = repository.state

  val pendingRelease: StateFlow<AppReleaseInfo?> = repository.pendingRelease

  /** Surfaced in Settings so a remote-config push can be seen landing without a new APK. */
  val configVersion: StateFlow<Int> = remoteConfig.config
    .map { it.configVersion }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

  val currentVersionName: String = BuildConfig.VERSION_NAME
  val currentVersionCode: Int = BuildConfig.VERSION_CODE

  fun checkForUpdates() {
    viewModelScope.launch { repository.checkForUpdates() }
  }

  /**
   * Re-runs the throttled check when the app comes back to the foreground. A daily-driver app can
   * stay warm for days, so a cold-start-only check would never fire again.
   */
  fun checkIfStale() {
    viewModelScope.launch { repository.maybeCheckOnLaunch() }
  }

  fun downloadAndInstall() {
    viewModelScope.launch { repository.downloadAndInstall() }
  }
}
