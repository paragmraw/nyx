package com.nyx.feature.widgets

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.designsystem.theme.NyxTheme
import com.nyx.core.domain.model.SmartListType
import com.nyx.core.domain.model.WidgetConfig
import com.nyx.core.domain.model.WidgetDataSourceKind
import com.nyx.core.domain.model.WidgetDensity
import com.nyx.core.domain.model.WidgetFontScale
import com.nyx.core.domain.model.WidgetSortBy
import com.nyx.core.domain.model.WidgetThemeMode
import com.nyx.core.domain.model.WidgetType
import com.nyx.core.domain.repository.WidgetConfigRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Shared AppWidget Configuration Activity for all 17 Nyx home screen widgets.
 * Supports Theme, Background Opacity (0%-100%), Corner Radius, Font Size, Density,
 * Data Source Filtering, Completed/Overdue/Dates/Checklists toggles, and Sort Order.
 */
@AndroidEntryPoint
class WidgetConfigActivity : ComponentActivity() {

  @Inject lateinit var widgetConfigRepository: WidgetConfigRepository
  @Inject lateinit var widgetUpdateDispatcher: WidgetUpdateDispatcher

  @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    val appWidgetId = intent?.extras?.getInt(
      AppWidgetManager.EXTRA_APPWIDGET_ID,
      AppWidgetManager.INVALID_APPWIDGET_ID
    ) ?: AppWidgetManager.INVALID_APPWIDGET_ID

    // Launched without a widget id there is nothing to configure, and the old `else 1001`
    // fallback wrote a bogus config row for a widget that does not exist.
    if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
      finish()
      return
    }

    // The launcher's APPWIDGET_CONFIGURE launch carries no "widget_type" extra, so resolve the
    // type from the provider that actually owns this id. Rejecting ids that are not Nyx's also
    // stops another app from launching us with an arbitrary id and writing bogus config rows.
    val provider = AppWidgetManager.getInstance(this).getAppWidgetInfo(appWidgetId)?.provider
    if (provider == null || provider.packageName != packageName) {
      finish()
      return
    }
    val requestedTypeName = intent?.getStringExtra("widget_type")
    val initialType = runCatching { WidgetType.valueOf(requestedTypeName.orEmpty()) }.getOrNull()
      ?: widgetTypeForReceiver(provider.className)
      ?: WidgetType.TASKS_STANDARD_LIST

    setResult(Activity.RESULT_CANCELED)

    setContent {
      NyxTheme {
        // The config is a data class held in `remember`, so a rotation threw away every choice
        // made on this screen. [WidgetConfigSaver] serialises the primitive fields instead.
        var config by rememberSaveable(stateSaver = WidgetConfigSaver) {
          mutableStateOf(
            WidgetConfig(
              appWidgetId = appWidgetId,
              widgetType = initialType
            )
          )
        }
        // This re-implemented the uiMode check by hand; isSystemInDarkTheme() is the same
        // question and keeps working when the system flips at sunset.
        val systemDark = isSystemInDarkTheme()
        var saving by remember { mutableStateOf(value = false) }
        val scope = rememberCoroutineScope()
        val resolved = resolveWidgetStyle(config, systemDark)
        // The preview painted resolved.textColor straight onto resolved.bgColor, and bgColor
        // carries the user's alpha: DARK at 0% opacity put #F5F5F3 on the light
        // secondaryContainer behind it at about 1.1:1, which made the preview invisible.
        // Compositing over an opaque wallpaper sample for the widget's theme and deriving the text
        // colour from the result keeps it readable at any opacity.
        val previewWallpaper = if (resolved.isDark) Color(0xFF181816) else Color(0xFFF4F3EF)
        val previewBackground = resolved.bgColor.compositeOver(previewWallpaper)
        val previewTextColor = contentColorOn(previewBackground)
        val previewMutedColor =
          if (previewBackground.luminance() <= 0.179f) Color(0xFFA8A8A2) else Color(0xFF4C5058)

        Scaffold(
          topBar = {
            TopAppBar(title = { Text("Configure Widget") })
          }
        ) { innerPadding ->
          LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
          ) {
            // Live Transparency & Style Preview
            item {
              Box(
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(NyxRadius.hero))
                  // The wallpaper sample is now the backdrop, so the composited card below is
                  // exactly what the user will see over it.
                  .background(previewWallpaper)
                  .padding(20.dp)
              ) {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(config.cornerRadiusDp.dp))
                    .background(previewBackground)
                    .padding(14.dp)
                ) {
                  Text(
                    text = config.widgetType.displayName,
                    color = previewTextColor,
                    style = MaterialTheme.typography.titleMedium
                  )
                  Spacer(Modifier.height(6.dp))
                  Text(
                    text = "Opacity ${(config.backgroundOpacity * 100).toInt()}% • ${config.fontScale.displayName} • ${config.density.displayName}",
                    color = previewMutedColor,
                    style = MaterialTheme.typography.bodySmall
                  )
                }
              }
            }

            // Theme & Opacity
            item {
              NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text("Theme & Opacity", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  WidgetThemeMode.entries.forEach { mode ->
                    FilterChip(
                      selected = config.themeMode == mode,
                      onClick = { config = config.copy(themeMode = mode) },
                      label = { Text(mode.displayName) }
                    )
                  }
                }
                Spacer(Modifier.height(10.dp))
                Text("Background Opacity: ${(config.backgroundOpacity * 100).toInt()}%")
                Slider(
                  value = config.backgroundOpacity,
                  onValueChange = { config = config.copy(backgroundOpacity = it) },
                  valueRange = 0f..1f,
                  // A Slider announces only its value, so TalkBack read "50 percent" with no clue
                  // what it controlled.
                  modifier = Modifier.semantics { contentDescription = "Background opacity" }
                )
                Text("Corner Radius: ${config.cornerRadiusDp}dp")
                Slider(
                  value = config.cornerRadiusDp.toFloat(),
                  onValueChange = { config = config.copy(cornerRadiusDp = it.toInt()) },
                  valueRange = 8f..32f,
                  modifier = Modifier.semantics { contentDescription = "Corner radius" }
                )
              }
            }

            // Typography & Density
            item {
              NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text("Typography & Density", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  WidgetFontScale.entries.forEach { fs ->
                    FilterChip(selected = config.fontScale == fs, onClick = { config = config.copy(fontScale = fs) }, label = { Text(fs.displayName) })
                  }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                  WidgetDensity.entries.forEach { d ->
                    FilterChip(selected = config.density == d, onClick = { config = config.copy(density = d) }, label = { Text(d.displayName) })
                  }
                }
              }
            }

            // Data Filtering & Sorting
            item {
              NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Text("Data Filter & Sort", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  listOf(SmartListType.TODAY, SmartListType.INBOX, SmartListType.NEXT_7_DAYS, SmartListType.ALL).forEach { sl ->
                    FilterChip(
                      selected = config.sourceKind == WidgetDataSourceKind.SMART_LIST && config.sourceId == sl.name,
                      onClick = { config = config.copy(sourceKind = WidgetDataSourceKind.SMART_LIST, sourceId = sl.name) },
                      label = { Text(sl.displayName) }
                    )
                  }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                  WidgetSortBy.entries.forEach { s ->
                    FilterChip(selected = config.sortBy == s, onClick = { config = config.copy(sortBy = s) }, label = { Text(s.displayName) })
                  }
                }
                Spacer(Modifier.height(8.dp))
                ToggleLine("Show Completed Items", config.showCompleted) { config = config.copy(showCompleted = it) }
                ToggleLine("Show Overdue Tasks", config.showOverdue) { config = config.copy(showOverdue = it) }
                ToggleLine("Show Due Dates", config.showDates) { config = config.copy(showDates = it) }
              }
            }

            item {
              Button(
                onClick = {
                  if (saving) return@Button
                  saving = true
                  scope.launch {
                    try {
                      widgetConfigRepository.upsertWidgetConfig(config)
                      widgetUpdateDispatcher.notifyDataChanged("WIDGET_${config.appWidgetId}")
                      val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                      setResult(Activity.RESULT_OK, result)
                      finish()
                    } finally {
                      // The write is asynchronous and the activity survives a failure, so the button
                      // must not stay disabled if the save never reaches finish().
                      saving = false
                    }
                  }
                },
                // An enabled button took a second tap while the first write was still running,
                // which queued duplicate rows for the same appWidgetId.
                enabled = !saving,
                modifier = Modifier.fillMaxWidth()
              ) {
                if (saving) {
                  CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary
                  )
                  Spacer(Modifier.width(8.dp))
                }
                Text(if (saving) "Saving…" else "Apply & Save Widget")
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun ToggleLine(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    // SpaceBetween with an unweighted Text let the label measure at its full intrinsic width, so
    // at 200% it pushed the Switch off the right edge of the row. Weighting the label leaves the
    // Switch its intrinsic width and lets the label wrap instead.
    Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    Spacer(Modifier.width(12.dp))
    Switch(checked = checked, onCheckedChange = onCheckedChange)
  }
}

