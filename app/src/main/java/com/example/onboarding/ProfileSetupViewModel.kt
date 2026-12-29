package com.example.onboarding

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.friendlyFirestoreErrorMessage
import com.example.models.UserAccount
import com.example.repositories.UserRepository
import com.example.repositories.UsernameTakenException
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface UsernameAvailabilityState {
    data object Idle : UsernameAvailabilityState
    data object Checking : UsernameAvailabilityState
    data object Available : UsernameAvailabilityState
    data object Taken : UsernameAvailabilityState
    data class Error(val message: String) : UsernameAvailabilityState
}

data class ProfileSetupUiState(
    val currentStep: OnboardingStep = OnboardingStep.IDENTITY,
    val fullName: String = "",
    val username: String = "",
    val dateOfBirthIso: String = "",
    val city: String = "",
    val photoUrl: String? = null,
    val previewBitmap: Bitmap? = null,
    val pendingEncodedImage: EncodedImage? = null,
    val encodedPhotoSummary: String? = null,
    val isCustomLocalPhoto: Boolean = false,
    val bio: String = "",
    val selectedGender: String? = null,
    val selectedInterests: Set<String> = emptySet(),
    val fullNameError: String? = null,
    val usernameError: String? = null,
    val dobError: String? = null,
    val cityError: String? = null,
    val bioError: String? = null,
    val photoError: String? = null,
    val generalError: String? = null,
    val usernameAvailability: UsernameAvailabilityState = UsernameAvailabilityState.Idle,
    val isCheckingOnNext: Boolean = false,
    val isSavingPhoto: Boolean = false,
    val isSubmitting: Boolean = false
)

