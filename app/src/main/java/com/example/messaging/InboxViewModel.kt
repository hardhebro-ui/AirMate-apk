package com.example.messaging

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.domain.MeetingStatus
import com.example.models.AppNotification
import com.example.models.BlockedUser
import com.example.models.Conversation
import com.example.models.EventInvitation
import com.example.models.Friendship
import com.example.models.MeetingRequest
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.example.repositories.UserRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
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
    val blockedUsers: List<BlockedUser> = emptyList(),
    val nowMillis: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val pendingInvitationsCount: Int = 0,
    val busyMeetingId: String? = null,
    val busyInvitationId: String? = null,
    val statusMessage: String? = null,
    val loadError: String? = null
) {
    val activeMeetings: List<MeetingRequest>
        get() = meetingRequests
            .filter { MeetingStatus.fromRaw(it.status).isActive }
            .sortedByDescending { it.updatedAt?.toDate()?.time ?: it.createdAt?.toDate()?.time ?: 0L }

    val pastMeetings: List<MeetingRequest>
        get() = meetingRequests
            .filter { MeetingStatus.fromRaw(it.status).isTerminal }
            .sortedByDescending { it.updatedAt?.toDate()?.time ?: it.createdAt?.toDate()?.time ?: 0L }

    val verifiedFriendships: List<Friendship>
        get() = friendRequests
            .filter { it.status == "VERIFIED" }
            .sortedByDescending { it.verifiedAt?.toDate()?.time ?: it.createdAt?.toDate()?.time ?: 0L }
}

