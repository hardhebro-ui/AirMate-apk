package com.example.profile

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.example.common.SampleDataBadge
import com.example.common.sanitizePublicPhotoUrl
import com.example.models.SocialEvent
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathTealDark
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel,
    fallbackDisplayName: String,
    fallbackPhotoUrl: String?,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onSignOutClick: () -> Unit,
    onOpenEvent: (SocialEvent) -> Unit,
    centerLat: Double,
    centerLng: Double,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = LocalSaathColors.current
    val account = state.account
    val displayName = account?.displayName?.ifBlank { fallbackDisplayName } ?: fallbackDisplayName
    val username = account?.username?.ifBlank { "airmate_explorer" } ?: "airmate_explorer"
    val bio = account?.bio?.ifBlank { "Discovering places & meeting great people on AirMate." }
        ?: "Discovering places & meeting great people on AirMate."
    val optedIn = state.availability?.optedIn == true

    var showDeletePhotoDialog by remember { mutableStateOf(false) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = Base64ImageHelper.processProfileImage(context, uri)
                res.fold(
                    onSuccess = { encoded -> viewModel.uploadProfileImage(encoded) },
                    onFailure = { err ->
                        viewModel.setPhotoError(
                            err.localizedMessage ?: "Could not process selected photo."
                        )
                    }
                )
            }
        }
    }

    LaunchedEffect(state.photoStatusMessage) {
        if (state.photoStatusMessage != null) {
            // Leave visible inline badge until user interacts or triggers another action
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
            // Top Profile Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("@$username", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onBackground)
                    if (account == null) SampleDataBadge("DEMO PROFILE")
                }
                Row {
                    IconButton(onClick = onToggleTheme, modifier = Modifier.testTag("theme_toggle_button")) {
                        Icon(
                            imageVector = if (isDarkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                            contentDescription = "Toggle light or dark theme"
                        )
                    }
                    IconButton(onClick = onSignOutClick, modifier = Modifier.testTag("sign_out_button")) {
                        Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = "Sign out")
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
                        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = extended.availableGreen)
                            TextButton(onClick = { viewModel.clearPhotoMessages() }) {
                                Text("OK")
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(contentAlignment = Alignment.BottomEnd) {
                        SaathAvatar(
                            initials = displayName.take(2),
                            photoUrl = sanitizePublicPhotoUrl(account?.photoUrl)
                                ?: sanitizePublicPhotoUrl(fallbackPhotoUrl),
                            bitmap = state.profileBitmap,
                            size = 84.dp,
                            accentColor = SaathTealDark,
                            showOnlineDot = optedIn
                        )
                        Surface(
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .size(32.dp)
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
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        StatCounter((account?.postsCount ?: 0L).toString(), "Posts")
                        StatCounter((account?.friendsCount ?: 0L).toString(), "Friends")
                        StatCounter((account?.joinedEventsCount ?: 0L).toString(), "Joined")
                        StatCounter(
                            if (state.hostedEvents.isNotEmpty()) state.hostedEvents.size.toString()
                            else (account?.hostedEventsCount ?: 0L).toString(),
                            "Hosted"
                        )
                    }
                }

                // Compact photo management actions
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        enabled = !state.isUpdatingPhoto,
                        onClick = {
                            photoPicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.testTag("profile_upload_photo_button")
                    ) {
                        Text(if (state.profileBitmap != null) "Replace photo" else "Add photo")
                    }
                    if (state.profileBitmap != null) {
                        TextButton(
                            enabled = !state.isUpdatingPhoto,
                            onClick = { showDeletePhotoDialog = true },
                            modifier = Modifier.testTag("profile_delete_photo_button")
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Remove", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(modifier = Modifier.height(3.dp))
                Text(bio, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                            ) {
                                Text(
                                    text = interest,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))

                // Opt-in Available Now Switch Card
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (optedIn) "Available Now • Visible (approx. area)" else "Available Now • Hidden",
                                style = MaterialTheme.typography.titleSmall,
                                color = if (optedIn) extended.availableGreen else MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Precise GPS coordinates are never shared publicly.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = optedIn,
                            onCheckedChange = {
                                viewModel.toggleAvailability(
                                    displayName = displayName,
                                    photoUrl = sanitizePublicPhotoUrl(account?.photoUrl)
                                        ?: sanitizePublicPhotoUrl(fallbackPhotoUrl),
                                    optedIn = it,
                                    centerLat = centerLat,
                                    centerLng = centerLng
                                )
                            },
                            modifier = Modifier.testTag("profile_availability_switch")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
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
                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        EmptyStateCard(
                            icon = Icons.Rounded.Edit,
                            title = "Share text updates with your city",
                            description = "Tap the central Create button → Text Post to publish a note to Explore Public. Feed posts are text-only to keep AirMate fast and lightweight."
                        )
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
                                description = "Create a public or private event using the + button. Events you host (including private ones) appear here for easy editing, invitations, and cancellation."
                            )
                        }
                    }
                }
            }
            ProfileTab.MEMORIES -> {
                item {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        EmptyStateCard(
                            icon = Icons.Outlined.ChatBubbleOutline,
                            title = "Text-based event memories",
                            description = "AirMate stores event memories as comments inside each event. Open any event you joined or hosted to read and share memories."
                        )
                    }
                }
            }
        }
    }

    if (showDeletePhotoDialog) {
        AlertDialog(
            onDismissRequest = { showDeletePhotoDialog = false },
            title = { Text("Remove profile photo?") },
            text = { Text("Your custom profile picture will be deleted from AirMate.") },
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
                TextButton(onClick = { showDeletePhotoDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StatCounter(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}
