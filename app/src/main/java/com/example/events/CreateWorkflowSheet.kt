package com.example.events

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.material3.OutlinedButton
import com.example.common.sanitizePublicPhotoUrl
import com.example.data.SaathSampleData
import com.example.domain.AvailabilityDuration
import com.example.location.LocationFetchResult
import com.example.location.LocationHelper
import com.example.models.MediaType
import com.example.repositories.DiscoveryRepository
import com.example.repositories.UserRepository
import com.example.ui.theme.SaathAvailableGreen
import com.example.ui.theme.SaathBlue
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SaathTealDark
import com.example.ui.theme.SunsetMagenta
import java.util.Locale
import kotlinx.coroutines.launch

private enum class CreateFlowStep {
    MENU, EVENT, ACTIVITY, AVAILABILITY, TEXT_POST
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreateWorkflowSheet(
    displayName: String,
    username: String,
    photoUrl: String?,
    centerLat: Double,
    centerLng: Double,
    discoveryRepository: DiscoveryRepository,
    userRepository: UserRepository,
    isUsingFallbackLocation: Boolean = false,
    onLocationResult: (LocationFetchResult) -> Unit = {},
    onEventPublished: () -> Unit = {},
    onDismiss: () -> Unit,
    onSuccessMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(CreateFlowStep.MENU) }
    var isSubmitting by remember { mutableStateOf(false) }
    var isResolvingLocation by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }

    suspend fun attemptLocationRefresh() {
        isResolvingLocation = true
        val res = LocationHelper.fetchCoarseLocationResult(context)
        isResolvingLocation = false
        onLocationResult(res)
        if (res is LocationFetchResult.Unavailable) {
            formError = "Couldn't get a location fix yet. Check GPS/network and try again."
        } else if (res is LocationFetchResult.LocationDisabled) {
            formError = "Device location services are off. Turn on Location to pin events in your city."
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) {
            scope.launch { attemptLocationRefresh() }
        } else {
            onLocationResult(LocationFetchResult.PermissionDenied)
            formError = "Location permission denied. Events will use the preview area until enabled."
        }
    }

    LaunchedEffect(Unit) {
        if (isUsingFallbackLocation && LocationHelper.hasLocationPermission(context)) {
            attemptLocationRefresh()
        }
    }

    val safePublicPhotoUrl = remember(photoUrl) { sanitizePublicPhotoUrl(photoUrl) }

    // Event Form State (reuses shared EventFormState + Material 3 date/time pickers + Base64 banner)
    var eventForm by remember { mutableStateOf(EventFormState()) }

    // Activity Form State
    var actTitle by remember { mutableStateOf("") }
    var actDesc by remember { mutableStateOf("") }
    var actType by remember { mutableStateOf("Coffee partner needed") }
    var actArea by remember { mutableStateOf("Mid-Market Area") }
    var actTime by remember { mutableStateOf("Today • 5:00 PM") }
    var actNeededCount by remember { mutableStateOf(1L) }
    var actExpireHours by remember { mutableStateOf(6L) }
    var actPickedLat by remember { mutableStateOf<Double?>(null) }
    var actPickedLng by remember { mutableStateOf<Double?>(null) }
    var actHasExplicitPin by remember { mutableStateOf(false) }
    var showActivityLocationPicker by remember { mutableStateOf(false) }

    // Available Now Form State
    var availOptIn by remember { mutableStateOf(true) }
    var availMood by remember { mutableStateOf("Coffee") }
    var availNote by remember { mutableStateOf("") }
    var availDuration by remember { mutableStateOf(AvailabilityDuration.HOUR_1) }

    // Text-Only Feed Post State (Build 03B policy: no photo/video Feed posts)
    var postCaption by remember { mutableStateOf("") }
    var postLocation by remember { mutableStateOf("") }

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
            if (step != CreateFlowStep.MENU) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { formError = null; step = CreateFlowStep.MENU }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to create menu")
                    }
                    Text(
                        text = when (step) {
                            CreateFlowStep.EVENT -> "Create an Event"
                            CreateFlowStep.ACTIVITY -> "Find Company"
                            CreateFlowStep.AVAILABILITY -> "Available Now"
                            CreateFlowStep.TEXT_POST -> "Create Text Post"
                            CreateFlowStep.MENU -> "Create"
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            formError?.let {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                ) {
                    Text(it, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                }
            }

            when (step) {
                CreateFlowStep.MENU -> {
                    Text("Share with AirMate", style = MaterialTheme.typography.headlineMedium)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Choose what you want to put on the map or feed.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(18.dp))

                    CreateOptionRow(
                        icon = Icons.Rounded.Celebration,
                        tint = SaathTealDark,
                        title = "Create an Event",
                        subtitle = "Host a public or private meetup with schedule, rules & banner",
                        tag = "create_option_event",
                        onClick = { step = CreateFlowStep.EVENT }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    CreateOptionRow(
                        icon = Icons.Rounded.GroupAdd,
                        tint = SaathCoral,
                        title = "Find Company",
                        subtitle = "Look for a movie, coffee, dinner, walking, or gaming partner",
                        tag = "create_option_activity",
                        onClick = { step = CreateFlowStep.ACTIVITY }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    CreateOptionRow(
                        icon = Icons.Rounded.RadioButtonChecked,
                        tint = SaathAvailableGreen,
                        title = "Available Now",
                        subtitle = "Opt in to appear on the map using your approx. neighborhood",
                        tag = "create_option_available",
                        onClick = { step = CreateFlowStep.AVAILABILITY }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(16.dp))
                    Text("Community Feed", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(10.dp))
                    CreateOptionRow(
                        icon = Icons.Rounded.EditNote,
                        tint = SaathBlue,
                        title = "Text Post",
                        subtitle = "Share a text update with your city (no media uploads on Feed)",
                        tag = "create_option_text_post",
                        onClick = { step = CreateFlowStep.TEXT_POST }
                    )
                }

                CreateFlowStep.EVENT -> {
                    if (isUsingFallbackLocation && !eventForm.hasExplicitPin) {
                        FallbackLocationBanner(
                            itemLabel = "event",
                            isResolvingLocation = isResolvingLocation,
                            onUseMyLocationClick = {
                                if (LocationHelper.hasLocationPermission(context)) {
                                    scope.launch { attemptLocationRefresh() }
                                } else {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_COARSE_LOCATION,
                                            Manifest.permission.ACCESS_FINE_LOCATION
                                        )
                                    )
                                }
                            }
                        )
                    }
                    EventFormFields(
                        state = eventForm,
                        onStateChange = {
                            formError = null
                            eventForm = it
                        },
                        hasExistingBanner = false,
                        defaultCenterLat = centerLat,
                        defaultCenterLng = centerLng
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting && !eventForm.isProcessingBanner,
                        onClick = {
                            val validationError = eventForm.validate()
                            if (validationError != null) {
                                formError = validationError
                                return@Button
                            }
                            isSubmitting = true
                            formError = null
                            scope.launch {
                                val res = discoveryRepository.createEvent(
                                    title = eventForm.title,
                                    description = eventForm.description,
                                    category = eventForm.category,
                                    areaLabel = eventForm.areaLabel,
                                    coarseLat = eventForm.pickedLat ?: centerLat.ifNaN(SaathSampleData.DEFAULT_CENTER_LAT),
                                    coarseLng = eventForm.pickedLng ?: centerLng.ifNaN(SaathSampleData.DEFAULT_CENTER_LNG),
                                    maxAttendees = eventForm.parsedMaxAttendees(),
                                    scheduledLabel = eventForm.computedScheduledLabel(),
                                    hostName = displayName,
                                    hostPhotoUrl = safePublicPhotoUrl,
                                    requiresApproval = eventForm.requiresApproval,
                                    visibility = eventForm.visibility,
                                    startTimeMillis = eventForm.startTimeMillis,
                                    endTimeMillis = eventForm.endTimeMillis,
                                    venueLabel = eventForm.venueLabel,
                                    contributionDetails = eventForm.contributionDetails,
                                    rules = eventForm.rules,
                                    bannerImage = eventForm.newEncodedBanner,
                                    useVenuePinPrecision = eventForm.hasExplicitPin
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onEventPublished()
                                    onSuccessMessage(
                                        if (eventForm.visibility == "PRIVATE") {
                                            "Private event created! Manage invitations in your Profile → Events."
                                        } else {
                                            "Event published to AirMate map!"
                                        }
                                    )
                                    onDismiss()
                                } else {
                                    formError = res.exceptionOrNull()?.localizedMessage ?: "Failed to create event."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("publish_event_button")
                    ) {
                        if (isSubmitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text(if (eventForm.visibility == "PRIVATE") "Create Private Event" else "Publish Event")
                    }
                }

                CreateFlowStep.ACTIVITY -> {
                    if (isUsingFallbackLocation && !actHasExplicitPin) {
                        FallbackLocationBanner(
                            itemLabel = "activity",
                            isResolvingLocation = isResolvingLocation,
                            onUseMyLocationClick = {
                                if (LocationHelper.hasLocationPermission(context)) {
                                    scope.launch { attemptLocationRefresh() }
                                } else {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_COARSE_LOCATION,
                                            Manifest.permission.ACCESS_FINE_LOCATION
                                        )
                                    )
                                }
                            }
                        )
                    }
                    val quickTypes = listOf("Coffee partner needed", "Movie partner needed", "Dinner companion", "Walking partner", "Gaming partner")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        quickTypes.forEach { t ->
                            FilterChip(selected = actType == t, onClick = { actType = t; if (actTitle.isBlank()) actTitle = t }, label = { Text(t, maxLines = 1) })
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(actTitle, { actTitle = it }, label = { Text("Headline") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(actDesc, { actDesc = it }, label = { Text("Short note") }, minLines = 2, modifier = Modifier.fillMaxWidth())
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
                                    tint = if (actHasExplicitPin) SunsetMagenta else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (actHasExplicitPin) "Activity map pin set" else "Activity location pin",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    val pinSubtitle = if (actHasExplicitPin && actPickedLat != null && actPickedLng != null) {
                                        String.format(
                                            Locale.US,
                                            "%.3f, %.3f • Rounded to ~100 m for privacy",
                                            actPickedLat,
                                            actPickedLng
                                        )
                                    } else {
                                        "Drop a pin on Google Maps so nearby people find your meetup block."
                                    }
                                    Text(
                                        text = pinSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = { showActivityLocationPicker = true },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("activity_drop_pin_button")
                                ) {
                                    Icon(Icons.Rounded.Map, null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (actHasExplicitPin) "Move Pin on Map" else "Drop Pin on Map")
                                }
                                if (actHasExplicitPin) {
                                    androidx.compose.material3.TextButton(
                                        onClick = {
                                            actPickedLat = null
                                            actPickedLng = null
                                            actHasExplicitPin = false
                                        },
                                        modifier = Modifier.testTag("activity_clear_pin_button")
                                    ) {
                                        Text("Clear")
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(actArea, { actArea = it }, label = { Text("Approx. area") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(actTime, { actTime = it }, label = { Text("When") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Spots needed", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(1L, 2L, 3L, 4L, 5L).forEach { count ->
                            FilterChip(
                                selected = actNeededCount == count,
                                onClick = { actNeededCount = count },
                                label = { Text(count.toString()) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Auto-expires after", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2L to "2h", 6L to "6h", 12L to "12h", 24L to "24h").forEach { (hours, label) ->
                            FilterChip(
                                selected = actExpireHours == hours,
                                onClick = { actExpireHours = hours },
                                label = { Text(label) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting && actTitle.trim().length >= 3,
                        onClick = {
                            isSubmitting = true
                            formError = null
                            val cat = when {
                                actType.contains("Movie", true) -> "MOVIES"
                                actType.contains("Dinner", true) -> "DINNER"
                                actType.contains("Walk", true) -> "WALKING"
                                actType.contains("Game", true) || actType.contains("Gaming", true) -> "GAMING"
                                else -> "COFFEE"
                            }
                            scope.launch {
                                val res = discoveryRepository.createActivity(
                                    title = actTitle,
                                    description = actDesc,
                                    activityType = actType,
                                    category = cat,
                                    areaLabel = actArea,
                                    coarseLat = actPickedLat ?: centerLat.ifNaN(SaathSampleData.DEFAULT_CENTER_LAT),
                                    coarseLng = actPickedLng ?: centerLng.ifNaN(SaathSampleData.DEFAULT_CENTER_LNG),
                                    neededCount = actNeededCount,
                                    timeLabel = actTime,
                                    creatorName = displayName,
                                    creatorPhotoUrl = safePublicPhotoUrl,
                                    expiresAtMillis = System.currentTimeMillis() + (actExpireHours * 3_600_000L),
                                    useVenuePinPrecision = actHasExplicitPin
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onSuccessMessage("Find Company request posted!")
                                    onDismiss()
                                } else {
                                    formError = res.exceptionOrNull()?.localizedMessage ?: "Failed to post activity."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        if (isSubmitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text("Post Request")
                    }
                }

                CreateFlowStep.AVAILABILITY -> {
                    if (isUsingFallbackLocation) {
                        FallbackLocationBanner(
                            itemLabel = "availability pin",
                            isResolvingLocation = isResolvingLocation,
                            onUseMyLocationClick = {
                                if (LocationHelper.hasLocationPermission(context)) {
                                    scope.launch { attemptLocationRefresh() }
                                } else {
                                    locationPermissionLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_COARSE_LOCATION,
                                            Manifest.permission.ACCESS_FINE_LOCATION
                                        )
                                    )
                                }
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Show me on the map", style = MaterialTheme.typography.titleSmall)
                            Text("Only your coarse neighborhood area is shared.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = availOptIn, onCheckedChange = { availOptIn = it })
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Mood", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("Coffee", "Food", "Movies", "Walking", "Gaming", "Travel").forEach { m ->
                            FilterChip(selected = availMood == m, onClick = { availMood = m }, label = { Text(m) })
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Visible for", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AvailabilityDuration.entries.forEach { d ->
                            FilterChip(
                                selected = availDuration == d,
                                onClick = { availDuration = d },
                                label = { Text(d.label) },
                                modifier = Modifier.testTag("create_avail_duration_${d.minutes}")
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(availNote, { availNote = it }, label = { Text("Status note (e.g., free for coffee until 5)") }, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting,
                        onClick = {
                            isSubmitting = true
                            formError = null
                            scope.launch {
                                val res = userRepository.updateAvailability(
                                    displayName = displayName,
                                    photoUrl = safePublicPhotoUrl,
                                    optedIn = availOptIn,
                                    areaLabel = "Approx. neighborhood",
                                    coarseLat = centerLat,
                                    coarseLng = centerLng,
                                    mood = availMood,
                                    note = availNote.ifBlank { "Open to hanging out!" },
                                    duration = availDuration
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onSuccessMessage(
                                        if (availOptIn) "You're live on AirMate for ${availDuration.label} (approx. area)."
                                        else "Availability hidden."
                                    )
                                    onDismiss()
                                } else {
                                    formError = res.exceptionOrNull()?.localizedMessage ?: "Could not update availability."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        if (isSubmitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text("Save Availability")
                    }
                }

                CreateFlowStep.TEXT_POST -> {
                    Text(
                        text = "Feed posts are text-only to keep AirMate fast and free of heavy media uploads.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = postCaption,
                        onValueChange = { postCaption = it.take(1000) },
                        label = { Text("Share a thought or city update...") },
                        minLines = 4,
                        supportingText = { Text("${postCaption.length}/1000") },
                        modifier = Modifier.fillMaxWidth().testTag("text_post_caption_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = postLocation,
                        onValueChange = { postLocation = it.take(100) },
                        label = { Text("Neighborhood tag (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting && postCaption.trim().isNotEmpty(),
                        onClick = {
                            isSubmitting = true
                            formError = null
                            scope.launch {
                                val res = discoveryRepository.createPost(
                                    caption = postCaption,
                                    mediaType = MediaType.TEXT,
                                    locationLabel = postLocation,
                                    authorName = displayName,
                                    authorUsername = username,
                                    authorPhotoUrl = safePublicPhotoUrl
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onSuccessMessage("Text post shared to Explore Public!")
                                    onDismiss()
                                } else {
                                    formError = res.exceptionOrNull()?.localizedMessage ?: "Failed to publish post."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("publish_text_post_button")
                    ) {
                        if (isSubmitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text("Share Text Post")
                    }
                }
            }
        }
    }

    if (showActivityLocationPicker) {
        EventLocationPickerDialog(
            initialLat = actPickedLat ?: centerLat.ifNaN(SaathSampleData.DEFAULT_CENTER_LAT),
            initialLng = actPickedLng ?: centerLng.ifNaN(SaathSampleData.DEFAULT_CENTER_LNG),
            dialogTitle = "Drop Activity Pin",
            confirmLabel = "Use Activity Location",
            onConfirm = { lat, lng, areaLabel ->
                actPickedLat = lat
                actPickedLng = lng
                actHasExplicitPin = true
                if (!areaLabel.isNullOrBlank()) {
                    actArea = areaLabel
                }
                showActivityLocationPicker = false
            },
            onDismiss = { showActivityLocationPicker = false }
        )
    }
}

private fun Double.ifNaN(fallback: Double): Double = if (this.isNaN()) fallback else this

@Composable
private fun FallbackLocationBanner(
    itemLabel: String,
    isResolvingLocation: Boolean,
    onUseMyLocationClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .testTag("create_event_fallback_location_notice")
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "Device location isn't active yet, so this $itemLabel will be placed in the preview area (approx. San Francisco) and may not appear to users in your city.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                enabled = !isResolvingLocation,
                onClick = onUseMyLocationClick,
                modifier = Modifier.testTag("create_use_my_location_button")
            ) {
                if (isResolvingLocation) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Finding approx. area...")
                } else {
                    Text("Use My Current Location")
                }
            }
        }
    }
}

@Composable
private fun CreateOptionRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag(tag),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = title, tint = tint, modifier = Modifier.size(24.dp))
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
