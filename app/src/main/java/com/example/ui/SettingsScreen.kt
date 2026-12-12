package com.example.ui

import android.content.Context
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudUpload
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.unit.dp
import com.example.core.designsystem.components.MeridianSectionHeader
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.domain.model.AccentPalette
import com.example.core.domain.model.AppThemeMode
import com.example.core.domain.model.UserPreferences
import com.example.core.network.auth.AuthState
import com.example.core.platform.ExactAlarmPermission
import com.example.core.platform.NotificationPermission
import com.example.core.sync.CloudSyncState
import com.example.core.sync.CloudSyncStatus
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  preferences: UserPreferences,
  backupStatus: String?,
  authState: AuthState,
  cloudSyncState: CloudSyncState,
  onGoogleSignIn: (Context) -> Unit,
  onGoogleSignOut: () -> Unit,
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
  var showPinDialog by remember { mutableStateOf(false) }
  var newPinText by remember { mutableStateOf("") }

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
      MeridianSectionHeader(
        title = "Appearance",
        subtitle = "Theme, accent colour and surface style"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text(text = "Theme Mode", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        // FlowRow instead of LazyRow: four long labels overflowed the card and the last
        // chip was clipped mid-word by the rounded corner.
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
        Spacer(Modifier.height(10.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          AccentPalette.entries.forEach { palette ->
            val isSelected = !preferences.useDynamicColor && preferences.accentPalette == palette
            val swatchColor = Color(palette.primaryHex)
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
                .background(swatchColor)
                .clickable(role = Role.RadioButton) { onSelectAccent(palette) }
                .semantics {
                  contentDescription = palette.displayName
                  selected = isSelected
                }
                .testTag("accent_swatch_${palette.name.lowercase()}"),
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
          }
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
          subtitle = "Match Daycraft to your wallpaper",
          checked = preferences.useDynamicColor,
          onCheckedChange = onToggleDynamicColor,
          testTag = "toggle_dynamic_color"
        )
      }
    }

    // Notifications, Briefings & Regional
    item {
      MeridianSectionHeader(
        title = "Notifications & Security",
        subtitle = "Briefings, reminders and app lock"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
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
          title = "Biometric / PIN App Lock",
          subtitle = "Require fingerprint, device lock, or 4-digit PIN on launch",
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
        // Only meaningful while app lock is on.
        if (preferences.biometricLockEnabled) {
          Spacer(Modifier.height(8.dp))
          OutlinedButton(
            onClick = { showPinDialog = true },
            modifier = Modifier.testTag("change_pin_button")
          ) {
            Text("Change Fallback PIN")
          }
        }
      }
    }

    // Cloud authentication and offline-first sync. Backup export below remains independent.
    item {
      MeridianSectionHeader(
        title = "Cloud & Offline Sync",
        subtitle = "Google sign-in, multi-device sync and conflict preservation"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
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
            text = authState.email ?: "Signed in with Google",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.testTag("cloud_account_email")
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
              onClick = onGoogleSignOut,
              enabled = !authState.isBusy,
              modifier = Modifier.testTag("cloud_sign_out_button")
            ) { Text("Sign out") }
          }
        } else {
          Text(
            text = "Sign in to sync across devices. Signing out never deletes local Daycraft data.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(Modifier.height(10.dp))
          Button(
            onClick = { onGoogleSignIn(context) },
            enabled = !authState.isBusy && authState.configurationMessage == null,
            modifier = Modifier.testTag("cloud_google_sign_in_button")
          ) { Text(if (authState.isBusy) "Signing in…" else "Sign in with Google") }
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
      MeridianSectionHeader(
        title = "Offline Backup, Export & Import",
        subtitle = "Full JSON snapshots, CSV spreadsheets & iCal (.ics) calendars"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = {
              onExportJson { payload ->
                pendingExportPayload = payload
                jsonCreateLauncher.launch("daycraft_backup.json")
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
                csvCreateLauncher.launch("daycraft_tasks.csv")
              }
            },
            modifier = Modifier.testTag("export_csv_button")
          ) { Text("Export CSV") }
          OutlinedButton(
            onClick = {
              onExportICal { payload ->
                pendingExportPayload = payload
                icalCreateLauncher.launch("daycraft_schedule.ics")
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

  if (showPinDialog) {
    AlertDialog(
      onDismissRequest = { showPinDialog = false },
      title = { Text("Set Fallback PIN") },
      text = {
        OutlinedTextField(
          value = newPinText,
          onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) newPinText = it },
          label = { Text("Enter 4–6 digit PIN") },
          singleLine = true
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            if (newPinText.length >= 4) {
              context.getSharedPreferences("daycraft_lock", 0)
                .edit().putString("pin_code", newPinText).apply()
              newPinText = ""
              showPinDialog = false
            }
          }
        ) { Text("Save") }
      },
      dismissButton = {
        TextButton(onClick = { showPinDialog = false }) { Text("Cancel") }
      }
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
  MeridianSurfaceCard(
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