class ProfileSetupViewModel(
    private val userRepository: UserRepository,
    private val user: FirebaseUser,
    existingAccount: UserAccount?
) : ViewModel() {

    private val googlePhotoUrl: String? = user.photoUrl?.toString()?.takeIf { it.isNotBlank() }

    private val _uiState = MutableStateFlow(
        ProfileSetupUiState(
            fullName = existingAccount?.displayName?.takeIf { it.isNotBlank() }
                ?: user.displayName?.takeIf { it.isNotBlank() }
                ?: "",
            username = existingAccount?.username?.takeIf { it.isNotBlank() && !it.endsWith("_${user.uid.take(4).lowercase()}") }
                ?: OnboardingValidator.suggestUsername(user.displayName, user.email),
            dateOfBirthIso = existingAccount?.dateOfBirth.orEmpty(),
            city = existingAccount?.city.orEmpty(),
            photoUrl = existingAccount?.photoUrl?.takeIf { it.startsWith("https://") } ?: googlePhotoUrl,
            isCustomLocalPhoto = false,
            bio = existingAccount?.bio.orEmpty(),
            selectedGender = existingAccount?.gender,
            selectedInterests = existingAccount?.interests?.toSet() ?: emptySet()
        )
    )
    val uiState: StateFlow<ProfileSetupUiState> = _uiState.asStateFlow()

    private var usernameCheckJob: Job? = null
    private var activePhotoJob: Job? = null

    init {
        val initialUsername = _uiState.value.username
        if (OnboardingValidator.validateUsername(initialUsername).isValid) {
            scheduleUsernameCheck(initialUsername, debounceMs = 150L)
        }
    }

    val hasGooglePhoto: Boolean
        get() = googlePhotoUrl != null

    fun onFullNameChanged(value: String) {
        _uiState.update {
            it.copy(
                fullName = value.take(OnboardingValidator.MAX_NAME_LENGTH),
                fullNameError = null,
                generalError = null
            )
        }
    }

    fun onUsernameChanged(value: String) {
        val sanitized = value.lowercase().filter { it.isLetterOrDigit() || it == '_' }
            .take(OnboardingValidator.MAX_USERNAME_LENGTH)
        val validation = OnboardingValidator.validateUsername(sanitized)
        _uiState.update {
            it.copy(
                username = sanitized,
                usernameError = if (sanitized.isNotEmpty() && !validation.isValid) validation.error else null,
                usernameAvailability = UsernameAvailabilityState.Idle,
                generalError = null
            )
        }
        usernameCheckJob?.cancel()
        if (validation.isValid) {
            scheduleUsernameCheck(sanitized, debounceMs = 450L)
        }
    }

    private fun scheduleUsernameCheck(normalized: String, debounceMs: Long) {
        usernameCheckJob?.cancel()
        usernameCheckJob = viewModelScope.launch {
            delay(debounceMs)
            _uiState.update { it.copy(usernameAvailability = UsernameAvailabilityState.Checking) }
            val result = userRepository.isUsernameAvailable(normalized, user.uid)
            if (_uiState.value.username != normalized) return@launch
            result.fold(
                onSuccess = { available ->
                    _uiState.update {
                        it.copy(
                            usernameAvailability = if (available) {
                                UsernameAvailabilityState.Available
                            } else {
                                UsernameAvailabilityState.Taken
                            },
                            usernameError = if (!available) "That username is already taken." else null
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            usernameAvailability = UsernameAvailabilityState.Error(
                                friendlyFirestoreErrorMessage(
                                    err,
                                    "Couldn't verify username right now."
                                )
                            )
                        )
                    }
                }
            )
        }
    }

    fun onDateOfBirthSelected(isoDate: String) {
        val validation = OnboardingValidator.validateDateOfBirth(isoDate)
        _uiState.update {
            it.copy(
                dateOfBirthIso = isoDate,
                dobError = validation.error,
                generalError = null
            )
        }
    }

    fun onCityChanged(value: String) {
        _uiState.update {
            it.copy(
                city = value.take(OnboardingValidator.MAX_CITY_LENGTH),
                cityError = null,
                generalError = null
            )
        }
    }

    fun processAndStageProfilePhoto(appContext: Context, uri: Uri) {
        if (activePhotoJob?.isActive == true || _uiState.value.isSavingPhoto) return
        val safeContext = appContext.applicationContext ?: appContext
        activePhotoJob = viewModelScope.launch {
            _uiState.update { it.copy(isSavingPhoto = true, photoError = null) }
            try {
                val result = Base64ImageHelper.processProfileImage(safeContext, uri)
                result.fold(
                    onSuccess = { encoded -> onEncodedPhotoReady(encoded) },
                    onFailure = { err ->
                        onPhotoSaveFailed(
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: "Could not process that image. Please try another JPEG, PNG, or WebP photo."
                        )
                    }
                )
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isSavingPhoto = false) }
                throw e
            } finally {
                activePhotoJob = null
                _uiState.update { it.copy(isSavingPhoto = false) }
            }
        }
    }

    fun onPhotoSaveStarted() {
        _uiState.update { it.copy(isSavingPhoto = true, photoError = null) }
    }

    fun onEncodedPhotoReady(encoded: EncodedImage, localPreviewUri: String? = null) {
        val decoded = Base64ImageHelper.decodeBase64ToBitmap(
            encoded.imageBase64,
            Base64ImageHelper.PROFILE_MAX_BYTES
        )
        _uiState.update {
            it.copy(
                photoUrl = localPreviewUri ?: it.photoUrl,
                previewBitmap = decoded,
                pendingEncodedImage = encoded,
                encodedPhotoSummary = "${encoded.width}×${encoded.height} • ${Base64ImageHelper.formatKb(encoded.byteSize)}",
                isCustomLocalPhoto = true,
                isSavingPhoto = false,
                photoError = null
            )
        }
    }

    fun onRemoveCustomPhoto() {
        _uiState.update {
            it.copy(
                photoUrl = null,
                previewBitmap = null,
                pendingEncodedImage = null,
                encodedPhotoSummary = null,
                isCustomLocalPhoto = false,
                photoError = null
            )
        }
    }

    fun onPhotoSaveFailed(message: String) {
        _uiState.update {
            it.copy(
                isSavingPhoto = false,
                photoError = message
            )
        }
    }

    fun onUseGooglePhoto() {
        _uiState.update {
            it.copy(
                photoUrl = googlePhotoUrl,
                previewBitmap = null,
                pendingEncodedImage = null,
                encodedPhotoSummary = null,
                isCustomLocalPhoto = false,
                photoError = null
            )
        }
    }

    fun onBioChanged(value: String) {
        val trimmed = value.take(OnboardingValidator.MAX_BIO_LENGTH)
        _uiState.update {
            it.copy(
                bio = trimmed,
                bioError = OnboardingValidator.validateBio(trimmed).error,
                generalError = null
            )
        }
    }

    fun onGenderSelected(gender: String) {
        _uiState.update {
            it.copy(
                selectedGender = if (it.selectedGender == gender) null else gender,
                generalError = null
            )
        }
    }

    fun onInterestToggled(interest: String) {
        _uiState.update { state ->
            val updated = state.selectedInterests.toMutableSet()
            if (!updated.remove(interest) && updated.size < OnboardingValidator.MAX_INTERESTS) {
                updated.add(interest)
            }
            state.copy(selectedInterests = updated, generalError = null)
        }
    }

    fun dismissGeneralError() {
        _uiState.update { it.copy(generalError = null) }
    }

    fun onBackClicked(onExitToWelcome: () -> Unit) {
        when (_uiState.value.currentStep) {
            OnboardingStep.IDENTITY -> onExitToWelcome()
            OnboardingStep.ABOUT -> _uiState.update { it.copy(currentStep = OnboardingStep.IDENTITY, generalError = null) }
            OnboardingStep.PERSONALIZE -> _uiState.update { it.copy(currentStep = OnboardingStep.ABOUT, generalError = null) }
        }
    }

    fun onContinueClicked(onCompleted: (UserAccount) -> Unit) {
        val state = _uiState.value
        if (state.isSubmitting || state.isCheckingOnNext || state.isSavingPhoto) return

        when (state.currentStep) {
            OnboardingStep.IDENTITY -> advanceFromIdentity()
            OnboardingStep.ABOUT -> advanceFromAbout()
            OnboardingStep.PERSONALIZE -> submitProfile(onCompleted)
        }
    }

    private fun advanceFromIdentity() {
        val state = _uiState.value
        val nameCheck = OnboardingValidator.validateFullName(state.fullName)
        val userCheck = OnboardingValidator.validateUsername(state.username)
        val normalized = OnboardingValidator.normalizeUsername(state.username)

        if (!nameCheck.isValid || !userCheck.isValid) {
            _uiState.update {
                it.copy(
                    fullNameError = nameCheck.error,
                    usernameError = userCheck.error
                )
            }
            return
        }

        if (state.usernameAvailability is UsernameAvailabilityState.Taken) {
            _uiState.update { it.copy(usernameError = "That username is already taken.") }
            return
        }

        if (state.usernameAvailability is UsernameAvailabilityState.Available) {
            _uiState.update { it.copy(currentStep = OnboardingStep.ABOUT, generalError = null) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isCheckingOnNext = true, generalError = null, usernameError = null) }
            val result = userRepository.isUsernameAvailable(normalized, user.uid)
            result.fold(
                onSuccess = { available ->
                    if (available) {
                        _uiState.update {
                            it.copy(
                                isCheckingOnNext = false,
                                usernameAvailability = UsernameAvailabilityState.Available,
                                currentStep = OnboardingStep.ABOUT
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                isCheckingOnNext = false,
                                usernameAvailability = UsernameAvailabilityState.Taken,
                                usernameError = "That username is already taken."
                            )
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isCheckingOnNext = false,
                            generalError = friendlyFirestoreErrorMessage(
                                err,
                                "Couldn't check username availability. Please try again."
                            )
                        )
                    }
                }
            )
        }
    }

    private fun advanceFromAbout() {
        val state = _uiState.value
        val dobCheck = OnboardingValidator.validateDateOfBirth(state.dateOfBirthIso)
        val cityCheck = OnboardingValidator.validateCity(state.city)
        if (!dobCheck.isValid || !cityCheck.isValid) {
            _uiState.update {
                it.copy(
                    dobError = dobCheck.error,
                    cityError = cityCheck.error
                )
            }
            return
        }
        _uiState.update { it.copy(currentStep = OnboardingStep.PERSONALIZE, generalError = null) }
    }

    private fun submitProfile(onCompleted: (UserAccount) -> Unit) {
        val state = _uiState.value
        val nameCheck = OnboardingValidator.validateFullName(state.fullName)
        val userCheck = OnboardingValidator.validateUsername(state.username)
        val dobCheck = OnboardingValidator.validateDateOfBirth(state.dateOfBirthIso)
        val cityCheck = OnboardingValidator.validateCity(state.city)
        val bioCheck = OnboardingValidator.validateBio(state.bio)

        if (!nameCheck.isValid || !userCheck.isValid) {
            _uiState.update {
                it.copy(
                    currentStep = OnboardingStep.IDENTITY,
                    fullNameError = nameCheck.error,
                    usernameError = userCheck.error
                )
            }
            return
        }
        if (!dobCheck.isValid || !cityCheck.isValid) {
            _uiState.update {
                it.copy(
                    currentStep = OnboardingStep.ABOUT,
                    dobError = dobCheck.error,
                    cityError = cityCheck.error
                )
            }
            return
        }
        if (!bioCheck.isValid) {
            _uiState.update { it.copy(bioError = bioCheck.error) }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSubmitting = true, generalError = null) }
            try {
                val result = userRepository.completeOnboardingProfile(
                    user = user,
                    fullName = state.fullName,
                    username = OnboardingValidator.normalizeUsername(state.username),
                    dateOfBirth = state.dateOfBirthIso,
                    city = state.city,
                    // Never leak file:// paths into publicProfiles; keep only remote HTTPS URLs here
                    photoUrl = state.photoUrl?.takeIf { it.startsWith("https://") },
                    bio = state.bio,
                    gender = state.selectedGender,
                    interests = state.selectedInterests.toList()
                )
                result.fold(
                    onSuccess = { saved ->
                        // Upload compressed Base64 profile photo separately to profileImages/{uid}
                        val encoded = state.pendingEncodedImage
                        if (encoded != null) {
                            val imgResult = userRepository.saveProfileImage(user.uid, encoded)
                            if (imgResult.isFailure) {
                                _uiState.update {
                                    it.copy(
                                        isSubmitting = false,
                                        generalError = imgResult.exceptionOrNull()?.let { err ->
                                            friendlyFirestoreErrorMessage(
                                                err,
                                                "Your profile was saved, but your photo couldn't be uploaded. Tap Finish to retry or remove the photo to continue."
                                            )
                                        } ?: "Your profile was saved, but your photo couldn't be uploaded. Tap Finish to retry or remove the photo to continue."
                                    )
                                }
                                return@fold
                            }
                        }
                        _uiState.update { it.copy(isSubmitting = false) }
                        onCompleted(saved)
                    },
                    onFailure = { err ->
                        if (err is UsernameTakenException) {
                            _uiState.update {
                                it.copy(
                                    isSubmitting = false,
                                    currentStep = OnboardingStep.IDENTITY,
                                    usernameAvailability = UsernameAvailabilityState.Taken,
                                    usernameError = "That username was just claimed. Please choose another."
                                )
                            }
                        } else {
                            _uiState.update {
                                it.copy(
                                    isSubmitting = false,
                                    generalError = friendlyFirestoreErrorMessage(
                                        err,
                                        "Unable to save your profile right now. Please try again."
                                    )
                                )
                            }
                        }
                    }
                )
            } catch (e: CancellationException) {
                throw e
            }
        }
    }
}
