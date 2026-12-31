package com.nyx.feature.calendar

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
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
  modifier: Modifier = Modifier,
  onCancel: (() -> Unit)? = null,
  onRetry: (() -> Unit)? = null
) {
  // One right gutter for the card's text and bar; see the Column comment below.
  val endGutter = 16.dp
  val failed = progress.stage == CalendarSyncStage.FAILED
  val hasWarnings = progress.hasWarnings
  val showIssues = !progress.isRunning && (failed || hasWarnings)
  val showRetryRow = showIssues && onRetry != null
  val containerColor = when {
    failed -> MaterialTheme.colorScheme.errorContainer
    hasWarnings -> MaterialTheme.colorScheme.tertiaryContainer
    progress.isRunning -> MaterialTheme.colorScheme.secondaryContainer
    else -> MaterialTheme.colorScheme.primaryContainer
  }
  val contentColor = when {
    failed -> MaterialTheme.colorScheme.onErrorContainer
    hasWarnings -> MaterialTheme.colorScheme.onTertiaryContainer
    progress.isRunning -> MaterialTheme.colorScheme.onSecondaryContainer
    else -> MaterialTheme.colorScheme.onPrimaryContainer
  }
  val headlineText = if (hasWarnings) {
    "Synced with ${progress.errorCount} issue${if (progress.errorCount == 1) "" else "s"}"
  } else {
    progress.headline
  }

  Surface(
    modifier = modifier
      .fillMaxWidth()
      // The card reports a run that changes stage and percent on its own, so it is a polite
      // live region: the headline and percent are announced as they move instead of the user
      // having to hunt for them.
      .semantics { liveRegion = LiveRegionMode.Polite }
      .testTag("calendar_sync_progress_card"),
    shape = RoundedCornerShape(NyxRadius.chip),
    color = containerColor
  ) {
    Column(
      // The container used to pad end = 4.dp while three children each re-added
      // padding(end = 10.dp) — three different right insets in one card. The container now
      // carries no end padding (the trailing IconButton's own 48dp box supplies the gutter
      // through its 17dp internal inset) and the content children share endGutter.
      modifier = Modifier.padding(
        start = 14.dp,
        top = 10.dp,
        bottom = if (showRetryRow) 2.dp else 10.dp
      ),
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
            imageVector = if (failed || hasWarnings) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(16.dp)
          )
        }
        Text(
          text = headlineText,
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
              .then(if (onCancel == null) Modifier.padding(end = endGutter) else Modifier)
              .testTag("calendar_sync_progress_percent")
          )
          if (onCancel != null) {
            TextButton(
              onClick = onCancel,
              colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
              contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
              modifier = Modifier
                .padding(end = 8.dp)
                .heightIn(min = 48.dp)
                .testTag("calendar_sync_progress_cancel")
            ) {
              Text(
                text = "Cancel",
                style = MaterialTheme.typography.labelMedium
              )
            }
          }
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
            .padding(end = endGutter)
            .testTag("calendar_sync_progress_detail")
        )
      }

      val visibleErrors = if (showIssues) {
        progress.errors.filter { it.isNotBlank() && it != progress.detail }
      } else {
        emptyList()
      }
      if (visibleErrors.isNotEmpty()) {
        val shownErrors = visibleErrors.take(3)
        val remainingCount = maxOf(
          visibleErrors.size - shownErrors.size,
          progress.errorCount - shownErrors.size
        )
        Column(
          modifier = Modifier
            .fillMaxWidth()
            .padding(end = endGutter),
          verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          shownErrors.forEach { error ->
            Text(
              text = "• $error",
              style = MaterialTheme.typography.labelSmall,
              color = contentColor.copy(alpha = 0.92f),
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
          }
          if (remainingCount > 0) {
            Text(
              text = "+$remainingCount more in Sources",
              style = MaterialTheme.typography.labelSmall,
              color = contentColor.copy(alpha = 0.8f)
            )
          }
        }
      }

      if (progress.isRunning) {
        LinearProgressIndicator(
          progress = { progress.fraction },
          modifier = Modifier
            .fillMaxWidth()
            .padding(end = endGutter)
            .height(4.dp)
            // NyxRadius.dot, not an inline 2.dp: the bar radius is a token like every other
            // corner in the app.
            .clip(RoundedCornerShape(NyxRadius.dot))
            // The bar itself carries no text, so the percentage was invisible to a screen
            // reader. Spelling it out makes the card the one place that reports progress.
            .semantics { contentDescription = "Calendar sync ${progress.percent} percent" }
            .testTag("calendar_sync_progress_bar"),
          color = contentColor,
          trackColor = contentColor.copy(alpha = 0.25f)
        )
      }

      if (showIssues && onRetry != null) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(end = 4.dp),
          horizontalArrangement = Arrangement.End
        ) {
          TextButton(
            onClick = onRetry,
            colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier
              .heightIn(min = 48.dp)
              .testTag("calendar_sync_progress_retry")
          ) {
            Text(
              text = "Retry",
              style = MaterialTheme.typography.labelMedium
            )
          }
        }
      }
    }
  }
}
