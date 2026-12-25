package com.example.notifications

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.common.logSafeFirestoreDiagnostic
import com.example.models.AppNotification
import com.example.models.NotificationPreferences
import com.example.repositories.NotificationDataSource
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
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
    val alertsErrorMessage: String? = null,
    val markAllReadErrorMessage: String? = null,
    val paginationErrorMessage: String? = null,
    val preferencesErrorMessage: String? = null
)

class NotificationCenterViewModel(
    private val notificationRepository: NotificationDataSource,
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

    private var authObserverJob: Job? = null
    private var latestListenerJob: Job? = null
    private var preferencesListenerJob: Job? = null
    private var activeListenerUid: String? = null
    private var isDisposedByHost: Boolean = false

    init {
        startAuthObserver()
    }

    private fun startAuthObserver() {
        authObserverJob?.cancel()
        authObserverJob = viewModelScope.launch {
            notificationRepository.observeAuthUserId()
                .distinctUntilChanged()
                .collect { authUid ->
                    if (authUid == null || authUid != currentUserId) {
                        cancelListenersInternal(clearCachedData = true, clearErrors = true)
                        _uiState.update { it.copy(isLoading = false) }
                    } else if (!isDisposedByHost) {
                        ensureListenersRunningFor(authUid)
                    }
                }
        }
    }

    /**
     * Ensures listeners are active for [currentUserId] when the authenticated user matches
     * and the host screen is actively composed. Safe to call repeatedly (idempotent).
     */
    fun ensureListening() {
        isDisposedByHost = false
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == currentUserId) {
            ensureListenersRunningFor(authUid)
        } else {
            cancelListenersInternal(clearCachedData = true, clearErrors = true)
            _uiState.update { it.copy(isLoading = false) }
        }
    }

    private fun ensureListenersRunningFor(expectedUid: String) {
        if (activeListenerUid == expectedUid &&
            latestListenerJob?.isActive == true &&
            preferencesListenerJob?.isActive == true
        ) {
            return
        }
        if (activeListenerUid != null && activeListenerUid != expectedUid) {
            cancelListenersInternal(clearCachedData = true, clearErrors = true)
        }
        activeListenerUid = expectedUid
        if (latestListenerJob?.isActive != true) {
            startLatestListener(expectedUid)
        }
        if (preferencesListenerJob?.isActive != true) {
            startPreferencesListener(expectedUid)
        }
    }

    private fun startLatestListener(expectedUid: String) {
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == null || authUid != expectedUid) {
            latestListenerJob?.cancel()
            latestListenerJob = null
            activeListenerUid = null
            _uiState.update { it.copy(isLoading = false) }
            return
        }

        latestListenerJob?.cancel()
        _uiState.update { it.copy(isLoading = true, alertsErrorMessage = null) }
        latestListenerJob = viewModelScope.launch {
            notificationRepository.observeLatestNotifications(expectedUid, NotificationLogic.PAGE_SIZE)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    val liveUid = notificationRepository.authenticatedUserId()
                    if (liveUid == null || liveUid != expectedUid) {
                        // Auth changed or signed out while stream was tearing down; do not surface stale error.
                        _uiState.update { it.copy(isLoading = false) }
                        return@catch
                    }
                    logSafeFirestoreDiagnostic(
                        operation = "observeLatestNotifications",
                        phase = "vm_collect",
                        path = "notifications",
                        authUid = liveUid,
                        queryUid = expectedUid,
                        throwable = fs ?: error
                    )
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            alertsErrorMessage = friendlyFirestoreErrorMessage(
                                fs ?: error,
                                "Unable to load alerts right now.",
                                operationLabel = "load your alerts"
                            )
                        )
                    }
                }
                .collect { page ->
                    val liveUid = notificationRepository.authenticatedUserId()
                    if (liveUid == null || liveUid != expectedUid) return@collect
                    remoteLatest = page.notifications
                    if (remoteOlder.isEmpty()) {
                        oldestSnapshot = page.oldestSnapshot
                    }
                    val merged = mergeNotifications()
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            alertsErrorMessage = null,
                            notifications = merged,
                            unreadCount = merged.count { n -> !n.read },
                            hasMoreOlder = if (remoteOlder.isEmpty()) page.hasMore else it.hasMoreOlder
                        )
                    }
                }
        }
    }

    private fun startPreferencesListener(expectedUid: String) {
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == null || authUid != expectedUid) {
            preferencesListenerJob?.cancel()
            preferencesListenerJob = null
            return
        }

        preferencesListenerJob?.cancel()
        preferencesListenerJob = viewModelScope.launch {
            notificationRepository.observeNotificationPreferences(expectedUid)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    val liveUid = notificationRepository.authenticatedUserId()
                    if (liveUid == null || liveUid != expectedUid) return@catch
                    logSafeFirestoreDiagnostic(
                        operation = "observeNotificationPreferences",
                        phase = "vm_collect",
                        path = "users/$expectedUid/notificationPreferences/default",
                        authUid = liveUid,
                        queryUid = expectedUid,
                        throwable = fs ?: error
                    )
                    _uiState.update {
                        it.copy(
                            preferencesErrorMessage = friendlyFirestoreErrorMessage(
                                fs ?: error,
                                "Could not load notification preferences.",
                                operationLabel = "load notification preferences"
                            )
                        )
                    }
                }
                .collect { prefs ->
                    val liveUid = notificationRepository.authenticatedUserId()
                    if (liveUid == null || liveUid != expectedUid) return@collect
                    _uiState.update {
                        it.copy(
                            preferences = prefs.copy(userId = expectedUid),
                            preferencesErrorMessage = null
                        )
                    }
                }
        }
    }

    /**
     * Real retry: cancels any terminated/stale listener and starts a fresh stream
     * after verifying the authenticated Firebase UID matches [currentUserId].
     */
    fun retryAlerts() {
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == null || authUid != currentUserId) {
            cancelListenersInternal(clearCachedData = true, clearErrors = false)
            _uiState.update {
                it.copy(
                    isLoading = false,
                    alertsErrorMessage = "Please sign in again to load your alerts."
                )
            }
            return
        }
        isDisposedByHost = false
        activeListenerUid = currentUserId
        startLatestListener(currentUserId)
        if (preferencesListenerJob?.isActive != true) {
            startPreferencesListener(currentUserId)
        }
    }

    fun cancelListeners() {
        isDisposedByHost = true
        cancelListenersInternal(clearCachedData = false, clearErrors = false)
    }

    private fun cancelListenersInternal(clearCachedData: Boolean, clearErrors: Boolean) {
        latestListenerJob?.cancel()
        latestListenerJob = null
        preferencesListenerJob?.cancel()
        preferencesListenerJob = null
        activeListenerUid = null
        if (clearCachedData) {
            remoteLatest = emptyList()
            remoteOlder = emptyList()
            oldestSnapshot = null
            _uiState.update { state ->
                state.copy(
                    notifications = emptyList(),
                    unreadCount = 0,
                    hasMoreOlder = false,
                    isLoadingOlder = false,
                    isMarkingAllRead = false,
                    alertsErrorMessage = if (clearErrors) null else state.alertsErrorMessage,
                    markAllReadErrorMessage = if (clearErrors) null else state.markAllReadErrorMessage,
                    paginationErrorMessage = if (clearErrors) null else state.paginationErrorMessage,
                    preferencesErrorMessage = if (clearErrors) null else state.preferencesErrorMessage
                )
            }
        } else if (clearErrors) {
            _uiState.update {
                it.copy(
                    alertsErrorMessage = null,
                    markAllReadErrorMessage = null,
                    paginationErrorMessage = null,
                    preferencesErrorMessage = null
                )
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
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == null || authUid != currentUserId) {
            _uiState.update {
                it.copy(
                    isLoadingOlder = false,
                    paginationErrorMessage = "Please sign in again to load older alerts."
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingOlder = true, paginationErrorMessage = null) }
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
                            paginationErrorMessage = null,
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
                            paginationErrorMessage = friendlyFirestoreErrorMessage(
                                err,
                                "Could not load older notifications.",
                                operationLabel = "load older alerts"
                            )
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
            notificationRepository.markNotificationRead(notificationId).onFailure { err ->
                // Revert optimistic read state so unsupported/rejected docs remain accurate.
                remoteLatest = remoteLatest.map { if (it.id == notificationId) it.copy(read = false) else it }
                remoteOlder = remoteOlder.map { if (it.id == notificationId) it.copy(read = false) else it }
                val reverted = mergeNotifications()
                _uiState.update {
                    it.copy(
                        notifications = reverted,
                        unreadCount = reverted.count { n -> !n.read },
                        statusMessage = friendlyFirestoreErrorMessage(
                            err,
                            "Could not mark this alert as read.",
                            operationLabel = "mark this alert as read"
                        )
                    )
                }
            }
        }
    }

    fun markAllRead() {
        val state = _uiState.value
        if (state.isMarkingAllRead || state.unreadCount == 0) return
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == null || authUid != currentUserId) {
            _uiState.update {
                it.copy(
                    isMarkingAllRead = false,
                    markAllReadErrorMessage = "Please sign in again to mark alerts as read."
                )
            }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isMarkingAllRead = true, markAllReadErrorMessage = null) }
            notificationRepository.markAllNotificationsRead(currentUserId).fold(
                onSuccess = { count ->
                    remoteLatest = remoteLatest.map { it.copy(read = true) }
                    remoteOlder = remoteOlder.map { it.copy(read = true) }
                    val merged = mergeNotifications()
                    _uiState.update {
                        it.copy(
                            isMarkingAllRead = false,
                            markAllReadErrorMessage = null,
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
                            markAllReadErrorMessage = friendlyFirestoreErrorMessage(
                                err,
                                "Could not mark all alerts read.",
                                operationLabel = "mark all alerts as read"
                            )
                        )
                    }
                }
            )
        }
    }

    fun updatePreferences(transform: (NotificationPreferences) -> NotificationPreferences) {
        val previous = _uiState.value.preferences
        val authUid = notificationRepository.authenticatedUserId()
        if (authUid == null || authUid != currentUserId) {
            _uiState.update {
                it.copy(
                    isSavingPreferences = false,
                    preferencesErrorMessage = "Please sign in again to update notification preferences."
                )
            }
            return
        }
        val updated = transform(previous).copy(userId = currentUserId, accountAndSafety = true)
        _uiState.update {
            it.copy(
                preferences = updated,
                isSavingPreferences = true,
                preferencesErrorMessage = null
            )
        }
        viewModelScope.launch {
            notificationRepository.saveNotificationPreferences(currentUserId, updated).fold(
                onSuccess = {
                    _uiState.update { it.copy(isSavingPreferences = false, preferencesErrorMessage = null) }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            preferences = previous,
                            isSavingPreferences = false,
                            preferencesErrorMessage = friendlyFirestoreErrorMessage(
                                err,
                                "Could not save notification preferences.",
                                operationLabel = "save notification preferences"
                            )
                        )
                    }
                }
            )
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun clearAlertsError() {
        _uiState.update { it.copy(alertsErrorMessage = null) }
    }

    fun clearMarkAllReadError() {
        _uiState.update { it.copy(markAllReadErrorMessage = null) }
    }

    fun clearPaginationError() {
        _uiState.update { it.copy(paginationErrorMessage = null) }
    }

    fun clearPreferencesError() {
        _uiState.update { it.copy(preferencesErrorMessage = null) }
    }

    override fun onCleared() {
        authObserverJob?.cancel()
        cancelListenersInternal(clearCachedData = false, clearErrors = false)
        super.onCleared()
    }
}
