package com.example.notifications

import com.example.common.friendlyFirestoreErrorMessage
import com.example.common.sanitizeDiagnosticMessage
import com.example.models.AppNotification
import com.example.models.NotificationPreferences
import com.example.repositories.NotificationDataSource
import com.example.repositories.NotificationDiagnostics
import com.example.repositories.NotificationsPage
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], manifest = Config.NONE)
class NotificationCenterViewModelTest {

    private lateinit var dispatcher: TestDispatcher

    @Before
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun permissionDenied(msg: String = "Missing or insufficient permissions.") =
        FirebaseFirestoreException(msg, FirebaseFirestoreException.Code.PERMISSION_DENIED)

    private fun sampleNotification(
        id: String,
        userId: String = "uid_a",
        type: String = "EVENT",
        read: Boolean = false
    ) = AppNotification(
        id = id,
        userId = userId,
        type = type,
        title = "Title $id",
        body = "Body $id",
        read = read,
        createdAt = Timestamp(Date(1_700_000_000_000L))
    )

    private class FakeNotificationDataSource(initialUid: String?) : NotificationDataSource {
        val authUidFlow = MutableStateFlow(initialUid)
        var latestStarts = 0
        var latestCancels = 0
        var activeLatestListeners = 0
        var prefStarts = 0
        var lastLatestQueryUid: String? = null

        var latestFactory: (String) -> Flow<NotificationsPage> = { latestEmitter }
        val latestEmitter = MutableSharedFlow<NotificationsPage>(replay = 1)
        val prefsEmitter = MutableSharedFlow<NotificationPreferences>(replay = 1)

        var markReadResult: Result<Unit> = Result.success(Unit)
        var markAllReadResult: Result<Int> = Result.success(0)
        var loadOlderResult: Result<NotificationsPage> =
            Result.success(NotificationsPage(emptyList(), null, false))
        var savePrefsResult: Result<Unit> = Result.success(Unit)

        override fun authenticatedUserId(): String? = authUidFlow.value

        override fun observeAuthUserId(): Flow<String?> = authUidFlow

        override fun observeLatestNotifications(userId: String, pageSize: Long): Flow<NotificationsPage> =
            latestFactory(userId)
                .onStart {
                    latestStarts += 1
                    activeLatestListeners += 1
                    lastLatestQueryUid = userId
                }
                .onCompletion { cause ->
                    if (cause != null || activeLatestListeners > 0) {
                        activeLatestListeners = (activeLatestListeners - 1).coerceAtLeast(0)
                    }
                    latestCancels += 1
                }

        override suspend fun loadOlderNotifications(
            userId: String,
            afterSnapshot: DocumentSnapshot,
            pageSize: Long
        ): Result<NotificationsPage> = loadOlderResult

        override suspend fun markNotificationRead(notificationId: String): Result<Unit> =
            markReadResult

        override suspend fun markAllNotificationsRead(userId: String): Result<Int> =
            markAllReadResult

        override fun observeNotificationPreferences(userId: String): Flow<NotificationPreferences> =
            prefsEmitter.onStart { prefStarts += 1 }

        override suspend fun saveNotificationPreferences(
            userId: String,
            prefs: NotificationPreferences
        ): Result<Unit> = savePrefsResult
    }

    @Test
    fun listenerCancelsOnSignOutAndClearsState() = runTest {
        val fake = FakeNotificationDataSource("uid_a")
        val vm = NotificationCenterViewModel(fake, "uid_a")
        advanceUntilIdle()

        fake.latestEmitter.emit(
            NotificationsPage(listOf(sampleNotification("n1")), oldestSnapshot = null, hasMore = false)
        )
        advanceUntilIdle()
        assertEquals(1, fake.activeLatestListeners)
        assertEquals(1, vm.uiState.value.notifications.size)

        // Sign out
        fake.authUidFlow.value = null
        advanceUntilIdle()

        assertEquals(0, fake.activeLatestListeners)
        assertTrue(vm.uiState.value.notifications.isEmpty())
        assertEquals(0, vm.uiState.value.unreadCount)
        assertNull(vm.uiState.value.alertsErrorMessage)
    }

