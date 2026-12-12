package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.designsystem.components.MeridianEmptyState
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.designsystem.components.PriorityBadge
import com.example.core.domain.model.TaskItem

@Composable
fun SearchScreen(
  query: String,
  results: List<TaskItem>,
  onQueryChange: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  LazyColumn(
    modifier = modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    item {
      OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = Modifier
          .fillMaxWidth()
          .testTag("fts_search_input"),
        label = { Text("Full-text search (Room FTS4)") },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        singleLine = true
      )
    }

    if (query.isBlank()) {
      item {
        MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          MeridianEmptyState(
            icon = Icons.Outlined.Search,
            title = "Instant Offline Search",
            subtitle = "Powered by Room FTS4 virtual index across task titles and Markdown bodies."
          )
        }
      }
    } else if (results.isEmpty()) {
      item {
        MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          MeridianEmptyState(
            icon = Icons.Outlined.Search,
            title = "No matching tasks",
            subtitle = "Try another keyword or capture a new task in the Tasks tab."
          )
        }
      }
    } else {
      items(results, key = { it.id }) { task ->
        MeridianSurfaceCard(modifier = Modifier.fillMaxWidth()) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(text = task.title, style = MaterialTheme.typography.titleMedium)
              if (task.markdownBody.isNotBlank()) {
                Text(
                  text = task.markdownBody,
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 2
                )
              }
            }
            PriorityBadge(priority = task.priority)
          }
        }
      }
    }
  }
}
