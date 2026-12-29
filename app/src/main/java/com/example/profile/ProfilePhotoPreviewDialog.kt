package com.example.profile

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.ui.theme.SaathTealDark

/**
 * Shared preview-before-save dialog rendered above Profile, Edit Profile, and Settings.
 * Displays upload errors and a Retry action directly inside the dialog instead of hiding them
 * behind the modal scrim, while preserving the user's previous profile picture until save succeeds.
 */
@Composable
fun ProfilePhotoPreviewDialog(
    displayName: String,
    previewBitmap: Bitmap,
    encodedImage: EncodedImage,
    isUploading: Boolean,
    errorMessage: String?,
    onConfirmSave: () -> Unit,
    onRetry: () -> Unit,
    onDismissError: () -> Unit,
    onDiscard: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!isUploading) onDiscard() },
        title = { Text("Save profile photo?") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SaathAvatar(
                    initials = displayName.ifBlank { "AM" }.take(2),
                    bitmap = previewBitmap,
                    size = 112.dp,
                    accentColor = SaathTealDark
                )
                Text(
                    text = "Compressed JPEG • ${encodedImage.width}×${encodedImage.height} px • ${Base64ImageHelper.formatKb(encodedImage.byteSize)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                if (isUploading) {
                    Text(
                        text = "Uploading… Your previous photo stays visible until this completes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center
                    )
                }
                errorMessage?.let { err ->
                    ErrorBanner(
                        message = err,
                        onDismiss = onDismissError,
                        onRetry = if (!isUploading) onRetry else null,
                        retryLabel = "Retry",
                        modifier = Modifier.testTag("profile_photo_dialog_error")
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isUploading,
                onClick = if (errorMessage != null) onRetry else onConfirmSave,
                modifier = Modifier.testTag("confirm_save_profile_photo")
            ) {
                if (isUploading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("Uploading...")
                } else {
                    Text(if (errorMessage != null) "Retry Save" else "Save Photo")
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isUploading,
                onClick = onDiscard,
                modifier = Modifier.testTag("discard_profile_photo_button")
            ) {
                Text("Cancel")
            }
        }
    )
}
