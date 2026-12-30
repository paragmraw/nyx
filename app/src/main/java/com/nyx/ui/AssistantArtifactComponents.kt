package com.nyx.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nyx.core.designsystem.theme.LocalNyxColors
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.designsystem.theme.NyxRadius
import com.nyx.core.domain.model.AssistantArtifact
import com.nyx.core.domain.model.AssistantArtifactItem
import com.nyx.core.domain.model.AssistantArtifactTone
import com.nyx.core.domain.model.AssistantArtifactType

private const val MAX_RENDERED_ARTIFACTS = 4
private const val CHECKLIST_COLLAPSED_LIMIT = 5

private data class ArtifactToneStyle(
  val accent: Color,
  val container: Color,
  val border: Color,
  val badgeContainer: Color
)

@Composable
private fun artifactToneStyle(tone: AssistantArtifactTone): ArtifactToneStyle {
  val colorScheme = MaterialTheme.colorScheme
  val nyxColors = LocalNyxColors.current
  val isDark = nyxColors.isDark || colorScheme.surface.luminance() < 0.5f

  val accent = when (tone) {
    AssistantArtifactTone.NEUTRAL -> colorScheme.onSurfaceVariant
    AssistantArtifactTone.ACCENT -> colorScheme.primary
    // Positive / warning / info used to hard-code six hex literals, which meant the artifact
    // cards ignored the user's accent palette and drifted from every other green, amber and blue
    // in the app. The semantic tokens are already theme-aware, so `isDark` is only needed below.
    AssistantArtifactTone.POSITIVE -> nyxColors.quadrantNotUrgentUnimportant
    AssistantArtifactTone.WARNING -> nyxColors.priorityMedium
    AssistantArtifactTone.DANGER -> colorScheme.error
    AssistantArtifactTone.INFO -> nyxColors.priorityLow
  }

  return if (tone == AssistantArtifactTone.NEUTRAL) {
    ArtifactToneStyle(
      accent = accent,
      container = colorScheme.surfaceContainerHigh.copy(alpha = 0.65f),
      border = colorScheme.outlineVariant.copy(alpha = 0.65f),
      badgeContainer = colorScheme.surfaceContainerHighest
    )
  } else {
    ArtifactToneStyle(
      accent = accent,
      container = accent.copy(alpha = if (isDark) 0.14f else 0.08f),
      border = accent.copy(alpha = if (isDark) 0.34f else 0.24f),
      badgeContainer = accent.copy(alpha = if (isDark) 0.20f else 0.12f)
    )
  }
}

private fun calloutIconFor(tone: AssistantArtifactTone): ImageVector = when (tone) {
  AssistantArtifactTone.INFO -> Icons.Rounded.Info
  AssistantArtifactTone.POSITIVE -> Icons.Rounded.CheckCircle
  AssistantArtifactTone.WARNING -> Icons.Rounded.Warning
  AssistantArtifactTone.DANGER -> Icons.Rounded.ErrorOutline
  AssistantArtifactTone.ACCENT,
  AssistantArtifactTone.NEUTRAL -> Icons.Rounded.AutoAwesome
}

/** Renders up to 4 inline structured artifacts attached to an assistant message. */
@Composable
internal fun AssistantArtifactList(
  artifacts: List<AssistantArtifact>,
  modifier: Modifier = Modifier
) {
  if (artifacts.isEmpty()) return

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    artifacts.take(MAX_RENDERED_ARTIFACTS).forEach { artifact ->
      AssistantArtifactCard(artifact = artifact)
    }
  }
}

