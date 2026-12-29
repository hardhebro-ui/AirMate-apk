package com.example.profile

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.models.UserAccount
import com.example.onboarding.OnboardingOptions
import com.example.onboarding.OnboardingValidator
import android.graphics.Bitmap

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditProfileSheet(
    account: UserAccount?,
    fallbackDisplayName: String,
    photoUrl: String?,
    profileBitmap: Bitmap?,
    isSaving: Boolean,
    isUpdatingPhoto: Boolean,
    photoError: String? = null,
    onDismissPhotoError: () -> Unit = {},
    onRetryPhoto: (() -> Unit)? = null,
    onPickPhoto: () -> Unit,
    onRemovePhoto: () -> Unit,
    onSave: (displayName: String, bio: String, city: String, interests: List<String>) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var displayName by remember(account) {
        mutableStateOf(account?.displayName?.ifBlank { fallbackDisplayName } ?: fallbackDisplayName)
    }
    var bio by remember(account) { mutableStateOf(account?.bio.orEmpty()) }
    var city by remember(account) { mutableStateOf(account?.city.orEmpty()) }
    var selectedInterests by remember(account) {
        mutableStateOf(account?.interests?.toSet() ?: emptySet())
    }
    var nameError by remember { mutableStateOf<String?>(null) }
    var cityError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Edit Profile",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )

            photoError?.let { err ->
                ErrorBanner(
                    message = err,
                    onDismiss = onDismissPhotoError,
                    onRetry = if (!isUpdatingPhoto) (onRetryPhoto ?: onPickPhoto) else null,
                    retryLabel = "Retry"
                )
            }

            // Photo row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                SaathAvatar(
                    initials = displayName.ifBlank { "AM" }.take(2),
                    photoUrl = photoUrl,
                    bitmap = profileBitmap,
                    size = 64.dp
                )
                Column(modifier = Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onPickPhoto,
                            enabled = !isUpdatingPhoto,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("edit_profile_pick_photo")
                        ) {
                            if (isUpdatingPhoto) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Processing...")
                            } else {
                                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (profileBitmap != null) "Replace" else "Add photo")
                            }
                        }
                        if (profileBitmap != null) {
                            TextButton(
                                onClick = onRemovePhoto,
                                enabled = !isUpdatingPhoto,
                                modifier = Modifier.testTag("edit_profile_remove_photo")
                            ) {
                                Text("Remove", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    Text(
                        text = "Compressed JPEG • max 512×512 px / 150 KB",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = displayName,
                onValueChange = {
                    displayName = it.take(OnboardingValidator.MAX_NAME_LENGTH)
                    nameError = null
                },
                label = { Text("Display name") },
                leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
                singleLine = true,
                isError = nameError != null,
                supportingText = nameError?.let { m -> { Text(m) } },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().testTag("edit_profile_name_input")
            )

            OutlinedTextField(
                value = bio,
                onValueChange = { bio = it.take(OnboardingValidator.MAX_BIO_LENGTH) },
                label = { Text("Bio") },
                minLines = 3,
                maxLines = 4,
                supportingText = {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Visible on your public profile")
                        Text("${bio.length}/${OnboardingValidator.MAX_BIO_LENGTH}")
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().testTag("edit_profile_bio_input")
            )

            OutlinedTextField(
                value = city,
                onValueChange = {
                    city = it.take(OnboardingValidator.MAX_CITY_LENGTH)
                    cityError = null
                },
                label = { Text("City / General area") },
                leadingIcon = { Icon(Icons.Rounded.LocationCity, contentDescription = null) },
                singleLine = true,
                isError = cityError != null,
                supportingText = {
                    Text(cityError ?: "Never shares exact GPS coordinates.")
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().testTag("edit_profile_city_input")
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Interests (${selectedInterests.size}/${OnboardingValidator.MAX_INTERESTS})",
                    style = MaterialTheme.typography.titleSmall
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OnboardingOptions.interests.forEach { interest ->
                        val selected = interest in selectedInterests
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = selectedInterests.toMutableSet()
                                if (!next.remove(interest) && next.size < OnboardingValidator.MAX_INTERESTS) {
                                    next.add(interest)
                                }
                                selectedInterests = next
                            },
                            label = { Text(interest, style = MaterialTheme.typography.labelMedium) },
                            leadingIcon = if (selected) {
                                { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !isSaving,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f).height(50.dp)
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val nameCheck = OnboardingValidator.validateFullName(displayName)
                        val cityCheck = OnboardingValidator.validateCity(city)
                        nameError = nameCheck.error
                        cityError = cityCheck.error
                        if (nameCheck.isValid && cityCheck.isValid) {
                            onSave(displayName, bio, city, selectedInterests.toList())
                        }
                    },
                    enabled = !isSaving,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1.4f).height(50.dp).testTag("edit_profile_save_button")
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Saving...")
                    } else {
                        Text("Save Changes", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
