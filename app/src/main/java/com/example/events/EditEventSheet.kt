package com.example.events

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.location.LocationHelper
import com.example.models.EventCategory
import com.example.models.SocialEvent

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditEventSheet(
    event: SocialEvent,
    existingBannerBitmap: Bitmap?,
    isSaving: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSave: (EventFormState) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var formState by remember(event.id) {
        mutableStateOf(
            EventFormState(
                title = event.title,
                description = event.description,
                category = EventCategory.fromRaw(event.category),
                visibility = event.visibility.ifBlank { "PUBLIC" },
                areaLabel = event.areaLabel,
                venueLabel = event.venueLabel.orEmpty(),
                maxAttendeesText = event.maxAttendees.toString(),
                requiresApproval = event.requiresApproval,
                contributionDetails = event.contributionDetails.orEmpty(),
                rules = event.rules.orEmpty(),
                startTimeMillis = event.startTimeMillis ?: (System.currentTimeMillis() + 3_600_000L * 24L),
                endTimeMillis = event.endTimeMillis,
                pickedLat = event.coarseLat.takeIf { LocationHelper.isValidCoordinatePair(event.coarseLat, event.coarseLng) },
                pickedLng = event.coarseLng.takeIf { LocationHelper.isValidCoordinatePair(event.coarseLat, event.coarseLng) },
                hasExplicitPin = LocationHelper.isValidCoordinatePair(event.coarseLat, event.coarseLng),
                bannerPreviewBitmap = existingBannerBitmap
            )
        )
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text("Edit Event", style = MaterialTheme.typography.headlineSmall)
            Spacer(modifier = Modifier.height(12.dp))

            val displayError = validationError ?: errorMessage
            displayError?.let {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                ) {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            EventFormFields(
                state = formState,
                onStateChange = {
                    validationError = null
                    formState = it
                },
                hasExistingBanner = event.hasBanner || existingBannerBitmap != null,
                defaultCenterLat = event.coarseLat,
                defaultCenterLng = event.coarseLng
            )

            Spacer(modifier = Modifier.height(18.dp))
            Button(
                enabled = !isSaving && !formState.isProcessingBanner,
                onClick = {
                    val err = formState.validate()
                    if (err != null) {
                        validationError = err
                    } else {
                        onSave(formState)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .testTag("edit_event_save_button")
            ) {
                if (isSaving) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text("Save Changes")
                }
            }
        }
    }
}
