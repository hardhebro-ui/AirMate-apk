package com.example.events

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.common.EventDateTimeFormatter
import com.example.models.EventComment
import com.example.models.EventInvitation
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral

@Composable
fun HostInvitationsSection(
    invitations: List<EventInvitation>,
    eventActive: Boolean,
    isBusy: Boolean,
    onInviteByUsername: (String) -> Unit,
    onRevokeInvitation: (String) -> Unit
) {
    val extended = LocalSaathColors.current
    var inviteUsername by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Rounded.MailOutline, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(
                text = "Invitations (${invitations.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        if (eventActive) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = inviteUsername,
                    onValueChange = { inviteUsername = it.trim().lowercase().take(20) },
                    label = { Text("Invite @username") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).testTag("event_invite_username_input")
                )
                Button(
                    enabled = !isBusy && inviteUsername.length >= 3,
                    onClick = {
                        val candidate = inviteUsername
                        inviteUsername = ""
                        onInviteByUsername(candidate)
                    },
                    modifier = Modifier.testTag("event_send_invite_button")
                ) {
                    Icon(Icons.Rounded.PersonAdd, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Invite")
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        if (invitations.isEmpty()) {
            Text(
                text = "No invitations sent yet. Invite friends by their AirMate username.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                invitations.forEach { inv ->
                    val statusColor = when (inv.status) {
                        "ACCEPTED" -> extended.availableGreen
                        "DECLINED" -> MaterialTheme.colorScheme.error
                        else -> SaathCoral
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = inv.inviteeName?.takeIf { it.isNotBlank() } ?: "User ${inv.inviteeId.take(6)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Text(
                                    text = inv.status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = statusColor
                                )
                            }
                            TextButton(
                                enabled = !isBusy,
                                onClick = { onRevokeInvitation(inv.inviteeId) }
                            ) {
                                Text("Revoke", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EventMemoriesSection(
    memories: List<EventComment>,
    isLoading: Boolean,
    errorMessage: String?,
    isEventStarted: Boolean,
    canPublishMemory: Boolean,
    unavailableReason: String?,
    hasMore: Boolean,
    isHost: Boolean,
    currentUserId: String,
    isSubmitting: Boolean,
    onPublishMemory: (String) -> Unit,
    onEditMemory: (String, String) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onLoadMore: () -> Unit
) {
    var memoryText by remember { mutableStateOf("") }
    var editingMemory by remember { mutableStateOf<EventComment?>(null) }
    var editDraft by remember { mutableStateOf("") }
    var deleteConfirmId by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("event_memories_section")
    ) {
        HorizontalDivider()
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = if (isEventStarted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Event Memories (${memories.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (isEventStarted) {
                "Share experiences and highlights from this event."
            } else {
                "Memories become available once the event starts."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))

        if (!isEventStarted) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("event_memories_locked_banner")
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = unavailableReason ?: "Memories become available once the event starts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (canPublishMemory) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = memoryText,
                    onValueChange = { memoryText = it.take(500) },
                    label = { Text("Publish a memory...") },
                    maxLines = 3,
                    supportingText = { Text("${memoryText.length}/500") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("event_memory_input")
                )
                Button(
                    enabled = !isSubmitting && memoryText.trim().isNotEmpty(),
                    onClick = {
                        val toSend = memoryText.trim()
                        memoryText = ""
                        onPublishMemory(toSend)
                    },
                    modifier = Modifier.testTag("event_memory_publish_button")
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.AutoMirrored.Rounded.Send, "Publish memory", modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        } else {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            ) {
                Text(
                    text = unavailableReason ?: "Only the host and approved attendees can publish memories.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (isEventStarted || memories.isNotEmpty()) {
            when {
                isLoading -> EventNotesLoadingRow("Loading memories...")
                errorMessage != null -> Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                memories.isEmpty() -> Text(
                    text = "No memories published yet. Be the first to share a highlight!",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
                else -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        memories.forEach { memory ->
                            EventNoteCard(
                                entry = memory,
                                isMemory = true,
                                isOwn = memory.authorId == currentUserId,
                                canDelete = memory.authorId == currentUserId || isHost,
                                isSubmitting = isSubmitting,
                                onEdit = {
                                    editingMemory = memory
                                    editDraft = memory.text
                                },
                                onDelete = { deleteConfirmId = memory.id }
                            )
                        }
                    }
                    if (hasMore) {
                        TextButton(
                            enabled = !isLoading,
                            onClick = onLoadMore,
                            modifier = Modifier.testTag("event_memories_load_more_button")
                        ) {
                            Text("Load earlier notes")
                        }
                    }
                }
            }
        }
    }

    editingMemory?.let { target ->
        EditEventNoteDialog(
            title = "Edit memory",
            draft = editDraft,
            onDraftChange = { editDraft = it },
            onDismiss = { editingMemory = null },
            onSave = { updated ->
                editingMemory = null
                onEditMemory(target.id, updated)
            }
        )
    }

    deleteConfirmId?.let { targetId ->
        DeleteEventNoteDialog(
            title = "Delete memory?",
            body = "This event memory will be permanently removed.",
            onDismiss = { deleteConfirmId = null },
            onConfirm = {
                deleteConfirmId = null
                onDeleteMemory(targetId)
            }
        )
    }
}

@Composable
fun PreStartConversationSection(
    comments: List<EventComment>,
    isLoading: Boolean,
    errorMessage: String?,
    isHistorical: Boolean,
    canPostComment: Boolean,
    hasMore: Boolean,
    isHost: Boolean,
    currentUserId: String,
    isSubmitting: Boolean,
    onAddComment: (String) -> Unit,
    onEditComment: (String, String) -> Unit,
    onDeleteComment: (String) -> Unit,
    onLoadMore: () -> Unit
) {
    var commentText by remember { mutableStateOf("") }
    var editingComment by remember { mutableStateOf<EventComment?>(null) }
    var editDraft by remember { mutableStateOf("") }
    var deleteConfirmId by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("pre_start_conversation_section")
    ) {
        HorizontalDivider()
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.ChatBubbleOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Pre-Start Conversation (${comments.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = if (isHistorical) {
                "Archived discussion from before the event started. New experiences belong in Event Memories above."
            } else {
                "Ask questions, coordinate arrival times, and plan before the event starts."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))

        if (canPostComment) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = commentText,
                    onValueChange = { commentText = it.take(500) },
                    label = { Text("Add a pre-start comment...") },
                    maxLines = 3,
                    supportingText = { Text("${commentText.length}/500") },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("event_comment_input")
                )
                Button(
                    enabled = !isSubmitting && commentText.trim().isNotEmpty(),
                    onClick = {
                        val toSend = commentText.trim()
                        commentText = ""
                        onAddComment(toSend)
                    },
                    modifier = Modifier.testTag("event_comment_send_button")
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.AutoMirrored.Rounded.Send, "Post comment", modifier = Modifier.size(18.dp))
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        } else if (!isHistorical) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            ) {
                Text(
                    text = "Only the host and approved attendees can comment before the event starts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        when {
            isLoading -> EventNotesLoadingRow("Loading conversation...")
            errorMessage != null -> Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
            comments.isEmpty() -> Text(
                text = if (isHistorical) {
                    "No pre-start conversation messages were posted."
                } else {
                    "No messages yet. Ask a question or coordinate arrival times!"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp)
            )
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    comments.forEach { comment ->
                        EventNoteCard(
                            entry = comment,
                            isMemory = false,
                            isOwn = comment.authorId == currentUserId,
                            canDelete = comment.authorId == currentUserId || isHost,
                            isSubmitting = isSubmitting,
                            onEdit = {
                                editingComment = comment
                                editDraft = comment.text
                            },
                            onDelete = { deleteConfirmId = comment.id }
                        )
                    }
                }
                if (hasMore) {
                    TextButton(
                        enabled = !isLoading,
                        onClick = onLoadMore,
                        modifier = Modifier.testTag("pre_start_load_more_button")
                    ) {
                        Text("Load more messages")
                    }
                }
            }
        }
    }

    editingComment?.let { target ->
        EditEventNoteDialog(
            title = "Edit comment",
            draft = editDraft,
            onDraftChange = { editDraft = it },
            onDismiss = { editingComment = null },
            onSave = { updated ->
                editingComment = null
                onEditComment(target.id, updated)
            }
        )
    }

    deleteConfirmId?.let { targetId ->
        DeleteEventNoteDialog(
            title = "Delete comment?",
            body = "This pre-start comment will be permanently removed.",
            onDismiss = { deleteConfirmId = null },
            onConfirm = {
                deleteConfirmId = null
                onDeleteComment(targetId)
            }
        )
    }
}

@Composable
private fun EventNotesLoadingRow(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(modifier = Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun EventNoteCard(
    entry: EventComment,
    isMemory: Boolean,
    isOwn: Boolean,
    canDelete: Boolean,
    isSubmitting: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (isMemory) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isOwn) "${entry.authorName} (You)" else entry.authorName,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = EventDateTimeFormatter.formatCommentTimestamp(entry.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row {
                    if (isOwn) {
                        IconButton(
                            enabled = !isSubmitting,
                            onClick = onEdit
                        ) {
                            Icon(
                                Icons.Rounded.Edit,
                                contentDescription = if (isMemory) "Edit memory" else "Edit comment",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    if (canDelete) {
                        IconButton(
                            enabled = !isSubmitting,
                            onClick = onDelete
                        ) {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = when {
                                    isOwn && isMemory -> "Delete memory"
                                    isOwn -> "Delete comment"
                                    isMemory -> "Moderate memory"
                                    else -> "Moderate comment"
                                },
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
private fun EditEventNoteDialog(
    title: String,
    draft: String,
    onDraftChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { onDraftChange(it.take(500)) },
                minLines = 2,
                maxLines = 4,
                supportingText = { Text("${draft.length}/500") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                enabled = draft.trim().isNotEmpty(),
                onClick = { onSave(draft.trim()) }
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun DeleteEventNoteDialog(
    title: String,
    body: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