/** Renders a single structured [AssistantArtifact] card. */
@Composable
internal fun AssistantArtifactCard(
  artifact: AssistantArtifact,
  modifier: Modifier = Modifier
) {
  val toneStyle = artifactToneStyle(artifact.tone)

  if (artifact.type == AssistantArtifactType.CALLOUT) {
    CalloutArtifactCard(
      artifact = artifact,
      toneStyle = toneStyle,
      modifier = modifier.testTag("artifact_card_${artifact.id}")
    )
    return
  }

  Surface(
    modifier = modifier
      .fillMaxWidth()
      .testTag("artifact_card_${artifact.id}"),
    shape = RoundedCornerShape(NyxRadius.control),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    border = BorderStroke(1.dp, toneStyle.border)
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      ArtifactHeader(
        title = artifact.title,
        subtitle = artifact.subtitle,
        toneStyle = toneStyle
      )

      when (artifact.type) {
        AssistantArtifactType.METRIC_GRID -> MetricGridArtifactBody(
          items = artifact.items,
          defaultTone = artifact.tone
        )

        AssistantArtifactType.TIMELINE -> TimelineArtifactBody(
          items = artifact.items,
          defaultTone = artifact.tone
        )

        AssistantArtifactType.CHECKLIST -> ChecklistArtifactBody(
          artifactId = artifact.id,
          items = artifact.items
        )

        AssistantArtifactType.KEY_VALUE -> KeyValueArtifactBody(
          items = artifact.items
        )

        AssistantArtifactType.TABLE -> TableArtifactBody(
          headers = artifact.headers,
          rows = artifact.rows
        )

        AssistantArtifactType.CALLOUT -> Unit
      }
    }
  }
}

@Composable
private fun ArtifactHeader(
  title: String,
  subtitle: String,
  toneStyle: ArtifactToneStyle
) {
  if (title.isBlank() && subtitle.isBlank()) return

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .background(toneStyle.container)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    if (title.isNotBlank()) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
      ) {
        Box(
          modifier = Modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(toneStyle.accent)
        )
        Text(
          text = title,
          style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
          color = MaterialTheme.colorScheme.onSurface,
          // Model-written titles are often a full sentence. Unweighted beside the 6dp dot they
          // were also measured with no reserved room, so they clipped early at 200% font scale.
          maxLines = 3,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
      }
    }
    if (subtitle.isNotBlank()) {
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
  HorizontalDivider(
    thickness = 0.5.dp,
    color = toneStyle.border
  )
}

@Composable
private fun MetricGridArtifactBody(
  items: List<AssistantArtifactItem>,
  defaultTone: AssistantArtifactTone
) {
  if (items.isEmpty()) return

  val fontScale = LocalDensity.current.fontScale
  // Two half-width cells could not hold a metric once the type was scaled up: at 200% the value
  // was clipped to a couple of glyphs, so the grid collapses to one column instead.
  val rows = remember(items, fontScale) { items.chunked(if (fontScale > 1.3f) 1 else 2) }
  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(10.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    rows.forEach { rowItems ->
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        rowItems.forEach { item ->
          val itemTone = if (item.tone == AssistantArtifactTone.NEUTRAL && item.isHighlighted) {
            defaultTone
          } else {
            item.tone
          }
          val itemStyle = artifactToneStyle(itemTone)
          Surface(
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(NyxRadius.chip),
            color = itemStyle.container,
            border = BorderStroke(
              width = if (item.isHighlighted) 1.dp else 0.5.dp,
              color = if (item.isHighlighted) itemStyle.accent.copy(alpha = 0.55f) else itemStyle.border
            )
          ) {
            Column(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
              verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(
                  text = item.label.uppercase(),
                  style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis,
                  modifier = Modifier.weight(1f, fill = false)
                )
                if (item.badge.isNotBlank()) {
                  Spacer(Modifier.width(4.dp))
                  ArtifactBadgePill(text = item.badge, toneStyle = itemStyle)
                }
              }
              Text(
                text = item.value.ifBlank { "—" },
                style = MaterialTheme.typography.titleMedium.copy(
                  fontFamily = NyxMonoFont,
                  fontWeight = FontWeight.Bold
                ),
                color = if (itemTone == AssistantArtifactTone.NEUTRAL) {
                  MaterialTheme.colorScheme.onSurface
                } else {
                  itemStyle.accent
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
              )
              if (item.subtitle.isNotBlank()) {
                Text(
                  text = item.subtitle,
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                  maxLines = 2,
                  overflow = TextOverflow.Ellipsis
                )
              }
            }
          }
        }
        // Only pad out an odd cell in the two-column grid; in the single-column fallback every row
        // holds one metric and a trailing spacer would halve it.
        if (rowItems.size == 1 && fontScale <= 1.3f) {
          Spacer(Modifier.weight(1f))
        }
      }
    }
  }
}

