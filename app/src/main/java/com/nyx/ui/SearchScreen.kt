package com.nyx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.components.NyxEmptyState
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.components.PriorityBadge
import com.nyx.core.domain.model.TaskItem
import com.nyx.core.domain.model.TaskPriority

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
  val focusManager = LocalFocusManager.current

  Column(
    // wrapContentWidth was a no-op here: fillMaxSize had already pinned the width, so this was
    // only paying for a modifier node.
    modifier = modifier.fillMaxSize()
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
      // Material's large shape rather than CircleShape: a circle on a singleLine field shrinks
      // into a squashed oval once the field grows to fit 200% text.
      shape = MaterialTheme.shapes.large,
      singleLine = true,
      keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
      // Search was declared as the IME action but nothing handled it, so the key did nothing.
      // Dropping focus dismisses the keyboard and hands the results back to the user.
      keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
    )

    when {
      query.isBlank() -> {
        NyxEmptyState(
          icon = Icons.Outlined.Search,
          title = "Search everything",
          subtitle = "Find any task or note by title or content. Works offline."
        )
      }

      results.isEmpty() -> {
        NyxEmptyState(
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
            NyxSurfaceCard(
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
                      maxLines = 2,
                      // maxLines without an overflow clipped the second line mid-glyph at 200%.
                      overflow = TextOverflow.Ellipsis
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
