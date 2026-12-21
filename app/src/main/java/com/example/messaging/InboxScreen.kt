package com.example.messaging

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.PersonAddAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.common.EmptyStateCard
import com.example.common.SaathAvatar
import com.example.common.SampleDataBadge
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SaathTealDark

@Composable
fun InboxScreen(
    viewModel: InboxViewModel,
    onExploreClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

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
                Text("Chats, meetups, friends & alerts", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.showSamplePreviews) SampleDataBadge("INCLUDES SAMPLE")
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
                                tonalElevation = 1.dp
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SaathAvatar(
                                        initials = conv.title.take(2),
                                        size = 46.dp,
                                        accentColor = SaathTealDark
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(conv.title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                                            if (conv.sampleData) SampleDataBadge("DEMO")
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(conv.lastMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        if (conv.sampleTimeLabel.isNotBlank()) {
                                            Text(conv.sampleTimeLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        if (conv.sampleUnreadCount > 0) {
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(conv.sampleUnreadCount.toString(), style = MaterialTheme.typography.labelSmall, color = Color.White)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                InboxSection.MEETUPS -> {
                    if (state.meetingRequests.isEmpty()) {
                        item {
                            EmptyStateCard(
                                icon = Icons.Rounded.EventAvailable,
                                title = "No meetup requests",
                                description = "Requests to join your Find Company plans will show up here.",
                                actionLabel = "Browse Activities",
                                onActionClick = onExploreClick
                            )
                        }
                    } else {
                        items(state.meetingRequests, key = { it.id }) { req ->
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 1.dp
                            ) {
                                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                                        Text(req.title, style = MaterialTheme.typography.titleMedium)
                                        if (req.sampleData) SampleDataBadge("DEMO")
                                    }
                                    Spacer(modifier = Modifier.height(4.dp))
                                    if (req.sampleCounterpartName.isNotBlank()) {
                                        Text("From ${req.sampleCounterpartName}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        Spacer(modifier = Modifier.height(4.dp))
                                    }
                                    Text(req.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Surface(shape = RoundedCornerShape(999.dp), color = SaathCoral.copy(alpha = 0.14f)) {
                                        Text(
                                            text = "Status: ${req.status}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SaathCoral,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                InboxSection.FRIENDS -> {
                    if (state.friendRequests.isEmpty()) {
                        item {
                            EmptyStateCard(
                                icon = Icons.Rounded.PersonAddAlt,
                                title = "No friend requests yet",
                                description = "Meet people at local events first — AirMate keeps connections authentic."
                            )
                        }
                    } else {
                        items(state.friendRequests, key = { it.id }) { fr ->
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 1.dp
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SaathAvatar(
                                        initials = fr.sampleDisplayName.ifBlank { "FR" }.take(2),
                                        size = 46.dp,
                                        accentColor = SaathCoral
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(fr.sampleDisplayName.ifBlank { "Pending request" }, style = MaterialTheme.typography.titleSmall)
                                            if (fr.sampleData) SampleDataBadge("DEMO")
                                        }
                                        if (fr.sampleUsername.isNotBlank()) {
                                            Text("@${fr.sampleUsername}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Text(fr.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }

                InboxSection.NOTIFICATIONS -> {
                    if (state.notifications.isEmpty()) {
                        item {
                            EmptyStateCard(
                                icon = Icons.Rounded.NotificationsNone,
                                title = "All caught up",
                                description = "Event reminders, saved spots, and meetup updates will appear here."
                            )
                        }
                    } else {
                        items(state.notifications, key = { it.id.ifBlank { it.title } }) { notif ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { viewModel.markRead(notif) },
                                shape = MaterialTheme.shapes.large,
                                color = if (!notif.read) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.surface,
                                tonalElevation = 1.dp
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.primaryContainer),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Rounded.NotificationsNone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(notif.title, style = MaterialTheme.typography.titleSmall, fontWeight = if (!notif.read) FontWeight.Bold else FontWeight.Medium)
                                            if (notif.sampleData) SampleDataBadge("DEMO")
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(notif.body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (!notif.read) {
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
                    }
                }
            }
        }
    }
}
