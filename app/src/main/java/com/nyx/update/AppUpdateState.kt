package com.nyx.update

import com.nyx.core.network.app.AppReleaseInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the updater is currently doing, rendered directly by the Settings card. */
sealed interface AppUpdateState {
  data object Idle : AppUpdateState

  data object Checking : AppUpdateState

  data class UpToDate(val currentVersionName: String) : AppUpdateState

  data class Available(val release: AppReleaseInfo) : AppUpdateState

  /** [percent] is null when the server published no size, so progress is indeterminate. */
  data class Downloading(val percent: Int?) : AppUpdateState

  data object Installing : AppUpdateState

  data class Failed(val message: String) : AppUpdateState
}

/** Outcome of the PackageInstaller session, published from the broadcast receiver. */
sealed interface InstallResult {
  data object Success : InstallResult

  data class Failure(val message: String) : InstallResult
}

/**
 * Process-wide hand-off from [UpdateInstallReceiver] to the repository.
 *
 * A BroadcastReceiver cannot hold injected dependencies, and the result of an install session
 * arrives long after the call that started it, so the two meet here.
 */
object UpdateInstallBus {
  private val _result = MutableStateFlow<InstallResult?>(null)
  val result: StateFlow<InstallResult?> = _result.asStateFlow()

  fun publish(result: InstallResult) {
    _result.value = result
  }
}
