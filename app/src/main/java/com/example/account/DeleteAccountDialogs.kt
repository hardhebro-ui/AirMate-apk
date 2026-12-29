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
import androidx.compose.material.icons.rounded.DeleteForever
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
import androidx.compose.material3.LinearProgressIndicator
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
 * Multi-step permanent account deletion dialog:
 * Step 1: Explains permanent impact (what is deleted vs. preserved for shared/safety integrity).
 * Step 2: Requires explicit checkbox + typing "DELETE" + fresh reauthentication (Google or Password).
 * During execution: Locks dismissal and shows live per-step progress or retryable error feedback.
 */
@Composable
fun DeleteAccountFlowDialog(
    email: String?,
    providers: ConnectedAuthProviders,
    deletionState: AccountDeletionState,
    onDismiss: () -> Unit,
    onResetToReauth: () -> Unit = {},
    onConfirmPasswordDeletion: (password: String) -> Unit,
    onConfirmGoogleDeletion: () -> Unit,
    onRetryDeletionAfterReauth: () -> Unit
) {
    var stage by remember { mutableStateOf(DeleteDialogStage.IMPACT_EXPLANATION) }
    var understoodChecked by remember { mutableStateOf(false) }
    var confirmPhrase by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    val isBusy = deletionState is AccountDeletionState.Reauthenticating ||
        deletionState is AccountDeletionState.Deleting
    val phraseMatches = confirmPhrase.trim().equals("DELETE", ignoreCase = true)

    when (deletionState) {
        is AccountDeletionState.Reauthenticating -> {
            AlertDialog(
                onDismissRequest = {},
                icon = {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                },
                title = { Text("Verifying identity") },
                text = {
                    Text(
                        "Confirming your credentials before permanently deleting your AirMate account…",
                        style = MaterialTheme.typography.bodyMedium
                    )
                },
                confirmButton = {}
            )
            return
        }

        is AccountDeletionState.Deleting -> {
            val progress = (deletionState.completedSteps.size.toFloat() / AccountDeletionStep.totalCount.toFloat())
                .coerceIn(0.05f, 1f)
            AlertDialog(
                onDismissRequest = {},
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                },
                title = { Text("Deleting account…") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.error
                        )
                        Text(
                            text = "${deletionState.currentStep.label} (${deletionState.completedSteps.size}/${AccountDeletionStep.totalCount})",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Please keep AirMate open until deletion finishes. Your sign-in account is removed only after data cleanup completes.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {}
            )
            return
        }

        is AccountDeletionState.Success -> {
            // App AuthStateListener automatically transitions to AuthScreen on sign-out.
            return
        }

        is AccountDeletionState.Error -> {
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
                        if (deletionState.requiresRecentLogin) "Verify again to continue"
                        else "Deletion paused"
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(deletionState.message, style = MaterialTheme.typography.bodyMedium)
                        if (deletionState.completedSteps.isNotEmpty()) {
                            Text(
                                text = "Completed steps (${deletionState.completedSteps.size}/${AccountDeletionStep.totalCount}) will be skipped safely when you retry.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {
                    if (deletionState.canRetry) {
                        Button(
                            onClick = {
                                if (deletionState.failedStep == AccountDeletionStep.REAUTHENTICATE || deletionState.requiresRecentLogin) {
                                    password = ""
                                    stage = DeleteDialogStage.CONFIRM_AND_REAUTH
                                    onResetToReauth()
                                } else {
                                    onRetryDeletionAfterReauth()
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            modifier = Modifier.testTag("delete_account_retry_button")
                        ) {
                            Text(
                                if (deletionState.requiresRecentLogin || deletionState.failedStep == AccountDeletionStep.REAUTHENTICATE) {
                                    "Verify Again"
                                } else {
                                    "Retry"
                                }
                            )
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            )
            return
        }

        AccountDeletionState.Idle -> Unit
    }

    if (stage == DeleteDialogStage.IMPACT_EXPLANATION) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) onDismiss() },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Delete AirMate account?") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "This action is permanent and cannot be undone.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Text(
                        text = "What will be deleted:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "• Private account details (email, date of birth, gender)\n" +
                            "• Public profile, bio, profile picture & reserved username\n" +
                            "• Push notification tokens, preferences & your alerts\n" +
                            "• Saved bookmarks, block list & live availability status\n" +
                            "• Your feed posts, Find Company activities & solo hosted events\n" +
                            "• Pending outgoing meetup requests & host invitations\n" +
                            "• Local device preferences, caches & pending background work",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "What is kept or anonymized for other members:",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "• Hosted events with approved attendees are cancelled (if active) and shown as \"Deleted member\"\n" +
                            "• Past shared conversations, messages, completed meetups & verified friendships stay visible to the other member\n" +
                            "• Safety & moderation reports remain stored as required for community safety",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = { stage = DeleteDialogStage.CONFIRM_AND_REAUTH },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.testTag("delete_account_continue_button")
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        )
    } else {
        AlertDialog(
            onDismissRequest = { if (!isBusy) onDismiss() },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteForever,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = { Text("Confirm & verify identity") },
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
                            text = "I understand my account and personal data will be permanently deleted.",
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
                            text = "Enter your password${if (!email.isNullOrBlank()) " for $email" else ""}:",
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
                            onClick = onConfirmGoogleDeletion,
                            enabled = understoodChecked && phraseMatches && !isBusy,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("delete_account_google_verify_button")
                        ) {
                            Text(
                                text = "Verify with Google & Delete",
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
                        onClick = { onConfirmPasswordDeletion(password) },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("delete_account_confirm_button")
                    ) {
                        Text("Delete Forever")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = onDismiss
                ) {
                    Text("Cancel")
                }
            }
        )
    }
}
