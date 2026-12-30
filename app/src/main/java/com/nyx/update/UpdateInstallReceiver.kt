package com.nyx.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/**
 * Receives the outcome of a [PackageInstaller] session.
 *
 * The system does not install silently for a normal app: it hands back the exact confirmation
 * intent for us to launch, which is the one tap the user sees per update.
 */
class UpdateInstallReceiver : BroadcastReceiver() {

  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != ACTION_INSTALL_STATUS) return
    val status = intent.getIntExtra(
      PackageInstaller.EXTRA_STATUS,
      PackageInstaller.STATUS_FAILURE
    )
    when (status) {
      PackageInstaller.STATUS_PENDING_USER_ACTION -> launchConfirmation(context, intent)
      PackageInstaller.STATUS_SUCCESS -> UpdateInstallBus.publish(InstallResult.Success)
      else -> UpdateInstallBus.publish(
        InstallResult.Failure(
          intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            ?: "Install failed (status $status)."
        )
      )
    }
  }

  private fun launchConfirmation(context: Context, intent: Intent) {
    val confirmation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
    } else {
      @Suppress("DEPRECATION")
      intent.getParcelableExtra(Intent.EXTRA_INTENT)
    } ?: return
    confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(confirmation) }
  }

  companion object {
    const val ACTION_INSTALL_STATUS = "com.nyx.action.INSTALL_STATUS"
  }
}