/**
 * Saves every field of [WidgetConfig] as a primitive so the configuration screen survives a
 * rotation. Enums are stored by name and restored with `valueOf`, so the saver stays correct even
 * if an enum is reordered.
 */
private val WidgetConfigSaver = listSaver<WidgetConfig, Any?>(
  save = { c ->
    listOf(
      c.appWidgetId, c.widgetType.name, c.themeMode.name, c.accentColorHex,
      c.backgroundOpacity, c.cornerRadiusDp, c.fontScale.name, c.density.name,
      c.sourceKind.name, c.sourceId, c.showCompleted, c.showOverdue, c.showDates,
      c.showChecklists, c.sortBy.name, c.timelineDaysCount, ArrayList(c.quickActions),
      c.updatedAtMillis
    )
  }
) { v ->
  WidgetConfig(
    appWidgetId = v[0] as Int,
    widgetType = WidgetType.valueOf(v[1] as String),
    themeMode = WidgetThemeMode.valueOf(v[2] as String),
    accentColorHex = v[3] as String,
    backgroundOpacity = v[4] as Float,
    cornerRadiusDp = v[5] as Int,
    fontScale = WidgetFontScale.valueOf(v[6] as String),
    density = WidgetDensity.valueOf(v[7] as String),
    sourceKind = WidgetDataSourceKind.valueOf(v[8] as String),
    sourceId = v[9] as String,
    showCompleted = v[10] as Boolean,
    showOverdue = v[11] as Boolean,
    showDates = v[12] as Boolean,
    showChecklists = v[13] as Boolean,
    sortBy = WidgetSortBy.valueOf(v[14] as String),
    timelineDaysCount = v[15] as Int,
    quickActions = (v[16] as? List<*>)?.filterIsInstance<String>().orEmpty(),
    updatedAtMillis = v[17] as Long
  )
}
