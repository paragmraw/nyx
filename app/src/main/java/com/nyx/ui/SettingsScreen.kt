package com.nyx.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.AutoAwesome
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxSectionHeader
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import com.nyx.core.network.auth.AuthState
import com.nyx.core.platform.ExactAlarmPermission
import com.nyx.core.platform.NotificationPermission
import com.nyx.core.sync.CloudSyncState
import com.nyx.core.sync.CloudSyncStatus
import java.text.DateFormat
import java.util.Date

private enum class CloudAuthTab {
  SIGN_IN,
  CREATE_ACCOUNT
}

private enum class CloudAuthAction {
  SIGN_IN,
  REGISTER,
  PAIR,
  SIGN_OUT
}

private val USERNAME_PATTERN = Regex("^[A-Za-z0-9._-]{3,32}$")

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
  onSignInWithPasskey: () -> Unit,
  onRegisterWithPasskey: (String) -> Unit,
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
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  var pendingExportPayload by remember { mutableStateOf<String?>(null) }
  var cloudUsername by rememberSaveable { mutableStateOf("") }
  var selectedAuthTab by rememberSaveable { mutableStateOf(CloudAuthTab.SIGN_IN) }
  var activeAuthAction by remember { mutableStateOf<CloudAuthAction?>(null) }
  var showSignOutConfirm by remember { mutableStateOf(false) }
  var showApprovePairingDialog by remember { mutableStateOf(false) }
  var showManageDevicesDialog by remember { mutableStateOf(false) }

  LaunchedEffect(authState.isBusy) {
    if (!authState.isBusy) activeAuthAction = null
  }

  LaunchedEffect(authState.isSignedIn) {
    if (authState.isSignedIn) {
      cloudUsername = ""
      selectedAuthTab = CloudAuthTab.SIGN_IN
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

  val jsonCreateLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("application/json")
  ) { uri ->
    val payload = pendingExportPayload ?: return@rememberLauncherForActivityResult
    if (uri != null) {
      runCatching {
        context.contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray()) }
      }
    }
    pendingExportPayload = null
  }

  val csvCreateLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("text/csv")
  ) { uri ->
    val payload = pendingExportPayload ?: return@rememberLauncherForActivityResult
    if (uri != null) {
      runCatching {
        context.contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray()) }
      }
    }
    pendingExportPayload = null
  }

  val icalCreateLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.CreateDocument("text/calendar")
  ) { uri ->
    val payload = pendingExportPayload ?: return@rememberLauncherForActivityResult
    if (uri != null) {
      runCatching {
        context.contentResolver.openOutputStream(uri)?.use { it.write(payload.toByteArray()) }
      }
    }
    pendingExportPayload = null
  }

  val jsonImportLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.OpenDocument()
  ) { uri ->
    if (uri != null) {
      val content = runCatching {
        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
      }.getOrNull()
      if (!content.isNullOrBlank()) {
        onImportJson(content)
      }
    }
  }

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .wrapContentWidth(Alignment.CenterHorizontally)
      .widthIn(max = 640.dp),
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
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
          AccentPalette.entries.forEach { palette ->
            val isSelected = !preferences.useDynamicColor && preferences.accentPalette == palette
            val swatchColor = Color(palette.primaryHex)
            // The whole cell is the target and carries the name: a bare coloured circle is
            // unusable for anyone who cannot separate the hues, and with the set this small
            // the names are what make it feel curated rather than like a colour wheel.
            Column(
              modifier = Modifier
                .weight(1f)
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.RadioButton) { onSelectAccent(palette) }
                .semantics {
                  contentDescription = palette.displayName
                  selected = isSelected
                }
                .padding(vertical = 4.dp)
                .testTag("accent_swatch_${palette.name.lowercase()}"),
              horizontalAlignment = Alignment.CenterHorizontally
            ) {
              Box(
                modifier = Modifier
                  .size(48.dp)
                  .clip(CircleShape)
                  // Ring drawn as a padded background so the selected swatch stays a
                  // clean circle rather than gaining a square halo.
                  .then(
                    if (isSelected) {
                      Modifier.background(MaterialTheme.colorScheme.onSurface, CircleShape)
                    } else {
                      Modifier
                    }
                  )
                  .padding(if (isSelected) 3.dp else 0.dp)
                  .clip(CircleShape)
                  .background(swatchColor),
                contentAlignment = Alignment.Center
              ) {
                if (isSelected) {
                  Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp)
                  )
                }
              }
              Spacer(Modifier.height(6.dp))
              Text(
                text = palette.displayName,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                color = if (isSelected) {
                  MaterialTheme.colorScheme.onSurface
                } else {
                  MaterialTheme.colorScheme.onSurfaceVariant
                }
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
          val showUsernameError = trimmedUsername.isNotEmpty() && !usernameIsValid

          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            FilterChip(
              selected = selectedAuthTab == CloudAuthTab.SIGN_IN,
              onClick = {
                if (selectedAuthTab != CloudAuthTab.SIGN_IN) {
                  selectedAuthTab = CloudAuthTab.SIGN_IN
                  onClearAuthMessages()
                }
              },
              label = { Text("Sign in") },
              modifier = Modifier.testTag("cloud_auth_tab_sign_in")
            )
            FilterChip(
              selected = selectedAuthTab == CloudAuthTab.CREATE_ACCOUNT,
              onClick = {
                if (selectedAuthTab != CloudAuthTab.CREATE_ACCOUNT) {
                  selectedAuthTab = CloudAuthTab.CREATE_ACCOUNT
                  onClearAuthMessages()
                }
              },
              label = { Text("Create account") },
              modifier = Modifier.testTag("cloud_auth_tab_create_account")
            )
          }
          Spacer(Modifier.height(10.dp))

          if (selectedAuthTab == CloudAuthTab.SIGN_IN) {
            Text(
              text = "Sign in with a passkey saved on this device, or link from a device that's already signed in.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Button(
              onClick = {
                activeAuthAction = CloudAuthAction.SIGN_IN
                onClearAuthMessages()
                onSignInWithPasskey()
              },
              enabled = authEnabled,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("cloud_passkey_sign_in_button")
            ) {
              Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(Modifier.size(8.dp))
              Text(
                if (authState.isBusy && activeAuthAction == CloudAuthAction.SIGN_IN) {
                  "Signing in…"
                } else {
                  "Sign in with Passkey"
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
              text = "Already signed in on another phone or tablet? Link this device in seconds without typing.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          } else {
            Text(
              text = "Pick a username and save a passkey on this device. You can link more devices afterward.",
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
              label = { Text("Username") },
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
                  if (usernameIsValid && authEnabled) {
                    activeAuthAction = CloudAuthAction.REGISTER
                    onClearAuthMessages()
                    onRegisterWithPasskey(trimmedUsername)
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
                activeAuthAction = CloudAuthAction.REGISTER
                onClearAuthMessages()
                onRegisterWithPasskey(trimmedUsername)
              },
              enabled = usernameIsValid && authEnabled,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("cloud_passkey_register_button")
            ) {
              Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
              )
              Spacer(Modifier.size(8.dp))
              Text(
                if (authState.isBusy && activeAuthAction == CloudAuthAction.REGISTER) {
                  "Creating account…"
                } else {
                  "Create account with Passkey"
                }
              )
            }
          }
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
                pendingExportPayload = payload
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
                pendingExportPayload = payload
                csvCreateLauncher.launch("nyx_tasks.csv")
              }
            },
            modifier = Modifier.testTag("export_csv_button")
          ) { Text("Export CSV") }
          OutlinedButton(
            onClick = {
              onExportICal { payload ->
                pendingExportPayload = payload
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
        contentDescription = title,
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
    modifier = Modifier.fillMaxWidth(),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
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
      onCheckedChange = onCheckedChange,
      enabled = enabled,
      modifier = Modifier.testTag(testTag)
    )
  }
}
