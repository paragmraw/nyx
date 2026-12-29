package com.nyx.feature.widgets

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
        var config by remember {
          mutableStateOf(
            WidgetConfig(
              appWidgetId = appWidgetId,
              widgetType = initialType
            )
          )
        }
        val scope = rememberCoroutineScope()
        val resolved = resolveWidgetStyle(
          config,
          (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        )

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
                  .background(MaterialTheme.colorScheme.secondaryContainer)
                  .padding(20.dp)
              ) {
                Column(
                  modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(config.cornerRadiusDp.dp))
                    .background(resolved.bgColor)
                    .padding(14.dp)
                ) {
                  Text(
                    text = config.widgetType.displayName,
                    color = resolved.textColor,
                    style = MaterialTheme.typography.titleMedium
                  )
                  Spacer(Modifier.height(6.dp))
                  Text(
                    text = "Opacity ${(config.backgroundOpacity * 100).toInt()}% • ${config.fontScale.displayName} • ${config.density.displayName}",
                    color = resolved.mutedTextColor,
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
                  valueRange = 0f..1f
                )
                Text("Corner Radius: ${config.cornerRadiusDp}dp")
                Slider(
                  value = config.cornerRadiusDp.toFloat(),
                  onValueChange = { config = config.copy(cornerRadiusDp = it.toInt()) },
                  valueRange = 8f..32f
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
                  scope.launch {
                    widgetConfigRepository.upsertWidgetConfig(config)
                    widgetUpdateDispatcher.notifyDataChanged("WIDGET_${config.appWidgetId}")
                    val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    setResult(Activity.RESULT_OK, result)
                    finish()
                  }
                },
                modifier = Modifier.fillMaxWidth()
              ) {
                Text("Apply & Save Widget")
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
    Text(label, style = MaterialTheme.typography.bodyMedium)
    Switch(checked = checked, onCheckedChange = onCheckedChange)
  }
}
