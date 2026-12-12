package com.example.core.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.core.designsystem.theme.LocalMeridianColors
import com.example.core.designsystem.theme.MeridianMonoFont
import com.example.core.domain.model.TaskPriority

@Composable
fun MeridianSurfaceCard(
  modifier: Modifier = Modifier,
  shape: Shape = MaterialTheme.shapes.medium,
  contentPadding: PaddingValues = PaddingValues(16.dp),
  onClick: (() -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit
) {
  val semantic = LocalMeridianColors.current
  val baseModifier = modifier
    .clip(shape)
    .then(
      if (onClick != null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
      } else {
        Modifier
      }
    )

  Surface(
    modifier = baseModifier,
    shape = shape,
    color = semantic.cardSurface,
    border = BorderStroke(1.dp, semantic.cardBorder),
    // Cards previously had no shadow and only a 1px border against a near-identical
    // background. A soft lift in light theme separates the card from the page.
    shadowElevation = if (semantic.isDark) 0.dp else 2.dp,
    tonalElevation = 0.dp
  ) {
    Column(
      modifier = Modifier.padding(contentPadding),
      content = content
    )
  }
}

@Composable
fun MeridianAmbientBackground(
  modifier: Modifier = Modifier,
  content: @Composable () -> Unit
) {
  val semantic = LocalMeridianColors.current
  val backgroundColor = MaterialTheme.colorScheme.background

  Box(
    modifier = modifier
      .background(backgroundColor)
      .drawBehind {
        if (!semantic.isAmoled) {
          // A single soft wash anchored bottom-left. The previous top-right glow sat
          // behind the app bar and tinted it brown, which read as a rendering fault.
          val center = Offset(size.width * 0.18f, size.height * 0.92f)
          val radius = size.maxDimension * 0.6f
          drawCircle(
            brush = Brush.radialGradient(
              colors = listOf(semantic.ambientGlow, Color.Transparent),
              center = center,
              radius = radius
            ),
            radius = radius,
            center = center
          )
        }
      }
  ) {
    content()
  }
}

@Composable
fun PriorityBadge(
  priority: TaskPriority,
  modifier: Modifier = Modifier
) {
  // "No priority" is the absence of a badge, not a badge saying "NONE".
  if (priority == TaskPriority.NONE) return

  val semantic = LocalMeridianColors.current
  val accent = when (priority) {
    TaskPriority.HIGH -> semantic.priorityHigh
    TaskPriority.MEDIUM -> semantic.priorityMedium
    TaskPriority.LOW -> semantic.priorityLow
    TaskPriority.NONE -> semantic.priorityNone
  }
  Row(
    modifier = modifier
      .clip(RoundedCornerShape(8.dp))
      .background(accent.copy(alpha = 0.12f))
      .padding(horizontal = 8.dp, vertical = 3.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(5.dp)
  ) {
    // Colour is carried by the dot; the label uses an on-surface tone so it stays
    // legible. The previous accent-on-accent-wash pairing measured ~2.1:1 (amber).
    Box(
      modifier = Modifier
        .size(6.dp)
        .clip(CircleShape)
        .background(accent)
    )
    Text(
      text = priority.displayName,
      style = MaterialTheme.typography.labelSmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant
    )
  }
}

@Composable
fun MeridianMetricPill(
  label: String,
  value: String,
  icon: ImageVector,
  modifier: Modifier = Modifier,
  accentColor: Color = MaterialTheme.colorScheme.primary
) {
  MeridianSurfaceCard(
    modifier = modifier,
    shape = MaterialTheme.shapes.small,
    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Box(
        modifier = Modifier
          .size(32.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(accentColor.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = icon,
          contentDescription = null,
          tint = accentColor,
          modifier = Modifier.size(18.dp)
        )
      }
      Spacer(Modifier.width(10.dp))
      Column {
        Text(
          text = value,
          style = MaterialTheme.typography.titleMedium.copy(fontFamily = MeridianMonoFont),
          color = MaterialTheme.colorScheme.onSurface
        )
        Text(
          text = label,
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
  }
}

@Composable
fun MeridianSectionHeader(
  title: String,
  subtitle: String? = null,
  modifier: Modifier = Modifier,
  trailing: (@Composable () -> Unit)? = null
) {
  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically
  ) {
    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface
      )
      if (!subtitle.isNullOrBlank()) {
        Text(
          text = subtitle,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )
      }
    }
    if (trailing != null) {
      Spacer(Modifier.width(12.dp))
      trailing()
    }
  }
}

@Composable
fun MeridianEmptyState(
  icon: ImageVector,
  title: String,
  subtitle: String,
  modifier: Modifier = Modifier,
  actionLabel: String? = null,
  onAction: (() -> Unit)? = null
) {
  Column(
    modifier = modifier
      .fillMaxWidth()
      .padding(horizontal = 24.dp, vertical = 32.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.Center
  ) {
    Box(
      modifier = Modifier
        .size(64.dp)
        .clip(CircleShape)
        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
      contentAlignment = Alignment.Center
    ) {
      Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        modifier = Modifier.size(30.dp)
      )
    }
    Spacer(Modifier.height(16.dp))
    Text(
      text = title,
      style = MaterialTheme.typography.titleLarge,
      color = MaterialTheme.colorScheme.onSurface,
      textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(6.dp))
    Text(
      text = subtitle,
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      textAlign = TextAlign.Center
    )
    if (actionLabel != null && onAction != null) {
      Spacer(Modifier.height(16.dp))
      Button(onClick = onAction) {
        Text(text = actionLabel)
      }
    }
  }
}
