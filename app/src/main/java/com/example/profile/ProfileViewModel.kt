package com.example.profile

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.EncodedImage
import com.example.common.friendlyFirestoreErrorMessage
import com.example.data.SaathSampleData
import com.example.models.EventMemory
import com.example.models.SocialEvent
import com.example.models.UserAccount
import com.example.models.UserAvailability
import com.example.repositories.DiscoveryRepository
import com.example.repositories.UserRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ProfileTab(val label: String) {
    POSTS("Posts"),
    EVENTS("Events"),
    MEMORIES("Memories")
}

data class ProfileUiState(
    val account: UserAccount? = null,
    val availability: UserAvailability? = null,
    val profileBitmap: Bitmap? = null,
    val hostedEvents: List<SocialEvent> = emptyList(),
    val isUpdatingPhoto: Boolean = false,
    val photoStatusMessage: String? = null,
    val photoError: String? = null,
    val selectedTab: ProfileTab = ProfileTab.POSTS,
    val sampleMemories: List<EventMemory> = SaathSampleData.sampleMemories,
    val sampleEvents: List<SocialEvent> = SaathSampleData.sampleEvents.take(3)
)

class ProfileViewModel(
    private val userRepository: UserRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(ProfileTab.POSTS)
    private val _account = MutableStateFlow<UserAccount?>(null)
    private val _availability = MutableStateFlow<UserAvailability?>(null)
    private val _profileBitmap = MutableStateFlow<Bitmap?>(null)
    private val _hostedEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _isUpdatingPhoto = MutableStateFlow(false)
    private val _photoStatusMessage = MutableStateFlow<String?>(null)
    private val _photoError = MutableStateFlow<String?>(null)

    private val _photoState = combine(
        _profileBitmap,
        _isUpdatingPhoto,
        _photoStatusMessage,
        _photoError
    ) { bmp, updating, msg, err ->
        PhotoState(bmp, updating, msg, err)
    }

    val uiState: StateFlow<ProfileUiState> = combine(
        _account,
        _availability,
        _selectedTab,
        _hostedEvents,
        _photoState
    ) { account, avail, tab, hosted, photo ->
        ProfileUiState(
            account = account,
            availability = avail,
            profileBitmap = photo.bitmap,
            hostedEvents = hosted,
            isUpdatingPhoto = photo.isUpdating,
            photoStatusMessage = photo.statusMessage,
            photoError = photo.error,
            selectedTab = tab
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = ProfileUiState()
    )

    init {
        viewModelScope.launch {
            userRepository.observeUserAccount(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing account", fs ?: error)
                }
                .collect { _account.value = it }
        }
        viewModelScope.launch {
            userRepository.observeMyAvailability(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing availability", fs ?: error)
                }
                .collect { _availability.value = it }
        }
        viewModelScope.launch {
            discoveryRepository.observeMyHostedEvents(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing hosted events", fs ?: error)
                }
                .collect { _hostedEvents.value = it }
        }
        loadProfileImage()
    }

    fun loadProfileImage(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val result = userRepository.getProfileImageBitmap(currentUserId, forceRefresh)
            result.onSuccess { bmp -> _profileBitmap.value = bmp }
        }
    }

    fun uploadProfileImage(encoded: EncodedImage) {
        viewModelScope.launch {
            _isUpdatingPhoto.value = true
            _photoError.value = null
            val result = userRepository.saveProfileImage(currentUserId, encoded)
            _isUpdatingPhoto.value = false
            result.fold(
                onSuccess = { bmp ->
                    _profileBitmap.value = bmp
                    _photoStatusMessage.value = "Profile photo updated."
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not upload profile photo."
                    )
                }
            )
        }
    }

    fun setPhotoError(message: String) {
        _photoError.value = message
    }

    fun deleteProfileImage() {
        viewModelScope.launch {
            _isUpdatingPhoto.value = true
            _photoError.value = null
            val result = userRepository.deleteProfileImage(currentUserId)
            _isUpdatingPhoto.value = false
            result.fold(
                onSuccess = {
                    _profileBitmap.value = null
                    _photoStatusMessage.value = "Profile photo removed."
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not remove profile photo."
                    )
                }
            )
        }
    }

    fun clearPhotoMessages() {
        _photoStatusMessage.value = null
        _photoError.value = null
    }

    fun selectTab(tab: ProfileTab) {
        _selectedTab.value = tab
    }

    fun toggleAvailability(displayName: String, photoUrl: String?, optedIn: Boolean, centerLat: Double, centerLng: Double) {
        viewModelScope.launch {
            val current = _availability.value
            userRepository.updateAvailability(
                displayName = displayName,
                photoUrl = photoUrl,
                optedIn = optedIn,
                areaLabel = current?.areaLabel?.ifBlank { "Approx. neighborhood" } ?: "Approx. neighborhood",
                coarseLat = centerLat,
                coarseLng = centerLng,
                mood = current?.mood?.ifBlank { "Coffee" } ?: "Coffee",
                note = current?.note?.ifBlank { "Open to connecting nearby." } ?: "Open to connecting nearby."
            )
        }
    }
}

private data class PhotoState(
    val bitmap: Bitmap?,
    val isUpdating: Boolean,
    val statusMessage: String?,
    val error: String?
)
