package com.example.map

import android.graphics.Bitmap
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.activities.categoryColor
import com.example.activities.categoryIcon
import com.example.common.SaathAvatar
import com.example.common.SampleDataBadge
import com.example.events.EventCommentsSection
import com.example.events.HostInvitationsSection
import com.example.models.CompanyActivity
import com.example.models.DistanceFilter
import com.example.models.EventAttendee
import com.example.models.EventComment
import com.example.models.EventInvitation
import com.example.models.SocialEvent
import com.example.models.UserAvailability
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventDetailSheet(
    event: SocialEvent,
    currentUserId: String,
    isHost: Boolean,
    bannerBitmap: Bitmap?,
    myAttendance: EventAttendee?,
    attendees: List<EventAttendee>,
    invitations: List<EventInvitation>,
    comments: List<EventComment>,
    commentsLoading: Boolean,
    commentsError: String?,
    isActionInProgress: Boolean,
    onDismiss: () -> Unit,
    onJoinOrRequestClick: () -> Unit,
    onLeaveClick: () -> Unit,
    onApproveAttendee: (String) -> Unit,
    onDeclineAttendee: (String) -> Unit,
    onEditEventClick: () -> Unit,
    onCancelEventConfirm: () -> Unit,
    onInviteByUsername: (String) -> Unit,
    onRevokeInvitation: (String) -> Unit,
    onAddComment: (String) -> Unit,
    onEditComment: (String, String) -> Unit,
    onDeleteComment: (String) -> Unit,
    onReportClick: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = categoryColor(event.category)
    val extended = LocalSaathColors.current
    var showFullDetails by remember { mutableStateOf(false) }
    var showCancelConfirmDialog by remember { mutableStateOf(false) }

    val approvedCount = remember(attendees) { attendees.count { it.status == "APPROVED" } }
    val pendingAttendees = remember(attendees) { attendees.filter { it.status == "REQUESTED" } }
    val isEventOpen = event.status == "ACTIVE"
    val myStatus = myAttendance?.status
    val canPostComment = !event.sampleData && (isHost || myStatus == "APPROVED")
    val bannerImg = remember(bannerBitmap) { bannerBitmap?.takeIf { !it.isRecycled }?.asImageBitmap() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            if (bannerImg != null) {
                Image(
                    bitmap = bannerImg,
                    contentDescription = "${event.title} banner",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(MaterialTheme.shapes.large)
                )
                Spacer(modifier = Modifier.height(16.dp))
            } else if (event.sampleBannerRes != null) {
                Image(
                    painter = painterResource(id = event.sampleBannerRes),
                    contentDescription = event.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .clip(MaterialTheme.shapes.large)
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(shape = RoundedCornerShape(999.dp), color = accent) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(categoryIcon(event.category), null, tint = Color.White, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = event.category.lowercase().replaceFirstChar { it.uppercase() },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White
                        )
                    }
                }
                if (event.sampleData) SampleDataBadge("SAMPLE EVENT")
                if (!event.sampleData && event.visibility == "PRIVATE") {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(Icons.Rounded.Lock, null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(12.dp))
                            Text(
                                text = "PRIVATE",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
                if (!event.sampleData && event.requiresApproval) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = "Approval Required",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
                if (!event.sampleData && event.status != "ACTIVE") {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            text = event.status,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(event.title, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = if (isHost) "Hosted by you" else "Hosted by ${event.hostName}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(event.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(14.dp))
            InfoRow(Icons.Rounded.Schedule, event.scheduledLabel)
            Spacer(modifier = Modifier.height(6.dp))
            InfoRow(Icons.Rounded.LocationOn, "${event.areaLabel} • approx. ${event.distanceKm} km away")
            Spacer(modifier = Modifier.height(6.dp))
            InfoRow(
                Icons.Rounded.Group,
                if (event.sampleData) {
                    "${event.attendeeCount} / ${event.maxAttendees} participants"
                } else {
                    "${event.attendeeCount} / ${event.maxAttendees} listed • $approvedCount approved RSVP(s)"
                }
            )
            Spacer(modifier = Modifier.height(12.dp))
            val ratio = (event.attendeeCount.toFloat() / event.maxAttendees.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f)
            LinearProgressIndicator(
                progress = { ratio },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(999.dp))
            )

            if (!event.sampleData && myStatus != null) {
                Spacer(modifier = Modifier.height(12.dp))
                val badgeColor = when (myStatus) {
                    "APPROVED" -> extended.availableGreen
                    "REQUESTED" -> SaathCoral
                    else -> MaterialTheme.colorScheme.error
                }
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = badgeColor.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = badgeColor, modifier = Modifier.size(18.dp))
                        Text(
                            text = when (myStatus) {
                                "APPROVED" -> "Your RSVP is approved."
                                "REQUESTED" -> "Your join request is awaiting host approval."
                                "DECLINED" -> "The host declined this join request."
                                else -> "RSVP status: $myStatus"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = badgeColor
                        )
                    }
                }
            }

            if (showFullDetails) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Text("Event Details & Guidelines", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text("Visibility: ${event.visibility.lowercase().replaceFirstChar { it.uppercase() }}", style = MaterialTheme.typography.bodySmall)
                        Text("Status: ${event.status}", style = MaterialTheme.typography.bodySmall)
                        event.venueLabel?.takeIf { it.isNotBlank() }?.let {
                            Text("Venue / spot: $it", style = MaterialTheme.typography.bodySmall)
                        }
                        event.contributionDetails?.takeIf { it.isNotBlank() }?.let {
                            Text("Contribution: $it", style = MaterialTheme.typography.bodySmall)
                        }
                        event.rules?.takeIf { it.isNotBlank() }?.let {
                            Text("Rules: $it", style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Exact GPS coordinates are never exposed publicly.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (event.sampleData) {
                            Text("This is a sample preview event shown while live events are unavailable.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                when {
                    event.sampleData -> {
                        Button(
                            onClick = onJoinOrRequestClick,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("event_rsvp_button")
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Preview Only")
                        }
                    }
                    isHost -> {
                        OutlinedButton(
                            enabled = false,
                            onClick = {},
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("event_host_badge")
                        ) {
                            Text("You're the Host")
                        }
                    }
                    myStatus == "APPROVED" -> {
                        OutlinedButton(
                            enabled = !isActionInProgress,
                            onClick = onLeaveClick,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("event_leave_button")
                        ) {
                            Text("Leave Event")
                        }
                    }
                    myStatus == "REQUESTED" -> {
                        OutlinedButton(
                            enabled = !isActionInProgress,
                            onClick = onLeaveClick,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("event_cancel_request_button")
                        ) {
                            Text("Cancel Request")
                        }
                    }
                    myStatus == "DECLINED" -> {
                        OutlinedButton(
                            enabled = false,
                            onClick = {},
                            modifier = Modifier.weight(1.3f)
                        ) {
                            Text("Declined")
                        }
                    }
                    else -> {
                        Button(
                            enabled = isEventOpen && !isActionInProgress,
                            onClick = onJoinOrRequestClick,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("event_rsvp_button")
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                when {
                                    !isEventOpen -> "Closed"
                                    event.requiresApproval -> "Request to Join"
                                    else -> "Join Event"
                                }
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = { showFullDetails = !showFullDetails },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("event_details_toggle")
                ) {
                    Text(if (showFullDetails) "Hide" else "Details")
                }
                OutlinedButton(onClick = onReportClick) {
                    Icon(Icons.Rounded.Flag, "Report event", modifier = Modifier.size(18.dp))
                }
            }

            // Host-only Edit / Cancel actions
            if (isHost && !event.sampleData) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = !isActionInProgress,
                        onClick = onEditEventClick,
                        modifier = Modifier.weight(1f).testTag("event_edit_button")
                    ) {
                        Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Edit")
                    }
                    if (event.status == "ACTIVE") {
                        OutlinedButton(
                            enabled = !isActionInProgress,
                            onClick = { showCancelConfirmDialog = true },
                            modifier = Modifier.weight(1f).testTag("event_cancel_button")
                        ) {
                            Icon(Icons.Rounded.Cancel, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Cancel Event", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Host-only attendee approval section
            if (isHost && !event.sampleData) {
                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Manage Attendees (${attendees.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                if (attendees.isEmpty()) {
                    Text(
                        text = "No RSVP requests yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    if (pendingAttendees.isNotEmpty()) {
                        Text(
                            text = "Pending approval (${pendingAttendees.size})",
                            style = MaterialTheme.typography.labelMedium,
                            color = SaathCoral
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        attendees.forEach { att ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SaathAvatar(
                                        initials = att.displayName.ifBlank { "AM" }.take(2),
                                        photoUrl = att.photoUrl,
                                        size = 36.dp,
                                        accentColor = accent
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = att.displayName.ifBlank { "AirMate Member" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = att.status,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = when (att.status) {
                                                "APPROVED" -> extended.availableGreen
                                                "REQUESTED" -> SaathCoral
                                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                    if (att.status == "REQUESTED") {
                                        OutlinedButton(
                                            enabled = !isActionInProgress,
                                            onClick = { onDeclineAttendee(att.userId) },
                                            modifier = Modifier.padding(end = 6.dp)
                                        ) {
                                            Text("Decline")
                                        }
                                        Button(
                                            enabled = !isActionInProgress,
                                            onClick = { onApproveAttendee(att.userId) }
                                        ) {
                                            Text("Approve")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                HostInvitationsSection(
                    invitations = invitations,
                    eventActive = event.status == "ACTIVE",
                    isBusy = isActionInProgress,
                    onInviteByUsername = onInviteByUsername,
                    onRevokeInvitation = onRevokeInvitation
                )
            }

            // Text-based event memories via comments (Build 03B)
            if (!event.sampleData) {
                Spacer(modifier = Modifier.height(18.dp))
                EventCommentsSection(
                    comments = comments,
                    isLoading = commentsLoading,
                    errorMessage = commentsError,
                    canPostComment = canPostComment,
                    isHost = isHost,
                    currentUserId = currentUserId,
                    isSubmitting = isActionInProgress,
                    onAddComment = onAddComment,
                    onEditComment = onEditComment,
                    onDeleteComment = onDeleteComment
                )
            }
        }
    }

    if (showCancelConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showCancelConfirmDialog = false },
            title = { Text("Cancel this event?") },
            text = { Text("This marks the event as CANCELLED and blocks new RSVPs. Attendance history and comments will remain preserved.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelConfirmDialog = false
                        onCancelEventConfirm()
                    }
                ) { Text("Cancel Event", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showCancelConfirmDialog = false }) { Text("Keep Active") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDetailSheet(
    activity: CompanyActivity,
    isOwnPost: Boolean,
    isActionInProgress: Boolean,
    onDismiss: () -> Unit,
    onSendInterestClick: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showFullDetails by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(shape = RoundedCornerShape(999.dp), color = SaathCoral.copy(alpha = 0.16f)) {
                    Text(
                        text = "FIND COMPANY • ${activity.category.lowercase().replaceFirstChar { it.uppercase() }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = SaathCoral,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                if (activity.sampleData) SampleDataBadge("SAMPLE ACTIVITY")
            }
            Spacer(modifier = Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(SaathCoral.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(categoryIcon(activity.category), null, tint = SaathCoral, modifier = Modifier.size(26.dp))
                }
                Spacer(modifier = Modifier.width(14.dp))
                Column {
                    Text(activity.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        text = if (isOwnPost) "Posted by you" else "Posted by ${activity.creatorName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(activity.description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(14.dp))
            InfoRow(Icons.Rounded.Schedule, activity.timeLabel)
            Spacer(modifier = Modifier.height(6.dp))
            InfoRow(Icons.Rounded.Group, "Looking for ${activity.neededCount} participant(s)")
            Spacer(modifier = Modifier.height(6.dp))
            InfoRow(Icons.Rounded.LocationOn, "${activity.areaLabel} • approx. ${activity.distanceKm} km away")
            if (showFullDetails) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("Activity Details", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                        Text("Status: ${activity.status}", style = MaterialTheme.typography.bodySmall)
                        Text("Exact meetup spot is shared only after mutual acceptance.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = !isOwnPost && !isActionInProgress,
                    onClick = onSendInterestClick,
                    modifier = Modifier
                        .weight(1.2f)
                        .testTag("activity_interest_button")
                ) {
                    Icon(Icons.Rounded.WavingHand, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        when {
                            activity.sampleData -> "Preview Only"
                            isOwnPost -> "Your Post"
                            else -> "Send Request"
                        }
                    )
                }
                OutlinedButton(
                    onClick = { showFullDetails = !showFullDetails },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("activity_details_toggle")
                ) {
                    Text(if (showFullDetails) "Hide Details" else "View Details")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonPreviewSheet(
    availability: UserAvailability,
    avatarBitmap: Bitmap? = null,
    isSelf: Boolean,
    isActionInProgress: Boolean,
    onDismiss: () -> Unit,
    onWaveClick: () -> Unit
) {
    val extended = LocalSaathColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showFullDetails by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SaathAvatar(
                    initials = availability.sampleAvatarInitials.ifBlank { availability.displayName.take(2) },
                    photoUrl = availability.photoUrl,
                    bitmap = avatarBitmap,
                    size = 64.dp,
                    accentColor = Color(availability.sampleAvatarColorHex),
                    showOnlineDot = true
                )
                Spacer(modifier = Modifier.width(16.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(availability.displayName, style = MaterialTheme.typography.titleLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(extended.availableGreen))
                        Text(
                            text = "Available Now • ${availability.mood}",
                            style = MaterialTheme.typography.labelMedium,
                            color = extended.availableGreen
                        )
                    }
                    if (availability.sampleData) {
                        Spacer(modifier = Modifier.height(4.dp))
                        SampleDataBadge("SAMPLE USER • NOT LIVE")
                    }
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(availability.note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Spacer(modifier = Modifier.height(10.dp))
            InfoRow(Icons.Rounded.Schedule, "Active now (opt-in)")
            Spacer(modifier = Modifier.height(6.dp))
            InfoRow(Icons.Rounded.Group, "1 person opted in")
            Spacer(modifier = Modifier.height(6.dp))
            InfoRow(Icons.Rounded.LocationOn, "${availability.areaLabel} • approx. ${availability.distanceKm} km away")
            if (showFullDetails) {
                Spacer(modifier = Modifier.height(12.dp))
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Privacy-first presence: AirMate only shows an approximate neighborhood zone, never exact GPS coordinates or private profile details.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = !isSelf && !isActionInProgress,
                    onClick = onWaveClick,
                    modifier = Modifier
                        .weight(1.2f)
                        .testTag("person_wave_button")
                ) {
                    Icon(Icons.Rounded.WavingHand, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        when {
                            availability.sampleData -> "Preview Only"
                            isSelf -> "You"
                            else -> "Say Hi"
                        }
                    )
                }
                OutlinedButton(
                    onClick = { showFullDetails = !showFullDetails },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("person_details_toggle")
                ) {
                    Text(if (showFullDetails) "Hide Details" else "View Details")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DistanceFilterSheet(
    selectedDistance: DistanceFilter,
    selectedCategory: MapCategorySubFilter,
    allowSampleFallback: Boolean,
    onDistanceSelect: (DistanceFilter) -> Unit,
    onCategorySelect: (MapCategorySubFilter) -> Unit,
    onSampleToggle: (Boolean) -> Unit,
    onResetFilters: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Map Filters", style = MaterialTheme.typography.headlineMedium)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "Tune discovery radius, category, and preview fallback.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text("Radius", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DistanceFilter.entries.forEach { dist ->
                    FilterChip(
                        selected = dist == selectedDistance,
                        onClick = { onDistanceSelect(dist) },
                        label = { Text(dist.label) },
                        modifier = Modifier.testTag("radius_${dist.km}km")
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text("Category", style = MaterialTheme.typography.titleSmall)
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MapCategorySubFilter.entries.forEach { cat ->
                    FilterChip(
                        selected = cat == selectedCategory,
                        onClick = { onCategorySelect(cat) },
                        label = { Text(cat.label) },
                        modifier = Modifier.testTag("subcat_${cat.name.lowercase()}")
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Sample fallback when empty", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Shows clearly labeled demo data only when live backend data is unavailable.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = allowSampleFallback,
                    onCheckedChange = onSampleToggle,
                    modifier = Modifier.testTag("sample_fallback_switch")
                )
            }
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = onResetFilters,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Reset")
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1.4f)
                ) {
                    Text("Apply Filters")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchOverlaySheet(
    query: String,
    resultCount: Int,
    onQueryChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val suggestions = listOf("Coffee", "Music", "Movies", "Dinner", "Walking", "Gaming")
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Search AirMate", style = MaterialTheme.typography.titleLarge)
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                placeholder = { Text("Find people, events and activities") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("map_search_input")
            )
            Spacer(modifier = Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                suggestions.forEach { term ->
                    FilterChip(
                        selected = query.equals(term, ignoreCase = true),
                        onClick = { onQueryChange(if (query.equals(term, ignoreCase = true)) "" else term) },
                        label = { Text(term) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                "$resultCount matching places on the map",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("View Results")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapSetupInfoSheet(onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Key, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(10.dp))
                Text("Live Google Maps Setup", style = MaterialTheme.typography.titleLarge)
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "AirMate is currently running its interactive vector map preview because MAPS_API_KEY is not configured yet. Every marker, filter, cluster, and bottom sheet already works.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("1. Enable Maps SDK for Android in Google Cloud Console.", style = MaterialTheme.typography.bodySmall)
                    Text("2. Create an API key restricted to package com.aistudio.project.life.", style = MaterialTheme.typography.bodySmall)
                    Text("3. Add MAPS_API_KEY in the Secrets panel in AI Studio and rebuild.", style = MaterialTheme.typography.bodySmall)
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Got it")
            }
        }
    }
}

@Composable
private fun InfoRow(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
    }
}