class InboxViewModel(
    private val inboxRepository: InboxRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val userRepository: UserRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _selected = MutableStateFlow(InboxSection.CHATS)
    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    private val _meetings = MutableStateFlow<List<MeetingRequest>>(emptyList())
    private val _invitations = MutableStateFlow<List<EventInvitation>>(emptyList())
    private val _friends = MutableStateFlow<List<Friendship>>(emptyList())
    private val _notifications = MutableStateFlow<List<AppNotification>>(emptyList())
    private val _blockedUsers = MutableStateFlow<List<BlockedUser>>(emptyList())
    private val _nowMillis = MutableStateFlow(System.currentTimeMillis())

    private val _busyMeetingId = MutableStateFlow<String?>(null)
    private val _busyInvitationId = MutableStateFlow<String?>(null)
    private val _statusMessage = MutableStateFlow<String?>(null)
    private val _loadError = MutableStateFlow<String?>(null)

    private val _data = combine(
        _conversations,
        _meetings,
        _invitations,
        _friends,
        _notifications
    ) { convs, meets, invs, friends, notifs ->
        InboxDataBundle(convs, meets, invs, friends, notifs)
    }

    private val _meta = combine(
        _blockedUsers,
        _nowMillis,
        _busyMeetingId,
        _busyInvitationId,
        _statusMessage
    ) { blocked, now, busyMeet, busyInv, msg ->
        InboxMetaBundle(blocked, now, busyMeet, busyInv, msg)
    }

    val uiState: StateFlow<InboxUiState> = combine(
        _selected,
        _data,
        _meta,
        _loadError
    ) { section, data, meta, error ->
        val blockedIds = meta.blockedUsers
            .map { it.blockedUserId.ifBlank { it.id } }
            .filter { it.isNotBlank() }
            .toSet()

        val visibleMeetings = data.meetings.filter { m ->
            val otherUid = if (m.requesterId == currentUserId) m.hostId else m.requesterId
            otherUid !in blockedIds
        }
        val visibleInvitations = data.invitations.filter { it.hostId !in blockedIds }
        val visibleFriends = data.friendships.filter { f ->
            val otherUid = if (f.requesterId == currentUserId) f.recipientId else f.requesterId
            otherUid !in blockedIds
        }
        val visibleConversations = data.conversations.filter { c ->
            c.participantUids.none { it != currentUserId && it in blockedIds }
        }

        InboxUiState(
            currentUserId = currentUserId,
            selectedSection = section,
            conversations = visibleConversations,
            meetingRequests = visibleMeetings,
            eventInvitations = visibleInvitations,
            friendRequests = visibleFriends,
            notifications = data.notifications,
            blockedUsers = meta.blockedUsers,
            nowMillis = meta.nowMillis,
            unreadCount = data.notifications.count { !it.read },
            pendingInvitationsCount = visibleInvitations.count { it.status == "PENDING" },
            busyMeetingId = meta.busyMeetingId,
            busyInvitationId = meta.busyInvitationId,
            statusMessage = meta.statusMessage,
            loadError = error
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = InboxUiState(currentUserId = currentUserId)
    )

    init {
        observeInbox()
        startExpiryTicker()
    }

    private fun startExpiryTicker() {
        viewModelScope.launch {
            while (isActive) {
                delay(60_000L)
                _nowMillis.value = System.currentTimeMillis()
            }
        }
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
            discoveryRepository.observeMyInvitations(currentUserId)
                .catch { swallowOrRethrow("eventInvitations", it) }
                .collect { _invitations.value = it }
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
        viewModelScope.launch {
            userRepository.observeBlockedUsers(currentUserId)
                .catch { swallowOrRethrow("blockedUsers", it) }
                .collect { _blockedUsers.value = it }
        }
    }

    private fun swallowOrRethrow(name: String, error: Throwable) {
        val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        if (fs == null && error is CancellationException) throw error
        Log.w("InboxVM", "Stream error on $name", fs ?: error)
        _loadError.value = "Some inbox items could not be loaded right now."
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
        if (_busyInvitationId.value != null) return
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
        if (meeting.id.isBlank()) return
        if (meeting.hostId != currentUserId || meeting.status != MeetingStatus.PENDING.name) {
            _statusMessage.value = "Only the recipient host can respond to pending requests."
            return
        }
        if (_busyMeetingId.value != null) return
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

    fun startMeeting(meeting: MeetingRequest) {
        if (meeting.id.isBlank() || _busyMeetingId.value != null) return
        viewModelScope.launch {
            _busyMeetingId.value = meeting.id
            val result = inboxRepository.startMeeting(meeting.id)
            _busyMeetingId.value = null
            _statusMessage.value = if (result.isSuccess) {
                "Meetup marked in progress. Both participants can confirm completion after meeting."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not start meetup.")
                } ?: "Could not start meetup."
            }
        }
    }

    fun confirmMeetingCompletion(meeting: MeetingRequest) {
        if (meeting.id.isBlank() || _busyMeetingId.value != null) return
        viewModelScope.launch {
            _busyMeetingId.value = meeting.id
            val result = inboxRepository.confirmMeetingCompletion(
                meetingId = meeting.id,
                fallbackRequesterName = meeting.requesterName,
                fallbackHostName = meeting.hostName
            )
            _busyMeetingId.value = null
            _statusMessage.value = result.fold(
                onSuccess = { completed ->
                    if (completed) "Meetup completed! Verified friendship unlocked."
                    else "Your completion is confirmed. Waiting for the other participant."
                },
                onFailure = { err ->
                    friendlyFirestoreErrorMessage(err, "Could not confirm completion right now.")
                }
            )
        }
    }

    fun expireMeeting(meeting: MeetingRequest) {
        if (meeting.id.isBlank() || _busyMeetingId.value != null) return
        viewModelScope.launch {
            _busyMeetingId.value = meeting.id
            val result = inboxRepository.expireMeeting(meeting.id)
            _busyMeetingId.value = null
            _statusMessage.value = if (result.isSuccess) {
                "Meetup marked as expired."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not mark meetup expired.")
                } ?: "Could not mark meetup expired."
            }
        }
    }

    fun cancelMeeting(meeting: MeetingRequest) {
        if (meeting.id.isBlank()) return
        val status = MeetingStatus.fromRaw(meeting.status)
        if (status == MeetingStatus.PENDING && meeting.requesterId != currentUserId) {
            _statusMessage.value = "Only the requester can cancel a pending request."
            return
        }
        if (_busyMeetingId.value != null) return
        viewModelScope.launch {
            _busyMeetingId.value = meeting.id
            val result = inboxRepository.cancelMeetingRequest(meeting.id)
            _busyMeetingId.value = null
            _statusMessage.value = if (result.isSuccess) {
                "Meetup cancelled."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not cancel meetup right now.")
                } ?: "Could not cancel meetup right now."
            }
        }
    }

    fun openDirectConversation(
        otherUid: String,
        displayName: String,
        onReady: (Conversation, String) -> Unit
    ) {
        if (otherUid.isBlank() || otherUid == currentUserId) return
        val isBlocked = _blockedUsers.value.any { it.blockedUserId == otherUid || it.id == otherUid }
        if (isBlocked) {
            _statusMessage.value = "Unblock this user in Settings before starting a chat."
            return
        }
        val title = displayName.trim().ifBlank { "AirMate Member" }
        viewModelScope.launch {
            val res = inboxRepository.getOrCreateDirectConversation(otherUid, title)
            res.fold(
                onSuccess = { conv -> onReady(conv, title) },
                onFailure = { err ->
                    _statusMessage.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not open conversation right now."
                    )
                }
            )
        }
    }

    fun unblockUser(targetUid: String) {
        if (targetUid.isBlank()) return
        viewModelScope.launch {
            val result = userRepository.unblockUser(targetUid)
            _statusMessage.value = if (result.isSuccess) "User unblocked."
            else result.exceptionOrNull()?.let {
                friendlyFirestoreErrorMessage(it, "Could not unblock user.")
            } ?: "Could not unblock user."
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

private data class InboxMetaBundle(
    val blockedUsers: List<BlockedUser>,
    val nowMillis: Long,
    val busyMeetingId: String?,
    val busyInvitationId: String?,
    val statusMessage: String?
)
