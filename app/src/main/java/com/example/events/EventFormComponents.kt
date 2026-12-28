package com.example.events

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.EventDateTimeFormatter
import com.example.data.SaathSampleData
import com.example.models.EventCategory
import com.example.ui.theme.SunsetMagenta
import java.util.Locale
import kotlinx.coroutines.launch

data class EventFormState(
    val title: String = "",
    val description: String = "",
    val category: EventCategory = EventCategory.COFFEE,
    val visibility: String = "PUBLIC",
    val areaLabel: String = "Downtown Area",
    val venueLabel: String = "",
    val maxAttendeesText: String = "20",
    val requiresApproval: Boolean = false,
    val contributionDetails: String = "",
    val rules: String = "",
    val startTimeMillis: Long = System.currentTimeMillis() + 3_600_000L * 24L,
    val endTimeMillis: Long? = null,
    val pickedLat: Double? = null,
    val pickedLng: Double? = null,
    val hasExplicitPin: Boolean = false,
    val bannerPreviewBitmap: Bitmap? = null,
    val newEncodedBanner: EncodedImage? = null,
    val bannerRemoved: Boolean = false,
    val isProcessingBanner: Boolean = false,
    val bannerError: String? = null
) {
    val encodedBannerSummary: String?
        get() = newEncodedBanner?.let {
            "${it.width}×${it.height} • ${Base64ImageHelper.formatKb(it.byteSize)}"
        }

    fun validate(): String? {
        if (title.trim().length < 3) return "Event title must be at least 3 characters."
        val maxNum = maxAttendeesText.trim().toLongOrNull()
        if (maxNum == null || maxNum !in 1L..5000L) {
            return "Max participants must be a number between 1 and 5000."
        }
        val end = endTimeMillis
        if (end != null && end <= startTimeMillis) {
            return "End time must be after the start time."
        }
        return null
    }

    fun computedScheduledLabel(): String =
        EventDateTimeFormatter.formatScheduleLabel(startTimeMillis, endTimeMillis)

    fun parsedMaxAttendees(): Long =
        maxAttendeesText.trim().toLongOrNull()?.coerceIn(1L, 5000L) ?: 20L
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EventFormFields(
    state: EventFormState,
    onStateChange: (EventFormState) -> Unit,
    hasExistingBanner: Boolean = false,
    defaultCenterLat: Double = SaathSampleData.DEFAULT_CENTER_LAT,
    defaultCenterLng: Double = SaathSampleData.DEFAULT_CENTER_LNG
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showStartDatePicker by remember { mutableStateOf(false) }
    var showStartTimePicker by remember { mutableStateOf(false) }
    var showEndDatePicker by remember { mutableStateOf(false) }
    var showEndTimePicker by remember { mutableStateOf(false) }
    var showLocationPicker by remember { mutableStateOf(false) }

    val bannerPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onStateChange(state.copy(isProcessingBanner = true, bannerError = null))
            scope.launch {
                val res = Base64ImageHelper.processEventBanner(context, uri)
                res.fold(
                    onSuccess = { encoded ->
                        val preview = Base64ImageHelper.decodeBase64ToBitmap(
                            encoded.imageBase64,
                            Base64ImageHelper.BANNER_MAX_BYTES
                        )
                        onStateChange(
                            state.copy(
                                newEncodedBanner = encoded,
                                bannerPreviewBitmap = preview,
                                bannerRemoved = false,
                                isProcessingBanner = false,
                                bannerError = null
                            )
                        )
                    },
                    onFailure = { err ->
                        onStateChange(
                            state.copy(
                                isProcessingBanner = false,
                                bannerError = err.localizedMessage ?: "Could not process banner image."
                            )
                        )
                    }
                )
            }
        }
    }

    // Banner Picker + Preview
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            val previewImg = remember(state.bannerPreviewBitmap) {
                state.bannerPreviewBitmap?.takeIf { !it.isRecycled }?.asImageBitmap()
            }
            if (previewImg != null && !state.bannerRemoved) {
                Image(
                    bitmap = previewImg,
                    contentDescription = "Event banner preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(MaterialTheme.shapes.small)
                )
                Spacer(modifier = Modifier.height(8.dp))
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Optional banner (max 1200×600 px, 300 KB)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            state.encodedBannerSummary?.let { summary ->
                Text(
                    text = "Compressed: $summary",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
            state.bannerError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(4.dp))
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !state.isProcessingBanner,
                    onClick = {
                        bannerPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("event_pick_banner_button")
                ) {
                    if (state.isProcessingBanner) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.AddPhotoAlternate, null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        if ((previewImg != null && !state.bannerRemoved) || hasExistingBanner && !state.bannerRemoved) {
                            "Replace Banner"
                        } else {
                            "Add Banner"
                        }
                    )
                }
                if ((previewImg != null || hasExistingBanner) && !state.bannerRemoved) {
                    TextButton(
                        enabled = !state.isProcessingBanner,
                        onClick = {
                            onStateChange(
                                state.copy(
                                    bannerPreviewBitmap = null,
                                    newEncodedBanner = null,
                                    bannerRemoved = true,
                                    bannerError = null
                                )
                            )
                        },
                        modifier = Modifier.testTag("event_remove_banner_button")
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Remove", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.title,
        onValueChange = { onStateChange(state.copy(title = it.take(100))) },
        label = { Text("Event title *") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("event_title_input")
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.description,
        onValueChange = { onStateChange(state.copy(description = it.take(1000))) },
        label = { Text("Description") },
        minLines = 2,
        maxLines = 4,
        modifier = Modifier.fillMaxWidth().testTag("event_description_input")
    )

    Spacer(modifier = Modifier.height(10.dp))
    Text("Visibility", style = MaterialTheme.typography.labelLarge)
    Spacer(modifier = Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = state.visibility == "PUBLIC",
            onClick = { onStateChange(state.copy(visibility = "PUBLIC")) },
            leadingIcon = { Icon(Icons.Rounded.Public, null, modifier = Modifier.size(16.dp)) },
            label = { Text("Public") },
            modifier = Modifier.testTag("event_visibility_public")
        )
        FilterChip(
            selected = state.visibility == "PRIVATE",
            onClick = { onStateChange(state.copy(visibility = "PRIVATE")) },
            leadingIcon = { Icon(Icons.Rounded.Lock, null, modifier = Modifier.size(16.dp)) },
            label = { Text("Private (Invite Only)") },
            modifier = Modifier.testTag("event_visibility_private")
        )
    }
    if (state.visibility == "PRIVATE") {
        Text(
            text = "Private events stay hidden from public map discovery. Only you and invited guests can view them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    Spacer(modifier = Modifier.height(10.dp))
    Text("Category", style = MaterialTheme.typography.labelLarge)
    Spacer(modifier = Modifier.height(6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EventCategory.entries.forEach { cat ->
            FilterChip(
                selected = cat == state.category,
                onClick = { onStateChange(state.copy(category = cat)) },
                label = { Text(cat.displayName) }
            )
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
    Text("Start date & time", style = MaterialTheme.typography.labelLarge)
    Spacer(modifier = Modifier.height(6.dp))
    val (startH, startM) = EventDateTimeFormatter.extractHourAndMinute(state.startTimeMillis)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { showStartDatePicker = true },
            modifier = Modifier.weight(1f).testTag("event_start_date_button")
        ) {
            Icon(Icons.Rounded.CalendarMonth, null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(EventDateTimeFormatter.formatDate(state.startTimeMillis), maxLines = 1)
        }
        OutlinedButton(
            onClick = { showStartTimePicker = true },
            modifier = Modifier.weight(1f).testTag("event_start_time_button")
        ) {
            Icon(Icons.Rounded.Schedule, null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(EventDateTimeFormatter.formatTime(startH, startM), maxLines = 1)
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("End time (optional)", style = MaterialTheme.typography.labelLarge)
        if (state.endTimeMillis != null) {
            TextButton(onClick = { onStateChange(state.copy(endTimeMillis = null)) }) {
                Text("Clear")
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { showEndDatePicker = true },
            modifier = Modifier.weight(1f).testTag("event_end_date_button")
        ) {
            Icon(Icons.Rounded.CalendarMonth, null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                state.endTimeMillis?.let { EventDateTimeFormatter.formatDate(it) } ?: "Add end date",
                maxLines = 1
            )
        }
        OutlinedButton(
            onClick = { showEndTimePicker = true },
            modifier = Modifier.weight(1f).testTag("event_end_time_button")
        ) {
            Icon(Icons.Rounded.Schedule, null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            val endLabel = state.endTimeMillis?.let {
                val (eh, em) = EventDateTimeFormatter.extractHourAndMinute(it)
                EventDateTimeFormatter.formatTime(eh, em)
            } ?: "End time"
            Text(endLabel, maxLines = 1)
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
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
                    tint = if (state.hasExplicitPin) SunsetMagenta else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.hasExplicitPin) "Event map pin set" else "Event location pin",
                        style = MaterialTheme.typography.titleSmall
                    )
                    val subtitle = if (state.hasExplicitPin && state.pickedLat != null && state.pickedLng != null) {
                        String.format(
                            Locale.US,
                            "%.3f, %.3f • Rounded to ~100 m for privacy",
                            state.pickedLat,
                            state.pickedLng
                        )
                    } else {
                        "Drop a pin on Google Maps so nearby users see the exact meetup block."
                    }
                    Text(
                        text = subtitle,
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
                        .testTag("event_drop_pin_button")
                ) {
                    Icon(Icons.Rounded.Map, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (state.hasExplicitPin) "Move Pin on Map" else "Drop Pin on Map")
                }
                if (state.hasExplicitPin) {
                    TextButton(
                        onClick = {
                            onStateChange(
                                state.copy(
                                    pickedLat = null,
                                    pickedLng = null,
                                    hasExplicitPin = false
                                )
                            )
                        },
                        modifier = Modifier.testTag("event_clear_pin_button")
                    ) {
                        Text("Clear")
                    }
                }
            }
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.areaLabel,
        onValueChange = { onStateChange(state.copy(areaLabel = it.take(100))) },
        label = { Text("Neighborhood / approx. area *") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.venueLabel,
        onValueChange = { onStateChange(state.copy(venueLabel = it.take(120))) },
        label = { Text("Venue / meetup spot (optional)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.maxAttendeesText,
        onValueChange = { raw ->
            onStateChange(state.copy(maxAttendeesText = raw.filter { it.isDigit() }.take(4)))
        },
        label = { Text("Max participants (1–5000)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().testTag("event_max_attendees_input")
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.contributionDetails,
        onValueChange = { onStateChange(state.copy(contributionDetails = it.take(300))) },
        label = { Text("Cost / contribution details (optional)") },
        placeholder = { Text("e.g., Free, BYO snacks, split bill") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(10.dp))
    OutlinedTextField(
        value = state.rules,
        onValueChange = { onStateChange(state.copy(rules = it.take(500))) },
        label = { Text("Participation rules (optional)") },
        placeholder = { Text("e.g., Be respectful, arrive 10 min early") },
        minLines = 2,
        modifier = Modifier.fillMaxWidth()
    )
    Spacer(modifier = Modifier.height(10.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Requires host approval", style = MaterialTheme.typography.titleSmall)
            Text(
                "New RSVPs start as pending until you approve them.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = state.requiresApproval,
            onCheckedChange = { onStateChange(state.copy(requiresApproval = it)) },
            modifier = Modifier.testTag("create_event_requires_approval_switch")
        )
    }

    if (showStartDatePicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = EventDateTimeFormatter.localMillisToUtcDateMillis(state.startTimeMillis)
        )
        DatePickerDialog(
            onDismissRequest = { showStartDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { utc ->
                        val (h, m) = EventDateTimeFormatter.extractHourAndMinute(state.startTimeMillis)
                        val newStart = EventDateTimeFormatter.combineUtcDateAndLocalTime(utc, h, m)
                        onStateChange(state.copy(startTimeMillis = newStart))
                    }
                    showStartDatePicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showStartDatePicker = false }) { Text("Cancel") }
            }
        ) { DatePicker(state = pickerState) }
    }

    if (showStartTimePicker) {
        val (h, m) = EventDateTimeFormatter.extractHourAndMinute(state.startTimeMillis)
        val timeState = rememberTimePickerState(initialHour = h, initialMinute = m)
        AlertDialog(
            onDismissRequest = { showStartTimePicker = false },
            title = { Text("Select start time") },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val utcDate = EventDateTimeFormatter.localMillisToUtcDateMillis(state.startTimeMillis)
                    val newStart = EventDateTimeFormatter.combineUtcDateAndLocalTime(
                        utcDate, timeState.hour, timeState.minute
                    )
                    onStateChange(state.copy(startTimeMillis = newStart))
                    showStartTimePicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showStartTimePicker = false }) { Text("Cancel") }
            }
        )
    }

    if (showEndDatePicker) {
        val base = state.endTimeMillis ?: (state.startTimeMillis + 7_200_000L)
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = EventDateTimeFormatter.localMillisToUtcDateMillis(base)
        )
        DatePickerDialog(
            onDismissRequest = { showEndDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { utc ->
                        val (h, m) = EventDateTimeFormatter.extractHourAndMinute(base)
                        val newEnd = EventDateTimeFormatter.combineUtcDateAndLocalTime(utc, h, m)
                        onStateChange(state.copy(endTimeMillis = newEnd))
                    }
                    showEndDatePicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showEndDatePicker = false }) { Text("Cancel") }
            }
        ) { DatePicker(state = pickerState) }
    }

    if (showEndTimePicker) {
        val base = state.endTimeMillis ?: (state.startTimeMillis + 7_200_000L)
        val (h, m) = EventDateTimeFormatter.extractHourAndMinute(base)
        val timeState = rememberTimePickerState(initialHour = h, initialMinute = m)
        AlertDialog(
            onDismissRequest = { showEndTimePicker = false },
            title = { Text("Select end time") },
            text = { TimePicker(state = timeState) },
            confirmButton = {
                TextButton(onClick = {
                    val utcDate = EventDateTimeFormatter.localMillisToUtcDateMillis(base)
                    val newEnd = EventDateTimeFormatter.combineUtcDateAndLocalTime(
                        utcDate, timeState.hour, timeState.minute
                    )
                    onStateChange(state.copy(endTimeMillis = newEnd))
                    showEndTimePicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showEndTimePicker = false }) { Text("Cancel") }
            }
        )
    }

    if (showLocationPicker) {
        val initialLat = state.pickedLat?.takeIf { it.isFinite() }
            ?: defaultCenterLat.takeIf { it.isFinite() }
            ?: SaathSampleData.DEFAULT_CENTER_LAT
        val initialLng = state.pickedLng?.takeIf { it.isFinite() }
            ?: defaultCenterLng.takeIf { it.isFinite() }
            ?: SaathSampleData.DEFAULT_CENTER_LNG
        EventLocationPickerDialog(
            initialLat = initialLat,
            initialLng = initialLng,
            onConfirm = { lat, lng, resolvedArea ->
                val shouldAutoFillArea = !resolvedArea.isNullOrBlank() &&
                    (state.areaLabel.isBlank() || state.areaLabel == "Downtown Area" || !state.hasExplicitPin)
                onStateChange(
                    state.copy(
                        pickedLat = lat,
                        pickedLng = lng,
                        hasExplicitPin = true,
                        areaLabel = if (shouldAutoFillArea) resolvedArea.orEmpty().take(100) else state.areaLabel
                    )
                )
                showLocationPicker = false
            },
            onDismiss = { showLocationPicker = false }
        )
    }
}
