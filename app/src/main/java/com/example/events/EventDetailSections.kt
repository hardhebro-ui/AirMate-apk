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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MailOutline
import androidx.compose.material.icons.rounded.PersonAdd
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
fun EventCommentsSection(
    comments: List<EventComment>,
    isLoading: Boolean,
    errorMessage: String?,
    canPostComment: Boolean,
    isHost: Boolean,
    currentUserId: String,
    isSubmitting: Boolean,
    onAddComment: (String) -> Unit,
    onEditComment: (String, String) -> Unit,
    onDeleteComment: (String) -> Unit
) {
    var commentText by remember { mutableStateOf("") }
    var editingComment by remember { mutableStateOf<EventComment?>(null) }
    var editDraft by remember { mutableStateOf("") }
    var deleteConfirmId by remember { mutableStateOf<String?>(null) }

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(Icons.Outlined.ChatBubbleOutline, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(
                text = "Memories & Comments (${comments.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Share text-based memories and updates from this event.",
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
                    label = { Text("Share a memory or comment...") },
                    maxLines = 3,
                    supportingText = { Text("${commentText.length}/500") },
                    modifier = Modifier.weight(1f).testTag("event_comment_input")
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
        } else {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            ) {
                Text(
                    text = "Only the host and approved attendees can post comments on this event.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        when {
            isLoading -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Loading comments...", style = MaterialTheme.typography.bodySmall)
                }
            }
            errorMessage != null -> {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            comments.isEmpty() -> {
                Text(
                    text = "No memories shared yet. Be the first to leave a note!",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 6.dp)
                )
            }
            else -> {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    comments.forEach { comment ->
                        val isOwn = comment.authorId == currentUserId
                        val canDelete = isOwn || isHost
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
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
                                            text = if (isOwn) "${comment.authorName} (You)" else comment.authorName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = EventDateTimeFormatter.formatCommentTimestamp(comment.createdAt),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row {
                                        if (isOwn) {
                                            IconButton(
                                                enabled = !isSubmitting,
                                                onClick = {
                                                    editingComment = comment
                                                    editDraft = comment.text
                                                }
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Edit,
                                                    contentDescription = "Edit comment",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        if (canDelete) {
                                            IconButton(
                                                enabled = !isSubmitting,
                                                onClick = { deleteConfirmId = comment.id }
                                            ) {
                                                Icon(
                                                    Icons.Rounded.DeleteOutline,
                                                    contentDescription = if (isOwn) "Delete comment" else "Moderate comment",
                                                    tint = MaterialTheme.colorScheme.error,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = comment.text,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    editingComment?.let { target ->
        AlertDialog(
            onDismissRequest = { editingComment = null },
            title = { Text("Edit comment") },
            text = {
                OutlinedTextField(
                    value = editDraft,
                    onValueChange = { editDraft = it.take(500) },
                    minLines = 2,
                    maxLines = 4,
                    supportingText = { Text("${editDraft.length}/500") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = editDraft.trim().isNotEmpty(),
                    onClick = {
                        val updated = editDraft.trim()
                        editingComment = null
                        onEditComment(target.id, updated)
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { editingComment = null }) { Text("Cancel") }
            }
        )
    }

    deleteConfirmId?.let { targetId ->
        AlertDialog(
            onDismissRequest = { deleteConfirmId = null },
            title = { Text("Delete comment?") },
            text = { Text("This text memory will be permanently removed.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmId = null
                        onDeleteComment(targetId)
                    }
                ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmId = null }) { Text("Cancel") }
            }
        )
    }
}
