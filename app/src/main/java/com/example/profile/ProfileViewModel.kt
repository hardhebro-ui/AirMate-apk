package com.example.profile

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SaathSampleData
import com.example.models.EventMemory
import com.example.models.SocialEvent
import com.example.models.UserAccount
import com.example.models.UserAvailability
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
    VIDEOS("Videos"),
    EVENTS("Events"),
    MEMORIES("Memories")
}

data class ProfileUiState(
    val account: UserAccount? = null,
    val availability: UserAvailability? = null,
    val selectedTab: ProfileTab = ProfileTab.POSTS,
    val sampleMemories: List<EventMemory> = SaathSampleData.sampleMemories,
    val sampleEvents: List<SocialEvent> = SaathSampleData.sampleEvents.take(3)
)

class ProfileViewModel(
    private val userRepository: UserRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(ProfileTab.POSTS)
    private val _account = MutableStateFlow<UserAccount?>(null)
    private val _availability = MutableStateFlow<UserAvailability?>(null)

    val uiState: StateFlow<ProfileUiState> = combine(
        _account,
        _availability,
        _selectedTab
    ) { account, avail, tab ->
        ProfileUiState(
            account = account,
            availability = avail,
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
