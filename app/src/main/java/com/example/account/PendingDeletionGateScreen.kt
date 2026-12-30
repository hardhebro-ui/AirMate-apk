package com.example.account

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.common.SaathBrandMark

/**
 * Mandatory, non-bypassable recovery gate rendered strictly BEFORE onboarding or any app content
 * whenever an authenticated user has a PENDING, PROCESSING, or COMPLETED account deletion request.
 */
@Composable
fun PendingDeletionGateScreen(
    state: DeletionGateState,
    onRestoreConfirmed: () -> Unit,
    onRetryStatus: () -> Unit,
    onSignOut: () -> Unit
) {
    // Prevent dismissing or bypassing the deletion gate with the system Back button.
    BackHandler(enabled = true) { }

    var showRestoreConfirm by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        when (state) {
            DeletionGateState.Checking -> {
                Column(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .testTag("deletion_gate_checking"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    SaathBrandMark(size = 64.dp)
                    Spacer(Modifier.height(16.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "Checking account status...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            is DeletionGateState.PendingRecovery -> {
                val isRestoring = state.actionState is RecoveryActionState.Restoring
                val deadlineText = GraceDeletionLogic.formatDeadlineDisplay(state.info.scheduledDeletionAt)
                val remainingText = GraceDeletionLogic.formatRemainingTime(state.info.remainingSeconds)
                val canRestore = state.info.canRestore &&
                    (state.actionState as? RecoveryActionState.Error)?.terminal != true

                Column(
                    modifier = Modifier
                        .widthIn(max = 440.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("pending_deletion_recovery_screen"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = MaterialTheme.shapes.extraLarge,
                        modifier = Modifier.size(64.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = "Account deletion scheduled",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                    }

                    Text(
                        text = "Your account is scheduled for deletion",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = "Your AirMate profile, data, and login remain intact during the 7-day grace period, while normal app access is paused.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Scheduled permanent deletion",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = deadlineText,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.testTag("pending_deletion_deadline_text")
                            )
                            Text(
                                text = remainingText,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    if (state.actionState is RecoveryActionState.Error) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = state.actionState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(4.dp))

                    Button(
                        onClick = { showRestoreConfirm = true },
                        enabled = canRestore && !isRestoring,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("restore_my_account_button")
                    ) {
                        if (isRestoring) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.RestoreFromTrash,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.size(8.dp))
                            Text("Restore My Account")
                        }
                    }

                    OutlinedButton(
                        onClick = onSignOut,
                        enabled = !isRestoring,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(52.dp)
                            .testTag("keep_scheduled_sign_out_button")
                    ) {
                        Text(
                            text = "Keep Account Scheduled for Deletion",
                            textAlign = TextAlign.Center
                        )
                    }
                }

                if (showRestoreConfirm) {
                    AlertDialog(
                        onDismissRequest = { if (!isRestoring) showRestoreConfirm = false },
                        title = { Text("Restore your AirMate account?") },
                        text = {
                            Text(
                                "This cancels your pending account deletion request and restores normal access to your account and data.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        },
                        confirmButton = {
                            Button(
                                onClick = {
                                    showRestoreConfirm = false
                                    onRestoreConfirmed()
                                },
                                modifier = Modifier
                                    .height(48.dp)
                                    .testTag("confirm_restore_account_button")
                            ) {
                                Text("Restore")
                            }
                        },
                        dismissButton = {
                            TextButton(
                                onClick = { showRestoreConfirm = false },
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }

            is DeletionGateState.BlockedProcessing -> {
                Column(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .testTag("deletion_gate_processing"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(36.dp),
                        strokeWidth = 3.dp,
                        color = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = "Deletion is being finalized",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "The recovery period has ended and your account is being permanently deleted. It can no longer be restored.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onSignOut,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("processing_sign_out_button")
                    ) {
                        Text("Sign Out")
                    }
                }
            }

            DeletionGateState.CompletedDeletion -> {
                Column(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .testTag("deletion_gate_completed"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(40.dp)
                    )
                    Text(
                        text = "Account deleted",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "This AirMate account has been permanently deleted.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onSignOut,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("completed_sign_out_button")
                    ) {
                        Text("Return to Sign In")
                    }
                }
            }

            is DeletionGateState.Error -> {
                Column(
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .testTag("deletion_gate_error"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    SaathBrandMark(size = 52.dp)
                    Text(
                        text = "Couldn't verify account status",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onRetryStatus,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("deletion_gate_retry_button")
                    ) {
                        Text("Try Again")
                    }
                    OutlinedButton(
                        onClick = onSignOut,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("deletion_gate_sign_out_button")
                    ) {
                        Text("Sign Out")
                    }
                }
            }

            DeletionGateState.AllowApp -> Unit
        }
    }
}
