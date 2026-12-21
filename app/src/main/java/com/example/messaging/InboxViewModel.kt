package com.example.messaging

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.data.SaathSampleData
import com.example.models.AppNotification
import com.example.models.Conversation
import com.example.models.EventInvitation
import com.example.models.Friendship
import com.example.models.MeetingRequest
import com.example.repositories.DiscoveryRepository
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
    val currentUserId: String = "",
    val selectedSection: InboxSection = InboxSection.CHATS,
    val conversations: List<Conversation> = emptyList(),
    val meetingRequests: List<MeetingRequest> = emptyList(),
    val eventInvitations: List<EventInvitation> = emptyList(),
    val friendRequests: List<Friendship> = emptyList(),
    val notifications: List<AppNotification> = emptyList(),
    val isSampleConversations: Boolean = false,
    val isSampleMeetings: Boolean = false,
    val isSampleFriends: Boolean = false,
    val isSampleNotifications: Boolean = false,
    val unreadCount: Int = 0,
    val pendingInvitationsCount: Int = 0,
    val busyMeetingId: String? = null,
    val busyInvitationId: String? = null,
    val statusMessage: String? = null
) {
    val activeSectionIsSample: Boolean
        get() = when (selectedSection) {
            InboxSection.CHATS -> isSampleConversations
            InboxSection.MEETUPS -> isSampleMeetings && eventInvitations.isEmpty()
            InboxSection.FRIENDS -> isSampleFriends
            InboxSection.NOTIFICATIONS -> isSampleNotifications
        }
}

private data class StreamStatus(
    val loaded: Boolean = false,
    val failed: Boolean = false
)

