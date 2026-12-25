package com.example.messaging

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
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PersonAddAlt
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.common.EmptyStateCard
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.domain.MeetingStatus
import com.example.domain.MeetupLifecycle
import com.example.models.AppNotification
import com.example.models.Conversation
import com.example.models.MeetingRequest
import com.example.notifications.NotificationCenterViewModel
import com.example.notifications.NotificationLogic
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SaathTealDark

@Composable
fun InboxScreen(
    viewModel: InboxViewModel,
    notificationViewModel: NotificationCenterViewModel,
    snackbarHostState: SnackbarHostState,
    onExploreClick: () -> Unit,
    onOpenEventId: (String) -> Unit,
    onOpenConversation: (Conversation, String) -> Unit,
    onNotificationClick: (AppNotification) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val notifState by notificationViewModel.uiState.collectAsStateWithLifecycle()
    val extended = LocalSaathColors.current
    var pendingCancelMeeting by remember { mutableStateOf<MeetingRequest?>(null) }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }
    LaunchedEffect(notifState.statusMessage) {
        notifState.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            notificationViewModel.clearStatusMessage()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Inbox", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onBackground)
                Text("Chats, meetups, verified friends & alerts", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        PrimaryTabRow(
            selectedTabIndex = state.selectedSection.ordinal,
            containerColor = MaterialTheme.colorScheme.background
        ) {
            InboxSection.entries.forEach { section ->
                Tab(
                    selected = section == state.selectedSection,
                    onClick = { viewModel.selectSection(section) },
                    text = { Text(section.label, style = MaterialTheme.typography.labelLarge, maxLines = 1) },
                    modifier = Modifier.testTag("inbox_tab_${section.name.lowercase()}")
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 104.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (state.selectedSection) {
                InboxSection.CHATS -> {
                    if (state.conversations.isEmpty()) {
                        item {
                            EmptyStateCard(
                                icon = Icons.Rounded.ChatBubbleOutline,
                                title = "No conversations yet",
                                description = "Join an event or send a meetup request to start chatting with your group.",
                                actionLabel = "Discover Map",
                                onActionClick = onExploreClick
                            )
                        }
                    } else {
                        items(state.conversations, key = { it.id }) { conv ->
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                tonalElevation = 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onOpenConversation(conv, conv.title.ifBlank { "AirMate Chat" })
                                    }
                                    .testTag("conversation_row_${conv.id}")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SaathAvatar(
                                        initials = conv.title.ifBlank { "AM" }.take(2),
                                        size = 46.dp,
                                        accentColor = SaathTealDark
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = conv.title.ifBlank { "AirMate Chat" },
                                                style = MaterialTheme.typography.titleSmall,
                                                maxLines = 1,
                                                modifier = Modifier.weight(1f)
                                            )
                                            val ts = conv.updatedAt?.toDate()?.time
                                                ?: conv.createdAt?.toDate()?.time
                                            if (ts != null && ts > 0L) {
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = ChatLogic.formatMessageTimestamp(ts, state.nowMillis),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        val preview = when {
                                            conv.lastMessage.isBlank() -> "Tap to start chatting"
                                            conv.lastSenderId == state.currentUserId -> "You: ${conv.lastMessage}"
                                            else -> conv.lastMessage
                                        }
                                        Text(
                                            text = preview,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                InboxSection.MEETUPS -> {
                    if (state.eventInvitations.isNotEmpty()) {
                        item(key = "header_event_invitations") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Lock,
                                    contentDescription = "Private event invitations",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = if (state.pendingInvitationsCount > 0) {
                                        "Event Invitations (${state.pendingInvitationsCount} pending)"
                                    } else {
                                        "Event Invitations"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                            }
                        }
                        items(state.eventInvitations, key = { "inv_${it.id.ifBlank { it.eventId }}" }) { inv ->
                            val isBusy = state.busyInvitationId == inv.id.ifBlank { inv.eventId }
                            val invStatusColor = when (inv.status) {
                                "ACCEPTED" -> extended.availableGreen
                                "DECLINED" -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> SaathCoral
                            }
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                tonalElevation = 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("event_invitation_card_${inv.eventId}")
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = inv.eventTitle.ifBlank { "Private Event" },
                                            style = MaterialTheme.typography.titleMedium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = "INVITED",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "From ${inv.hostName.ifBlank { "Event Host" }}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = invStatusColor.copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                text = "Status: ${inv.status}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = invStatusColor,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                        if (inv.status in setOf("PENDING", "ACCEPTED")) {
                                            TextButton(
                                                onClick = { onOpenEventId(inv.eventId) },
                                                modifier = Modifier.testTag("invitation_open_${inv.eventId}")
                                            ) {
                                                Text("View Event")
                                            }
                                        }
                                    }
                                    if (inv.status == "PENDING") {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End
                                        ) {
                                            OutlinedButton(
                                                enabled = !isBusy,
                                                onClick = { viewModel.respondToEventInvitation(inv, accept = false) },
                                                modifier = Modifier.testTag("invitation_decline_${inv.eventId}")
                                            ) {
                                                Text("Decline")
                                            }
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Button(
                                                enabled = !isBusy,
                                                onClick = { viewModel.respondToEventInvitation(inv, accept = true) },
                                                modifier = Modifier.testTag("invitation_accept_${inv.eventId}")
                                            ) {
                                                Text("Accept")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val activeMeetings = state.activeMeetings
                    val pastMeetings = state.pastMeetings

                    if (activeMeetings.isEmpty() && pastMeetings.isEmpty() && state.eventInvitations.isEmpty()) {
                        item {
                            EmptyStateCard(
                                icon = Icons.Rounded.EventAvailable,
                                title = "No meetup requests",
                                description = "Send a meetup request on the map or post a Find Company activity to get started.",
                                actionLabel = "Browse Map",
                                onActionClick = onExploreClick
                            )
                        }
                    } else {
                        if (activeMeetings.isNotEmpty()) {
                            item(key = "header_active_meetings") {
                                Text(
                                    text = "Active Meetups (${activeMeetings.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                            items(activeMeetings, key = { it.id }) { req ->
                                MeetupRequestCard(
                                    req = req,
                                    currentUserId = state.currentUserId,
                                    nowMillis = state.nowMillis,
                                    isBusy = state.busyMeetingId == req.id,
                                    onAccept = { viewModel.respondToMeeting(req, accept = true) },
                                    onDecline = { viewModel.respondToMeeting(req, accept = false) },
                                    onStart = { viewModel.startMeeting(req) },
                                    onConfirmComplete = { viewModel.confirmMeetingCompletion(req) },
                                    onMarkExpired = { viewModel.expireMeeting(req) },
                                    onCancelClick = { pendingCancelMeeting = req },
                                    onMessageClick = {
                                        val otherUid = if (req.requesterId == state.currentUserId) req.hostId else req.requesterId
                                        val otherName = if (req.requesterId == state.currentUserId) {
                                            req.hostName?.takeIf { it.isNotBlank() } ?: "AirMate Member"
                                        } else {
                                            req.requesterName?.takeIf { it.isNotBlank() } ?: "AirMate Member"
                                        }
                                        viewModel.openDirectConversation(otherUid, otherName, onOpenConversation)
                                    }
                                )
                            }
                        }
                        if (pastMeetings.isNotEmpty()) {
                            item(key = "header_past_meetings") {
                                Text(
                                    text = "Past Meetups (${pastMeetings.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp)
                                )
                            }
                            items(pastMeetings, key = { it.id }) { req ->
                                MeetupRequestCard(
                                    req = req,
                                    currentUserId = state.currentUserId,
                                    nowMillis = state.nowMillis,
                                    isBusy = false,
                                    onAccept = {},
                                    onDecline = {},
                                    onStart = {},
                                    onConfirmComplete = {},
                                    onMarkExpired = {},
                                    onCancelClick = {},
                                    onMessageClick = if (MeetingStatus.fromRaw(req.status) == MeetingStatus.COMPLETED) {
                                        {
                                            val otherUid = if (req.requesterId == state.currentUserId) req.hostId else req.requesterId
                                            val otherName = if (req.requesterId == state.currentUserId) {
                                                req.hostName?.takeIf { it.isNotBlank() } ?: "AirMate Member"
                                            } else {
                                                req.requesterName?.takeIf { it.isNotBlank() } ?: "AirMate Member"
                                            }
                                            viewModel.openDirectConversation(otherUid, otherName, onOpenConversation)
                                        }
                                    } else null
                                )
                            }
                        }
                    }
                }

                InboxSection.FRIENDS -> {
                    item {
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = "Verified friendship protection",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = "Verified friendships are unlocked only when both participants independently confirm a completed meetup.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    val verified = state.verifiedFriendships
                    if (verified.isEmpty()) {
                        item {
                            EmptyStateCard(
                                icon = Icons.Rounded.PersonAddAlt,
                                title = "No verified friendships yet",
                                description = "Start a meetup from the Meetups tab and both confirm completion after meeting to unlock a verified friendship."
                            )
                        }
                    } else {
                        items(verified, key = { it.id }) { fr ->
                            val counterpartName = if (fr.requesterId == state.currentUserId) {
                                fr.recipientName?.takeIf { it.isNotBlank() } ?: "Verified AirMate"
                            } else {
                                fr.requesterName?.takeIf { it.isNotBlank() } ?: "Verified AirMate"
                            }
                            val otherUid = if (fr.requesterId == state.currentUserId) fr.recipientId else fr.requesterId
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                tonalElevation = 0.dp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.openDirectConversation(otherUid, counterpartName, onOpenConversation)
                                    }
                                    .testTag("verified_friend_card_${fr.id}")
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SaathAvatar(
                                        initials = counterpartName.take(2),
                                        size = 46.dp,
                                        accentColor = extended.availableGreen
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(counterpartName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = "Verified • Tap to message",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = extended.availableGreen.copy(alpha = 0.14f)
                                    ) {
                                        Text(
                                            text = "VERIFIED",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = extended.availableGreen,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                InboxSection.NOTIFICATIONS -> {
                    notifState.alertsErrorMessage?.let { err ->
                        item(key = "notif_alerts_error") {
                            ErrorBanner(
                                message = err,
                                onDismiss = { notificationViewModel.clearAlertsError() },
                                onRetry = { notificationViewModel.retryAlerts() }
                            )
                        }
                    }
                    notifState.markAllReadErrorMessage?.let { err ->
                        item(key = "notif_mark_all_error") {
                            ErrorBanner(
                                message = err,
                                onDismiss = { notificationViewModel.clearMarkAllReadError() }
                            )
                        }
                    }
                    notifState.paginationErrorMessage?.let { err ->
                        item(key = "notif_pagination_error") {
                            ErrorBanner(
                                message = err,
                                onDismiss = { notificationViewModel.clearPaginationError() },
                                onRetry = { notificationViewModel.loadOlderNotifications() }
                            )
                        }
                    }

                    if (notifState.notifications.isNotEmpty() || notifState.unreadCount > 0) {
                        item(key = "notif_header_bar") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (notifState.unreadCount > 0) {
                                        "${notifState.unreadCount} unread"
                                    } else {
                                        "All caught up"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onBackground
                                )
                                if (notifState.unreadCount > 0) {
                                    TextButton(
                                        enabled = !notifState.isMarkingAllRead,
                                        onClick = { notificationViewModel.markAllRead() },
                                        modifier = Modifier.testTag("notifications_mark_all_read")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.DoneAll,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (notifState.isMarkingAllRead) "Updating…" else "Mark all read")
                                    }
                                }
                            }
                        }
                    }

                    if (notifState.isLoading && notifState.notifications.isEmpty()) {
                        item(key = "notif_loading") {
                            Box(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                CircularProgressIndicator()
                            }
                        }
                    } else if (notifState.notifications.isEmpty()) {
                        item(key = "notif_empty") {
                            EmptyStateCard(
                                icon = Icons.Rounded.NotificationsNone,
                                title = "All caught up",
                                description = "Messages, event updates, meetup requests, verified friendships, and post reactions will appear here."
                            )
                        }
                    } else {
                        items(notifState.notifications, key = { it.id.ifBlank { "${it.type}_${it.title}" } }) { notif ->
                            val categoryIcon = when (notif.type.uppercase()) {
                                "MESSAGE" -> Icons.Rounded.ChatBubbleOutline
                                "EVENT" -> Icons.Rounded.Event
                                "MEETUP" -> Icons.Rounded.Group
                                "FRIEND" -> Icons.Rounded.VerifiedUser
                                "FEED" -> Icons.Rounded.FavoriteBorder
                                "SAFETY" -> Icons.Rounded.Security
                                else -> Icons.Rounded.NotificationsNone
                            }
                            val tsMillis = notif.createdAt?.toDate()?.time ?: 0L
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        notificationViewModel.markRead(notif.id)
                                        onNotificationClick(notif)
                                    }
                                    .testTag("notification_row_${notif.id}"),
                                shape = MaterialTheme.shapes.large,
                                color = if (!notif.read) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                                else MaterialTheme.colorScheme.surface,
                                border = BorderStroke(
                                    1.dp,
                                    if (!notif.read) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                                    else MaterialTheme.colorScheme.outlineVariant
                                ),
                                tonalElevation = 0.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = categoryIcon,
                                            contentDescription = NotificationLogic.typeLabel(notif.type),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = NotificationLogic.typeLabel(notif.type).uppercase(),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = NotificationLogic.formatRelativeTime(tsMillis, state.nowMillis),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = notif.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = if (!notif.read) FontWeight.Bold else FontWeight.Medium
                                        )
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = notif.body,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (!notif.actorName.isNullOrBlank()) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                text = "From ${notif.actorName}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (!notif.read) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .padding(top = 6.dp)
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(SaathCoral)
                                        )
                                    }
                                }
                            }
                        }

                        if (notifState.hasMoreOlder) {
                            item(key = "notif_load_more") {
                                Box(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    OutlinedButton(
                                        enabled = !notifState.isLoadingOlder,
                                        onClick = { notificationViewModel.loadOlderNotifications() },
                                        modifier = Modifier.testTag("notifications_load_more")
                                    ) {
                                        if (notifState.isLoadingOlder) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text("Loading…")
                                        } else {
                                            Text("Load older alerts")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingCancelMeeting?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingCancelMeeting = null },
            title = { Text("Cancel this meetup?") },
            text = { Text("This marks \"${target.title}\" as CANCELLED for both participants.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingCancelMeeting = null
                        viewModel.cancelMeeting(target)
                    },
                    modifier = Modifier.testTag("confirm_cancel_meeting_button")
                ) {
                    Text("Cancel Meetup", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCancelMeeting = null }) { Text("Keep Active") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeetupRequestCard(
    req: MeetingRequest,
    currentUserId: String,
    nowMillis: Long,
    isBusy: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onStart: () -> Unit,
    onConfirmComplete: () -> Unit,
    onMarkExpired: () -> Unit,
    onCancelClick: () -> Unit,
    onMessageClick: (() -> Unit)? = null
) {
    val extended = LocalSaathColors.current
    val isIncoming = req.hostId == currentUserId
    val isOutgoing = req.requesterId == currentUserId
    val status = MeetingStatus.fromRaw(req.status)
    val expiresMillis = req.expiresAt?.toDate()?.time
    val isPastExpiry = MeetupLifecycle.isMeetingExpired(status, expiresMillis, nowMillis)
    val myConfirmed = if (isIncoming) req.hostConfirmedCompleted else req.requesterConfirmedCompleted
    val otherConfirmed = if (isIncoming) req.requesterConfirmedCompleted else req.hostConfirmedCompleted

    val counterpartLabel = when {
        isIncoming -> "From ${req.requesterName?.takeIf { it.isNotBlank() } ?: "AirMate member"}"
        isOutgoing -> "To ${req.hostName?.takeIf { it.isNotBlank() } ?: "Host"}"
        else -> ""
    }
    val statusColor = when (status) {
        MeetingStatus.ACCEPTED -> extended.availableGreen
        MeetingStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary
        MeetingStatus.COMPLETED -> extended.availableGreen
        MeetingStatus.DECLINED, MeetingStatus.CANCELLED, MeetingStatus.EXPIRED ->
            MaterialTheme.colorScheme.onSurfaceVariant
        MeetingStatus.PENDING -> SaathCoral
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth().testTag("meeting_card_${req.id}")
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(req.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = if (isIncoming) "INCOMING" else "OUTGOING",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            if (counterpartLabel.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (!req.areaLabel.isNullOrBlank()) "$counterpartLabel • ${req.areaLabel}" else counterpartLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(req.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (status == MeetingStatus.IN_PROGRESS) {
                Spacer(modifier = Modifier.height(8.dp))
                val hint = when {
                    myConfirmed && otherConfirmed -> "Both confirmed!"
                    myConfirmed -> "You confirmed • Waiting for the other participant."
                    otherConfirmed -> "Other participant confirmed • Confirm to unlock Verified Friendship."
                    else -> "Confirm after you meet. Both participants must confirm independently."
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(shape = RoundedCornerShape(999.dp), color = statusColor.copy(alpha = 0.14f)) {
                    Text(
                        text = status.displayLabel.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                if (isPastExpiry) {
                    Surface(shape = RoundedCornerShape(999.dp), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(
                            text = "PAST EXPIRY",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            if (status.isActive) {
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isIncoming && status == MeetingStatus.PENDING && !isPastExpiry) {
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = onDecline,
                            modifier = Modifier.testTag("meeting_decline_${req.id}")
                        ) { Text("Decline") }
                        Button(
                            enabled = !isBusy,
                            onClick = onAccept,
                            modifier = Modifier.testTag("meeting_accept_${req.id}")
                        ) { Text("Accept") }
                    }
                    if (status == MeetingStatus.ACCEPTED && !isPastExpiry) {
                        Button(
                            enabled = !isBusy,
                            onClick = onStart,
                            modifier = Modifier.testTag("meeting_start_${req.id}")
                        ) { Text("Start Meetup") }
                    }
                    if (status == MeetingStatus.IN_PROGRESS && !myConfirmed) {
                        Button(
                            enabled = !isBusy,
                            onClick = onConfirmComplete,
                            modifier = Modifier.testTag("meeting_confirm_complete_${req.id}")
                        ) { Text("Confirm Completed") }
                    }
                    if (isPastExpiry && status in setOf(MeetingStatus.PENDING, MeetingStatus.ACCEPTED)) {
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = onMarkExpired,
                            modifier = Modifier.testTag("meeting_expire_${req.id}")
                        ) { Text("Mark Expired") }
                    }
                    val canCancel = (status == MeetingStatus.PENDING && isOutgoing) ||
                        status in setOf(MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS)
                    if (status in setOf(MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS) && onMessageClick != null) {
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = onMessageClick,
                            modifier = Modifier.testTag("meeting_message_${req.id}")
                        ) { Text("Message") }
                    }
                    if (canCancel) {
                        OutlinedButton(
                            enabled = !isBusy,
                            onClick = onCancelClick,
                            modifier = Modifier.testTag("meeting_cancel_${req.id}")
                        ) { Text("Cancel") }
                    }
                }
            } else if (status == MeetingStatus.COMPLETED && onMessageClick != null) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onMessageClick,
                    modifier = Modifier.testTag("meeting_message_${req.id}")
                ) { Text("Message") }
            }
        }
    }
}
