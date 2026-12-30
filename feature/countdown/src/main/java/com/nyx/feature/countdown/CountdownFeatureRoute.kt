package com.nyx.feature.countdown

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.HourglassTop
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.nyx.core.designsystem.components.NyxEmptyState
import com.nyx.core.designsystem.components.NyxScrollAwareFab
import com.nyx.core.designsystem.components.NyxSurfaceCard
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.domain.engine.DayMath
import com.nyx.core.domain.model.CountdownDisplayUnit
import com.nyx.core.domain.model.CountdownItem
import com.nyx.core.domain.model.CountdownMode
import com.nyx.core.domain.repository.CountdownRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs

@HiltViewModel
class CountdownViewModel @Inject constructor(
  private val countdownRepository: CountdownRepository
) : ViewModel() {

  val countdowns: StateFlow<List<CountdownItem>> = countdownRepository.observeCountdowns()
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

  fun createCountdown(
    title: String,
    daysOffset: Int,
    mode: CountdownMode,
    coverUri: String?,
    isAnnual: Boolean
  ) {
    if (title.isBlank()) return
    val targetMillis = DayMath.plusDays(System.currentTimeMillis(), daysOffset)
    viewModelScope.launch {
      countdownRepository.upsertCountdown(
        CountdownItem(
          id = UUID.randomUUID().toString(),
          title = title.trim(),
          targetEpochMillis = targetMillis,
          mode = mode,
          coverImageUri = coverUri,
          isAnnualRecurring = isAnnual,
          isPinned = true
        )
      )
    }
  }

  fun cycleUnit(item: CountdownItem) {
    val units = CountdownDisplayUnit.entries
    val nextUnit = units[(units.indexOf(item.displayUnit) + 1) % units.size]
    viewModelScope.launch { countdownRepository.upsertCountdown(item.copy(displayUnit = nextUnit)) }
  }

  fun togglePin(item: CountdownItem) {
    viewModelScope.launch { countdownRepository.upsertCountdown(item.copy(isPinned = !item.isPinned)) }
  }

  fun deleteCountdown(id: String) {
    viewModelScope.launch { countdownRepository.deleteCountdown(id) }
  }
}

