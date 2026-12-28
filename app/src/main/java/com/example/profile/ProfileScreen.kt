package com.example.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.activities.EventListCard
import com.example.common.Base64ImageHelper
import com.example.common.EmptyStateCard
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.common.sanitizePublicPhotoUrl
import com.example.domain.AvailabilityDuration
import com.example.feed.FeedLogic
import com.example.models.SocialEvent
import com.example.models.SocialPost
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathGradients
import com.example.ui.theme.SaathTealDark
import com.example.ui.theme.SunsetRed
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel,
    fallbackDisplayName: String,
    fallbackPhotoUrl: String?,
    onOpenSettings: () -> Unit,
    onOpenEditProfile: () -> Unit,
    onOpenEvent: (SocialEvent) -> Unit,
    centerLat: Double,
    centerLng: Double,
    onLoadMemories: () -> Unit = {},
    hasUpdateAvailable: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = LocalSaathColors.current
    val account = state.account
    val displayName = account?.displayName?.ifBlank { fallbackDisplayName } ?: fallbackDisplayName
    val username = account?.username?.ifBlank { "airmate_user" } ?: "airmate_user"
    val bio = account?.bio?.ifBlank { "Discovering places & meeting great people on AirMate." }
        ?: "Discovering places & meeting great people on AirMate."
    val optedIn = state.availabilityIsActive
    var showDeletePhotoDialog by remember { mutableStateOf(false) }
    var showAvailabilitySheet by remember { mutableStateOf(false) }
    var postPendingDelete by remember { mutableStateOf<SocialPost?>(null) }

    LaunchedEffect(state.selectedTab) {
        if (state.selectedTab == ProfileTab.MEMORIES) {
            onLoadMemories()
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.setProcessingPhoto(true)
            scope.launch {
                val res = Base64ImageHelper.processProfileImage(context, uri)
                res.fold(
                    onSuccess = { encoded -> viewModel.stageProfileImagePreview(encoded) },
                    onFailure = { err ->
                        viewModel.setPhotoError(
                            err.localizedMessage ?: "Could not process selected photo."
                        )
                    }
                )
            }
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars),
        contentPadding = PaddingValues(bottom = 104.dp)
    ) {
        item {
            // Premium Top Profile Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "@$username",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (!state.isDiscoverable) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = "Hidden",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.testTag("profile_settings_button")
                ) {
                    Box {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = if (hasUpdateAvailable) {
                                "Open settings (update available)"
                            } else {
                                "Open settings"
                            }
                        )
                        if (hasUpdateAvailable) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(SunsetRed)
                            )
                        }
                    }
                }
            }
        }

        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
            ) {
                state.photoError?.let { err ->
                    ErrorBanner(
                        message = err,
                        onDismiss = { viewModel.clearPhotoMessages() },
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }
                state.photoStatusMessage?.let { msg ->
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.availableGreen.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, extended.availableGreen.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = extended.availableGreen,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { viewModel.clearPhotoMessages() }) {
                                Text("OK")
                            }
                        }
                    }
                }

                // Instagram-inspired avatar + stats row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        Box(
                            modifier = Modifier
                                .size(92.dp)
                                .clip(CircleShape)
                                .border(
                                    width = 2.5.dp,
                                    brush = if (optedIn) {
                                        SaathGradients.storyRing
                                    } else {
                                        Brush.linearGradient(
                                            listOf(
                                                MaterialTheme.colorScheme.outline,
                                                MaterialTheme.colorScheme.outlineVariant
                                            )
                                        )
                                    },
                                    shape = CircleShape
                                )
                                .padding(4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            SaathAvatar(
                                initials = displayName.take(2),
                                photoUrl = sanitizePublicPhotoUrl(account?.photoUrl)
                                    ?: sanitizePublicPhotoUrl(fallbackPhotoUrl),
                                bitmap = state.profileBitmap,
                                size = 80.dp,
                                accentColor = SaathTealDark
                            )
                        }
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(30.dp)
                                .clip(CircleShape)
                                .clickable(enabled = !state.isUpdatingPhoto) {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                }
                                .testTag("profile_change_photo_button"),
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                            border = BorderStroke(2.dp, MaterialTheme.colorScheme.background)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                if (state.isUpdatingPhoto) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.PhotoCamera,
                                        contentDescription = "Update profile photo",
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(18.dp))
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.SpaceAround
                    ) {
                        StatCounter(
                            if (state.myPosts.isNotEmpty() || state.isPostsLoaded) state.myPosts.size.toString()
                            else (account?.postsCount ?: 0L).toString(),
                            "Posts"
                        )
                        StatCounter(state.verifiedFriendsCount.toString(), "Friends")
                        StatCounter(state.completedMeetupsCount.toString(), "Meetups")
                        StatCounter(
                            if (state.hostedEvents.isNotEmpty()) state.hostedEvents.size.toString()
                            else (account?.hostedEventsCount ?: 0L).toString(),
                            "Hosted"
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = bio,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                account?.city?.takeIf { it.isNotBlank() }?.let { city ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = "City",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = city,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                val userInterests = account?.interests.orEmpty()
                if (userInterests.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        userInterests.forEach { interest ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Text(
                                    text = interest,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Instagram-style Edit Profile + Settings action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onOpenEditProfile,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("profile_edit_button")
                    ) {
                        Text("Edit Profile", style = MaterialTheme.typography.labelLarge)
                    }
                    OutlinedButton(
                        onClick = onOpenSettings,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .testTag("profile_settings_action_button")
                    ) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Settings", style = MaterialTheme.typography.labelLarge)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Opt-in Available Now Switch Card
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (optedIn) {
                                        "Available Now • ${state.availabilityRemainingMinutes}m left"
                                    } else {
                                        "Available Now • Hidden"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (optedIn) extended.availableGreen else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (optedIn) {
                                        val mood = state.availability?.mood?.ifBlank { "Coffee" } ?: "Coffee"
                                        val area = state.availability?.areaLabel?.ifBlank { "Approx. neighborhood" } ?: "Approx. neighborhood"
                                        "$mood • $area"
                                    } else {
                                        "Auto-expires after selected duration. Coarse area only."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { showAvailabilitySheet = true },
                                modifier = Modifier.testTag("profile_avail_customize_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Tune,
                                    contentDescription = "Customize availability"
                                )
                            }
                            Switch(
                                checked = optedIn,
                                onCheckedChange = { enabled ->
                                    viewModel.toggleAvailability(
                                        displayName = displayName,
                                        photoUrl = sanitizePublicPhotoUrl(account?.photoUrl)
                                            ?: sanitizePublicPhotoUrl(fallbackPhotoUrl),
                                        optedIn = enabled,
                                        centerLat = centerLat,
                                        centerLng = centerLng,
                                        duration = state.selectedDuration
                                    )
                                },
                                modifier = Modifier.testTag("profile_availability_switch")
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AvailabilityDuration.entries.forEach { d ->
                                FilterChip(
                                    selected = state.selectedDuration == d,
                                    onClick = {
                                        viewModel.selectAvailabilityDuration(d)
                                        if (optedIn) {
                                            viewModel.toggleAvailability(
                                                displayName = displayName,
                                                photoUrl = sanitizePublicPhotoUrl(account?.photoUrl)
                                                    ?: sanitizePublicPhotoUrl(fallbackPhotoUrl),
                                                optedIn = true,
                                                centerLat = centerLat,
                                                centerLng = centerLng,
                                                duration = d
                                            )
                                        }
                                    },
                                    label = { Text(d.label, style = MaterialTheme.typography.labelSmall) },
                                    modifier = Modifier.testTag("profile_avail_duration_${d.minutes}")
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }
        }

        item {
            PrimaryTabRow(
                selectedTabIndex = state.selectedTab.ordinal,
                containerColor = MaterialTheme.colorScheme.background
            ) {
                ProfileTab.entries.forEach { tab ->
                    Tab(
                        selected = tab == state.selectedTab,
                        onClick = { viewModel.selectTab(tab) },
                        text = { Text(tab.label, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
                        modifier = Modifier.testTag("profile_tab_${tab.name.lowercase()}")
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        when (state.selectedTab) {
            ProfileTab.POSTS -> {
                when {
                    !state.isPostsLoaded -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    state.postsError != null && state.myPosts.isEmpty() -> {
                        item {
                            ErrorBanner(
                                message = state.postsError ?: "Could not load your posts.",
                                onDismiss = { viewModel.clearPostsError() },
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }
                    }
                    state.myPosts.isEmpty() -> {
                        item {
                            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                EmptyStateCard(
                                    icon = Icons.Rounded.Edit,
                                    title = "Share text updates with your city",
                                    description = "Tap the central + button → Text Post to publish a note to Explore Public. Feed posts stay text-only."
                                )
                            }
                        }
                    }
                    else -> {
                        items(state.myPosts, key = { "my_post_${it.id}" }) { post ->
                            ProfilePostCard(
                                post = post,
                                isDeleting = state.deletingPostId == post.id,
                                onDeleteClick = { postPendingDelete = post },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
            ProfileTab.EVENTS -> {
                if (state.hostedEvents.isNotEmpty()) {
                    item {
                        Text(
                            text = "Your Hosted Events (${state.hostedEvents.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                    }
                    items(state.hostedEvents, key = { it.id }) { event ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            EventListCard(event = event, onClick = { onOpenEvent(event) })
                        }
                    }
                } else {
                    item {
                        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                            EmptyStateCard(
                                icon = Icons.Rounded.Event,
                                title = "No hosted events yet",
                                description = "Create a public or private event using the + button. Events you host appear here for management."
                            )
                        }
                    }
                }
            }
            ProfileTab.MEMORIES -> {
                when {
                    state.isLoadingMemories && state.memoryEvents.isEmpty() -> {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 28.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    }
                    state.memoryEvents.isEmpty() -> {
                        item {
                            Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                                EmptyStateCard(
                                    icon = Icons.Outlined.ChatBubbleOutline,
                                    title = "Text-based event memories",
                                    description = "Event memories are saved as comments inside each event. Join or host an event to start sharing memories."
                                )
                            }
                        }
                    }
                    else -> {
                        item {
                            Text(
                                text = "Tap an event to view or add text memories",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                            )
                        }
                        items(state.memoryEvents, key = { "memory_${it.id}" }) { event ->
                            Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                                EventListCard(event = event, onClick = { onOpenEvent(event) })
                            }
                        }
                    }
                }
            }
        }
    }

    // Preview-before-save dialog for profile picture!
    val pendingBmp = state.pendingPreviewBitmap
    val pendingEnc = state.pendingPreviewImage
    if (pendingBmp != null && pendingEnc != null) {
        AlertDialog(
            onDismissRequest = { if (!state.isUpdatingPhoto) viewModel.discardStagedImage() },
            title = { Text("Save profile photo?") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SaathAvatar(
                        initials = displayName.take(2),
                        bitmap = pendingBmp,
                        size = 112.dp,
                        accentColor = SaathTealDark
                    )
                    Text(
                        text = "Compressed JPEG • ${pendingEnc.width}×${pendingEnc.height} px • ${Base64ImageHelper.formatKb(pendingEnc.byteSize)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !state.isUpdatingPhoto,
                    onClick = { viewModel.confirmSaveStagedImage() },
                    modifier = Modifier.testTag("confirm_save_profile_photo")
                ) {
                    if (state.isUpdatingPhoto) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Saving...")
                    } else {
                        Text("Save Photo")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !state.isUpdatingPhoto,
                    onClick = { viewModel.discardStagedImage() }
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showDeletePhotoDialog) {
        AlertDialog(
            onDismissRequest = { showDeletePhotoDialog = false },
            title = { Text("Remove profile photo?") },
            text = { Text("Your custom profile picture will be removed from AirMate.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeletePhotoDialog = false
                        viewModel.deleteProfileImage()
                    }
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeletePhotoDialog = false }) { Text("Cancel") }
            }
        )
    }

    postPendingDelete?.let { post ->
        AlertDialog(
            onDismissRequest = { postPendingDelete = null },
            title = { Text("Delete post?") },
            text = { Text("This text post will be permanently removed from AirMate.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val targetId = post.id
                        postPendingDelete = null
                        viewModel.deletePost(targetId)
                    },
                    modifier = Modifier.testTag("confirm_delete_post_button")
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { postPendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    if (showAvailabilitySheet) {
        val current = state.availability
        AvailabilityEditSheet(
            initialMood = current?.mood.orEmpty(),
            initialNote = current?.note.orEmpty(),
            initialAreaLabel = current?.areaLabel.orEmpty(),
            initialDuration = state.selectedDuration,
            isCurrentlyActive = optedIn,
            onSave = { mood, note, areaLabel, duration, activateNow ->
                viewModel.saveAvailabilityDetails(
                    displayName = displayName,
                    photoUrl = sanitizePublicPhotoUrl(account?.photoUrl)
                        ?: sanitizePublicPhotoUrl(fallbackPhotoUrl),
                    mood = mood,
                    note = note,
                    areaLabel = areaLabel,
                    duration = duration,
                    optedIn = activateNow,
                    centerLat = centerLat,
                    centerLng = centerLng,
                    onSuccess = { showAvailabilitySheet = false }
                )
            },
            onDismiss = { showAvailabilitySheet = false }
        )
    }
}

@Composable
private fun ProfilePostCard(
    post: SocialPost,
    isDeleting: Boolean,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .testTag("profile_post_card_${post.id}")
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = FeedLogic.formatRelativePostTime(post),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(
                    enabled = !isDeleting,
                    onClick = onDeleteClick,
                    modifier = Modifier.testTag("profile_delete_post_${post.id}")
                ) {
                    if (isDeleting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete post",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Text(
                text = post.caption,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(end = 10.dp)
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "${post.likesCount.coerceAtLeast(0L)} likes • ${post.visibility.lowercase().replaceFirstChar { it.uppercase() }}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatCounter(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}
