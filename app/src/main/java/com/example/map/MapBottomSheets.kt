package com.example.map

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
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
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.location.LocationHelper
import com.example.activities.EventLifecycleBadge
import com.example.activities.categoryColor
import com.example.activities.categoryIcon
import com.example.common.SaathAvatar
import com.example.common.SampleDataBadge
import com.example.domain.EventInteractionPolicy
import com.example.domain.EventLifecycle
import com.example.domain.EventLifecycleState
import com.example.domain.MeetupLifecycle
import com.example.events.EventMemoriesSection
import com.example.events.HostInvitationsSection
import com.example.events.PreStartConversationSection
import com.example.models.CompanyActivity
import com.example.models.DistanceFilter
import com.example.models.EventAttendee
import com.example.models.EventComment
import com.example.models.EventInvitation
import com.example.models.MapMarkerItem
import com.example.models.SocialEvent
import com.example.models.UserAvailability
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EventDetailSheet(
    event: SocialEvent,
    currentUserId: String,
    nowMillis: Long,
    isHost: Boolean,
    bannerBitmap: Bitmap?,
    myAttendance: EventAttendee?,
    attendees: List<EventAttendee>,
    invitations: List<EventInvitation>,
    comments: List<EventComment>,
    commentsLoading: Boolean,
    commentsHasMore: Boolean = false,
    commentsError: String?,
    isActionInProgress: Boolean,
    onDismiss: () -> Unit,
    onJoinOrRequestClick: () -> Unit,
    onLeaveClick: () -> Unit,
    onApproveAttendee: (String) -> Unit,
    onDeclineAttendee: (String) -> Unit,
    onEditEventClick: () -> Unit,
    onStartEventConfirm: () -> Unit = {},
    onCancelEventConfirm: () -> Unit,
    onCompleteEventConfirm: () -> Unit,
    onInviteByUsername: (String) -> Unit,
    onRevokeInvitation: (String) -> Unit,
    onAddComment: (String) -> Unit,
    onPublishMemory: (String) -> Unit = {},
    onEditComment: (String, String, Boolean) -> Unit,
    onDeleteComment: (String, Boolean) -> Unit,
    onLoadMoreComments: () -> Unit = {},
    onReportWithReason: (String) -> Unit,
    onBlockHost: (String) -> Unit
) {
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val accent = categoryColor(event.category)
    val extended = LocalSaathColors.current
    var showFullDetails by remember { mutableStateOf(false) }
    var showStartConfirmDialog by remember { mutableStateOf(false) }
    var showCancelConfirmDialog by remember { mutableStateOf(false) }
    var showCompleteConfirmDialog by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }

    val approvedAttendees = remember(attendees) { attendees.filter { it.status == "APPROVED" } }
    val approvedCount = approvedAttendees.size
    val pendingAttendees = remember(attendees) { attendees.filter { it.status == "REQUESTED" } }
    val lifecycle = EventLifecycle.evaluate(event, nowMillis)
    val isEventFull = lifecycle.state == EventLifecycleState.FULL
    val isEventOpen = lifecycle.isJoinable && !lifecycle.isTerminal
    val myStatus = myAttendance?.status
    val interactionAccess = EventInteractionPolicy.evaluateAccess(
        event = event,
        isHost = isHost,
        isApprovedAttendee = myStatus == "APPROVED",
        nowMillis = nowMillis
    )
    val classifiedComments = remember(comments, event.startedAt, event.startTimestamp, event.startTimeMillis) {
        EventInteractionPolicy.partitionComments(comments, event)
    }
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
            FlowRow(
                verticalArrangement = Arrangement.spacedBy(6.dp),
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
                if (event.sampleData) {
                    SampleDataBadge("SAMPLE EVENT")
                } else {
                    EventLifecycleBadge(lifecycle = lifecycle)
                }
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

            // Quick Actions: Open Directions in Maps & Share Event summary
            val hasValidCoords = LocationHelper.isValidCoordinatePair(event.coarseLat, event.coarseLng)
            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    enabled = hasValidCoords,
                    onClick = { openEventDirections(context, event) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("event_directions_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Directions,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Directions", maxLines = 1)
                }
                OutlinedButton(
                    onClick = { shareEventSummary(context, event, lifecycle.label) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("event_share_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share", maxLines = 1)
                }
            }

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
                        Text("Status: ${lifecycle.label} (${lifecycle.detailLabel})", style = MaterialTheme.typography.bodySmall)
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
                            enabled = isEventOpen && !isEventFull && !isActionInProgress,
                            onClick = onJoinOrRequestClick,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("event_rsvp_button")
                        ) {
                            Icon(Icons.Rounded.NotificationsActive, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                when {
                                    lifecycle.state == EventLifecycleState.CANCELLED -> "Cancelled"
                                    lifecycle.state == EventLifecycleState.ENDED -> "Ended"
                                    lifecycle.state == EventLifecycleState.CLOSED -> "Closed"
                                    isEventFull -> "Event Full"
                                    event.requiresApproval -> "Request to Join"
                                    lifecycle.isLiveOrOngoing -> "Join Now"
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
                if (!event.sampleData && !isHost) {
                    OutlinedButton(onClick = { showReportDialog = true }) {
                        Icon(Icons.Rounded.Flag, "Report event", modifier = Modifier.size(18.dp))
                    }
                }
            }

            if (!event.sampleData && !isHost && event.hostId.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = { showBlockDialog = true },
                    modifier = Modifier.testTag("event_block_host_button")
                ) {
                    Icon(Icons.Rounded.Block, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Block host", color = MaterialTheme.colorScheme.error)
                }
            }

            // Host-only Edit / Complete / Cancel actions
            if (isHost && !event.sampleData) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        enabled = !isActionInProgress,
                        onClick = onEditEventClick,
                        modifier = Modifier.weight(1f).testTag("event_edit_button")
                    ) {
                        Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Edit")
                    }
                    if (event.status == "ACTIVE") {
                        OutlinedButton(
                            enabled = !isActionInProgress,
                            onClick = { showCompleteConfirmDialog = true },
                            modifier = Modifier.weight(1.1f).testTag("event_complete_button")
                        ) {
                            Icon(Icons.Rounded.TaskAlt, null, tint = extended.availableGreen, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (lifecycle.isLiveOrOngoing) "End Event" else "Complete", color = extended.availableGreen)
                        }
                        OutlinedButton(
                            enabled = !isActionInProgress,
                            onClick = { showCancelConfirmDialog = true },
                            modifier = Modifier.weight(1f).testTag("event_cancel_button")
                        ) {
                            Icon(Icons.Rounded.Cancel, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Cancel", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                if (interactionAccess.canStartEvent) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        enabled = !isActionInProgress,
                        onClick = { showStartConfirmDialog = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("event_start_button")
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Start Event Now")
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
            } else if (!event.sampleData && approvedAttendees.isNotEmpty()) {
                // Privacy-safe approved attendee roster for guests (display name & avatar only; zero PII)
                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Going (${approvedAttendees.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    approvedAttendees.forEach { att ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                        ) {
                            SaathAvatar(
                                initials = att.displayName.ifBlank { "AM" }.take(2),
                                photoUrl = att.photoUrl,
                                size = 32.dp,
                                accentColor = accent
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = att.displayName.ifBlank { "AirMate Member" },
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            // Separated Pre-Start Conversation & Event Memories (Task 4)
            if (!event.sampleData) {
                if (interactionAccess.isEventStarted) {
                    Spacer(modifier = Modifier.height(18.dp))
                    EventMemoriesSection(
                        memories = classifiedComments.memories,
                        isLoading = commentsLoading,
                        errorMessage = commentsError,
                        isEventStarted = true,
                        canPublishMemory = interactionAccess.canPublishMemory,
                        unavailableReason = interactionAccess.memoryUnavailableReason,
                        hasMore = commentsHasMore,
                        isHost = isHost,
                        currentUserId = currentUserId,
                        isSubmitting = isActionInProgress,
                        onPublishMemory = onPublishMemory,
                        onEditMemory = { id, text -> onEditComment(id, text, true) },
                        onDeleteMemory = { id -> onDeleteComment(id, true) },
                        onLoadMore = onLoadMoreComments
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    PreStartConversationSection(
                        comments = classifiedComments.conversation,
                        isLoading = commentsLoading,
                        errorMessage = commentsError,
                        isHistorical = true,
                        canPostComment = false,
                        hasMore = commentsHasMore,
                        isHost = isHost,
                        currentUserId = currentUserId,
                        isSubmitting = isActionInProgress,
                        onAddComment = onAddComment,
                        onEditComment = { id, text -> onEditComment(id, text, false) },
                        onDeleteComment = { id -> onDeleteComment(id, false) },
                        onLoadMore = onLoadMoreComments
                    )
                } else {
                    Spacer(modifier = Modifier.height(18.dp))
                    PreStartConversationSection(
                        comments = classifiedComments.conversation,
                        isLoading = commentsLoading,
                        errorMessage = commentsError,
                        isHistorical = false,
                        canPostComment = interactionAccess.canPostConversation,
                        hasMore = commentsHasMore,
                        isHost = isHost,
                        currentUserId = currentUserId,
                        isSubmitting = isActionInProgress,
                        onAddComment = onAddComment,
                        onEditComment = { id, text -> onEditComment(id, text, false) },
                        onDeleteComment = { id -> onDeleteComment(id, false) },
                        onLoadMore = onLoadMoreComments
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    EventMemoriesSection(
                        memories = classifiedComments.memories,
                        isLoading = commentsLoading,
                        errorMessage = commentsError,
                        isEventStarted = false,
                        canPublishMemory = false,
                        unavailableReason = interactionAccess.memoryUnavailableReason,
                        hasMore = false,
                        isHost = isHost,
                        currentUserId = currentUserId,
                        isSubmitting = isActionInProgress,
                        onPublishMemory = onPublishMemory,
                        onEditMemory = { id, text -> onEditComment(id, text, true) },
                        onDeleteMemory = { id -> onDeleteComment(id, true) },
                        onLoadMore = onLoadMoreComments
                    )
                }
            }
        }
    }

    if (showStartConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showStartConfirmDialog = false },
            title = { Text("Start this event now?") },
            text = {
                Text("This records the official server start time and unlocks Event Memories for you and approved attendees. Pre-Start Conversation stays preserved separately.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStartConfirmDialog = false
                        onStartEventConfirm()
                    },
                    modifier = Modifier.testTag("confirm_start_event_button")
                ) { Text("Start Event") }
            },
            dismissButton = {
                TextButton(onClick = { showStartConfirmDialog = false }) { Text("Not Yet") }
            }
        )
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

    if (showCompleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showCompleteConfirmDialog = false },
            title = { Text("End this event?") },
            text = { Text("This marks the event as Ended and closes new RSVPs while keeping comments and attendee history preserved.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCompleteConfirmDialog = false
                        onCompleteEventConfirm()
                    }
                ) { Text("Mark Ended") }
            },
            dismissButton = {
                TextButton(onClick = { showCompleteConfirmDialog = false }) { Text("Not Yet") }
            }
        )
    }

    if (showReportDialog) {
        ReportReasonDialog(
            title = "Report Event",
            onDismiss = { showReportDialog = false },
            onSubmit = { reason ->
                showReportDialog = false
                onReportWithReason(reason)
            }
        )
    }

    if (showBlockDialog) {
        BlockUserConfirmDialog(
            displayName = event.hostName.ifBlank { "this host" },
            onDismiss = { showBlockDialog = false },
            onConfirm = { reason ->
                showBlockDialog = false
                onBlockHost(reason)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDetailSheet(
    activity: CompanyActivity,
    nowMillis: Long,
    isOwnPost: Boolean,
    isActionInProgress: Boolean,
    onDismiss: () -> Unit,
    onSendInterestClick: () -> Unit,
    onEditActivityClick: () -> Unit = {},
    onCloseActivityConfirm: () -> Unit,
    onReportWithReason: (String) -> Unit,
    onBlockCreator: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showFullDetails by remember { mutableStateOf(false) }
    var showCloseConfirm by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }

    val expMillis = activity.expiresAt?.toDate()?.time
    val isExpired = expMillis != null && expMillis > 0L && nowMillis > expMillis
    val isFull = activity.acceptedCount >= activity.neededCount
    val canRequest = !isOwnPost && !activity.sampleData && activity.status == "OPEN" && !isFull && !isExpired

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
                if (!activity.sampleData && (isFull || isExpired || activity.status != "OPEN")) {
                    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                        Text(
                            text = when {
                                activity.status != "OPEN" -> activity.status
                                isExpired -> "EXPIRED"
                                else -> "FULL"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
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
            InfoRow(Icons.Rounded.Group, "${activity.acceptedCount} / ${activity.neededCount} spot(s) filled")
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
                if (isOwnPost && !activity.sampleData && activity.status != "CLOSED") {
                    OutlinedButton(
                        enabled = !isActionInProgress,
                        onClick = onEditActivityClick,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("activity_edit_button")
                    ) {
                        Icon(Icons.Rounded.Edit, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Edit", maxLines = 1)
                    }
                    OutlinedButton(
                        enabled = !isActionInProgress,
                        onClick = { showCloseConfirm = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("activity_close_button")
                    ) {
                        Icon(Icons.Rounded.Cancel, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Close", color = MaterialTheme.colorScheme.error, maxLines = 1)
                    }
                } else {
                    Button(
                        enabled = canRequest && !isActionInProgress,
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
                                isExpired -> "Expired"
                                isFull || activity.status == "FILLED" -> "Full"
                                activity.status != "OPEN" -> "Closed"
                                else -> "Send Request"
                            }
                        )
                    }
                }
                OutlinedButton(
                    onClick = { showFullDetails = !showFullDetails },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("activity_details_toggle")
                ) {
                    Text(if (showFullDetails) "Hide" else "Details")
                }
                if (!activity.sampleData && !isOwnPost) {
                    OutlinedButton(onClick = { showReportDialog = true }) {
                        Icon(Icons.Rounded.Flag, "Report activity", modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (!activity.sampleData && !isOwnPost && activity.creatorId.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = { showBlockDialog = true },
                    modifier = Modifier.testTag("activity_block_user_button")
                ) {
                    Icon(Icons.Rounded.Block, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Block user", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showCloseConfirm) {
        AlertDialog(
            onDismissRequest = { showCloseConfirm = false },
            title = { Text("Close this activity?") },
            text = { Text("No new meetup requests will be accepted for this activity.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCloseConfirm = false
                        onCloseActivityConfirm()
                    }
                ) { Text("Close Activity", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showCloseConfirm = false }) { Text("Keep Open") }
            }
        )
    }
    if (showReportDialog) {
        ReportReasonDialog(
            title = "Report Activity",
            onDismiss = { showReportDialog = false },
            onSubmit = { reason ->
                showReportDialog = false
                onReportWithReason(reason)
            }
        )
    }
    if (showBlockDialog) {
        BlockUserConfirmDialog(
            displayName = activity.creatorName.ifBlank { "this user" },
            onDismiss = { showBlockDialog = false },
            onConfirm = { reason ->
                showBlockDialog = false
                onBlockCreator(reason)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonPreviewSheet(
    availability: UserAvailability,
    nowMillis: Long,
    avatarBitmap: Bitmap? = null,
    isSelf: Boolean,
    isActionInProgress: Boolean,
    onDismiss: () -> Unit,
    onWaveClick: () -> Unit,
    onReportWithReason: (String) -> Unit,
    onBlockPerson: (String) -> Unit
) {
    val extended = LocalSaathColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showFullDetails by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }
    val remainingMin = remember(availability.expiresAt, nowMillis) {
        MeetupLifecycle.remainingMinutes(availability.expiresAt?.toDate()?.time, nowMillis)
    }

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
            InfoRow(
                Icons.Rounded.Schedule,
                if (remainingMin > 0L) "Active now • expires in ${remainingMin} min" else "Active now (opt-in)"
            )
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
                    Text(if (showFullDetails) "Hide" else "Details")
                }
                if (!availability.sampleData && !isSelf) {
                    OutlinedButton(onClick = { showReportDialog = true }) {
                        Icon(Icons.Rounded.Flag, "Report user", modifier = Modifier.size(18.dp))
                    }
                }
            }
            if (!availability.sampleData && !isSelf && availability.userId.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = { showBlockDialog = true },
                    modifier = Modifier.testTag("person_block_button")
                ) {
                    Icon(Icons.Rounded.Block, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Block user", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (showReportDialog) {
        ReportReasonDialog(
            title = "Report User",
            onDismiss = { showReportDialog = false },
            onSubmit = { reason ->
                showReportDialog = false
                onReportWithReason(reason)
            }
        )
    }
    if (showBlockDialog) {
        BlockUserConfirmDialog(
            displayName = availability.displayName.ifBlank { "this user" },
            onDismiss = { showBlockDialog = false },
            onConfirm = { reason ->
                showBlockDialog = false
                onBlockPerson(reason)
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportReasonDialog(
    title: String,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit
) {
    val reasons = listOf(
        "Spam or misleading",
        "Harassment or unsafe behavior",
        "Inappropriate content",
        "Fake meetup or scam"
    )
    var selectedReason by remember { mutableStateOf(reasons.first()) }
    var extraNotes by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Select a reason for this report:", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    reasons.forEach { reason ->
                        FilterChip(
                            selected = selectedReason == reason,
                            onClick = { selectedReason = reason },
                            label = { Text(reason, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OutlinedTextField(
                    value = extraNotes,
                    onValueChange = { extraNotes = it.take(240) },
                    label = { Text("Optional details") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val combined = if (extraNotes.isBlank()) selectedReason
                    else "$selectedReason: ${extraNotes.trim()}"
                    onSubmit(combined)
                },
                modifier = Modifier.testTag("submit_report_confirm_button")
            ) {
                Text("Submit Report")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun BlockUserConfirmDialog(
    displayName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Block $displayName?") },
        text = {
            Text("You won't see their events, activities, availability, or meetup requests, and they won't be able to send you new invitations or requests. You can unblock them anytime in Profile.")
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm("Blocked by user") },
                modifier = Modifier.testTag("confirm_block_user_button")
            ) {
                Text("Block", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DistanceFilterSheet(
    selectedDistance: DistanceFilter,
    selectedCategory: MapCategorySubFilter,
    showPastAndCancelled: Boolean,
    allowSampleFallback: Boolean,
    onDistanceSelect: (DistanceFilter) -> Unit,
    onCategorySelect: (MapCategorySubFilter) -> Unit,
    onShowPastAndCancelledToggle: (Boolean) -> Unit,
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
                "Tune discovery radius, category, status, and preview fallback.",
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
                    Text("Show ended & cancelled events", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Off by default to keep the map focused on upcoming and live meetups.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = showPastAndCancelled,
                    onCheckedChange = onShowPastAndCancelledToggle,
                    modifier = Modifier.testTag("show_past_events_switch")
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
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

private fun openEventDirections(context: Context, event: SocialEvent) {
    val label = event.venueLabel?.takeIf { it.isNotBlank() }
        ?: event.areaLabel.ifBlank { event.title }
    val geoUri = Uri.parse(
        "geo:${event.coarseLat},${event.coarseLng}?q=${Uri.encode("${event.coarseLat},${event.coarseLng}($label)")}"
    )
    val mapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
        setPackage("com.google.android.apps.maps")
    }
    try {
        context.startActivity(mapsIntent)
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, geoUri))
        } catch (_: ActivityNotFoundException) {
            try {
                val webUri = Uri.parse(
                    "https://www.google.com/maps/search/?api=1&query=${event.coarseLat},${event.coarseLng}"
                )
                context.startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No maps app available on this device.", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

private fun shareEventSummary(context: Context, event: SocialEvent, lifecycleLabel: String) {
    val categoryText = event.category.lowercase().replaceFirstChar { it.uppercase() }
    val areaText = event.areaLabel.ifBlank { "Nearby area" }
    val venueLine = event.venueLabel?.takeIf { it.isNotBlank() }?.let { "\nSpot: $it" }.orEmpty()
    val summary = buildString {
        append(event.title)
        append(" ($categoryText • $lifecycleLabel)")
        append("\nWhen: ").append(event.scheduledLabel)
        append("\nArea: ").append(areaText)
        append(venueLine)
        if (event.hostName.isNotBlank()) {
            append("\nHost: ").append(event.hostName)
        }
        append("\n\nShared from AirMate — Discover. Meet. Connect.")
    }
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, event.title)
        putExtra(Intent.EXTRA_TEXT, summary)
    }
    try {
        context.startActivity(Intent.createChooser(sendIntent, "Share event"))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "Unable to open share menu.", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SearchOverlaySheet(
    query: String,
    airMateMarkers: List<MapMarkerItem>,
    placesState: PlacesSearchUiState,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSelectAirMateMarker: (MapMarkerItem) -> Unit,
    onSelectPlaceSuggestion: (PlaceSuggestion) -> Unit,
    onDismiss: () -> Unit
) {
    val quickTerms = listOf("Coffee", "Music", "Movies", "Dinner", "Walking", "Gaming")
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Search AirMate & Places",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("map_search_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close search"
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotBlank()) {
                        IconButton(
                            onClick = onClearQuery,
                            modifier = Modifier.testTag("map_search_clear_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search"
                            )
                        }
                    }
                },
                placeholder = { Text("Events, people, restaurants, addresses...") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("map_search_input")
            )
            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                quickTerms.forEach { term ->
                    FilterChip(
                        selected = query.equals(term, ignoreCase = true),
                        onClick = {
                            if (query.equals(term, ignoreCase = true)) {
                                onClearQuery()
                            } else {
                                onQueryChange(term)
                            }
                        },
                        label = { Text(term) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            AirMateSearchMatchesSection(
                markers = airMateMarkers,
                query = query.trim(),
                onSelectMarker = onSelectAirMateMarker
            )
            Spacer(modifier = Modifier.height(16.dp))
            PlacesResultsSection(
                placesState = placesState,
                query = query.trim(),
                onSelectSuggestion = onSelectPlaceSuggestion
            )
            Spacer(modifier = Modifier.height(18.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("map_search_view_results_button")
            ) {
                Text("View AirMate Results (${airMateMarkers.size})")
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
