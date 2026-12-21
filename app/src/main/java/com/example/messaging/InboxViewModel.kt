package com.example.messaging

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SaathSampleData
import com.example.models.AppNotification
import com.example.models.Conversation
import com.example.models.Friendship
import com.example.models.MeetingRequest
import com.example.repositories.InboxRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class InboxSection(val label: String) {
    CHATS("Chats"),
    MEETUPS("Meetups"),
    FRIENDS("Friends"),
    NOTIFICATIONS("Alerts")
}

data class InboxUiState(
    val selectedSection: InboxSection = InboxSection.CHATS,
    val conversations: List<Conversation> = SaathSampleData.sampleConversations,
    val meetingRequests: List<MeetingRequest> = SaathSampleData.sampleMeetingRequests,
    val friendRequests: List<Friendship> = SaathSampleData.sampleFriendRequests,
    val notifications: List<AppNotification> = SaathSampleData.sampleNotifications,
    val unreadCount: Int = 1,
    val showSamplePreviews: Boolean = true
)

class InboxViewModel(
    private val inboxRepository: InboxRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _selected = MutableStateFlow(InboxSection.CHATS)
    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val _meetings = MutableStateFlow<List<MeetingRequest>>(emptyList())
    private val _friends = MutableStateFlow<List<Friendship>>(emptyList())
    private val _notifications = MutableStateFlow<List<AppNotification>>(emptyList())
    private val _showSamples = MutableStateFlow(true)

    val uiState: StateFlow<InboxUiState> = combine(
        _selected,
        _conversations,
        _meetings,
        _friends,
        _notifications
    ) { section, convs, meets, friends, notifs ->
        val showSamples = _showSamples.value
        val mergedNotifs = if (showSamples) notifs + SaathSampleData.sampleNotifications else notifs
        InboxUiState(
            selectedSection = section,
            conversations = if (showSamples) convs + SaathSampleData.sampleConversations else convs,
            meetingRequests = if (showSamples) meets + SaathSampleData.sampleMeetingRequests else meets,
            friendRequests = if (showSamples) friends + SaathSampleData.sampleFriendRequests else friends,
            notifications = mergedNotifs,
            unreadCount = mergedNotifs.count { !it.read },
            showSamplePreviews = showSamples
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = InboxUiState()
    )

    init {
        observeInbox()
    }

    private fun observeInbox() {
        viewModelScope.launch {
            inboxRepository.observeConversations(currentUserId)
                .catch { swallowOrRethrow("conversations", it) }
                .collect { _conversations.value = it }
        }
        viewModelScope.launch {
            inboxRepository.observeMeetingRequests(currentUserId)
                .catch { swallowOrRethrow("meetings", it) }
                .collect { _meetings.value = it }
        }
        viewModelScope.launch {
            inboxRepository.observeFriendships(currentUserId)
                .catch { swallowOrRethrow("friendships", it) }
                .collect { _friends.value = it }
        }
        viewModelScope.launch {
            inboxRepository.observeNotifications(currentUserId)
                .catch { swallowOrRethrow("notifications", it) }
                .collect { _notifications.value = it }
        }
    }

    private fun swallowOrRethrow(name: String, error: Throwable) {
        val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        if (fs == null && error is CancellationException) throw error
        Log.w("InboxVM", "Stream error on $name", fs ?: error)
    }

    fun selectSection(section: InboxSection) {
        _selected.value = section
    }

    fun markRead(notification: AppNotification) {
        if (notification.sampleData || notification.read || notification.id.isBlank()) return
        viewModelScope.launch {
            inboxRepository.markNotificationRead(notification.id)
        }
    }
}
