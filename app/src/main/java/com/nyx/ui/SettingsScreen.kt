package com.nyx.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxSectionHeader
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.domain.model.AccentPalette
import com.nyx.core.domain.model.AppThemeMode
import com.nyx.core.domain.model.OllamaSettingsSummary
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.network.auth.AuthState
import com.nyx.core.platform.ExactAlarmPermission
import com.nyx.core.platform.NotificationPermission
import com.nyx.core.sync.CloudSyncState
import com.nyx.core.sync.CloudSyncStatus
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  preferences: UserPreferences,
  backupStatus: String?,
  authState: AuthState,
  recoveryCode: String?,
  cloudSyncState: CloudSyncState,
  onSignIn: (String, String) -> Unit,
  onRegister: (String, String) -> Unit,
  onSignOut: () -> Unit,
  onRecoverPassword: (String, String, String) -> Unit,
  onChangePassword: (String, String) -> Unit,
  onReissueRecoveryCode: () -> Unit,
  onRecoveryCodeDismissed: () -> Unit,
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
  ollamaSettings: OllamaSettingsSummary = OllamaSettingsSummary(),
  ollamaStatus: String? = null,
  onSaveOllamaSettings: (apiKey: String?, baseUrl: String, model: String) -> Unit = { _, _, _ -> },
  onClearOllamaApiKey: () -> Unit = {},
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  var pendingExportPayload by remember { mutableStateOf<String?>(null) }
  var cloudUsername by rememberSaveable { mutableStateOf("") }
  // Deliberately not rememberSaveable: a password must never be written to saved instance state.
  var cloudPassword by remember { mutableStateOf("") }
  // Deliberately not rememberSaveable: API keys must never be written to saved instance state.
  var ollamaApiKey by remember { mutableStateOf("") }
  var ollamaBaseUrl by remember(ollamaSettings.baseUrl) { mutableStateOf(ollamaSettings.baseUrl) }
  var ollamaModel by remember(ollamaSettings.model) { mutableStateOf(ollamaSettings.model) }
  var showRecoverDialog by remember { mutableStateOf(false) }
  var showChangePasswordDialog by remember { mutableStateOf(false) }
  var recoverUsername by rememberSaveable { mutableStateOf("") }
  var recoverCode by remember { mutableStateOf("") }
  var recoverNewPassword by remember { mutableStateOf("") }
  var currentPasswordInput by remember { mutableStateOf("") }
  var newPasswordInput by remember { mutableStateOf("") }

  // Clear the fields once a session exists so signing out later does not reveal the old password.
  LaunchedEffect(authState.isSignedIn) {
    if (authState.isSignedIn) {
      cloudUsername = ""
      cloudPassword = ""
      recoverCode = ""
      recoverNewPassword = ""
      currentPasswordInput = ""
      newPasswordInput = ""
      showRecoverDialog = false
      showChangePasswordDialog = false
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
        subtitle = "Username sign-in, multi-device sync and conflict preservation"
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
              onClick = onSignOut,
              enabled = !authState.isBusy,
              modifier = Modifier.testTag("cloud_sign_out_button")
            ) { Text("Sign out") }
          }
          Spacer(Modifier.height(4.dp))
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            TextButton(
              onClick = { showChangePasswordDialog = true },
              enabled = !authState.isBusy,
              modifier = Modifier.testTag("cloud_change_password_button")
            ) { Text("Change password") }
            TextButton(
              onClick = onReissueRecoveryCode,
              enabled = !authState.isBusy,
              modifier = Modifier.testTag("cloud_recovery_code_button")
            ) { Text("Recovery code") }
          }
        } else {
          Text(
            text = "Sign in to sync across devices, or create a new account. " +
              "Signing out never deletes local Nyx data.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(Modifier.height(10.dp))
          val credentialsReady = cloudUsername.isNotBlank() && cloudPassword.isNotEmpty()
          val credentialsEnabled = !authState.isBusy && authState.configurationMessage == null
          OutlinedTextField(
            value = cloudUsername,
            onValueChange = { cloudUsername = it },
            label = { Text("Username") },
            singleLine = true,
            enabled = !authState.isBusy,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Ascii,
              imeAction = ImeAction.Next
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("cloud_username_field")
          )
          Spacer(Modifier.height(8.dp))
          OutlinedTextField(
            value = cloudPassword,
            onValueChange = { cloudPassword = it },
            label = { Text("Password") },
            singleLine = true,
            enabled = !authState.isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Password,
              imeAction = ImeAction.Done
            ),
            // Submitting from the keyboard mirrors the Sign in button.
            keyboardActions = KeyboardActions(
              onDone = {
                if (credentialsReady && credentialsEnabled) onSignIn(cloudUsername, cloudPassword)
              }
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("cloud_password_field")
          )
          Spacer(Modifier.height(12.dp))
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Button(
              onClick = { onSignIn(cloudUsername, cloudPassword) },
              enabled = credentialsReady && credentialsEnabled,
              modifier = Modifier.testTag("cloud_sign_in_button")
            ) { Text(if (authState.isBusy) "Signing in…" else "Sign in") }
            OutlinedButton(
              onClick = { onRegister(cloudUsername, cloudPassword) },
              enabled = credentialsReady && credentialsEnabled,
              modifier = Modifier.testTag("cloud_register_button")
            ) { Text("Create account") }
          }
          TextButton(
            onClick = {
              recoverUsername = cloudUsername
              showRecoverDialog = true
            },
            enabled = !authState.isBusy && authState.configurationMessage == null,
            modifier = Modifier.testTag("cloud_forgot_password_button")
          ) { Text("Forgot password?") }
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

    // AI Assistant (Ollama)
    item {
      NyxSectionHeader(
        title = "AI Assistant (Ollama)",
        subtitle = "Configure direct Ollama API access for Hermes planning"
      )
      Spacer(Modifier.height(10.dp))
      NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text(
          text = if (ollamaSettings.hasApiKey) {
            "API key saved: ${ollamaSettings.maskedKey}"
          } else {
            "Not configured — using offline mode"
          },
          style = MaterialTheme.typography.titleSmall,
          color = if (ollamaSettings.hasApiKey) {
            MaterialTheme.colorScheme.primary
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          },
          modifier = Modifier.testTag("ollama_connection_status")
        )
        Spacer(Modifier.height(6.dp))
        Text(
          text = "Your API key is stored in encrypted device storage and is never persisted in UI saved state. Leave the key field blank to keep the existing key when updating model or URL.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
          value = ollamaApiKey,
          onValueChange = { ollamaApiKey = it },
          label = { Text("Ollama API Key") },
          placeholder = {
            Text(if (ollamaSettings.hasApiKey) "Enter new key to replace" else "Paste your Ollama API key")
          },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Next
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("ollama_api_key_field")
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
          value = ollamaModel,
          onValueChange = { ollamaModel = it },
          label = { Text("Model") },
          placeholder = { Text(OllamaSettingsSummary.DEFAULT_OLLAMA_MODEL) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Next
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("ollama_model_field")
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
          value = ollamaBaseUrl,
          onValueChange = { ollamaBaseUrl = it },
          label = { Text("Base URL") },
          placeholder = { Text(OllamaSettingsSummary.DEFAULT_OLLAMA_BASE_URL) },
          singleLine = true,
          keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("ollama_base_url_field")
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = {
              val keyToSave = ollamaApiKey.trim().takeIf { it.isNotEmpty() }
              onSaveOllamaSettings(keyToSave, ollamaBaseUrl, ollamaModel)
              ollamaApiKey = ""
            },
            modifier = Modifier.testTag("ollama_save_settings_button")
          ) { Text("Save Settings") }
          OutlinedButton(
            onClick = {
              ollamaApiKey = ""
              onClearOllamaApiKey()
            },
            enabled = ollamaSettings.hasApiKey,
            modifier = Modifier.testTag("ollama_clear_key_button")
          ) { Text("Clear Key") }
        }
        if (ollamaStatus != null) {
          Spacer(Modifier.height(8.dp))
          Text(
            text = ollamaStatus,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag("ollama_settings_status")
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

  // Shown once after registration, a recovery, or an explicit re-issue. It is the only copy: the
  // backend stores a hash, so a dismissed dialog cannot be reopened.
  if (recoveryCode != null) {
    AlertDialog(
      onDismissRequest = onRecoveryCodeDismissed,
      title = { Text("Save your recovery code") },
      text = {
        Column {
          SelectionContainer {
            Text(
              text = recoveryCode,
              style = MaterialTheme.typography.titleMedium,
              modifier = Modifier.testTag("recovery_code_value")
            )
          }
          Spacer(Modifier.height(12.dp))
          Text(
            text = "This is the only way to reset a forgotten password: Nyx has no email recovery. " +
              "It is shown once and replaces any earlier code.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
        }
      },
      confirmButton = {
        TextButton(
          onClick = onRecoveryCodeDismissed,
          modifier = Modifier.testTag("recovery_code_dismiss")
        ) { Text("I've saved it") }
      }
    )
  }

  if (showRecoverDialog) {
    AlertDialog(
      onDismissRequest = { showRecoverDialog = false },
      title = { Text("Reset password") },
      text = {
        Column {
          Text(
            text = "Enter your recovery code to set a new password. Every device is signed out.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(Modifier.height(12.dp))
          OutlinedTextField(
            value = recoverUsername,
            onValueChange = { recoverUsername = it },
            label = { Text("Username") },
            singleLine = true,
            enabled = !authState.isBusy,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("recover_username_field")
          )
          Spacer(Modifier.height(8.dp))
          OutlinedTextField(
            value = recoverCode,
            onValueChange = { recoverCode = it },
            label = { Text("Recovery code") },
            singleLine = true,
            enabled = !authState.isBusy,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Ascii,
              imeAction = ImeAction.Next
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("recover_code_field")
          )
          Spacer(Modifier.height(8.dp))
          OutlinedTextField(
            value = recoverNewPassword,
            onValueChange = { recoverNewPassword = it },
            label = { Text("New password") },
            singleLine = true,
            enabled = !authState.isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("recover_new_password_field")
          )
        }
      },
      confirmButton = {
        TextButton(
          onClick = { onRecoverPassword(recoverUsername, recoverCode, recoverNewPassword) },
          enabled = !authState.isBusy && recoverCode.isNotBlank() && recoverNewPassword.isNotEmpty(),
          modifier = Modifier.testTag("recover_submit_button")
        ) { Text("Reset password") }
      },
      dismissButton = {
        TextButton(onClick = { showRecoverDialog = false }) { Text("Cancel") }
      }
    )
  }

  if (showChangePasswordDialog) {
    AlertDialog(
      onDismissRequest = { showChangePasswordDialog = false },
      title = { Text("Change password") },
      text = {
        Column {
          Text(
            text = "Every device, including this one, will need the new password.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(Modifier.height(12.dp))
          OutlinedTextField(
            value = currentPasswordInput,
            onValueChange = { currentPasswordInput = it },
            label = { Text("Current password") },
            singleLine = true,
            enabled = !authState.isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("current_password_field")
          )
          Spacer(Modifier.height(8.dp))
          OutlinedTextField(
            value = newPasswordInput,
            onValueChange = { newPasswordInput = it },
            label = { Text("New password") },
            singleLine = true,
            enabled = !authState.isBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("new_password_field")
          )
        }
      },
      confirmButton = {
        TextButton(
          onClick = { onChangePassword(currentPasswordInput, newPasswordInput) },
          enabled = !authState.isBusy &&
            currentPasswordInput.isNotEmpty() &&
            newPasswordInput.isNotEmpty(),
          modifier = Modifier.testTag("change_password_submit_button")
        ) { Text("Change password") }
      },
      dismissButton = {
        TextButton(onClick = { showChangePasswordDialog = false }) { Text("Cancel") }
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
