package com.example.onboarding

import android.content.ActivityNotFoundException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AlternateEmail
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LocationCity
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.common.Base64ImageHelper
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.common.SaathBrandMark
import com.example.models.UserAccount
import com.example.ui.theme.LocalSaathColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSetupScreen(
    viewModel: ProfileSetupViewModel,
    userId: String,
    onCompleted: (UserAccount) -> Unit,
    onExitToWelcome: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showDatePicker by remember { mutableStateOf(false) }

    val fallbackDocPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.processAndStageProfilePhoto(context.applicationContext, uri)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.processAndStageProfilePhoto(context.applicationContext, uri)
        }
    }

    fun launchPhotoSelection() {
        if (state.isSavingPhoto) return
        try {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (_: ActivityNotFoundException) {
            try {
                fallbackDocPickerLauncher.launch(arrayOf("image/*"))
            } catch (_: ActivityNotFoundException) {
                viewModel.onPhotoSaveFailed("No photo picker app is available on this device.")
            }
        }
    }

    BackHandler(enabled = !state.isSubmitting) {
        viewModel.onBackClicked(onExitToWelcome)
    }

    val animatedProgress by animateFloatAsState(
        targetValue = state.currentStep.stepNumber / OnboardingStep.entries.size.toFloat(),
        animationSpec = spring(),
        label = "onboarding_progress"
    )

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .widthIn(max = 560.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SaathBrandMark(size = 32.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "AirMate",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = "Step ${state.currentStep.stepNumber} of ${OnboardingStep.entries.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("onboarding_step_badge")
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { animatedProgress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .testTag("onboarding_progress_bar"),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    strokeCap = StrokeCap.Round
                )
            }
        },
        bottomBar = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { viewModel.onBackClicked(onExitToWelcome) },
                        enabled = !state.isSubmitting && !state.isCheckingOnNext,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .testTag("onboarding_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.currentStep == OnboardingStep.IDENTITY) "Sign Out" else "Back",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }

                    Button(
                        onClick = { viewModel.onContinueClicked(onCompleted) },
                        enabled = !state.isSubmitting && !state.isCheckingOnNext && !state.isSavingPhoto,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1.4f)
                            .height(52.dp)
                            .testTag("onboarding_continue_button")
                    ) {
                        if (state.isSubmitting || state.isCheckingOnNext) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (state.isSubmitting) "Saving..." else "Checking...",
                                style = MaterialTheme.typography.labelLarge
                            )
                        } else {
                            Text(
                                text = if (state.currentStep == OnboardingStep.PERSONALIZE) {
                                    "Complete Setup"
                                } else {
                                    "Continue"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = if (state.currentStep == OnboardingStep.PERSONALIZE) {
                                    Icons.Rounded.Check
                                } else {
                                    Icons.AutoMirrored.Rounded.ArrowForward
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 560.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Text(
                    text = state.currentStep.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = state.currentStep.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                state.generalError?.let { msg ->
                    Spacer(modifier = Modifier.height(14.dp))
                    ErrorBanner(
                        message = msg,
                        onDismiss = viewModel::dismissGeneralError
                    )
                }

                Spacer(modifier = Modifier.height(22.dp))

                AnimatedContent(
                    targetState = state.currentStep,
                    transitionSpec = {
                        val forward = targetState.stepNumber >= initialState.stepNumber
                        (slideInHorizontally { if (forward) it / 3 else -it / 3 } + fadeIn())
                            .togetherWith(slideOutHorizontally { if (forward) -it / 3 else it / 3 } + fadeOut())
                    },
                    label = "onboarding_step_content"
                ) { step ->
                    when (step) {
                        OnboardingStep.IDENTITY -> IdentityStepContent(
                            state = state,
                            hasGooglePhoto = viewModel.hasGooglePhoto,
                            onPickPhoto = { launchPhotoSelection() },
                            onUseGooglePhoto = viewModel::onUseGooglePhoto,
                            onRemovePhoto = viewModel::onRemoveCustomPhoto,
                            onFullNameChanged = viewModel::onFullNameChanged,
                            onUsernameChanged = viewModel::onUsernameChanged
                        )

                        OnboardingStep.ABOUT -> AboutStepContent(
                            state = state,
                            onOpenDatePicker = { showDatePicker = true },
                            onCityChanged = viewModel::onCityChanged
                        )

                        OnboardingStep.PERSONALIZE -> PersonalizeStepContent(
                            state = state,
                            onBioChanged = viewModel::onBioChanged,
                            onGenderSelected = viewModel::onGenderSelected,
                            onInterestToggled = viewModel::onInterestToggled
                        )
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    if (showDatePicker) {
        val todayMillis = remember { System.currentTimeMillis() }
        val datePickerState = rememberDatePickerState(
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                    utcTimeMillis <= todayMillis
            }
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            viewModel.onDateOfBirthSelected(
                                OnboardingValidator.formatUtcMillisToIso(millis)
                            )
                        }
                        showDatePicker = false
                    },
                    modifier = Modifier.testTag("dob_confirm_button")
                ) {
                    Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(
                state = datePickerState,
                title = {
                    Text(
                        text = "Select your date of birth",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(start = 24.dp, top = 16.dp)
                    )
                }
            )
        }
    }
}

@Composable
private fun IdentityStepContent(
    state: ProfileSetupUiState,
    hasGooglePhoto: Boolean,
    onPickPhoto: () -> Unit,
    onUseGooglePhoto: () -> Unit,
    onRemovePhoto: () -> Unit,
    onFullNameChanged: (String) -> Unit,
    onUsernameChanged: (String) -> Unit
) {
    val extended = LocalSaathColors.current
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        // Profile Photo Picker Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 20.dp, horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.BottomEnd) {
                    SaathAvatar(
                        initials = state.fullName.ifBlank { "AM" }.take(2),
                        photoUrl = state.photoUrl,
                        bitmap = state.previewBitmap,
                        size = 96.dp,
                        accentColor = MaterialTheme.colorScheme.primary
                    )
                    Surface(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .size(36.dp)
                            .clip(CircleShape)
                            .clickable(enabled = !state.isSavingPhoto, onClick = onPickPhoto)
                            .testTag("onboarding_photo_button"),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        border = BorderStroke(2.dp, MaterialTheme.colorScheme.surface)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.isSavingPhoto) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PhotoCamera,
                                    contentDescription = "Choose profile photo",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Profile photo",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = if (state.encodedPhotoSummary != null) {
                        "Compressed photo ready (${state.encodedPhotoSummary})"
                    } else if (state.isCustomLocalPhoto) {
                        "Custom photo selected"
                    } else if (hasGooglePhoto) {
                        "Using your Google photo — tap the camera to change"
                    } else {
                        "Upload a photo (max 512×512 px, 150 KB compressed)"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (state.isCustomLocalPhoto || state.encodedPhotoSummary != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasGooglePhoto) {
                            TextButton(
                                onClick = onUseGooglePhoto,
                                modifier = Modifier.testTag("onboarding_use_google_photo")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Use Google photo")
                            }
                        }
                        TextButton(
                            onClick = onRemovePhoto,
                            modifier = Modifier.testTag("onboarding_remove_photo")
                        ) {
                            Text("Remove", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                state.photoError?.let { err ->
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Full Name
        OutlinedTextField(
            value = state.fullName,
            onValueChange = onFullNameChanged,
            label = { Text("Full name *") },
            placeholder = { Text("Your name") },
            leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
            singleLine = true,
            isError = state.fullNameError != null,
            supportingText = state.fullNameError?.let { msg -> { Text(msg) } },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Next
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("onboarding_name_input")
        )

        // Unique Username
        OutlinedTextField(
            value = state.username,
            onValueChange = onUsernameChanged,
            label = { Text("Username *") },
            placeholder = { Text("unique_handle") },
            leadingIcon = { Icon(Icons.Rounded.AlternateEmail, contentDescription = null) },
            trailingIcon = {
                when (state.usernameAvailability) {
                    UsernameAvailabilityState.Checking -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    UsernameAvailabilityState.Available -> Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Username available",
                        tint = extended.availableGreen
                    )
                    UsernameAvailabilityState.Taken -> Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = "Username taken",
                        tint = MaterialTheme.colorScheme.error
                    )
                    else -> Unit
                }
            },
            singleLine = true,
            isError = state.usernameError != null ||
                state.usernameAvailability is UsernameAvailabilityState.Taken ||
                state.usernameAvailability is UsernameAvailabilityState.Error,
            supportingText = {
                when {
                    state.usernameError != null -> Text(state.usernameError)
                    state.usernameAvailability is UsernameAvailabilityState.Available -> Text(
                        text = "@${state.username} is available",
                        color = extended.availableGreen
                    )
                    state.usernameAvailability is UsernameAvailabilityState.Checking -> Text("Checking availability...")
                    state.usernameAvailability is UsernameAvailabilityState.Error -> Text(
                        text = state.usernameAvailability.message,
                        color = MaterialTheme.colorScheme.error
                    )
                    else -> Text("3–20 lowercase letters, numbers, or underscores.")
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("onboarding_username_input")
        )
    }
}

@Composable
private fun AboutStepContent(
    state: ProfileSetupUiState,
    onOpenDatePicker: () -> Unit,
    onCityChanged: (String) -> Unit
) {
    val ageYears = remember(state.dateOfBirthIso) {
        if (state.dateOfBirthIso.isNotBlank()) {
            OnboardingValidator.calculateAgeYears(state.dateOfBirthIso)
        } else {
            null
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        // Date of Birth selector card
        Column {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenDatePicker)
                    .testTag("onboarding_dob_button"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (state.dobError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.outline
                    }
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CalendarMonth,
                        contentDescription = null,
                        tint = if (state.dobError != null) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Date of birth *",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (state.dobError != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = if (state.dateOfBirthIso.isNotBlank()) {
                                OnboardingValidator.formatIsoForDisplay(state.dateOfBirthIso)
                            } else {
                                "Select your birth date (18+ only)"
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (state.dateOfBirthIso.isNotBlank()) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    if (ageYears != null && ageYears >= OnboardingValidator.MIN_AGE_YEARS) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "$ageYears yrs",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = state.dobError ?: "AirMate is for adults 18+. Your exact birth date stays private.",
                style = MaterialTheme.typography.bodySmall,
                color = if (state.dobError != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 14.dp)
            )
        }

        // City input
        OutlinedTextField(
            value = state.city,
            onValueChange = onCityChanged,
            label = { Text("City *") },
            placeholder = { Text("e.g., Mumbai, Austin, London") },
            leadingIcon = { Icon(Icons.Rounded.LocationCity, contentDescription = null) },
            singleLine = true,
            isError = state.cityError != null,
            supportingText = {
                Text(state.cityError ?: "Shown as your general area to help discover nearby events.")
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
                imeAction = ImeAction.Done
            ),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("onboarding_city_input")
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonalizeStepContent(
    state: ProfileSetupUiState,
    onBioChanged: (String) -> Unit,
    onGenderSelected: (String) -> Unit,
    onInterestToggled: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        // Optional Bio
        OutlinedTextField(
            value = state.bio,
            onValueChange = onBioChanged,
            label = { Text("Bio (optional)") },
            placeholder = { Text("Share what you enjoy doing around town...") },
            minLines = 3,
            maxLines = 4,
            isError = state.bioError != null,
            supportingText = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(state.bioError ?: "Visible on your public profile.")
                    Text("${state.bio.length}/${OnboardingValidator.MAX_BIO_LENGTH}")
                }
            },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("onboarding_bio_input")
        )

        // Optional Gender
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Gender (optional)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OnboardingOptions.genders.forEach { option ->
                    val selected = state.selectedGender == option
                    FilterChip(
                        selected = selected,
                        onClick = { onGenderSelected(option) },
                        label = { Text(option) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.testTag("onboarding_gender_${option.lowercase().replace(" ", "_")}")
                    )
                }
            }
        }

        // Optional Interests (Multi-select)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Interests (optional)",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (state.selectedInterests.isNotEmpty()) {
                    Text(
                        text = "${state.selectedInterests.size} selected",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OnboardingOptions.interests.forEach { interest ->
                    val selected = interest in state.selectedInterests
                    FilterChip(
                        selected = selected,
                        onClick = { onInterestToggled(interest) },
                        label = { Text(interest) },
                        leadingIcon = if (selected) {
                            { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else {
                            null
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier.testTag("onboarding_interest_${interest.lowercase()}")
                    )
                }
            }
        }

        // Privacy Reassurance Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = "Privacy protected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = "Your email, date of birth, and gender remain private. Only your name, username, city, bio, and interests are shared publicly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
