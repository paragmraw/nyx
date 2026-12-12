package com.example.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.unit.dp
import com.example.core.designsystem.components.MeridianSectionHeader
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.domain.model.AccentPalette
import com.example.core.domain.model.AppModuleTab
import com.example.core.domain.model.AppThemeMode
import com.example.core.domain.model.UserPreferences

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
  preferences: UserPreferences,
  backupStatus: String?,
  onSelectThemeMode: (AppThemeMode) -> Unit,
  onSelectAccent: (AccentPalette) -> Unit,
  onToggleDynamicColor: (Boolean) -> Unit,
  onToggleTranslucent: (Boolean) -> Unit,
  onToggleBiometricLock: (Boolean) -> Unit,
  onSelectStartOfWeek: (Int) -> Unit,
  onToggle24HourFormat: (Boolean) -> Unit,
  onToggleDailyBriefings: (Boolean) -> Unit,
  onToggleQuickAddNotification: (Boolean) -> Unit,
  onToggleTab: (AppModuleTab) -> Unit,
  onExportJson: ((String) -> Unit) -> Unit,
  onExportCsv: ((String) -> Unit) -> Unit,
  onExportICal: ((String) -> Unit) -> Unit,
  onImportJson: (String) -> Unit,
  onOpenAnalytics: () -> Unit,
  onOpenAssistant: () -> Unit,
  onOpenWidgetsStudio: () -> Unit,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  var pendingExportPayload by remember { mutableStateOf<String?>(null) }
  var showPinDialog by remember { mutableStateOf(false) }
  var newPinText by remember { mutableStateOf("") }

  val notificationPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (granted) onToggleQuickAddNotification(true)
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
      .widthIn(max = 720.dp),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
  ) {
    // Quick Access Studios
    item {
      MeridianSectionHeader(
        title = "Daycraft Power Tools",
        subtitle = "Insights, AI Assistant & 17 Home Screen Widgets"
      )
      Spacer(Modifier.height(8.dp))
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsNavCard(
          icon = Icons.Outlined.Analytics,
          title = "Productivity Insights & Analytics",
          subtitle = "Achievement score, 30-day completion chart & focus trends",
          testTag = "open_analytics_card",
          onClick = onOpenAnalytics
        )
        SettingsNavCard(
          icon = Icons.Outlined.AutoAwesome,
          title = "Productivity Assistant",
          subtitle = "Break down projects into subtasks, daily plan & transcript extractor",
          testTag = "open_assistant_card",
          onClick = onOpenAssistant
        )
        SettingsNavCard(
          icon = Icons.Outlined.Widgets,
          title = "Home Screen Widgets Suite",
          subtitle = "Preview & configure all 17 Jetpack Glance widgets",
          testTag = "open_widgets_studio_card",
          onClick = onOpenWidgetsStudio
        )
      }
    }

    // Appearance & Theme
    item {
      MeridianSectionHeader(
        title = "Appearance & Surfaces",
        subtitle = "Light, Dark, AMOLED Black, custom accents & translucent glass"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Text(text = "Theme Mode", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          items(AppThemeMode.entries) { mode ->
            FilterChip(
              selected = preferences.themeMode == mode,
              onClick = { onSelectThemeMode(mode) },
              label = { Text(mode.name.replace('_', ' ')) },
              modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
            )
          }
        }
        Spacer(Modifier.height(14.dp))
        Text(text = "Accent Palette", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          AccentPalette.entries.forEach { palette ->
            val selected = !preferences.useDynamicColor && preferences.accentPalette == palette
            val swatchColor = Color(palette.primaryHex)
            Box(
              modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(swatchColor)
                .then(
                  if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                  else Modifier
                )
                .clickable { onSelectAccent(palette) }
                .testTag("accent_swatch_${palette.name.lowercase()}"),
              contentAlignment = Alignment.Center
            ) {
              if (selected) {
                Icon(
                  imageVector = Icons.Rounded.Check,
                  contentDescription = palette.displayName,
                  tint = Color.White,
                  modifier = Modifier.size(20.dp)
                )
              }
            }
          }
        }
        Spacer(Modifier.height(16.dp))
        PreferenceSwitchRow(
          title = "Translucent Glass Surfaces",
          subtitle = "Layered translucent cards with ambient atmospheric glow",
          checked = preferences.translucentSurfaces,
          onCheckedChange = onToggleTranslucent,
          testTag = "toggle_translucent_surfaces"
        )
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "Material You Dynamic Color",
          subtitle = "Derive tones from Android wallpaper (Android 12+)",
          checked = preferences.useDynamicColor,
          onCheckedChange = onToggleDynamicColor,
          testTag = "toggle_dynamic_color"
        )
      }
    }

    // Notifications, Briefings & Regional
    item {
      MeridianSectionHeader(
        title = "Schedule, Briefings & Security",
        subtitle = "Daily summaries, status-bar quick capture & Biometric/PIN App Lock"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text("Start of Week", style = MaterialTheme.typography.titleSmall)
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
              selected = preferences.startOfWeek == 1,
              onClick = { onSelectStartOfWeek(1) },
              label = { Text("Monday") },
              modifier = Modifier.testTag("start_week_mon")
            )
            FilterChip(
              selected = preferences.startOfWeek == 7,
              onClick = { onSelectStartOfWeek(7) },
              label = { Text("Sunday") },
              modifier = Modifier.testTag("start_week_sun")
            )
          }
        }
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "24-Hour Clock",
          subtitle = "Display schedule timelines & reminders in 24h format",
          checked = preferences.use24HourFormat,
          onCheckedChange = onToggle24HourFormat,
          testTag = "toggle_24h_clock"
        )
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "Morning & Evening Briefings",
          subtitle = "Automatic WorkManager daily schedule summaries (8:00 AM / 9:00 PM)",
          checked = preferences.morningBriefingMinutes != null,
          onCheckedChange = onToggleDailyBriefings,
          testTag = "toggle_daily_briefings"
        )
        Spacer(Modifier.height(10.dp))
        PreferenceSwitchRow(
          title = "Persistent Quick-Add Bar",
          subtitle = "Pin a silent status-bar shortcut for instant task capture",
          checked = preferences.quickAddNotificationEnabled,
          onCheckedChange = { wantEnable ->
            if (wantEnable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
              notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
              onToggleQuickAddNotification(wantEnable)
            }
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
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
          onClick = { showPinDialog = true },
          modifier = Modifier.testTag("change_pin_button")
        ) {
          Text("Change Fallback PIN")
        }
      }
    }

    // Backup, Export & Import (SAF - Zero Storage Permissions)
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

    // Modular Navigation Bar
    item {
      MeridianSectionHeader(
        title = "Modular Navigation Bar",
        subtitle = "Toggle modules on or off to keep your workspace focused"
      )
      Spacer(Modifier.height(10.dp))
      MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
        AppModuleTab.entries.forEachIndexed { index, tab ->
          val enabled = tab in preferences.enabledTabs
          PreferenceSwitchRow(
            title = tab.label,
            subtitle = if (tab == AppModuleTab.TASKS) "Primary anchor module (always visible)" else "Show ${tab.label} in navigation bar",
            checked = enabled,
            enabled = tab != AppModuleTab.TASKS,
            onCheckedChange = { onToggleTab(tab) },
            testTag = "toggle_tab_${tab.name.lowercase()}"
          )
          if (index < AppModuleTab.entries.lastIndex) {
            Spacer(Modifier.height(10.dp))
          }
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
