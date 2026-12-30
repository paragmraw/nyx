package com.nyx.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.os.Build
import com.nyx.BuildConfig
import com.nyx.config.RemoteConfigRepository
import com.nyx.core.network.app.AppReleaseApi
import com.nyx.core.network.app.AppReleaseDownloader
import com.nyx.core.network.app.AppReleaseInfo
import com.nyx.core.platform.InstallUnknownAppsPermission
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Checks for, downloads and installs a newer Nyx build.
 *
 * Nothing here is silent: Android requires one confirmation tap for a self-update, which is the
 * whole point of this over a manual side-load. Everything before that tap — noticing the
 * release, fetching the multi-megabyte APK, verifying its checksum, staging the install session
 * — is automatic.
 */
@Singleton
class AppUpdateRepository @Inject constructor(
  private val api: AppReleaseApi,
  private val downloader: AppReleaseDownloader,
  private val remoteConfig: RemoteConfigRepository,
  @ApplicationContext private val context: Context
) {
  private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
  val state: StateFlow<AppUpdateState> = _state.asStateFlow()

  /**
   * The release currently offered, held across download and install states so the UI keeps
   * showing its "Download & install" action instead of falling back to "Check for updates"
   * the moment the download starts.
   */
  private val _pendingRelease = MutableStateFlow<AppReleaseInfo?>(null)
  val pendingRelease: StateFlow<AppReleaseInfo?> = _pendingRelease.asStateFlow()

  private val updateDir = File(context.filesDir, UPDATES_DIR_NAME)
  private val apkFile = File(updateDir, APK_FILE_NAME)
  private val lastCheckFile = File(context.filesDir, LAST_CHECK_FILE_NAME)

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

  init {
    // Install sessions outlive the call that started them, so their outcome arrives here.
    scope.launch { UpdateInstallBus.result.collect { applyInstallResult(it) } }
  }

  /** Asks the server what is published, and reports whether it is newer than this build. */
  suspend fun checkForUpdates(): AppUpdateState {
    _state.value = AppUpdateState.Checking
    val loaded = runCatching { api.latestRelease() }
    loaded.onFailure { error ->
      val failed = AppUpdateState.Failed(
        error.message?.takeIf { it.isNotBlank() } ?: "Could not reach the update server."
      )
      _state.value = failed
      return failed
    }
    val release = loaded.getOrThrow()
    recordCheck()
    val next =
      if (release.isKnown && isNewerVersion(BuildConfig.VERSION_CODE, release.versionCode)) {
        _pendingRelease.value = release
        AppUpdateState.Available(release)
      } else {
        _pendingRelease.value = null
        AppUpdateState.UpToDate(BuildConfig.VERSION_NAME)
      }
    _state.value = next
    return next
  }

  /**
   * Throttled check, run on cold start and again whenever the app returns to the foreground.
   * Both the toggle and the interval come from `/v1/app/config`, so the cadence can be changed
   * by pushing to main with no new APK. A resume within the interval is a no-op.
   */
  suspend fun maybeCheckOnLaunch() {
    val config = remoteConfig.config.value
    if (!config.flag(FLAG_UPDATE_CHECK_ENABLED, default = true)) return
    val intervalHours =
      config.intValue(VALUE_UPDATE_CHECK_INTERVAL_HOURS, default = 24).coerceAtLeast(1)
    val sinceLastCheck = System.currentTimeMillis() - readLastCheck()
    if (sinceLastCheck in 0 until intervalHours * MILLIS_PER_HOUR) return
    checkForUpdates()
  }

  /** Downloads the pending release, verifies it, and hands it to the system installer. */
  suspend fun downloadAndInstall(): Boolean {
    val release = (_state.value as? AppUpdateState.Available)?.release ?: return false
    val url = release.downloadUrl?.takeIf { it.isNotBlank() }
    if (url == null) {
      _state.value = AppUpdateState.Failed("This release published no download URL.")
      return false
    }
    if (!InstallUnknownAppsPermission.isGranted(context)) {
      _state.value = AppUpdateState.Failed(
        "Allow installs from Nyx in system settings, then try again."
      )
      return false
    }

    runCatching {
      downloader.download(url, apkFile, release.sizeBytes) { percent ->
        _state.value = AppUpdateState.Downloading(percent)
      }
    }.onFailure { error ->
      _state.value = AppUpdateState.Failed(
        error.message?.takeIf { it.isNotBlank() } ?: "The update could not be downloaded."
      )
      return false
    }

    // A checksum is optional in the manifest, but when present it is the only thing standing
    // between a corrupted or swapped download and a signed install prompt.
    val expected = release.sha256?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
    if (expected != null && sha256Hex(apkFile) != expected) {
      apkFile.delete()
      _state.value = AppUpdateState.Failed(
        "Checksum mismatch — the downloaded APK did not match the published SHA-256."
      )
      return false
    }

    return runCatching {
      _state.value = AppUpdateState.Installing
      startInstallSession(apkFile)
      true
    }.getOrElse { error ->
      _state.value = AppUpdateState.Failed(
        error.message?.takeIf { it.isNotBlank() } ?: "The installer could not be started."
      )
      false
    }
  }

  private fun startInstallSession(file: File) {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setSize(file.length())
    val sessionId = installer.createSession(params)
    try {
      installer.openSession(sessionId).use { session ->
        session.openWrite(WRITE_NAME, 0, file.length()).use { out ->
          file.inputStream().use { input -> input.copyTo(out) }
          session.fsync(out)
        }
        session.commit(statusIntentSender(sessionId))
      }
    } catch (error: Throwable) {
      // Leaving a dangling session behind would occupy the app's install quota.
      runCatching { installer.abandonSession(sessionId) }
      throw error
    }
  }

  private fun statusIntentSender(sessionId: Int): IntentSender {
    val intent = Intent(context, UpdateInstallReceiver::class.java)
      .setAction(UpdateInstallReceiver.ACTION_INSTALL_STATUS)
    // The installer fills the result extras into this PendingIntent, which Android 12+ only
    // allows when it is explicitly mutable.
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    } else {
      PendingIntent.FLAG_UPDATE_CURRENT
    }
    return PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender
  }

  private fun applyInstallResult(result: InstallResult?) {
    when (result) {
      null -> Unit
      // Normally the process is replaced before this is observed; it only surfaces on a build
      // that installed without killing us (for example a same-version re-install).
      InstallResult.Success -> _state.value = AppUpdateState.UpToDate(BuildConfig.VERSION_NAME)
      is InstallResult.Failure -> _state.value = AppUpdateState.Failed(result.message)
    }
  }

  private fun recordCheck() {
    runCatching { lastCheckFile.writeText(System.currentTimeMillis().toString()) }
  }

  private fun readLastCheck(): Long =
    runCatching { lastCheckFile.readText().trim().toLong() }.getOrDefault(0L)

  companion object {
    const val FLAG_UPDATE_CHECK_ENABLED = "appUpdateCheckEnabled"
    const val VALUE_UPDATE_CHECK_INTERVAL_HOURS = "updateCheckIntervalHours"
    private const val WRITE_NAME = "nyx-update"
    private const val UPDATES_DIR_NAME = "updates"
    private const val APK_FILE_NAME = "nyx-update.apk"
    private const val LAST_CHECK_FILE_NAME = "update_last_check"
    private const val MILLIS_PER_HOUR = 3_600_000L
  }
}

/**
 * `publishedVersionCode` 0 is the server's "no manifest published" sentinel, and 0 is never
 * greater than an installed version, so an unknown manifest can never look like an update.
 */
internal fun isNewerVersion(installedVersionCode: Int, publishedVersionCode: Int): Boolean =
  publishedVersionCode > installedVersionCode

internal fun sha256Hex(file: File): String {
  val digest = MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input ->
    val buffer = ByteArray(64 * 1024)
    while (true) {
      val read = input.read(buffer)
      if (read <= 0) break
      digest.update(buffer, 0, read)
    }
  }
  return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}
