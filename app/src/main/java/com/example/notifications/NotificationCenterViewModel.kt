package com.example.notifications

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.models.AppNotification
import com.example.models.NotificationPreferences
import com.example.repositories.NotificationRepository
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotificationCenterUiState(
    val notifications: List<AppNotification> = emptyList(),
    val preferences: NotificationPreferences = NotificationPreferences(),
    val unreadCount: Int = 0,
    val isLoading: Boolean = true,
    val isLoadingOlder: Boolean = false,
    val hasMoreOlder: Boolean = false,
    val isMarkingAllRead: Boolean = false,
    val isSavingPreferences: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class NotificationCenterViewModel(
    private val notificationRepository: NotificationRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        NotificationCenterUiState(
            preferences = NotificationPreferences(userId = currentUserId),
            isLoading = true
        )
    )
    val uiState: StateFlow<NotificationCenterUiState> = _uiState.asStateFlow()

    private var remoteLatest: List<AppNotification> = emptyList()
    private var remoteOlder: List<AppNotification> = emptyList()
    private var oldestSnapshot: DocumentSnapshot? = null

    init {
        observeLatest()
        observePreferences()
    }

    private fun observeLatest() {
        viewModelScope.launch {
            notificationRepository.observeLatestNotifications(currentUserId, NotificationLogic.PAGE_SIZE)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("NotifCenterVM", "Notifications stream error", fs ?: error)
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = friendlyFirestoreErrorMessage(
                                fs ?: error,
                                "Unable to load notifications right now."
                            )
                        )
                    }
                }
                .collect { page ->
                    remoteLatest = page.notifications
                    if (remoteOlder.isEmpty()) {
                        oldestSnapshot = page.oldestSnapshot
                    }
                    val merged = mergeNotifications()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            notifications = merged,
                            unreadCount = merged.count { n -> !n.read },
                            hasMoreOlder = if (remoteOlder.isEmpty()) page.hasMore else it.hasMoreOlder
                        )
                    }
                }
        }
    }

    private fun observePreferences() {
        viewModelScope.launch {
            notificationRepository.observeNotificationPreferences(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("NotifCenterVM", "Preferences stream error", fs ?: error)
                }
                .collect { prefs ->
                    _uiState.update { it.copy(preferences = prefs.copy(userId = currentUserId)) }
                }
        }
    }

    private fun mergeNotifications(): List<AppNotification> {
        val byId = linkedMapOf<String, AppNotification>()
        remoteLatest.forEach { if (it.id.isNotBlank()) byId[it.id] = it }
        remoteOlder.forEach { if (it.id.isNotBlank() && it.id !in byId) byId[it.id] = it }
        return byId.values.sortedByDescending {
            it.createdAt?.toDate()?.time ?: 0L
        }
    }

    fun loadOlderNotifications() {
        val cursor = oldestSnapshot ?: return
        val state = _uiState.value
        if (state.isLoadingOlder || !state.hasMoreOlder) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingOlder = true, errorMessage = null) }
            notificationRepository.loadOlderNotifications(
                userId = currentUserId,
                afterSnapshot = cursor,
                pageSize = NotificationLogic.PAGE_SIZE
            ).fold(
                onSuccess = { page ->
                    val existingIds = (remoteLatest.map { it.id } + remoteOlder.map { it.id }).toSet()
                    val newOnes = page.notifications.filter { it.id !in existingIds }
                    remoteOlder = remoteOlder + newOnes
                    if (page.oldestSnapshot != null) {
                        oldestSnapshot = page.oldestSnapshot
                    }
                    val merged = mergeNotifications()
                    _uiState.update {
                        it.copy(
                            isLoadingOlder = false,
                            notifications = merged,
                            unreadCount = merged.count { n -> !n.read },
                            hasMoreOlder = page.hasMore && newOnes.isNotEmpty()
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingOlder = false,
                            errorMessage = friendlyFirestoreErrorMessage(err, "Could not load older notifications.")
                        )
                    }
                }
            )
        }
    }

    fun markRead(notificationId: String) {
        if (notificationId.isBlank()) return
        val target = _uiState.value.notifications.firstOrNull { it.id == notificationId }
        if (target != null && (target.read || target.sampleData)) return
        // Optimistic update
        remoteLatest = remoteLatest.map { if (it.id == notificationId) it.copy(read = true) else it }
        remoteOlder = remoteOlder.map { if (it.id == notificationId) it.copy(read = true) else it }
        val merged = mergeNotifications()
        _uiState.update { it.copy(notifications = merged, unreadCount = merged.count { n -> !n.read }) }
        viewModelScope.launch {
            notificationRepository.markNotificationRead(notificationId)
        }
    }

    fun markAllRead() {
        val state = _uiState.value
        if (state.isMarkingAllRead || state.unreadCount == 0) return
        viewModelScope.launch {
            _uiState.update { it.copy(isMarkingAllRead = true, errorMessage = null) }
            notificationRepository.markAllNotificationsRead(currentUserId).fold(
                onSuccess = { count ->
                    remoteLatest = remoteLatest.map { it.copy(read = true) }
                    remoteOlder = remoteOlder.map { it.copy(read = true) }
                    val merged = mergeNotifications()
                    _uiState.update {
                        it.copy(
                            isMarkingAllRead = false,
                            notifications = merged,
                            unreadCount = 0,
                            statusMessage = if (count > 0) "Marked $count alerts as read." else "All caught up."
                        )
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isMarkingAllRead = false,
                            errorMessage = friendlyFirestoreErrorMessage(err, "Could not mark all alerts read.")
                        )
                    }
                }
            )
        }
    }

    fun updatePreferences(transform: (NotificationPreferences) -> NotificationPreferences) {
        val previous = _uiState.value.preferences
        val updated = transform(previous).copy(userId = currentUserId, accountAndSafety = true)
        _uiState.update { it.copy(preferences = updated, isSavingPreferences = true, errorMessage = null) }
        viewModelScope.launch {
            notificationRepository.saveNotificationPreferences(currentUserId, updated).fold(
                onSuccess = {
                    _uiState.update { it.copy(isSavingPreferences = false) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            preferences = previous,
                            isSavingPreferences = false,
                            errorMessage = friendlyFirestoreErrorMessage(err, "Could not save notification preferences.")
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
}