@Composable
private fun TimelineArtifactBody(
  items: List<AssistantArtifactItem>,
  defaultTone: AssistantArtifactTone
) {
  if (items.isEmpty()) return

  val hasTimeValues = remember(items) { items.any { it.value.isNotBlank() } }
  val fontScale = LocalDensity.current.fontScale
  val railColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)

  Column(
    modifier = Modifier
      .fillMaxWidth()
      .padding(horizontal = 12.dp, vertical = 10.dp)
  ) {
    items.forEachIndexed { index, item ->
      val itemTone = if (item.tone == AssistantArtifactTone.NEUTRAL) defaultTone else item.tone
      val itemStyle = artifactToneStyle(itemTone)
      val isLast = index == items.lastIndex

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        if (hasTimeValues) {
          Text(
            text = item.value,
            style = MaterialTheme.typography.labelSmall.copy(
              fontFamily = NyxMonoFont,
              fontWeight = if (item.isHighlighted) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = if (item.isHighlighted) itemStyle.accent else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
              // The bounds were fixed in dp for a 12sp timestamp, so at 200% the value was squeezed
              // into a third of the width it needed. Scaling both ends with the font scale keeps
              // the timestamp readable at every size.
              .widthIn(min = 56.dp * fontScale, max = 82.dp * fontScale)
              .padding(top = 2.dp)
          )
        }

        // Accent rail + dot, drawn rather than laid out. As a fillMaxHeight() column inside a
        // height(IntrinsicSize.Min) row it forced an intrinsic measurement pass for every timeline
        // item in the chat list; drawing it behind the text costs nothing extra.
        Column(
          modifier = Modifier
            .weight(1f)
            .drawBehind {
              val centerX = 5.dp.toPx()
              if (!isLast) {
                drawLine(
                  color = railColor,
                  start = Offset(centerX, 16.dp.toPx()),
                  end = Offset(centerX, size.height),
                  strokeWidth = 1.5.dp.toPx()
                )
              }
              if (item.isHighlighted) {
                val center = Offset(centerX, 9.dp.toPx())
                val dotRadius = 5.dp.toPx()
                drawCircle(
                  color = itemStyle.accent.copy(alpha = 0.24f),
                  radius = dotRadius,
                  center = center
                )
                drawCircle(
                  color = itemStyle.accent,
                  radius = dotRadius,
                  center = center,
                  style = Stroke(width = 1.5.dp.toPx())
                )
              } else {
                drawCircle(
                  color = itemStyle.accent,
                  radius = 4.dp.toPx(),
                  center = Offset(centerX, 8.dp.toPx())
                )
              }
            }
            .padding(start = 18.dp, bottom = if (isLast) 0.dp else 10.dp),
          verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = item.label,
              style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (item.isHighlighted) FontWeight.SemiBold else FontWeight.Medium
              ),
              color = MaterialTheme.colorScheme.onSurface,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.weight(1f)
            )
            if (item.badge.isNotBlank()) {
              Spacer(Modifier.width(6.dp))
              ArtifactBadgePill(text = item.badge, toneStyle = itemStyle)
            }
          }
          if (item.subtitle.isNotBlank()) {
            Text(
              text = item.subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ChecklistArtifactBody(
  artifactId: String,
  items: List<AssistantArtifactItem>
) {
  if (items.isEmpty()) return

  val initialCheckedCsv = remember(artifactId, items) {
    items.mapIndexedNotNull { idx, item -> if (item.checked) idx else null }.joinToString(",")
  }
  var checkedCsv by rememberSaveable(artifactId) { mutableStateOf(initialCheckedCsv) }
  val checkedSet = remember(checkedCsv) {
    if (checkedCsv.isBlank()) {
      emptySet()
    } else {
      checkedCsv.split(',').mapNotNull { it.toIntOrNull() }.toSet()
    }
  }
  var expanded by rememberSaveable("${artifactId}_expanded") { mutableStateOf(false) }

  val canCollapse = items.size > CHECKLIST_COLLAPSED_LIMIT
  val visibleCount = if (canCollapse && !expanded) CHECKLIST_COLLAPSED_LIMIT else items.size

  Column(modifier = Modifier.fillMaxWidth()) {
    for (index in 0 until visibleCount) {
      val item = items[index]
      val isChecked = index in checkedSet
      val itemStyle = artifactToneStyle(item.tone)

      if (index > 0) {
        HorizontalDivider(
          thickness = 0.5.dp,
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .testTag("artifact_check_${artifactId}_$index")
          // toggleable does not apply minimumInteractiveComponentSize, so the 8dp vertical
          // padding left ~38dp hit targets. This has to come before toggleable to size the node
          // the touch handler is attached to.
          .heightIn(min = 48.dp)
          .toggleable(
            value = isChecked,
            role = Role.Checkbox,
            onValueChange = { nowChecked ->
              val next = checkedSet.toMutableSet()
              if (nowChecked) next.add(index) else next.remove(index)
              checkedCsv = next.sorted().joinToString(",")
            }
          )
          .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Icon(
          imageVector = if (isChecked) {
            Icons.Rounded.CheckCircle
          } else {
            Icons.Rounded.RadioButtonUnchecked
          },
          contentDescription = null,
          tint = if (isChecked) {
            MaterialTheme.colorScheme.primary
          } else if (item.tone != AssistantArtifactTone.NEUTRAL) {
            itemStyle.accent
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          },
          modifier = Modifier.size(18.dp)
        )

        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
          Text(
            text = item.label,
            style = MaterialTheme.typography.bodyMedium.copy(
              textDecoration = if (isChecked) TextDecoration.LineThrough else TextDecoration.None
            ),
            color = if (isChecked) {
              MaterialTheme.colorScheme.onSurfaceVariant
            } else {
              MaterialTheme.colorScheme.onSurface
            },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          if (item.subtitle.isNotBlank()) {
            Text(
              text = item.subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        }

        val trailingMeta = item.badge.ifBlank { item.value }
        if (trailingMeta.isNotBlank()) {
          ArtifactBadgePill(text = trailingMeta, toneStyle = itemStyle)
        }
      }
    }

    if (canCollapse) {
      HorizontalDivider(
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
      )
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.End
      ) {
        TextButton(
          onClick = { expanded = !expanded },
          contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
          modifier = Modifier.testTag("artifact_checklist_toggle_$artifactId")
        ) {
          Text(
            text = if (expanded) "Show less" else "Show all (${items.size})",
            style = MaterialTheme.typography.labelMedium
          )
        }
      }
    }
  }
}

@Composable
private fun CalloutArtifactCard(
  artifact: AssistantArtifact,
  toneStyle: ArtifactToneStyle,
  modifier: Modifier = Modifier
) {
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(
      topStart = 4.dp,
      bottomStart = 4.dp,
      topEnd = NyxRadius.control,
      bottomEnd = NyxRadius.control
    ),
    color = toneStyle.container,
    border = BorderStroke(1.dp, toneStyle.border)
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        // The 3dp rail was a Box with fillMaxHeight() inside a height(IntrinsicSize.Min) row,
        // which paid an intrinsic pass on every callout in the chat list. Drawing it behind the
        // content gives the same rail for free.
        .drawBehind {
          drawRect(
            color = toneStyle.accent,
            size = Size(3.dp.toPx(), size.height)
          )
        }
        .padding(start = 3.dp)
    ) {
      Row(
        modifier = Modifier
          .weight(1f)
          .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
      ) {
        Icon(
          imageVector = calloutIconFor(artifact.tone),
          contentDescription = null,
          tint = toneStyle.accent,
          modifier = Modifier
            .padding(top = 1.dp)
            .size(18.dp)
        )
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
          if (artifact.title.isNotBlank()) {
            Text(
              text = artifact.title,
              style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
              color = MaterialTheme.colorScheme.onSurface
            )
          }
          if (artifact.subtitle.isNotBlank()) {
            Text(
              text = artifact.subtitle,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }
          if (artifact.body.isNotBlank()) {
            InlineMarkdownText(
              text = artifact.body,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface
            )
          }
        }
      }
    }
  }
}

@Composable
private fun KeyValueArtifactBody(
  items: List<AssistantArtifactItem>
) {
  if (items.isEmpty()) return

  Column(modifier = Modifier.fillMaxWidth()) {
    items.forEachIndexed { index, item ->
      val itemStyle = artifactToneStyle(item.tone)
      if (index > 0) {
        HorizontalDivider(
          thickness = 0.5.dp,
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
      }
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Column(
          modifier = Modifier.weight(1f),
          verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
          Text(
            text = item.label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
          )
          if (item.subtitle.isNotBlank()) {
            Text(
              text = item.subtitle,
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        }

        Spacer(Modifier.width(12.dp))

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
          // The value group used to be unweighted, so it was measured before the weighted label
          // column and squeezed the label down to nothing. `fill = false` keeps the value at its
          // intrinsic width while still guaranteeing the label a share of the row.
          modifier = Modifier.weight(1f, fill = false)
        ) {
          if (item.value.isNotBlank()) {
            Text(
              text = item.value,
              style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = NyxMonoFont,
                fontWeight = FontWeight.SemiBold
              ),
              color = if (item.tone == AssistantArtifactTone.NEUTRAL) {
                MaterialTheme.colorScheme.onSurface
              } else {
                itemStyle.accent
              },
              maxLines = 2,
              overflow = TextOverflow.Ellipsis
            )
          }
          if (item.badge.isNotBlank()) {
            ArtifactBadgePill(text = item.badge, toneStyle = itemStyle)
          }
        }
      }
    }
  }
}

@Composable
private fun TableArtifactBody(
  headers: List<String>,
  rows: List<List<String>>
) {
  if (headers.isEmpty()) return

  val fontScale = LocalDensity.current.fontScale
  val columnWidths = remember(headers, rows, fontScale) {
    headers.indices.map { col ->
      val maxChars = maxOf(
        headers[col].length,
        rows.maxOfOrNull { it.getOrElse(col) { "" }.length } ?: 0
      )
      // Same font-scale-aware sizing as the Markdown table so a 200% user gets a usable measure.
      markdownColumnWidthDp(maxChars, fontScale)
    }
  }

  // `width(IntrinsicSize.Max)` cost an intrinsic measurement pass and still left a narrow table
  // floating inside the card. Taking the wider of the columns and the card fixes both.
  BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
    val viewportWidth = maxWidth
    val tableWidth = maxOf(
      columnWidths.fold(0.dp) { total, width -> total + width },
      viewportWidth
    )
    Column(
      modifier = Modifier
        .horizontalScroll(rememberScrollState())
        .widthIn(min = viewportWidth)
        .width(tableWidth)
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.8f)),
        verticalAlignment = Alignment.CenterVertically
      ) {
        headers.forEachIndexed { col, header ->
          InlineMarkdownText(
            text = header,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
              .width(columnWidths[col])
              .padding(horizontal = 10.dp, vertical = 7.dp)
          )
        }
      }

      rows.forEachIndexed { rowIndex, row ->
        HorizontalDivider(
          thickness = 0.5.dp,
          color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
        val rowBg = if (rowIndex % 2 == 1) {
          MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.55f)
        } else {
          Color.Transparent
        }
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .background(rowBg),
          verticalAlignment = Alignment.CenterVertically
        ) {
          headers.indices.forEach { col ->
            InlineMarkdownText(
              text = row.getOrElse(col) { "" },
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier
                .width(columnWidths[col])
                .padding(horizontal = 10.dp, vertical = 7.dp)
            )
          }
        }
      }
    }
  }
}

@Composable
private fun ArtifactBadgePill(
  text: String,
  toneStyle: ArtifactToneStyle
) {
  Surface(
    shape = RoundedCornerShape(NyxRadius.cell),
    color = toneStyle.badgeContainer
  ) {
    Text(
      text = text,
      style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
      color = toneStyle.accent,
      maxLines = 2,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
    )
  }
}
