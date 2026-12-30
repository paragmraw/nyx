package com.nyx.core.platform

import android.Manifest
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat

/**
 * Runtime permissions that silently disable a feature when missing.
 *
 * Both of these were declared in the manifest and then never requested, so the Focus timer ran
 * with an invisible foreground notification and reminders quietly degraded to inexact delivery.
 * Keeping the checks in one shared module stops a future caller from forgetting again.
 */
object NotificationPermission {

  /** POST_NOTIFICATIONS only exists from Android 13 (API 33). */
  fun isRequired(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

  fun isGranted(context: Context): Boolean =
    !isRequired() ||
      ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.POST_NOTIFICATIONS
      ) == PackageManager.PERMISSION_GRANTED
}

/**
 * Returns a lambda that launches the POST_NOTIFICATIONS request. On API < 33 it immediately
 * reports `true`, so callers can use it unconditionally.
 */
@Composable
fun rememberNotificationPermissionRequester(onResult: (Boolean) -> Unit): () -> Unit {
  val launcher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted -> onResult(granted) }
  return {
    if (NotificationPermission.isRequired()) {
      launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    } else {
      onResult(true)
    }
  }
}

/**
 * SCHEDULE_EXACT_ALARM is a special (non-runtime) permission. Apps targeting API 33+ start with
 * it denied and can only get it back through a system settings screen, which is why the app has
 * to send the user there explicitly.
 */
object ExactAlarmPermission {

  fun isRequired(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

  fun isGranted(context: Context): Boolean {
    if (!isRequired()) return true
    val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return false
    return alarmManager.canScheduleExactAlarms()
  }

  /** Intent that opens the system screen where the user can allow exact alarms for Nyx. */
  fun settingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
      data = Uri.parse("package:${context.packageName}")
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * REQUEST_INSTALL_PACKAGES is a special permission, not a runtime one: from Android 8 the user
 * grants it per-app through a system screen, and there is no dialog to request it with.
 *
 * The in-app updater needs it before PackageInstaller will show its confirmation prompt.
 */
object InstallUnknownAppsPermission {

  fun isRequired(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

  fun isGranted(context: Context): Boolean =
    !isRequired() || context.packageManager.canRequestPackageInstalls()

  /** Intent that opens the "Install unknown apps" screen scoped to Nyx. */
  fun settingsIntent(context: Context): Intent =
    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
      data = Uri.parse("package:${context.packageName}")
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
