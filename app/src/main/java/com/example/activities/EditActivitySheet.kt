package com.example.activities

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.events.EventLocationPickerDialog
import com.example.location.LocationHelper
import com.example.models.CompanyActivity
import com.example.ui.theme.SunsetMagenta
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditActivitySheet(
    activity: CompanyActivity,
    isSaving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (
        title: String,
        description: String,
        activityType: String,
        category: String,
        areaLabel: String,
        neededCount: Long,
        timeLabel: String,
        coarseLat: Double?,
        coarseLng: Double?,
        useVenuePinPrecision: Boolean,
        expiresAtMillis: Long?
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val minSpots = remember(activity.acceptedCount) { activity.acceptedCount.coerceAtLeast(1L) }

    val quickTypes = remember {
        listOf(
            "Coffee partner needed",
            "Movie partner needed",
            "Dinner companion",
            "Walking partner",
            "Gaming partner"
        )
    }

    var actType by remember(activity.id) { mutableStateOf(activity.activityType.ifBlank { "Coffee partner needed" }) }
    var actTitle by remember(activity.id) { mutableStateOf(activity.title) }
    var actDesc by remember(activity.id) { mutableStateOf(activity.description) }
    var actArea by remember(activity.id) { mutableStateOf(activity.areaLabel) }
    var actTime by remember(activity.id) { mutableStateOf(activity.timeLabel) }
    var actNeededCount by remember(activity.id) { mutableLongStateOf(activity.neededCount.coerceAtLeast(minSpots)) }
    var extendHours by remember(activity.id) { mutableLongStateOf(0L) }

    val hasInitialCoords = LocationHelper.isValidCoordinatePair(activity.coarseLat, activity.coarseLng)
    var pickedLat by remember(activity.id) { mutableDoubleStateOf(if (hasInitialCoords) activity.coarseLat else 37.7749) }
    var pickedLng by remember(activity.id) { mutableDoubleStateOf(if (hasInitialCoords) activity.coarseLng else -122.4194) }
    var hasUpdatedPin by remember(activity.id) { mutableStateOf(false) }
    var showLocationPicker by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Edit Activity", style = MaterialTheme.typography.headlineMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Update details, spot count, duration, or move your meetup pin.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(14.dp))

            val displayedError = localError ?: errorMessage
            displayedError?.let { err ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Text(
                        text = err,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                quickTypes.forEach { typeOption ->
                    FilterChip(
                        selected = actType.equals(typeOption, ignoreCase = true),
                        onClick = { actType = typeOption },
                        label = { Text(typeOption, maxLines = 1) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = actTitle,
                onValueChange = {
                    localError = null
                    actTitle = it.take(100)
                },
                label = { Text("Headline *") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edit_activity_title_input")
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = actDesc,
                onValueChange = { actDesc = it.take(600) },
                label = { Text("Short note") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))

            // Reusable drop-pin map card
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = if (hasUpdatedPin || hasInitialCoords) SunsetMagenta else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (hasUpdatedPin) "Updated meetup pin set" else "Activity location pin",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = if (hasUpdatedPin || hasInitialCoords) {
                                    String.format(
                                        Locale.US,
                                        "%.3f, %.3f • Rounded to ~100 m for privacy",
                                        pickedLat,
                                        pickedLng
                                    )
                                } else {
                                    "Drop a pin on Google Maps so nearby people find your meetup area."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { showLocationPicker = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("edit_activity_drop_pin_button")
                        ) {
                            Icon(Icons.Rounded.Map, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (hasUpdatedPin || hasInitialCoords) "Move Pin on Map" else "Drop Pin on Map")
                        }
                        if (hasUpdatedPin) {
                            TextButton(
                                onClick = {
                                    hasUpdatedPin = false
                                    if (hasInitialCoords) {
                                        pickedLat = activity.coarseLat
                                        pickedLng = activity.coarseLng
                                    }
                                }
                            ) {
                                Text("Revert")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = actArea,
                onValueChange = {
                    localError = null
                    actArea = it.take(100)
                },
                label = { Text("Approx. area *") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = actTime,
                onValueChange = { actTime = it.take(80) },
                label = { Text("When") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = if (activity.acceptedCount > 0L) {
                    "Spots needed (at least ${activity.acceptedCount} already accepted)"
                } else {
                    "Spots needed"
                },
                style = MaterialTheme.typography.labelLarge
            )
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1L, 2L, 3L, 4L, 5L).filter { it >= minSpots }.plus(minSpots).distinct().sorted().forEach { count ->
                    FilterChip(
                        selected = actNeededCount == count,
                        onClick = { actNeededCount = count },
                        label = { Text(count.toString()) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text("Auto-expire timer", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0L to "Keep", 2L to "2h", 6L to "6h", 12L to "12h", 24L to "24h").forEach { (hours, label) ->
                    FilterChip(
                        selected = extendHours == hours,
                        onClick = { extendHours = hours },
                        label = { Text(label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    enabled = !isSaving,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Cancel")
                }
                Button(
                    enabled = !isSaving,
                    onClick = {
                        if (actTitle.trim().length < 3) {
                            localError = "Headline must be at least 3 characters."
                            return@Button
                        }
                        if (actArea.trim().isEmpty()) {
                            localError = "Please enter an approximate area."
                            return@Button
                        }
                        localError = null
                        val category = deriveActivityCategory(actType, activity.category)
                        val newExpiryMillis = if (extendHours > 0L) {
                            System.currentTimeMillis() + (extendHours * 3_600_000L)
                        } else {
                            null
                        }
                        onSave(
                            actTitle,
                            actDesc,
                            actType,
                            category,
                            actArea,
                            actNeededCount,
                            actTime,
                            if (hasUpdatedPin) pickedLat else null,
                            if (hasUpdatedPin) pickedLng else null,
                            hasUpdatedPin,
                            newExpiryMillis
                        )
                    },
                    modifier = Modifier
                        .weight(1.4f)
                        .testTag("save_edited_activity_button")
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Save Changes")
                    }
                }
            }
        }
    }

    if (showLocationPicker) {
        EventLocationPickerDialog(
            initialLat = pickedLat,
            initialLng = pickedLng,
            dialogTitle = "Drop Activity Pin",
            confirmLabel = "Use Activity Location",
            onConfirm = { lat, lng, areaLabel ->
                pickedLat = lat
                pickedLng = lng
                hasUpdatedPin = true
                if (!areaLabel.isNullOrBlank()) {
                    actArea = areaLabel
                }
                showLocationPicker = false
            },
            onDismiss = { showLocationPicker = false }
        )
    }
}

private fun deriveActivityCategory(activityType: String, fallback: String): String = when {
    activityType.contains("Movie", true) -> "MOVIES"
    activityType.contains("Dinner", true) -> "DINNER"
    activityType.contains("Walk", true) -> "WALKING"
    activityType.contains("Game", true) || activityType.contains("Gaming", true) -> "GAMING"
    activityType.contains("Coffee", true) -> "COFFEE"
    else -> fallback.ifBlank { "COFFEE" }
}
