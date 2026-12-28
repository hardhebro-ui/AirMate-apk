package com.example.messaging

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.models.ChatMessage
import com.example.models.Conversation
import com.example.repositories.InboxRepository
import com.example.repositories.UserRepository
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatUiState(
    val conversation: Conversation = Conversation(),
    val currentUserId: String = "",
    val counterpartName: String = "Chat",
    val counterpartUid: String? = null,
    val counterpartAvatar: Bitmap? = null,
    val messages: List<DisplayChatMessage> = emptyList(),
    val composerText: String = "",
    val isLoading: Boolean = true,
    val isLoadingOlder: Boolean = false,
    val hasMoreOlder: Boolean = false,
    val isBlocked: Boolean = false,
    val isSendingAny: Boolean = false,
    val isSafetyActionBusy: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * Per-conversation ViewModel that attaches a single bounded real-time listener only while
 * the chat screen is active, supports one-shot pagination for older history, and manages
 * idempotent optimistic send/retry states.
 */
class ChatViewModel(
    private val inboxRepository: InboxRepository,
    private val userRepository: UserRepository,
    private val currentUserId: String,
    initialConversation: Conversation,
    displayTitle: String
) : ViewModel() {

    private val conversationId = initialConversation.id
    private val counterpartUid = ChatLogic.counterpartUid(initialConversation.participantUids, currentUserId)

    private val _uiState = MutableStateFlow(
        ChatUiState(
            conversation = initialConversation,
            currentUserId = currentUserId,
            counterpartName = displayTitle.ifBlank { initialConversation.title.ifBlank { "AirMate Chat" } },
            counterpartUid = counterpartUid,
            isLoading = true
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var remoteLatest: List<ChatMessage> = emptyList()
    private var remoteOlder: List<ChatMessage> = emptyList()
    private var pendingMessages: List<PendingChatMessage> = emptyList()
    private var oldestSnapshot: DocumentSnapshot? = null
    private var messagesJob: Job? = null
    private var blockedJob: Job? = null
    private val inFlightIds = mutableSetOf<String>()

    init {
        if (conversationId.isBlank()) {
            _uiState.update { it.copy(isLoading = false, errorMessage = "Conversation is unavailable.") }
        }
        loadCounterpartProfile()
    }

    /**
     * Attaches the bounded real-time message and block-status listeners while the chat UI is visible.
     * Idempotent so re-entering composition never creates duplicate listeners.
     */
    fun attachListeners() {
        if (conversationId.isNotBlank() && messagesJob?.isActive != true) {
            attachMessageListener()
        }
        if (counterpartUid != null && blockedJob?.isActive != true) {
            observeBlockStatus()
        }
    }

    /**
     * Immediately detaches active Firestore listeners when leaving the chat screen to avoid
     * background reads and stale listener accumulation.
     */
    fun detachListeners() {
        messagesJob?.cancel()
        messagesJob = null
        blockedJob?.cancel()
        blockedJob = null
    }

    private fun attachMessageListener() {
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            inboxRepository.observeLatestMessages(conversationId, ChatLogic.PAGE_SIZE)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ChatVM", "Message listener error for $conversationId", fs ?: error)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = friendlyFirestoreErrorMessage(
                                fs ?: error,
                                "Unable to load messages right now. Check your connection."
                            )
                        )
                    }
                }
                .collect { page ->
                    remoteLatest = page.messages
                    if (remoteOlder.isEmpty()) {
                        oldestSnapshot = page.oldestSnapshot
                    }
                    // Clear confirmed messages from pending queue
                    val confirmedIds = page.messages.map { it.id }.toSet()
                    pendingMessages = pendingMessages.filter { it.id !in confirmedIds }
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            hasMoreOlder = if (remoteOlder.isEmpty()) page.hasMore else it.hasMoreOlder,
                            messages = recomputeMessages(),
                            isSendingAny = inFlightIds.isNotEmpty()
                        )
                    }
                }
        }
    }

    private fun observeBlockStatus() {
        val other = counterpartUid ?: return
        blockedJob?.cancel()
        blockedJob = viewModelScope.launch {
            userRepository.observeBlockedUsers(currentUserId)
                .catch { err -> Log.w("ChatVM", "Block status error", err) }
                .collect { blocked ->
                    val blockedByMe = blocked.any { it.blockedUserId == other || it.id == other }
                    _uiState.update { it.copy(isBlocked = blockedByMe) }
                }
        }
    }

    private fun loadCounterpartProfile() {
        val other = counterpartUid ?: return
        viewModelScope.launch {
            userRepository.getPublicProfile(other).onSuccess { profile ->
                if (profile != null && profile.displayName.isNotBlank()) {
                    _uiState.update { it.copy(counterpartName = profile.displayName) }
                }
            }
            userRepository.getProfileImageBitmap(other).onSuccess { bmp ->
                if (bmp != null) {
                    _uiState.update { it.copy(counterpartAvatar = bmp) }
                }
            }
        }
    }

    private fun recomputeMessages(): List<DisplayChatMessage> =
        ChatLogic.mergeMessages(
            remote = remoteLatest,
            olderRemote = remoteOlder,
            pending = pendingMessages,
            currentUserId = currentUserId
        )

    fun onComposerTextChanged(value: String) {
        _uiState.update { it.copy(composerText = value.take(ChatLogic.MAX_MESSAGE_LENGTH + 50), errorMessage = null) }
    }

    fun sendMessage() {
        val state = _uiState.value
        if (state.isBlocked) {
            _uiState.update { it.copy(errorMessage = "Unblock this user in Settings before sending messages.") }
            return
        }
        val validationError = ChatLogic.validateMessageText(state.composerText)
        if (validationError != null) {
            _uiState.update { it.copy(errorMessage = validationError) }
            return
        }
        // Guard against rapid duplicate sends with identical text while one is already in flight
        val text = state.composerText.trim()
        if (state.isSendingAny && pendingMessages.any { it.status == MessageDeliveryStatus.SENDING && it.text == text }) {
            return
        }

        val clientId = ChatLogic.generateClientMessageId()
        val pending = PendingChatMessage(
            id = clientId,
            conversationId = conversationId,
            senderId = currentUserId,
            text = text,
            createdAtMillis = System.currentTimeMillis(),
            status = MessageDeliveryStatus.SENDING
        )
        pendingMessages = pendingMessages + pending
        _uiState.update {
            it.copy(
                composerText = "",
                errorMessage = null,
                messages = recomputeMessages()
            )
        }
        dispatchSend(pending)
    }

    fun retryMessage(messageId: String) {
        if (messageId in inFlightIds) return
        val existing = pendingMessages.firstOrNull { it.id == messageId } ?: return
        val updated = existing.copy(status = MessageDeliveryStatus.SENDING, errorMessage = null)
        pendingMessages = pendingMessages.map { if (it.id == messageId) updated else it }
        _uiState.update {
            it.copy(
                errorMessage = null,
                messages = recomputeMessages()
            )
        }
        dispatchSend(updated)
    }

    fun dismissFailedMessage(messageId: String) {
        pendingMessages = pendingMessages.filterNot { it.id == messageId && it.status == MessageDeliveryStatus.FAILED }
        _uiState.update { it.copy(messages = recomputeMessages()) }
    }

    private fun dispatchSend(pending: PendingChatMessage) {
        if (!inFlightIds.add(pending.id)) return
        _uiState.update { it.copy(isSendingAny = true) }

        viewModelScope.launch {
            val result = inboxRepository.sendMessage(
                conversationId = pending.conversationId,
                clientMessageId = pending.id,
                rawText = pending.text
            )
            inFlightIds.remove(pending.id)
            if (result.isSuccess) {
                // Keep in pending as SENT until snapshot listener returns server timestamp (prevents flicker)
                pendingMessages = pendingMessages.map {
                    if (it.id == pending.id) it.copy(status = MessageDeliveryStatus.SENT, errorMessage = null) else it
                }
                _uiState.update {
                    it.copy(
                        isSendingAny = inFlightIds.isNotEmpty(),
                        messages = recomputeMessages()
                    )
                }
            } else {
                val err = result.exceptionOrNull()
                val friendly = err?.let {
                    friendlyFirestoreErrorMessage(
                        it,
                        "Message could not be sent. Check connection or privacy restrictions."
                    )
                } ?: "Message could not be sent."
                pendingMessages = pendingMessages.map {
                    if (it.id == pending.id) it.copy(status = MessageDeliveryStatus.FAILED, errorMessage = friendly) else it
                }
                _uiState.update {
                    it.copy(
                        isSendingAny = inFlightIds.isNotEmpty(),
                        errorMessage = friendly,
                        messages = recomputeMessages()
                    )
                }
            }
        }
    }

    fun loadOlderMessages() {
        val state = _uiState.value
        val cursor = oldestSnapshot ?: return
        if (state.isLoadingOlder || !state.hasMoreOlder) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingOlder = true, errorMessage = null) }
            val result = inboxRepository.loadOlderMessages(conversationId, cursor, ChatLogic.PAGE_SIZE)
            result.fold(
                onSuccess = { page ->
                    val existingIds = (remoteOlder.map { it.id } + remoteLatest.map { it.id }).toSet()
                    val newOnes = page.messages.filter { it.id !in existingIds }
                    remoteOlder = remoteOlder + newOnes
                    if (page.oldestSnapshot != null) {
                        oldestSnapshot = page.oldestSnapshot
                    }
                    _uiState.update {
                        it.copy(
                            isLoadingOlder = false,
                            hasMoreOlder = page.hasMore && newOnes.isNotEmpty(),
                            messages = recomputeMessages()
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingOlder = false,
                            errorMessage = friendlyFirestoreErrorMessage(err, "Could not load earlier messages.")
                        )
                    }
                }
            )
        }
    }

    fun blockCounterpart() {
        val other = counterpartUid ?: return
        val state = _uiState.value
        if (state.isSafetyActionBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSafetyActionBusy = true, errorMessage = null) }
            val result = userRepository.blockUser(
                targetUid = other,
                displayName = state.counterpartName,
                reason = "Blocked from chat"
            )
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            isSafetyActionBusy = false,
                            isBlocked = true,
                            statusMessage = "User blocked. Manage blocked users in Settings."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSafetyActionBusy = false,
                            errorMessage = friendlyFirestoreErrorMessage(err, "Could not block this user.")
                        )
                    }
                }
            )
        }
    }

    fun reportCounterpart(reason: String) {
        val other = counterpartUid ?: return
        val state = _uiState.value
        if (state.isSafetyActionBusy) return
        val cleanReason = reason.trim().ifBlank { "Reported from chat" }.take(500)
        viewModelScope.launch {
            _uiState.update { it.copy(isSafetyActionBusy = true, errorMessage = null) }
            val result = inboxRepository.submitReport(
                targetType = "USER",
                targetId = other,
                reason = cleanReason
            )
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            isSafetyActionBusy = false,
                            statusMessage = "Report submitted. Thank you for helping keep AirMate safe."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isSafetyActionBusy = false,
                            errorMessage = friendlyFirestoreErrorMessage(err, "Could not submit report.")
                        )
                    }
                }
            )
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        detachListeners()
        super.onCleared()
    }
}
