package com.example.account

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.authentication.ConnectedAuthProviders

private enum class DeleteDialogStage {
    IMPACT_EXPLANATION,
    CONFIRM_AND_REAUTH
}

/**
 * 7-day grace-period account deletion request dialog:
 * Step 1: Explains the 7-day recovery window (account & data remain intact during the grace period).
 * Step 2: Requires checkbox + typing "DELETE" + fresh reauthentication (Password or Google).
 * On acceptance: Displays server-authoritative scheduled deletion date/time & requires Sign Out.
 */
@Composable
fun DeleteAccountFlowDialog(
    email: String?,
    providers: ConnectedAuthProviders,
    requestState: GraceDeletionRequestState,
    onDismiss: () -> Unit,
    onResetToReauth: () -> Unit = {},
    onConfirmPasswordRequest: (password: String) -> Unit,
    onConfirmGoogleRequest: () -> Unit,
    onRetryRequestAfterReauth: () -> Unit,
    onSignOutAfterScheduled: () -> Unit
) {
    var stage by remember { mutableStateOf(DeleteDialogStage.IMPACT_EXPLANATION) }
    var understoodChecked by remember { mutableStateOf(false) }
    var confirmPhrase by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val isBusy = requestState is GraceDeletionRequestState.Reauthenticating ||
        requestState is GraceDeletionRequestState.Submitting
    val phraseMatches = confirmPhrase.trim().equals("DELETE", ignoreCase = true)

    when (requestState) {
        is GraceDeletionRequestState.Reauthenticating -> {
            AlertDialog(
                onDismissRequest = {},
                icon = {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                },
                title = { Text("Verifying identity") },
                text = {
                    Text(
                        "Confirming your credentials before scheduling account deletion…",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {}
            )
            return
        }

        is GraceDeletionRequestState.Submitting -> {
            AlertDialog(
                onDismissRequest = {},
                icon = {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                },
                title = { Text("Scheduling deletion…") },
                text = {
                    Text(
                        "Submitting your 7-day account deletion request. Your account data remains intact during the grace period.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {}
            )
            return
        }

        is GraceDeletionRequestState.Scheduled -> {
            val deadlineText = GraceDeletionLogic.formatDeadlineDisplay(requestState.info.scheduledDeletionAt)
            val remainingText = GraceDeletionLogic.formatRemainingTime(requestState.info.remainingSeconds)
            val emailNotice = GraceDeletionLogic.formatEmailStatusNotice(requestState.info.emailStatus)
            AlertDialog(
                onDismissRequest = {},
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                title = { Text("Deletion scheduled") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Your AirMate account is scheduled for permanent deletion on:",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = deadlineText,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("scheduled_deletion_date_text")
                                )
                                Text(
                                    text = remainingText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(
                            text = "Your account and data remain intact during the 7-day grace period. Sign back in anytime before the deadline to restore your account. $emailNotice",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = onSignOutAfterScheduled,
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("deletion_scheduled_sign_out_button")
                    ) {
                        Text("Sign Out")
                    }
                }
            )
            return
        }

        is GraceDeletionRequestState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                title = {
                    Text(
                        if (requestState.requiresRecentLogin) "Verify again to continue"
                        else "Couldn't schedule deletion"
                    )
                },
                text = {
                    Text(requestState.message, style = MaterialTheme.typography.bodyMedium)
                },
                confirmButton = {
                    if (requestState.canRetry) {
                        Button(
                            onClick = {
                                if (requestState.requiresRecentLogin || requestState.type == GraceErrorType.CANCELLED) {
                                    password = ""
                                    stage = DeleteDialogStage.CONFIRM_AND_REAUTH
                                    onResetToReauth()
                                } else {
                                    onRetryRequestAfterReauth()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("delete_account_retry_button")
                        ) {
                            Text(if (requestState.requiresRecentLogin) "Verify Again" else "Retry")
                        }
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.height(48.dp)
                    ) {
                        Text("Close")
                    }
                }
            )
            return
        }

        GraceDeletionRequestState.Idle -> Unit
    }

    if (stage == DeleteDialogStage.IMPACT_EXPLANATION) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) onDismiss() },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Delete your AirMate account?") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "7-day grace period: Your account and all data remain intact for 7 days. Sign back in anytime before the deadline to restore your account.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Text(
                        text = "What happens after 7 days:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "• Your login, profile details, picture & username are permanently deleted\n" +
                            "• Your posts, activities, solo events, notifications, bookmarks & blocks are removed\n" +
                            "• Pending outgoing meetup requests & invitations are removed",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "What is preserved for other members & safety:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "• Shared events with approved attendees are cancelled (if active) and shown as \"Deleted member\"\n" +
                            "• Past shared messages, completed meetups & verified friendships stay intact\n" +
                            "• Safety & moderation reports remain preserved as required",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { stage = DeleteDialogStage.CONFIRM_AND_REAUTH },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("delete_account_continue_button")
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Cancel")
                }
            }
        )
    } else {
        AlertDialog(
            onDismissRequest = { if (!isBusy) onDismiss() },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Confirm deletion request") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(
                            checked = understoodChecked,
                            onCheckedChange = { understoodChecked = it },
                            modifier = Modifier.testTag("delete_account_understand_checkbox")
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "I understand my account will be scheduled for permanent deletion after 7 days unless I restore it.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedTextField(
                        value = confirmPhrase,
                        onValueChange = { confirmPhrase = it },
                        label = { Text("Type DELETE to confirm") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("delete_account_phrase_input")
                    )

                    if (providers.hasPassword) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "Verify your password${if (!email.isNullOrBlank()) " for $email" else ""}:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Current password") },
                            singleLine = true,
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showPassword = !showPassword }) {
                                    Icon(
                                        imageVector = if (showPassword) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = if (showPassword) "Hide password" else "Show password"
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("delete_account_password_input")
                        )
                    }

                    if (providers.hasGoogle) {
                        OutlinedButton(
                            onClick = onConfirmGoogleRequest,
                            enabled = understoodChecked && phraseMatches && !isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("delete_account_google_verify_button")
                        ) {
                            Text(
                                text = "Verify with Google & Request Deletion",
                                color = if (understoodChecked && phraseMatches) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (providers.hasPassword) {
                    Button(
                        enabled = understoodChecked && phraseMatches && password.isNotBlank() && !isBusy,
                        onClick = { onConfirmPasswordRequest(password) },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("delete_account_confirm_button")
                    ) {
                        Text("Request Account Deletion")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = onDismiss,
                    modifier = Modifier.height(48.dp)
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
