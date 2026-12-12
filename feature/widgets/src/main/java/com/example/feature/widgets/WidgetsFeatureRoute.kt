package com.example.feature.widgets

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.core.database.dao.WidgetConfigDao
import com.example.core.designsystem.components.MeridianEmptyState
import com.example.core.designsystem.components.MeridianSectionHeader
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.domain.model.WidgetGroup
import com.example.core.domain.model.WidgetType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class WidgetCatalogViewModel @Inject constructor(
  widgetConfigDao: WidgetConfigDao
) : ViewModel() {
  val configuredWidgetCount: StateFlow<Int> = widgetConfigDao.observeAllConfigs()
    .map { it.size }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
}

private fun groupIcon(group: WidgetGroup): ImageVector = when (group) {
  WidgetGroup.TASKS -> Icons.Outlined.CheckCircle
  WidgetGroup.CALENDAR -> Icons.Outlined.CalendarMonth
  WidgetGroup.HABITS -> Icons.Outlined.LocalFireDepartment
  WidgetGroup.FOCUS -> Icons.Outlined.Timer
  WidgetGroup.COUNTDOWN -> Icons.Outlined.HourglassTop
  WidgetGroup.QUICK_ACTIONS -> Icons.Outlined.Widgets
}

@Composable
fun WidgetsFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: WidgetCatalogViewModel = hiltViewModel()
) {
  val configuredCount by viewModel.configuredWidgetCount.collectAsStateWithLifecycle()
  val context = LocalContext.current

  LazyColumn(
    modifier = modifier
      .fillMaxSize()
      .wrapContentWidth(Alignment.CenterHorizontally)
      .widthIn(max = 640.dp),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    item {
      MeridianSectionHeader(
        title = "Widgets",
        subtitle = if (configuredCount == 0) {
          "Add Daycraft to your home screen"
        } else {
          "$configuredCount customised"
        }
      )
    }

    if (configuredCount == 0) {
      item {
        MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          MeridianEmptyState(
            icon = Icons.Outlined.Widgets,
            title = "Nothing added yet",
            subtitle = "Pick a widget below to see its options, then add it from your home screen."
          )
        }
      }
    }

    // Grouped by the feature each widget belongs to, so the list has structure
    // and each row carries a description of what it actually shows.
    WidgetGroup.entries.forEach { group ->
      val widgets = WidgetType.entries.filter { it.group == group }
      if (widgets.isNotEmpty()) {
        item {
          Spacer(Modifier.height(4.dp))
          Text(
            text = group.displayName,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
          )
        }
        items(widgets.size) { index ->
          val widgetType = widgets[index]
          MeridianSurfaceCard(
            modifier = Modifier
              .fillMaxWidth()
              .testTag("widget_catalog_item_${widgetType.name.lowercase()}"),
            onClick = {
              context.startActivity(
                Intent(context, WidgetConfigActivity::class.java).apply {
                  putExtra("widget_type", widgetType.name)
                }
              )
            }
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f)
              ) {
                Icon(
                  imageVector = groupIcon(group),
                  contentDescription = null,
                  tint = MaterialTheme.colorScheme.primary
                )
                Column {
                  Text(text = widgetType.displayName, style = MaterialTheme.typography.titleMedium)
                  Text(
                    text = widgetType.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                  )
                }
              }
              Icon(
                Icons.Outlined.Tune,
                contentDescription = "Customise",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
        }
      }
    }
  }
}
