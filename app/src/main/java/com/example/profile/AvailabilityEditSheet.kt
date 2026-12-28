package com.example.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.AvailabilityDuration

private val AVAILABILITY_MOODS = listOf(
    "Coffee",
    "Walking",
    "Dinner",
    "Gaming",
    "Movies",
    "Food",
    "Sports",
    "Travel"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AvailabilityEditSheet(
    initialMood: String,
    initialNote: String,
    initialAreaLabel: String,
    initialDuration: AvailabilityDuration,
    isCurrentlyActive: Boolean,
    onSave: (mood: String, note: String, areaLabel: String, duration: AvailabilityDuration, activateNow: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mood by remember(initialMood) { mutableStateOf(initialMood.ifBlank { "Coffee" }) }
    var note by remember(initialNote) { mutableStateOf(initialNote) }
    var areaLabel by remember(initialAreaLabel) { mutableStateOf(initialAreaLabel) }
    var duration by remember(initialDuration) { mutableStateOf(initialDuration) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Column {
                Text(
                    text = "Customize Available Now",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Share only your approximate area. Presence auto-expires after your chosen duration.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "What are you up for?",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AVAILABILITY_MOODS.forEach { option ->
                        FilterChip(
                            selected = mood.equals(option, ignoreCase = true),
                            onClick = { mood = option },
                            label = { Text(option) },
                            modifier = Modifier.testTag("avail_mood_${option.lowercase()}")
                        )
                    }
                }
            }

            OutlinedTextField(
                value = note,
                onValueChange = { note = it.take(160) },
                label = { Text("Short note (optional)") },
                placeholder = { Text("Up for a quick coffee or walk nearby.") },
                supportingText = { Text("${note.length}/160") },
                maxLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("avail_note_input")
            )

            OutlinedTextField(
                value = areaLabel,
                onValueChange = { areaLabel = it.take(100) },
                label = { Text("Approximate area label") },
                placeholder = { Text("e.g., Downtown, Westside") },
                supportingText = { Text("Coarse neighborhood only — never your exact address") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("avail_area_input")
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Auto-expire after",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AvailabilityDuration.entries.forEach { d ->
                        FilterChip(
                            selected = duration == d,
                            onClick = { duration = d },
                            label = { Text(d.label) },
                            modifier = Modifier.testTag("avail_sheet_duration_${d.minutes}")
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onSave(mood, note, areaLabel, duration, isCurrentlyActive)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("avail_save_draft_button")
                ) {
                    Text(if (isCurrentlyActive) "Update" else "Save")
                }
                if (!isCurrentlyActive) {
                    Button(
                        onClick = {
                            onSave(mood, note, areaLabel, duration, true)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("avail_go_live_button")
                    ) {
                        Text("Go Live")
                    }
                }
            }
        }
    }
}