class InboxViewModel(
    private val inboxRepository: InboxRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _selected = MutableStateFlow(InboxSection.CHATS)
    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val _meetings = MutableStateFlow<List<MeetingRequest>>(emptyList())
    private val _invitations = MutableStateFlow<List<EventInvitation>>(emptyList())
    private val _friends = MutableStateFlow<List<Friendship>>(emptyList())
    private val _notifications = MutableStateFlow<List<AppNotification>>(emptyList())

    private val _convStatus = MutableStateFlow(StreamStatus())
    private val _meetStatus = MutableStateFlow(StreamStatus())
    private val _friendStatus = MutableStateFlow(StreamStatus())
    private val _notifStatus = MutableStateFlow(StreamStatus())

    private val _busyMeetingId = MutableStateFlow<String?>(null)
    private val _busyInvitationId = MutableStateFlow<String?>(null)
    private val _statusMessage = MutableStateFlow<String?>(null)

    private val _statuses = combine(
        _convStatus,
        _meetStatus,
        _friendStatus,
        _notifStatus
    ) { conv, meet, fr, notif ->
        listOf(conv, meet, fr, notif)
    }

    private val _data = combine(
        _conversations,
        _meetings,
        _invitations,
        _friends,
        _notifications
    ) { convs, meets, invs, friends, notifs ->
        InboxDataBundle(convs, meets, invs, friends, notifs)
    }

    private val _busy = combine(_busyMeetingId, _busyInvitationId) { busyMeet, busyInv ->
        busyMeet to busyInv
    }

    val uiState: StateFlow<InboxUiState> = combine(
        _selected,
        _data,
        _statuses,
        _busy,
        _statusMessage
    ) { section, data, statuses, busyPair, message ->
        val (convs, meets, invs, friends, notifs) = data
        val (busyMeetId, busyInvId) = busyPair
        val convSt = statuses[0]
        val meetSt = statuses[1]
        val friendSt = statuses[2]
        val notifSt = statuses[3]

        val useSampleConvs = convs.isEmpty() && (convSt.loaded || convSt.failed)
        val useSampleMeets = meets.isEmpty() && invs.isEmpty() && (meetSt.loaded || meetSt.failed)
        val useSampleFriends = friends.isEmpty() && (friendSt.loaded || friendSt.failed)
        val useSampleNotifs = notifs.isEmpty() && (notifSt.loaded || notifSt.failed)

        InboxUiState(
            currentUserId = currentUserId,
            selectedSection = section,
            conversations = if (convs.isNotEmpty()) convs else if (useSampleConvs) SaathSampleData.sampleConversations else emptyList(),
            meetingRequests = if (meets.isNotEmpty()) meets else if (useSampleMeets) SaathSampleData.sampleMeetingRequests else emptyList(),
            eventInvitations = invs,
            friendRequests = if (friends.isNotEmpty()) friends else if (useSampleFriends) SaathSampleData.sampleFriendRequests else emptyList(),
            notifications = if (notifs.isNotEmpty()) notifs else if (useSampleNotifs) SaathSampleData.sampleNotifications else emptyList(),
            isSampleConversations = useSampleConvs && SaathSampleData.sampleConversations.isNotEmpty(),
            isSampleMeetings = useSampleMeets && SaathSampleData.sampleMeetingRequests.isNotEmpty(),
            isSampleFriends = useSampleFriends && SaathSampleData.sampleFriendRequests.isNotEmpty(),
            isSampleNotifications = useSampleNotifs && SaathSampleData.sampleNotifications.isNotEmpty(),
            // Never include demo unread notifications in the real badge count
            unreadCount = notifs.count { !it.read },
            pendingInvitationsCount = invs.count { it.status == "PENDING" },
            busyMeetingId = busyMeetId,
            busyInvitationId = busyInvId,
            statusMessage = message
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = InboxUiState(currentUserId = currentUserId)
    )

    init {
        observeInbox()
    }

    private fun observeInbox() {
        viewModelScope.launch {
            inboxRepository.observeConversations(currentUserId)
                .catch {
                    swallowOrRethrow("conversations", it)
                    _convStatus.value = StreamStatus(loaded = false, failed = true)
                }
                .collect {
                    _conversations.value = it
                    _convStatus.value = StreamStatus(loaded = true, failed = false)
                }
        }
        viewModelScope.launch {
            inboxRepository.observeMeetingRequests(currentUserId)
                .catch {
                    swallowOrRethrow("meetings", it)
                    _meetStatus.value = StreamStatus(loaded = false, failed = true)
                }
                .collect {
                    _meetings.value = it
                    _meetStatus.value = StreamStatus(loaded = true, failed = false)
                }
        }
        viewModelScope.launch {
            discoveryRepository.observeMyInvitations(currentUserId)
                .catch {
                    swallowOrRethrow("eventInvitations", it)
                }
                .collect {
                    _invitations.value = it
                }
        }
        viewModelScope.launch {
            inboxRepository.observeFriendships(currentUserId)
                .catch {
                    swallowOrRethrow("friendships", it)
                    _friendStatus.value = StreamStatus(loaded = false, failed = true)
                }
                .collect {
                    _friends.value = it
                    _friendStatus.value = StreamStatus(loaded = true, failed = false)
                }
        }
        viewModelScope.launch {
            inboxRepository.observeNotifications(currentUserId)
                .catch {
                    swallowOrRethrow("notifications", it)
                    _notifStatus.value = StreamStatus(loaded = false, failed = true)
                }
                .collect {
                    _notifications.value = it
                    _notifStatus.value = StreamStatus(loaded = true, failed = false)
                }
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

    fun respondToEventInvitation(invitation: EventInvitation, accept: Boolean) {
        if (invitation.eventId.isBlank()) return
        if (invitation.inviteeId != currentUserId || invitation.status != "PENDING") {
            _statusMessage.value = "Only the invited guest can respond to pending invitations."
            return
        }
        viewModelScope.launch {
            _busyInvitationId.value = invitation.id.ifBlank { invitation.eventId }
            val result = discoveryRepository.respondToEventInvitation(invitation.eventId, accept)
            _busyInvitationId.value = null
            _statusMessage.value = if (result.isSuccess) {
                if (accept) "Invitation accepted. You can now open the event and RSVP."
                else "Invitation declined."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not update invitation right now.")
                } ?: "Could not update invitation right now."
            }
        }
    }

    fun respondToMeeting(meeting: MeetingRequest, accept: Boolean) {
        if (meeting.sampleData || meeting.id.isBlank()) {
            _statusMessage.value = "Sample preview only — live meetup requests can be accepted or declined."
            return
        }
        if (meeting.hostId != currentUserId || meeting.status != "PENDING") {
            _statusMessage.value = "Only the recipient host can respond to pending requests."
            return
        }
        viewModelScope.launch {
            _busyMeetingId.value = meeting.id
            val result = inboxRepository.respondToMeetingRequest(meeting.id, accept)
            _busyMeetingId.value = null
            _statusMessage.value = if (result.isSuccess) {
                if (accept) "Meetup request accepted." else "Meetup request declined."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not update meetup request right now.")
                } ?: "Could not update meetup request right now."
            }
        }
    }

    fun cancelMeeting(meeting: MeetingRequest) {
        if (meeting.sampleData || meeting.id.isBlank()) {
            _statusMessage.value = "Sample preview only — live meetup requests can be cancelled."
            return
        }
        if (meeting.requesterId != currentUserId || meeting.status !in setOf("PENDING", "ACCEPTED")) {
            _statusMessage.value = "Only the sender can cancel this active request."
            return
        }
        viewModelScope.launch {
            _busyMeetingId.value = meeting.id
            val result = inboxRepository.cancelMeetingRequest(meeting.id)
            _busyMeetingId.value = null
            _statusMessage.value = if (result.isSuccess) {
                "Meetup request cancelled."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not cancel meetup request right now.")
                } ?: "Could not cancel meetup request right now."
            }
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }
}

private data class InboxDataBundle(
    val conversations: List<Conversation>,
    val meetings: List<MeetingRequest>,
    val invitations: List<EventInvitation>,
    val friendships: List<Friendship>,
    val notifications: List<AppNotification>
)
