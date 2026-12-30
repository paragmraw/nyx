package com.nyx.feature.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.sync.calendar.CalendarSyncProgress
import com.nyx.core.sync.calendar.CalendarSyncStage

/**
 * Live view of the background calendar sync: which stage is running, what it is working on right
 * now and how much of the run is complete. When the run finishes the same card becomes the summary
 * so the user still sees the result if the calendar screen was closed while the sync ran.
 */
@Composable
internal fun CalendarSyncProgressCard(
  progress: CalendarSyncProgress,
  onDismiss: () -> Unit,
  modifier: Modifier = Modifier
) {
  val failed = progress.stage == CalendarSyncStage.FAILED
  val containerColor = when {
    failed -> MaterialTheme.colorScheme.errorContainer
    progress.isRunning -> MaterialTheme.colorScheme.secondaryContainer
    else -> MaterialTheme.colorScheme.primaryContainer
  }
  val contentColor = when {
    failed -> MaterialTheme.colorScheme.onErrorContainer
    progress.isRunning -> MaterialTheme.colorScheme.onSecondaryContainer
    else -> MaterialTheme.colorScheme.onPrimaryContainer
  }

  Surface(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 16.dp, vertical = 4.dp)
      .testTag("calendar_sync_progress_card"),
    shape = RoundedCornerShape(NyxRadius.chip),
    color = containerColor
  ) {
    Column(
      modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        if (progress.isRunning) {
          CircularProgressIndicator(
            modifier = Modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = contentColor
          )
        } else {
          Icon(
            imageVector = if (failed) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(16.dp)
          )
        }
        Text(
          text = progress.headline,
          style = MaterialTheme.typography.titleSmall,
          color = contentColor,
          modifier = Modifier
            .weight(1f)
            .testTag("calendar_sync_progress_stage")
        )
        if (progress.isRunning) {
          Text(
            text = "${progress.percent}%",
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            modifier = Modifier
              .padding(end = 10.dp)
              .testTag("calendar_sync_progress_percent")
          )
        } else {
          IconButton(
            onClick = onDismiss,
            modifier = Modifier.testTag("calendar_sync_progress_dismiss")
          ) {
            Icon(
              Icons.Rounded.Close,
              contentDescription = "Dismiss sync status",
              tint = contentColor,
              modifier = Modifier.size(14.dp)
            )
          }
        }
      }

      if (progress.detail.isNotBlank()) {
        Text(
          text = progress.detail,
          style = MaterialTheme.typography.labelSmall,
          color = contentColor,
          modifier = Modifier
            .padding(end = 10.dp)
            .testTag("calendar_sync_progress_detail")
        )
      }

      if (progress.isRunning) {
        LinearProgressIndicator(
          progress = { progress.fraction },
          modifier = Modifier
            .fillMaxWidth()
            .padding(end = 10.dp)
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .testTag("calendar_sync_progress_bar"),
          color = contentColor,
          trackColor = contentColor.copy(alpha = 0.25f)
        )
      }
    }
  }
}