@Composable
fun CountdownFeatureRoute(
  modifier: Modifier = Modifier,
  viewModel: CountdownViewModel = hiltViewModel()
) {
  val items by viewModel.countdowns.collectAsStateWithLifecycle()
  var showCreateDialog by remember { mutableStateOf(false) }
  // Reading the configuration keeps this composable recomposing when the user changes the device
  // language; the formatter used to be remembered once with whatever locale it was born in, so
  // every date stayed in the old language until the process was killed.
  val locale = LocalConfiguration.current.locales[0]
  val dateFmt = remember(locale) { SimpleDateFormat("MMM d, yyyy", locale) }

  val listState = rememberLazyListState()

  Scaffold(
    modifier = modifier.fillMaxSize(),
    containerColor = Color.Transparent,
    contentWindowInsets = WindowInsets(0, 0, 0, 0),
    floatingActionButton = {
      NyxScrollAwareFab(listState = listState) {
        FloatingActionButton(
          onClick = { showCreateDialog = true },
          containerColor = MaterialTheme.colorScheme.primary,
          contentColor = MaterialTheme.colorScheme.onPrimary,
          modifier = Modifier.testTag("countdown_add_fab")
        ) { Icon(Icons.Rounded.Add, contentDescription = "Add countdown") }
      }
    }
  ) { innerPadding ->
    LazyColumn(
      state = listState,
      modifier = Modifier.fillMaxSize().padding(innerPadding),
      contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      if (items.isEmpty()) {
        item {
          NyxSurfaceCard(modifier = Modifier.fillMaxWidth()) {
            NyxEmptyState(
              icon = Icons.Outlined.HourglassTop,
              title = "Track what matters",
              subtitle = "Count down to events, or count up from anniversaries.",
              actionLabel = "Add Countdown",
              onAction = { showCreateDialog = true }
            )
          }
        }
      } else {
        items(items, key = { it.id }) { cd ->
          // Ceil the remaining time: a "1 day" countdown is one millisecond short of a full day
        // right after creation, so flooring showed "0 DAYS" immediately.
        val diffDays = Math.floorDiv(
          cd.targetEpochMillis - System.currentTimeMillis() + 86_399_999L,
          86_400_000L
        )
          val effectiveDays = if (cd.mode == CountdownMode.COUNT_UP) abs(diffDays) else diffDays
          val (numberText, unitText) = formatCountdownUnit(effectiveDays, cd.displayUnit)

          Box(
            modifier = Modifier
              .fillMaxWidth()
              // A floor, not a fixed height. 152dp of card left 116dp inside the 18dp padding,
              // but at 200% text the mode label, headline, date and unit chip need ~176dp — the
              // chip was being clipped by the card's own bottom edge.
              .heightIn(min = 152.dp)
              .clip(MaterialTheme.shapes.large)
              .background(
                Brush.linearGradient(
                  listOf(
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.secondaryContainer
                  )
                )
              )
              // No longer clickable as a whole card: tapping used to silently cycle the
              // display unit with no affordance and no undo. Unit switching is now explicit.
              .testTag("countdown_card_${cd.id}"),
            // Now that the card is sized by its content, its children must not compete to size it:
            // the padding-wrapped Row decides the height and the cover art matches it afterwards.
            contentAlignment = Alignment.Center
          ) {
            if (!cd.coverImageUri.isNullOrBlank()) {
              AsyncImage(
                model = cd.coverImageUri,
                // The event title is read out from the Text right beside this image, so
                // announcing it here made every card say the same thing twice.
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // matchParentSize, not fillMaxSize: inside a card whose height is now driven by
                // its text, a fillMaxSize image is measured against an unbounded height and would
                // stretch the card to the photo's intrinsic size.
                modifier = Modifier.matchParentSize()
              )
              // 45% black under white text was a contrast gamble on an arbitrary user photo —
              // nothing guarantees the photo is dark behind the label. 78% black puts white text
              // above 4.5:1 whatever the image is, in either theme.
              Box(modifier = Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.78f)))
            }

            val textColor = if (!cd.coverImageUri.isNullOrBlank()) Color.White else MaterialTheme.colorScheme.onPrimaryContainer

            Row(
              modifier = Modifier.fillMaxSize().padding(18.dp),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = if (cd.mode == CountdownMode.COUNTDOWN) "COUNTDOWN" else "COUNT UP • ANNIVERSARY",
                  style = MaterialTheme.typography.labelSmall,
                  // Full opacity: the scrim carries the contrast now, so a faded label was contrast
                  // given away for nothing.
                  color = textColor
                )
                Spacer(Modifier.height(4.dp))
                Text(cd.title, style = MaterialTheme.typography.headlineSmall, color = textColor)
                Text(dateFmt.format(Date(cd.targetEpochMillis)), style = MaterialTheme.typography.bodySmall, color = textColor)
                Spacer(Modifier.height(8.dp))
                AssistChip(
                  onClick = { viewModel.cycleUnit(cd) },
                  label = { Text("Show in ${nextUnitName(cd.displayUnit)}") },
                  leadingIcon = { Icon(Icons.Outlined.SwapHoriz, contentDescription = null, modifier = Modifier.size(16.dp)) },
                  colors = AssistChipDefaults.assistChipColors(
                    labelColor = textColor,
                    leadingIconContentColor = textColor
                  ),
                  border = AssistChipDefaults.assistChipBorder(
                    enabled = true,
                    borderColor = textColor.copy(alpha = 0.4f)
                  )
                )
              }
              Column(horizontalAlignment = Alignment.End) {
                Row {
                  IconButton(
                    onClick = { viewModel.togglePin(cd) },
                    // Pinned and unpinned used to differ only by an alpha — 0.45 tint measured
                    // ~2:1 on primaryContainer — and the label was "Pin" in both states, so
                    // neither a low-vision nor a screen-reader user could tell them apart. The
                    // dimmed tint is now 0.65 (≥ 3:1) and the state is spoken.
                    modifier = Modifier.semantics {
                      stateDescription = if (cd.isPinned) "Pinned" else "Not pinned"
                    }
                  ) {
                    Icon(
                      Icons.Outlined.PushPin,
                      contentDescription = "Pin to top",
                      tint = if (cd.isPinned) textColor else textColor.copy(alpha = 0.65f)
                    )
                  }
                  IconButton(onClick = { viewModel.deleteCountdown(cd.id) }) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Delete", tint = textColor.copy(alpha = 0.8f))
                  }
                }
                Text(
                  text = numberText,
                  style = MaterialTheme.typography.displayMedium.copy(fontFamily = NyxMonoFont),
                  color = textColor
                )
                Text(unitText, style = MaterialTheme.typography.labelMedium, color = textColor)
              }
            }
          }
        }
      }
    }
  }

  if (showCreateDialog) {
    var title by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(CountdownMode.COUNTDOWN) }
    var offsetDays by remember { mutableIntStateOf(30) }
    var coverUri by remember { mutableStateOf<String?>(null) }
    var isAnnual by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
      coverUri = uri?.toString()
    }

    AlertDialog(
      onDismissRequest = { showCreateDialog = false },
      title = { Text("New Countdown / Anniversary") },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Event title") }, singleLine = true)
          // FlowRow: two chips fitted, but "Count Up" in a longer locale or at 200% text did not —
          // the Row had no way to wrap, so the second chip was clipped by the dialog's edge.
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            FilterChip(selected = mode == CountdownMode.COUNTDOWN, onClick = { mode = CountdownMode.COUNTDOWN; offsetDays = 30 }, label = { Text("Countdown") })
            FilterChip(selected = mode == CountdownMode.COUNT_UP, onClick = { mode = CountdownMode.COUNT_UP; offsetDays = -100 }, label = { Text("Count Up") })
          }
          FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            val presets = if (mode == CountdownMode.COUNTDOWN) listOf(7, 30, 90, 365) else listOf(-30, -100, -365, -1000)
            presets.forEach { d ->
              FilterChip(selected = offsetDays == d, onClick = { offsetDays = d }, label = { Text("${abs(d)}d") })
            }
          }
          OutlinedButton(onClick = {
            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
          }) {
            Icon(Icons.Outlined.Image, null, Modifier.size(16.dp))
            Spacer(Modifier.size(6.dp))
            Text(if (coverUri == null) "Pick Cover Photo" else "Cover Selected ✓")
          }
          FilterChip(selected = isAnnual, onClick = { isAnnual = !isAnnual }, label = { Text("Annual Recurring Alert") })
        }
      },
      confirmButton = {
        TextButton(onClick = {
          viewModel.createCountdown(title, offsetDays, mode, coverUri, isAnnual)
          showCreateDialog = false
        }) { Text("Save") }
      },
      dismissButton = { TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") } }
    )
  }
}

private fun nextUnitName(current: CountdownDisplayUnit): String {
  val units = CountdownDisplayUnit.entries
  return units[(units.indexOf(current) + 1) % units.size].displayName
}

private fun formatCountdownUnit(days: Long, unit: CountdownDisplayUnit): Pair<String, String> = when (unit) {
  CountdownDisplayUnit.DAYS -> days.toString() to "DAYS"
  // String.format with the locale spelled out instead of "%.1f".format(…): the implicit default
  // locale was invisible to anyone reading this and is exactly what the DefaultLocale lint check
  // flags. The separator still follows the user's language — it is now a stated choice.
  CountdownDisplayUnit.WEEKS -> String.format(Locale.getDefault(), "%.1f", days / 7.0) to "WEEKS"
  CountdownDisplayUnit.MONTHS -> String.format(Locale.getDefault(), "%.1f", days / 30.44) to "MONTHS"
  CountdownDisplayUnit.YEARS -> String.format(Locale.getDefault(), "%.2f", days / 365.25) to "YEARS"
}
