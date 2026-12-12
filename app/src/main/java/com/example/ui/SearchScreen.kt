package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.core.designsystem.components.MeridianEmptyState
import com.example.core.designsystem.components.MeridianSurfaceCard
import com.example.core.designsystem.components.PriorityBadge
import com.example.core.domain.model.TaskItem
import com.example.core.domain.model.TaskPriority

@Composable
fun SearchScreen(
  query: String,
  results: List<TaskItem>,
  onQueryChange: (String) -> Unit,
  onOpenTask: (String) -> Unit,
  modifier: Modifier = Modifier
) {
  // Search exists for one purpose, so focus the field on entry instead of making the user tap it.
  val focusRequester = remember { FocusRequester() }
  LaunchedEffect(Unit) { focusRequester.requestFocus() }

  Column(
    modifier = modifier
      .fillMaxSize()
      .wrapContentWidth(Alignment.CenterHorizontally)
  ) {
    OutlinedTextField(
      value = query,
      onValueChange = onQueryChange,
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 16.dp, vertical = 12.dp)
        .focusRequester(focusRequester)
        .testTag("fts_search_input"),
      placeholder = { Text("Search tasks and notes") },
      leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
      trailingIcon = {
        if (query.isNotEmpty()) {
          IconButton(onClick = { onQueryChange("") }) {
            Icon(Icons.Rounded.Close, contentDescription = "Clear search")
          }
        }
      },
      shape = CircleShape,
      singleLine = true,
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
    )

    when {
      query.isBlank() -> {
        MeridianEmptyState(
          icon = Icons.Outlined.Search,
          title = "Search everything",
          subtitle = "Find any task or note by title or content. Works offline."
        )
      }

      results.isEmpty() -> {
        MeridianEmptyState(
          icon = Icons.Outlined.Search,
          title = "No matches",
          subtitle = "Try a different word, or add it as a new task."
        )
      }

      else -> {
        LazyColumn(
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          items(results, key = { it.id }) { task ->
            MeridianSurfaceCard(
              modifier = Modifier
                .fillMaxWidth()
                .testTag("search_result_${task.id}"),
              // Was a dead end: results could be found but never opened.
              onClick = { onOpenTask(task.id) }
            ) {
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
                if (task.priority != TaskPriority.NONE) {
                  PriorityBadge(priority = task.priority)
                }
              }
            }
          }
        }
      }
    }
  }
}
