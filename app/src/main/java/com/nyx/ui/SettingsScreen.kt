package com.nyx.ui

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.nyx.core.designsystem.components.NyxSectionHeader
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import com.nyx.core.network.app.AppReleaseInfo
import com.nyx.core.network.auth.AuthState
import com.nyx.core.platform.ExactAlarmPermission
import com.nyx.core.platform.InstallUnknownAppsPermission
import com.nyx.core.platform.NotificationPermission
import com.nyx.update.AppUpdateState
import com.nyx.core.sync.CloudSyncState
import com.nyx.core.sync.CloudSyncStatus
import java.text.DateFormat
import java.util.Date

private enum class CloudAuthAction {
  CONTINUE,
  PAIR,
  SIGN_OUT
}

private val USERNAME_PATTERN = Regex("^[A-Za-z0-9._-]{3,32}$")

private const val MAX_BACKUP_IMPORT_CHARS = 10_000_000

/**
 * The luminance at which black and white reach the same contrast ratio (~3:1) against a fill, so
 * a glyph drawn in black above it and white below it always picks the more legible of the two.
 * A fixed [Color.White] tick only reached ~3.2:1 on Amber and all but vanished on it.
 */
private const val TICK_LUMINANCE_CROSSOVER = 0.179f

/** Reads at most [limit] characters so an oversized or hostile backup file cannot exhaust the heap. */
private fun java.io.Reader.readBounded(limit: Int): String {
  val buffer = CharArray(8_192)
  val out = StringBuilder()
  while (true) {
    val read = read(buffer)
    if (read < 0) break
    out.append(buffer, 0, read)
    if (out.length > limit) error("file is too large to import")
  }
  return out.toString()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  preferences: UserPreferences,
  backupStatus: String?,
  authState: AuthState,
  cloudSyncState: CloudSyncState,
  activePairing: PairingCreateResponse? = null,
  pairingSecondsRemaining: Long = 0L,
  pairingLookup: PairingLookupResponse? = null,
  approvedDeviceLabel: String? = null,
  passkeys: List<PasskeyCredentialSummary> = emptyList(),
  linkedDevices: List<LinkedDeviceSummary> = emptyList(),
  isLoadingDevices: Boolean = false,
  deviceManagementError: String? = null,
  appUpdateState: AppUpdateState = AppUpdateState.Idle,
  pendingAppRelease: AppReleaseInfo? = null,
  installedVersionName: String = "",
  installedVersionCode: Int = 0,
  remoteConfigVersion: Int = 0,
  onCheckForAppUpdate: () -> Unit = {},
  onDownloadAndInstallUpdate: () -> Unit = {},
  onSignInWithPasskey: () -> Unit = {},
  onRegisterWithPasskey: (String) -> Unit = {},
  onContinueWithPasskey: (String?) -> Unit = { username ->
    if (username.isNullOrBlank()) onSignInWithPasskey() else onRegisterWithPasskey(username)
  },
  onAddPasskey: () -> Unit = {},
  onStartPairing: () -> Unit = {},
  onCancelPairing: () -> Unit = {},
  onLookupPairing: (String) -> Unit = {},
  onClearPairingLookup: () -> Unit = {},
  onApprovePairing: (PairingLookupResponse) -> Unit = {},
  onLoadPasskeysAndDevices: () -> Unit = {},
  onDeletePasskey: (String) -> Unit = {},
  onRevokeDevice: (String) -> Unit = {},
  onClearAuthMessages: () -> Unit = {},
  onSignOut: () -> Unit,
  onSyncNow: () -> Unit,
  onSelectThemeMode: (AppThemeMode) -> Unit,
  onSelectAccent: (AccentPalette) -> Unit,
  onToggleDynamicColor: (Boolean) -> Unit,
  onToggleTranslucent: (Boolean) -> Unit,
  onToggleBiometricLock: (Boolean) -> Unit,
  onToggleDailyBriefings: (Boolean) -> Unit,
  onToggleQuickAddNotification: (Boolean) -> Unit,
  onExportJson: ((String) -> Unit) -> Unit,
  onExportCsv: ((String) -> Unit) -> Unit,
  onExportICal: ((String) -> Unit) -> Unit,
  onImportJson: (String) -> Unit,
  modifier: Modifier = Modifier,
  onOpenCalendar: () -> Unit = {},
  onBackupMessage: (String) -> Unit = {}
) {
  val context = LocalContext.current
  // One payload per launcher: a single shared slot let a second export overwrite the bytes of the
  // first while its file picker was still open.
  var pendingJsonPayload by remember { mutableStateOf<String?>(null) }
  var pendingCsvPayload by remember { mutableStateOf<String?>(null) }
  var pendingIcalPayload by remember { mutableStateOf<String?>(null) }
  var cloudUsername by rememberSaveable { mutableStateOf("") }
  var activeAuthAction by remember { mutableStateOf<CloudAuthAction?>(null) }
  // Saveable: these are open/closed flags for dialogs the user is mid-way through, so a rotation
  // or a process death behind the passkey sheet should not silently drop the dialog they opened.
  var showSignOutConfirm by rememberSaveable { mutableStateOf(false) }
  var showApprovePairingDialog by rememberSaveable { mutableStateOf(false) }
  var showManageDevicesDialog by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(authState.isBusy) {
    if (!authState.isBusy) activeAuthAction = null
  }

  LaunchedEffect(authState.isSignedIn) {
    if (authState.isSignedIn) {
      cloudUsername = ""
    } else {
      showSignOutConfirm = false
      showApprovePairingDialog = false
      showManageDevicesDialog = false
    }
  }

  // Briefings and the Quick-Add bar both need POST_NOTIFICATIONS, so the request can no longer be
  // hard-wired to a single toggle. Remember what to enable once the user answers.
  var pendingNotificationAction by remember { mutableStateOf<(() -> Unit)?>(null) }
  val notificationPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (granted) pendingNotificationAction?.invoke()
    pendingNotificationAction = null
  }

  fun withNotificationPermission(enabling: Boolean, action: () -> Unit) {
    if (!enabling || NotificationPermission.isGranted(context)) {
      action()
    } else {
      pendingNotificationAction = action
      notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  fun writeExport(uri: Uri?, payload: String, successMessage: String) {
    if (uri == null) {
      onBackupMessage("Export cancelled.")
      return
    }
    val outcome = runCatching {
      val stream = context.contentResolver.openOutputStream(uri)
        ?: error("could not open the selected file for writing")
      stream.use { it.write(payload.toByteArray()) }
    }
    onBackupMessage(
      outcome.fold(
        onSuccess = { successMessage },
        onFailure = { "Export failed: ${it.message ?: "unknown error"}" }
      )
    )
  }

  val jsonCreateLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("application/json")
  ) { uri ->
    val payload = pendingJsonPayload
    pendingJsonPayload = null
    if (payload != null) {
      writeExport(uri, payload, "Exported full Nyx JSON backup (${payload.length} bytes).")
    }
  }

  val csvCreateLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("text/csv")
  ) { uri ->
    val payload = pendingCsvPayload
    pendingCsvPayload = null
    if (payload != null) {
      writeExport(uri, payload, "Exported tasks CSV (${payload.lines().size} rows).")
    }
  }

  val icalCreateLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("text/calendar")
  ) { uri ->
    val payload = pendingIcalPayload
    pendingIcalPayload = null
    if (payload != null) {
      writeExport(uri, payload, "Exported iCalendar (.ics) schedule.")
    }
  }

  val jsonImportLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument()
  ) { uri ->
    if (uri != null) {
      val read = runCatching {
        val stream = context.contentResolver.openInputStream(uri)
          ?: error("could not open the selected file")
        stream.bufferedReader().use { it.readBounded(MAX_BACKUP_IMPORT_CHARS) }
      }
      read.fold(
        onSuccess = { content ->
          if (content.isBlank()) {
            onBackupMessage("Import failed: the selected file was empty.")
          } else {
            onImportJson(content)
          }
        },
        onFailure = { onBackupMessage("Import failed: ${it.message ?: "could not read the file"}") }
      )
    }
  }

  // The 640dp clamp is applied inside a centring Box rather than chained onto the list itself.
  // On the list it only worked by accident of modifier order — fillMaxSize pinned the width and
  // wrapContentWidth happened to relax the minimum again before widthIn could cap the maximum —
  // so any reordering silently disabled the clamp.
  Box(
    modifier = modifier.fillMaxSize(),
    contentAlignment = Alignment.TopCenter
  ) {
  LazyColumn(
    modifier = Modifier
      .widthIn(max = 640.dp)
      .fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
  ) {
    // Appearance & Theme
    item {
      NyxSectionHeader(
        title = "Appearance",
        subtitle = "Theme, accent colour and surface style"
      )
      Spacer(Modifier.height(10.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text(text = "Theme Mode", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        // FlowRow instead of a Row: three chips fit one line today, but at large font scales
        // or on narrow phones they need to wrap rather than be clipped by the rounded corner.
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          AppThemeMode.entries.forEach { mode ->
            FilterChip(
              selected = preferences.themeMode == mode,
              onClick = { onSelectThemeMode(mode) },
              label = { Text(mode.displayName) },
              modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
            )
          }
        }
        Spacer(Modifier.height(16.dp))
        Text(text = "Accent Palette", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(6.dp))
        Text(
          text = "Five pigments, each tuned for light and dark.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        // Five weighted columns while the names fit; a wrapping flow once they do not. Five 1f
        // columns on a 411dp phone leave ~75dp each, and at 200% the names were clipped to
        // "Amb / Sage / Crim / Garn / Cob" — but a flow at 100% reflows a row that was never
        // broken (and on a narrow viewport wraps it onto two lines). Switching only above the
        // threshold fixes the enlarged case and leaves the normal one untouched.
        val fontScale = LocalDensity.current.fontScale
        if (fontScale > 1.15f) {
          FlowRow(
            modifier = Modifier
              .fillMaxWidth()
              .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            AccentPalette.entries.forEach { palette ->
              AccentSwatch(
                palette = palette,
                selected = !preferences.useDynamicColor && preferences.accentPalette == palette,
                onClick = { onSelectAccent(palette) },
                modifier = Modifier.widthIn(min = 88.dp)
              )
            }
          }
        } else {
          // selectableGroup tells a screen reader these swatches are one single-choice set.
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            AccentPalette.entries.forEach { palette ->
              AccentSwatch(
                palette = palette,
                selected = !preferences.useDynamicColor && preferences.accentPalette == palette,
                onClick = { onSelectAccent(palette) },
                modifier = Modifier.weight(1f)
              )
            }
          }
        }
        if (preferences.useDynamicColor) {
          Spacer(Modifier.height(10.dp))
          Text(
            text = "Wallpaper colours are in use — pick a pigment to return to Nyx's own palette.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        Spacer(Modifier.height(16.dp))
        PreferenceSwitchRow(
          title = "Translucent glass surfaces",
          subtitle = "See-through cards. Turn off for the crispest text.",
          checked = preferences.translucentSurfaces,
          onCheckedChange = onToggleTranslucent,
          testTag = "toggle_translucent_surfaces"
        )
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "Use wallpaper colours",
          subtitle = "Match Nyx to your wallpaper",
          checked = preferences.useDynamicColor,
          onCheckedChange = onToggleDynamicColor,
          testTag = "toggle_dynamic_color"
        )
      }
    }

    // Notifications, Briefings & Regional
    item {
      NyxSectionHeader(
        title = "Notifications & Security",
        subtitle = "Briefings, reminders and app lock"
      )
      Spacer(Modifier.height(10.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        PreferenceSwitchRow(
          title = "Morning & Evening Briefings",
          subtitle = "A summary of your day at 8:00 AM and 9:00 PM",
          checked = preferences.morningBriefingMinutes != null,
          onCheckedChange = { wantEnable ->
            withNotificationPermission(wantEnable) { onToggleDailyBriefings(wantEnable) }
          },
          testTag = "toggle_daily_briefings"
        )
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "Persistent Quick-Add Bar",
          subtitle = "Pin a silent status-bar shortcut for instant task capture",
          checked = preferences.quickAddNotificationEnabled,
          onCheckedChange = { wantEnable ->
            withNotificationPermission(wantEnable) { onToggleQuickAddNotification(wantEnable) }
          },
          testTag = "toggle_quick_add_bar"
        )
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "Biometric App Lock",
          subtitle = "Require your fingerprint or device screen lock on launch",
          checked = preferences.biometricLockEnabled,
          onCheckedChange = onToggleBiometricLock,
          testTag = "toggle_biometric_lock"
        )
        if (!ExactAlarmPermission.isGranted(context)) {
          Spacer(Modifier.height(8.dp))
          OutlinedButton(
            onClick = {
              runCatching { context.startActivity(ExactAlarmPermission.settingsIntent(context)) }
            },
            modifier = Modifier.testTag("fix_exact_alarms_button")
          ) {
            Text("Allow exact reminder times")
          }
        }
      }
    }

    // Cloud authentication and offline-first sync. Backup export below remains independent.
    item {
      NyxSectionHeader(
        title = "Cloud & Offline Sync",
        subtitle = "Passkeys, QR device linking, multi-device sync and conflict preservation"
      )
      Spacer(Modifier.height(10.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        if (authState.configurationMessage != null) {
          Text(
            text = "Cloud setup required: ${authState.configurationMessage}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("cloud_configuration_message")
          )
          Spacer(Modifier.height(10.dp))
        }

        if (authState.isSignedIn) {
          Text(
            text = authState.username ?: "Signed in",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("cloud_account_username")
          )
          Spacer(Modifier.height(6.dp))
          Text(
            text = when (cloudSyncState.status) {
              CloudSyncStatus.IDLE -> "Local changes are stored offline and ready to sync."
              CloudSyncStatus.SYNCING -> "Syncing local and cloud changes…"
              CloudSyncStatus.SUCCESS -> "Cloud sync is up to date."
              CloudSyncStatus.OFFLINE -> "Offline. Changes will sync when a connection returns."
              CloudSyncStatus.ERROR -> "Cloud sync needs attention. Local data is safe."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("cloud_sync_status")
          )
          cloudSyncState.lastSyncAtMillis?.let { timestamp ->
            Spacer(Modifier.height(4.dp))
            Text(
              text = "Last synced ${DateFormat.getDateTimeInstance().format(Date(timestamp))}",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          if (cloudSyncState.conflicts.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text(
              text = "${cloudSyncState.conflicts.size} conflict(s) preserved for review; no losing task was discarded.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.tertiary,
              modifier = Modifier.testTag("cloud_conflict_count")
            )
          }
          Spacer(Modifier.height(12.dp))
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Button(
              onClick = onSyncNow,
              enabled = cloudSyncState.status != CloudSyncStatus.SYNCING,
              modifier = Modifier.testTag("cloud_sync_now_button")
            ) { Text("Sync now") }
            OutlinedButton(
              onClick = {
                onClearAuthMessages()
                onClearPairingLookup()
                showApprovePairingDialog = true
              },
              enabled = !authState.isBusy && authState.configurationMessage == null,
              modifier = Modifier.testTag("cloud_approve_device_button")
            ) {
              Icon(
                imageVector = Icons.Outlined.QrCode2,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(Modifier.size(6.dp))
              Text("Link a New Device")
            }
          }
          Spacer(Modifier.height(8.dp))
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            OutlinedButton(
              onClick = {
                onClearAuthMessages()
                onLoadPasskeysAndDevices()
                showManageDevicesDialog = true
              },
              enabled = !authState.isBusy && authState.configurationMessage == null,
              modifier = Modifier.testTag("cloud_manage_devices_button")
            ) {
              Icon(
                imageVector = Icons.Outlined.Devices,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(Modifier.size(6.dp))
              Text("Passkeys & Linked Devices")
            }
            TextButton(
              onClick = { showSignOutConfirm = true },
              enabled = !authState.isBusy,
              modifier = Modifier.testTag("cloud_sign_out_button")
            ) {
              Text(
                if (authState.isBusy && activeAuthAction == CloudAuthAction.SIGN_OUT) {
                  "Signing out…"
                } else {
                  "Sign out"
                }
              )
            }
          }
        } else {
          val authEnabled = !authState.isBusy && authState.configurationMessage == null
          val trimmedUsername = cloudUsername.trim()
          val usernameIsValid = USERNAME_PATTERN.matches(trimmedUsername)
          val canContinue = authEnabled && (trimmedUsername.isEmpty() || usernameIsValid)
          val showUsernameError = trimmedUsername.isNotEmpty() && !usernameIsValid

          Text(
            text = "Enter your username to sign in or create an account with a passkey — or leave it blank to sign in with a saved passkey.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(Modifier.height(12.dp))
          OutlinedTextField(
            value = cloudUsername,
            onValueChange = {
              cloudUsername = it
              if (authState.error != null) onClearAuthMessages()
            },
            label = { Text("Username (optional for saved passkey)") },
            singleLine = true,
            enabled = !authState.isBusy,
            isError = showUsernameError,
            supportingText = {
              Text(
                text = "3–32 characters: letters, numbers, ., _, or -",
                color = if (showUsernameError) {
                  MaterialTheme.colorScheme.error
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                }
              )
            },
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Ascii,
              imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(
              onDone = {
                if (canContinue) {
                  activeAuthAction = CloudAuthAction.CONTINUE
                  onClearAuthMessages()
                  onContinueWithPasskey(trimmedUsername.ifEmpty { null })
                }
              }
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("cloud_username_field")
          )
          Spacer(Modifier.height(10.dp))
          Button(
            onClick = {
              activeAuthAction = CloudAuthAction.CONTINUE
              onClearAuthMessages()
              onContinueWithPasskey(trimmedUsername.ifEmpty { null })
            },
            enabled = canContinue,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("cloud_passkey_continue_button")
          ) {
            Icon(
              imageVector = Icons.Rounded.Key,
              contentDescription = null,
              modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
              if (authState.isBusy && activeAuthAction == CloudAuthAction.CONTINUE) {
                "Continuing…"
              } else {
                "Continue with Passkey"
              }
            )
          }
          Spacer(Modifier.height(8.dp))
          OutlinedButton(
            onClick = {
              activeAuthAction = CloudAuthAction.PAIR
              onClearAuthMessages()
              onStartPairing()
            },
            enabled = authEnabled,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("cloud_link_device_button")
          ) {
            Icon(
              imageVector = Icons.Outlined.QrCode2,
              contentDescription = null,
              modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(
              if (authState.isBusy && activeAuthAction == CloudAuthAction.PAIR) {
                "Starting pairing…"
              } else {
                "Link via QR or Code"
              }
            )
          }
          Spacer(Modifier.height(6.dp))
          Text(
            text = "Already signed in on another phone or tablet? Link this device without a passkey.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
        authState.error?.let { message ->
          Spacer(Modifier.height(8.dp))
          Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("cloud_auth_error")
          )
        }
        authState.notice?.let { message ->
          Spacer(Modifier.height(8.dp))
          Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("cloud_auth_notice")
          )
        }
        cloudSyncState.error?.let { message ->
          Spacer(Modifier.height(8.dp))
          Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("cloud_sync_error")
          )
        }
      }
    }

    // Connected Calendars (Google & Outlook)
    item {
      NyxSectionHeader(
        title = "Calendars (Google & Outlook)",
        subtitle = "Unified sync, cross-provider deduplication and private ICS feeds"
      )
      Spacer(Modifier.height(10.dp))
      SettingsNavCard(
        icon = Icons.Outlined.CalendarMonth,
        title = "Manage Connected Calendars",
        subtitle = "Sync Google Calendar & Outlook, inspect merged duplicates, or add .ics links",
        testTag = "settings_calendars_card",
        onClick = onOpenCalendar
      )
    }

    // Backup, Export & Import
    item {
      NyxSectionHeader(
        title = "Offline Backup, Export & Import",
        subtitle = "Full JSON snapshots, CSV spreadsheets & iCal (.ics) calendars"
      )
      Spacer(Modifier.height(10.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = {
              onExportJson { payload ->
                pendingJsonPayload = payload
                jsonCreateLauncher.launch("nyx_backup.json")
              }
            },
            modifier = Modifier.testTag("export_json_button")
          ) {
            Icon(Icons.Rounded.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(" Export JSON")
          }
          OutlinedButton(
            onClick = {
              onExportCsv { payload ->
                pendingCsvPayload = payload
                csvCreateLauncher.launch("nyx_tasks.csv")
              }
            },
            modifier = Modifier.testTag("export_csv_button")
          ) { Text("Export CSV") }
          OutlinedButton(
            onClick = {
              onExportICal { payload ->
                pendingIcalPayload = payload
                icalCreateLauncher.launch("nyx_schedule.ics")
              }
            },
            modifier = Modifier.testTag("export_ical_button")
          ) { Text("Export iCal") }
          OutlinedButton(
            onClick = { jsonImportLauncher.launch(arrayOf("application/json", "text/plain")) },
            modifier = Modifier.testTag("import_json_button")
          ) {
            Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(" Import JSON")
          }
        }
        if (backupStatus != null) {
          Spacer(Modifier.height(10.dp))
          Text(
            text = backupStatus,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
          )
        }
      }
    }

    // App Updates
    item {
      NyxSectionHeader(
        title = "App Updates",
        subtitle = "Push to main, update from inside Nyx"
      )
      Spacer(Modifier.height(10.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        AppUpdateCard(
          state = appUpdateState,
          pendingRelease = pendingAppRelease,
          installedVersionName = installedVersionName,
          installedVersionCode = installedVersionCode,
          remoteConfigVersion = remoteConfigVersion,
          onCheckForUpdate = onCheckForAppUpdate,
          onDownloadAndInstall = onDownloadAndInstallUpdate
        )
      }
    }
  }
  }

  if (showSignOutConfirm) {
    AlertDialog(
      onDismissRequest = { showSignOutConfirm = false },
      title = { Text("Sign out of Nyx Cloud?") },
      text = {
        Text(
          "Your local tasks, habits, and notes stay on this device. You can sign back in anytime with your passkey."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showSignOutConfirm = false
            activeAuthAction = CloudAuthAction.SIGN_OUT
            onSignOut()
          },
          modifier = Modifier.testTag("cloud_sign_out_confirm_button")
        ) { Text("Sign out") }
      },
      dismissButton = {
        TextButton(
          onClick = { showSignOutConfirm = false },
          modifier = Modifier.testTag("cloud_sign_out_cancel_button")
        ) { Text("Cancel") }
      }
    )
  }

  if (activePairing != null) {
    PairingWaitDialog(
      pairing = activePairing,
      remainingSeconds = pairingSecondsRemaining,
      error = authState.error,
      onGenerateNewCode = onStartPairing,
      onCancel = onCancelPairing
    )
  }

  if (showApprovePairingDialog) {
    ApproveDevicePairingDialog(
      isBusy = authState.isBusy,
      lookupResult = pairingLookup,
      approvedDeviceLabel = approvedDeviceLabel,
      error = authState.error,
      onLookup = onLookupPairing,
      onConfirmApprove = onApprovePairing,
      onClearLookup = onClearPairingLookup,
      onClearError = onClearAuthMessages,
      onDismiss = {
        showApprovePairingDialog = false
        onClearPairingLookup()
      }
    )
  }

  if (showManageDevicesDialog) {
    PasskeysAndDevicesDialog(
      passkeys = passkeys,
      devices = linkedDevices,
      isLoading = isLoadingDevices,
      isBusy = authState.isBusy,
      error = deviceManagementError,
      onAddPasskey = onAddPasskey,
      onDeletePasskey = onDeletePasskey,
      onRevokeDevice = onRevokeDevice,
      onDismiss = { showManageDevicesDialog = false }
    )
  }

}

@Composable
private fun AppUpdateCard(
  state: AppUpdateState,
  pendingRelease: AppReleaseInfo?,
  installedVersionName: String,
  installedVersionCode: Int,
  remoteConfigVersion: Int,
  onCheckForUpdate: () -> Unit,
  onDownloadAndInstall: () -> Unit
) {
  val context = LocalContext.current
  var installAllowed by remember {
    mutableStateOf(InstallUnknownAppsPermission.isGranted(context))
  }
  // The grant is given on a system screen, so re-read it when the user comes back from it.
  LifecycleResumeEffect(Unit) {
    installAllowed = InstallUnknownAppsPermission.isGranted(context)
    onPauseOrDispose { }
  }

  val busy = state is AppUpdateState.Checking ||
    state is AppUpdateState.Downloading ||
    state is AppUpdateState.Installing

  Column(
    modifier = Modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    VersionRow("Installed build", "$installedVersionName ($installedVersionCode)")
    VersionRow("Remote config", "v$remoteConfigVersion")
    Text(
      text = appUpdateStatusLine(state),
      style = MaterialTheme.typography.bodySmall,
      color = if (state is AppUpdateState.Failed) {
        MaterialTheme.colorScheme.error
      } else {
        MaterialTheme.colorScheme.onSurfaceVariant
      },
      modifier = Modifier.testTag("app_update_status")
    )
    Spacer(Modifier.height(4.dp))
    when {
      pendingRelease != null && !installAllowed -> Button(
        onClick = {
          runCatching {
            context.startActivity(InstallUnknownAppsPermission.settingsIntent(context))
          }
        },
        modifier = Modifier.testTag("app_update_allow_installs_button")
      ) { Text("Allow installs for Nyx") }

      pendingRelease != null -> Button(
        onClick = onDownloadAndInstall,
        enabled = !busy,
        modifier = Modifier.testTag("app_update_install_button")
      ) { Text("Download & install ${pendingRelease.versionName}") }

      else -> OutlinedButton(
        onClick = onCheckForUpdate,
        enabled = !busy,
        modifier = Modifier.testTag("app_update_check_button")
      ) { Text(if (busy) "Checking…" else "Check for updates") }
    }
  }
}

@Composable
private fun VersionRow(label: String, value: String) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    // spacedBy instead of SpaceBetween: the label now takes the slack, so the two texts need a
    // declared gap instead of relying on the arrangement to keep them apart.
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      // Weighted so the version string keeps a column of its own. Unweighted, the label ate the
      // whole row at 200% and squeezed the value to roughly zero width.
      modifier = Modifier.weight(1f),
      maxLines = 2,
      overflow = TextOverflow.Ellipsis
    )
    Text(
      text = value,
      style = MaterialTheme.typography.bodyMedium,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
  }
}

private fun appUpdateStatusLine(state: AppUpdateState): String = when (state) {
  AppUpdateState.Idle -> "Not checked yet."
  AppUpdateState.Checking -> "Checking for updates…"
  is AppUpdateState.UpToDate -> "You are on the latest build."
  is AppUpdateState.Available -> "Version ${state.release.versionName} is available."
  is AppUpdateState.Downloading ->
    state.percent?.let { "Downloading… $it%" } ?: "Downloading…"
  AppUpdateState.Installing -> "Waiting for the system installer…"
  is AppUpdateState.Failed -> state.message
}

@Composable
private fun SettingsNavCard(
  icon: ImageVector,
  title: String,
  subtitle: String,
  testTag: String,
  onClick: () -> Unit
) {
  NyxSurfaceCard(
    modifier = Modifier
      .fillMaxWidth()
      .testTag(testTag),
    onClick = onClick
  ) {
    Row(
      modifier = Modifier.fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      Row(
        modifier = Modifier.weight(1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.primary
        )
        Column {
          Text(text = title, style = MaterialTheme.typography.titleMedium)
          Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      }
      Icon(
        imageVector = Icons.Rounded.ChevronRight,
        // Decorative: the card is clickable and merging, so a description here repeated the
        // title the card already announces.
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
  }
}

@Composable
private fun PreferenceSwitchRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  testTag: String,
  enabled: Boolean = true
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      // The row is the control, not the Switch: the bare Switch carried no label, so TalkBack
      // read "On, switch" with no idea which preference it belonged to. Making the whole row
      // toggleable also gives it the full card width as a touch target instead of a 48dp dot.
      .toggleable(
        value = checked,
        enabled = enabled,
        role = Role.Switch,
        onValueChange = onCheckedChange
      )
      // Merging folds the title and subtitle into the toggleable node, so the announcement is
      // "Morning & Evening Briefings, On, switch" rather than two disconnected nodes.
      .semantics(mergeDescendants = true) {}
      .testTag(testTag),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(text = title, style = MaterialTheme.typography.titleSmall)
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
      )
    }
    Switch(
      checked = checked,
      // Null: the row above already owns the click, and a second handler here would make the
      // switch a separate, unlabelled accessibility node.
      onCheckedChange = null,
      enabled = enabled
    )
  }
}

/**
 * One accent swatch: the coloured circle plus its name.
 *
 * Extracted so the plain weighted row and the wrapping flow above share exactly one definition
 * of the cell — the tag, the role, the luminance-picked tick and the merged semantics must not
 * drift between the two layouts.
 */
@Composable
private fun AccentSwatch(
  palette: AccentPalette,
  selected: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val swatchColor = Color(palette.primaryHex)
  // The whole cell is the target and carries the name: a bare coloured circle is unusable for
  // anyone who cannot separate the hues, and with the set this small the names are what make
  // it feel curated rather than like a colour wheel.
  Column(
    modifier = modifier
      .clip(MaterialTheme.shapes.small)
      .clickable(role = Role.RadioButton, onClick = onClick)
      // mergeDescendants: the name is already drawn as the label under the circle, so a
      // contentDescription on top of it announced the palette twice. Merging lets the label be
      // the announcement, with `selected` still on the node itself.
      .semantics(mergeDescendants = true) {
        this.selected = selected
      }
      .padding(vertical = 4.dp)
      .testTag("accent_swatch_${palette.name.lowercase()}"),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    Box(
      modifier = Modifier
        .size(48.dp)
        .clip(CircleShape)
        // Ring drawn as a padded background so the selected swatch stays a clean circle
        // rather than gaining a square halo.
        .then(
          if (selected) {
            Modifier.background(MaterialTheme.colorScheme.onSurface, CircleShape)
          } else {
            Modifier
          }
        )
        .padding(if (selected) 3.dp else 0.dp)
        .clip(CircleShape)
        .background(swatchColor),
      contentAlignment = Alignment.Center
    ) {
      if (selected) {
        Icon(
          imageVector = Icons.Rounded.Check,
          contentDescription = null,
          // Picked from the swatch's own luminance: black and white are equally legible at
          // ~0.179, so a dark pigment like Amber gets a black tick instead of the ~3.2:1 white
          // one that sank into it.
          tint = if (swatchColor.luminance() > TICK_LUMINANCE_CROSSOVER) {
            Color.Black
          } else {
            Color.White
          },
          modifier = Modifier.size(20.dp)
        )
      }
    }
    Spacer(Modifier.height(6.dp))
    Text(
      text = palette.displayName,
      style = MaterialTheme.typography.labelMedium,
      maxLines = 1,
      // Ellipsis rather than a hard clip: anything that still does not fit says so instead of
      // losing letters to the rounded corner.
      overflow = TextOverflow.Ellipsis,
      color = if (selected) {
        MaterialTheme.colorScheme.onSurface
      } else {
        MaterialTheme.colorScheme.onSurfaceVariant
      }
    )
  }
}