    @Test
    fun listenerRestartsWhenAuthenticationBecomesValidAgain() = runTest {
        val fake = FakeNotificationDataSource(initialUid = null)
        val vm = NotificationCenterViewModel(fake, "uid_a")
        advanceUntilIdle()

        // Signed out initially: listener must never start.
        assertEquals(0, fake.latestStarts)
        assertFalse(vm.uiState.value.isLoading)

        // Sign in as uid_a: listener starts fresh.
        fake.authUidFlow.value = "uid_a"
        advanceUntilIdle()

        assertEquals(1, fake.latestStarts)
        assertEquals("uid_a", fake.lastLatestQueryUid)
        assertEquals(1, fake.activeLatestListeners)

        fake.latestEmitter.emit(
            NotificationsPage(listOf(sampleNotification("n1")), oldestSnapshot = null, hasMore = false)
        )
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.notifications.size)
        assertNull(vm.uiState.value.alertsErrorMessage)
    }

    @Test
    fun accountSwitchingCancelsOldListenerAndAvoidsDuplicates() = runTest {
        val fake = FakeNotificationDataSource("uid_a")
        val vm = NotificationCenterViewModel(fake, "uid_a")
        advanceUntilIdle()
        vm.ensureListening()
        vm.ensureListening()
        advanceUntilIdle()

        // Calling ensureListening repeatedly must not create duplicate listeners.
        assertEquals(1, fake.latestStarts)
        assertEquals(1, fake.prefStarts)
        assertEquals(1, fake.activeLatestListeners)

        // Switch to another account: VM scoped to uid_a must stop listening immediately.
        fake.authUidFlow.value = "uid_b"
        advanceUntilIdle()
        assertEquals(0, fake.activeLatestListeners)

        // Calling ensureListening while uid_b is active must not start a listener for uid_a.
        vm.ensureListening()
        advanceUntilIdle()
        assertEquals(1, fake.latestStarts)
        assertEquals(0, fake.activeLatestListeners)

        // Switching back to uid_a starts exactly one fresh listener.
        fake.authUidFlow.value = "uid_a"
        advanceUntilIdle()
        assertEquals(2, fake.latestStarts)
        assertEquals(1, fake.activeLatestListeners)
    }

    @Test
    fun retryAfterListenerFailureStartsFreshStreamAndClearsError() = runTest {
        val fake = FakeNotificationDataSource("uid_a")
        var attempt = 0
        fake.latestFactory = {
            attempt += 1
            if (attempt == 1) {
                kotlinx.coroutines.flow.flow {
                    throw permissionDenied()
                }
            } else {
                fake.latestEmitter
            }
        }

        val vm = NotificationCenterViewModel(fake, "uid_a")
        advanceUntilIdle()

        val err = vm.uiState.value.alertsErrorMessage
        assertNotNull(err)
        assertFalse(err!!.contains("published", ignoreCase = true))
        assertFalse(vm.uiState.value.isLoading)

        // Retry restarts the stream and recovers when new data arrives.
        vm.retryAlerts()
        advanceUntilIdle()
        assertEquals(2, fake.latestStarts)
        fake.latestEmitter.emit(
            NotificationsPage(listOf(sampleNotification("n_ok")), oldestSnapshot = null, hasMore = false)
        )
        advanceUntilIdle()

        assertNull(vm.uiState.value.alertsErrorMessage)
        assertEquals(1, vm.uiState.value.notifications.size)
        assertEquals("n_ok", vm.uiState.value.notifications.first().id)
    }

    @Test
    fun preferencesErrorRemainsSeparateFromAlertsError() = runTest {
        val fake = FakeNotificationDataSource("uid_a")
        fake.savePrefsResult = Result.failure(permissionDenied())
        val vm = NotificationCenterViewModel(fake, "uid_a")
        advanceUntilIdle()

        vm.updatePreferences { it.copy(messages = false) }
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.preferencesErrorMessage)
        assertNull(vm.uiState.value.alertsErrorMessage)
        assertNull(vm.uiState.value.markAllReadErrorMessage)
        assertNull(vm.uiState.value.paginationErrorMessage)
        // Reverted toggle back to previous value (default true).
        assertTrue(vm.uiState.value.preferences.messages)
    }

    @Test
    fun unsupportedNotificationDocumentFailsSafelyDuringReadUpdates() = runTest {
        val fake = FakeNotificationDataSource("uid_a")
        fake.markReadResult = Result.failure(permissionDenied())
        fake.markAllReadResult = Result.failure(permissionDenied())

        val vm = NotificationCenterViewModel(fake, "uid_a")
        advanceUntilIdle()
        fake.latestEmitter.emit(
            NotificationsPage(
                listOf(
                    sampleNotification("n_msg", type = "MESSAGE", read = false),
                    sampleNotification("n_event", type = "EVENT", read = false)
                ),
                oldestSnapshot = null,
                hasMore = false
            )
        )
        advanceUntilIdle()

        assertTrue(NotificationDiagnostics.hasUnsupportedLiveType(listOf("EVENT", "LEGACY_UNKNOWN")))
        assertTrue(NotificationDiagnostics.hasUnsupportedLiveType(listOf("PROMO")))
        assertFalse(
            NotificationDiagnostics.hasUnsupportedLiveType(
                listOf("EVENT", "MEETUP", "FRIEND", "MESSAGE", "FEED", "SAFETY", "SYSTEM")
            )
        )

        // Single mark-read failure reverts optimistic state and does not corrupt alertsErrorMessage.
        vm.markRead("n_msg")
        advanceUntilIdle()
        assertFalse(vm.uiState.value.notifications.first { it.id == "n_msg" }.read)
        assertEquals(2, vm.uiState.value.unreadCount)
        assertNull(vm.uiState.value.alertsErrorMessage)
        assertNotNull(vm.uiState.value.statusMessage)
        assertFalse(vm.uiState.value.statusMessage!!.contains("published", ignoreCase = true))

        // Batch mark-all-read failure populates markAllReadErrorMessage only.
        vm.markAllRead()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.markAllReadErrorMessage)
        assertFalse(vm.uiState.value.markAllReadErrorMessage!!.contains("published", ignoreCase = true))
        assertNull(vm.uiState.value.alertsErrorMessage)
        assertNull(vm.uiState.value.preferencesErrorMessage)
        assertEquals(2, vm.uiState.value.unreadCount)
    }

    @Test
    fun permissionDeniedMessageIsNeutralAndSanitizesDiagnosticEmails() {
        val msg = friendlyFirestoreErrorMessage(
            throwable = permissionDenied(),
            fallback = "Fallback",
            operationLabel = "load your alerts"
        )
        assertTrue(msg.contains("Permission denied", ignoreCase = true))
        assertTrue(msg.contains("load your alerts", ignoreCase = true))
        assertFalse(msg.contains("published", ignoreCase = true))
        assertFalse(msg.contains("republish", ignoreCase = true))
        assertFalse(msg.contains("firestore.rules", ignoreCase = true))

        val sanitized = sanitizeDiagnosticMessage("Denied for user alice@example.com on /notifications")
        assertFalse(sanitized.contains("alice@example.com"))
        assertTrue(sanitized.contains("[redacted]"))
    }
}
