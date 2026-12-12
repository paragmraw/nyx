package com.example.feature.widgets

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.example.core.database.dao.WidgetConfigDao
import com.example.core.designsystem.components.MeridianSectionHeader
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.designsystem.theme.MeridianMonoFont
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

@Composable
fun WidgetsFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: WidgetCatalogViewModel = hiltViewModel()
) {
  val configuredCount by viewModel.configuredWidgetCount.collectAsStateWithLifecycle()
  val context = LocalContext.current

  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    item {
      MeridianSectionHeader(
        title = "Daycraft Home Screen Widgets",
        subtitle = "All 17 Jetpack Glance widgets ready • $configuredCount customized"
      )
    }

    itemsIndexed(WidgetType.entries) { index, widgetType ->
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
            Icon(Icons.Outlined.Widgets, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column {
              Text(
                text = widgetType.name.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.titleMedium
              )
              Text(
                text = "Tap to customize Opacity (0–100%), Theme, Font & Filter",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
          }
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
              text = "#${(index + 1).toString().padStart(2, '0')}",
              style = MaterialTheme.typography.labelLarge.copy(fontFamily = MeridianMonoFont),
              color = MaterialTheme.colorScheme.primary
            )
            Icon(Icons.Outlined.Tune, contentDescription = "Configure widget", tint = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
      }
    }
  }
}
