package com.example.feed

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SaathSampleData
import com.example.models.SocialPost
import com.example.repositories.DiscoveryRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class FeedTab(val label: String) {
    FRIENDS("Friends"),
    EXPLORE("Explore Public")
}

data class FeedUiState(
    val selectedTab: FeedTab = FeedTab.EXPLORE,
    val explorePosts: List<SocialPost> = SaathSampleData.samplePublicPosts,
    val likedPostIds: Set<String> = emptySet(),
    val savedPostIds: Set<String> = emptySet(),
    val errorMessage: String? = null
)

class FeedViewModel(
    private val discoveryRepository: DiscoveryRepository
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(FeedTab.EXPLORE)
    private val _livePosts = MutableStateFlow<List<SocialPost>>(emptyList())
    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _savedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _error = MutableStateFlow<String?>(null)

    val uiState: StateFlow<FeedUiState> = combine(
        _selectedTab,
        _livePosts,
        _likedIds,
        _savedIds,
        _error
    ) { tab, live, liked, saved, err ->
        FeedUiState(
            selectedTab = tab,
            explorePosts = live + SaathSampleData.samplePublicPosts,
            likedPostIds = liked,
            savedPostIds = saved,
            errorMessage = err
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = FeedUiState()
    )

    init {
        viewModelScope.launch {
            discoveryRepository.observePublicPosts()
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    Log.w("FeedVM", "Failed observing public posts", firestoreError ?: error)
                    _error.value = "Showing sample posts while feed sync reconnects."
                }
                .collect { _livePosts.value = it }
        }
    }

    fun selectTab(tab: FeedTab) {
        _selectedTab.value = tab
    }

    fun toggleLike(postId: String) {
        val current = _likedIds.value
        _likedIds.value = if (postId in current) current - postId else current + postId
    }

    fun toggleSave(postId: String) {
        val current = _savedIds.value
        _savedIds.value = if (postId in current) current - postId else current + postId
    }

    fun dismissError() {
        _error.value = null
    }
}
