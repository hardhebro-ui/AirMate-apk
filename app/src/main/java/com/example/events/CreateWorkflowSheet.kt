package com.example.events

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.Celebration
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.SaathSampleData
import com.example.models.EventCategory
import com.example.models.MediaType
import com.example.repositories.DiscoveryRepository
import com.example.repositories.UserRepository
import com.example.ui.theme.SaathAvailableGreen
import com.example.ui.theme.SaathBlue
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SaathPurple
import com.example.ui.theme.SaathTealDark
import kotlinx.coroutines.launch

private enum class CreateFlowStep {
    MENU, EVENT, ACTIVITY, AVAILABILITY, PHOTO_POST, VIDEO_POST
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
    onDismiss: () -> Unit,
    onSuccessMessage: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(CreateFlowStep.MENU) }
    var isSubmitting by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }

    // Event Form State
    var eventTitle by remember { mutableStateOf("") }
    var eventDesc by remember { mutableStateOf("") }
    var eventArea by remember { mutableStateOf("Downtown Area") }
    var eventSchedule by remember { mutableStateOf("Sat • 6:00 PM") }
    var eventCategory by remember { mutableStateOf(EventCategory.COFFEE) }

    // Activity Form State
    var actTitle by remember { mutableStateOf("") }
    var actDesc by remember { mutableStateOf("") }
    var actType by remember { mutableStateOf("Coffee partner needed") }
    var actArea by remember { mutableStateOf("Mid-Market Area") }
    var actTime by remember { mutableStateOf("Today • 5:00 PM") }

    // Available Now Form State
    var availOptIn by remember { mutableStateOf(true) }
    var availMood by remember { mutableStateOf("Coffee") }
    var availNote by remember { mutableStateOf("") }

    // Post Form State
    var postCaption by remember { mutableStateOf("") }
    var postLocation by remember { mutableStateOf("") }
    var pickedMediaUri by remember { mutableStateOf<Uri?>(null) }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri -> pickedMediaUri = uri }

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
                            CreateFlowStep.PHOTO_POST -> "Create Photo Post"
                            CreateFlowStep.VIDEO_POST -> "Create Video Post"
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
                        subtitle = "Host a coffee meetup, party, movie night, or trip",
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
                    Text("Social Posts", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { step = CreateFlowStep.PHOTO_POST },
                            modifier = Modifier.weight(1f).height(52.dp).testTag("create_option_photo")
                        ) {
                            Icon(Icons.Rounded.AddPhotoAlternate, null, tint = SaathBlue, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Photo Post")
                        }
                        OutlinedButton(
                            onClick = { step = CreateFlowStep.VIDEO_POST },
                            modifier = Modifier.weight(1f).height(52.dp).testTag("create_option_video")
                        ) {
                            Icon(Icons.Rounded.Videocam, null, tint = SaathPurple, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Video Post")
                        }
                    }
                }

                CreateFlowStep.EVENT -> {
                    OutlinedTextField(eventTitle, { eventTitle = it }, label = { Text("Event title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(eventDesc, { eventDesc = it }, label = { Text("What's happening?") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Category", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EventCategory.entries.forEach { cat ->
                            FilterChip(
                                selected = cat == eventCategory,
                                onClick = { eventCategory = cat },
                                label = { Text(cat.displayName) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(eventArea, { eventArea = it }, label = { Text("Neighborhood / Area label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(eventSchedule, { eventSchedule = it }, label = { Text("Date & time label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting && eventTitle.trim().length >= 3,
                        onClick = {
                            isSubmitting = true
                            formError = null
                            scope.launch {
                                val res = discoveryRepository.createEvent(
                                    title = eventTitle,
                                    description = eventDesc,
                                    category = eventCategory,
                                    areaLabel = eventArea,
                                    coarseLat = centerLat.ifNaN(SaathSampleData.DEFAULT_CENTER_LAT),
                                    coarseLng = centerLng.ifNaN(SaathSampleData.DEFAULT_CENTER_LNG),
                                    maxAttendees = 20L,
                                    scheduledLabel = eventSchedule,
                                    hostName = displayName,
                                    hostPhotoUrl = photoUrl
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onSuccessMessage("Event published to AirMate map!")
                                    onDismiss()
                                } else {
                                    formError = res.exceptionOrNull()?.localizedMessage ?: "Failed to create event."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        if (isSubmitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text("Publish Event")
                    }
                }

                CreateFlowStep.ACTIVITY -> {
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
                    OutlinedTextField(actArea, { actArea = it }, label = { Text("Approx. area") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(actTime, { actTime = it }, label = { Text("When") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting && actTitle.trim().length >= 3,
                        onClick = {
                            isSubmitting = true
                            formError = null
                            val cat = when {
                                actType.contains("Movie", true) -> "MOVIES"
                                actType.contains("Dinner", true) -> "FOOD"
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
                                    coarseLat = centerLat,
                                    coarseLng = centerLng,
                                    neededCount = 1L,
                                    timeLabel = actTime,
                                    creatorName = displayName,
                                    creatorPhotoUrl = photoUrl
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
                                    photoUrl = photoUrl,
                                    optedIn = availOptIn,
                                    areaLabel = "Approx. neighborhood",
                                    coarseLat = centerLat,
                                    coarseLng = centerLng,
                                    mood = availMood,
                                    note = availNote.ifBlank { "Open to hanging out!" }
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onSuccessMessage(if (availOptIn) "You're live on AirMate (approx. area)." else "Availability hidden.")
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

                CreateFlowStep.PHOTO_POST, CreateFlowStep.VIDEO_POST -> {
                    val isVideo = step == CreateFlowStep.VIDEO_POST
                    OutlinedButton(
                        onClick = {
                            mediaPicker.launch(
                                PickVisualMediaRequest(
                                    if (isVideo) ActivityResultContracts.PickVisualMedia.VideoOnly
                                    else ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        Icon(if (isVideo) Icons.Rounded.Videocam else Icons.Rounded.AddPhotoAlternate, null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (pickedMediaUri != null) "Media selected (upload pipeline coming in Build 02)"
                            else if (isVideo) "Pick Video (Preview Metadata)" else "Pick Photo (Preview Metadata)"
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(postCaption, { postCaption = it }, label = { Text("Write a caption...") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(postLocation, { postLocation = it }, label = { Text("Place tag (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(
                        enabled = !isSubmitting && postCaption.trim().isNotEmpty(),
                        onClick = {
                            isSubmitting = true
                            formError = null
                            scope.launch {
                                val res = discoveryRepository.createPost(
                                    caption = postCaption,
                                    mediaType = if (isVideo) MediaType.VIDEO else MediaType.PHOTO,
                                    locationLabel = postLocation,
                                    authorName = displayName,
                                    authorUsername = username,
                                    authorPhotoUrl = photoUrl
                                )
                                isSubmitting = false
                                if (res.isSuccess) {
                                    onSuccessMessage("Post shared to Explore Public!")
                                    onDismiss()
                                } else {
                                    formError = res.exceptionOrNull()?.localizedMessage ?: "Failed to publish post."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(52.dp)
                    ) {
                        if (isSubmitting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Text("Share Post")
                    }
                }
            }
        }
    }
}

private fun Double.ifNaN(fallback: Double): Double = if (this.isNaN()) fallback else this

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
