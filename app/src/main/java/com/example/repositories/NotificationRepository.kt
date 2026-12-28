package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.common.logSafeFirestoreDiagnostic
import com.example.models.AppNotification
import com.example.models.NotificationPreferences
import com.example.notifications.NotificationLogic
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

data class NotificationsPage(
    val notifications: List<AppNotification>,
    val oldestSnapshot: DocumentSnapshot?,
    val hasMore: Boolean
)

/**
 * Minimal abstraction enabling deterministic unit testing of NotificationCenterViewModel
 * without changing Firestore collections, schema, or auth behavior.
 */
interface NotificationDataSource {
    fun authenticatedUserId(): String?
    fun observeAuthUserId(): Flow<String?>
    fun observeLatestNotifications(
        userId: String,
        pageSize: Long = NotificationLogic.PAGE_SIZE
    ): Flow<NotificationsPage>
    suspend fun loadOlderNotifications(
        userId: String,
        afterSnapshot: DocumentSnapshot,
        pageSize: Long = NotificationLogic.PAGE_SIZE
    ): Result<NotificationsPage>
    suspend fun markNotificationRead(notificationId: String): Result<Unit>
    suspend fun markAllNotificationsRead(userId: String): Result<Int>
    fun observeNotificationPreferences(userId: String): Flow<NotificationPreferences>
    suspend fun saveNotificationPreferences(
        userId: String,
        prefs: NotificationPreferences
    ): Result<Unit>
}

object NotificationDiagnostics {
    // Mirrors the subset of notification types currently allowed by the live validator.
    // Used strictly for diagnostic logging (never to silently discard notifications).
    val LIVE_VALIDATOR_TYPES: Set<String> = setOf(
        "EVENT", "MEETUP", "FRIEND", "MESSAGE", "FEED", "SAFETY", "SYSTEM"
    )

    fun hasUnsupportedLiveType(types: Collection<String>): Boolean =
        types.any { it.isNotBlank() && it !in LIVE_VALIDATOR_TYPES }

    fun safeTypeSummary(types: Collection<String>): String =
        types.map { it.ifBlank { "UNKNOWN" }.take(24) }.distinct().sorted().joinToString(",")
}

class NotificationRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) : NotificationDataSource {
    override fun authenticatedUserId(): String? = auth.currentUser?.uid

    override fun observeAuthUserId(): Flow<String?> = callbackFlow {
        val listener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            trySend(firebaseAuth.currentUser?.uid)
        }
        trySend(auth.currentUser?.uid)
        auth.addAuthStateListener(listener)
        awaitClose { auth.removeAuthStateListener(listener) }
    }.distinctUntilChanged()

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing notifications.")

    override fun observeLatestNotifications(
        userId: String,
        pageSize: Long
    ): Flow<NotificationsPage> {
        val authUid = auth.currentUser?.uid
        if (authUid.isNullOrBlank() || authUid != userId) {
            val mismatch = IllegalStateException("Authenticated user does not match notification query UID.")
            logSafeFirestoreDiagnostic(
                operation = "observeLatestNotifications",
                phase = "auth_guard",
                path = "notifications",
                authUid = authUid,
                queryUid = userId,
                throwable = mismatch
            )
            return flow { throw mismatch }
        }
        return db.collection("notifications")
            .whereEqualTo("userId", userId)
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(pageSize)
            .snapshots()
            .map { snapshot ->
                val items = snapshot.toObjects(
                    AppNotification::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                )
                NotificationsPage(
                    notifications = items,
                    oldestSnapshot = snapshot.documents.lastOrNull(),
                    hasMore = snapshot.documents.size >= pageSize
                )
            }
            .catch { e ->
                if (e is CancellationException) throw e
                logSafeFirestoreDiagnostic(
                    operation = "observeLatestNotifications",
                    phase = "snapshot_listener",
                    path = "notifications",
                    authUid = auth.currentUser?.uid,
                    queryUid = userId,
                    throwable = e
                )
                throw e
            }
    }

    override suspend fun loadOlderNotifications(
        userId: String,
        afterSnapshot: DocumentSnapshot,
        pageSize: Long
    ): Result<NotificationsPage> {
        val path = "notifications"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Unauthorized notification access." }
            val snapshot = db.collection("notifications")
                .whereEqualTo("userId", uid)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .startAfter(afterSnapshot)
                .limit(pageSize)
                .get()
                .await()
            val items = snapshot.toObjects(
                AppNotification::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            Result.success(
                NotificationsPage(
                    notifications = items,
                    oldestSnapshot = snapshot.documents.lastOrNull(),
                    hasMore = snapshot.documents.size >= pageSize
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logSafeFirestoreDiagnostic(
                operation = "loadOlderNotifications",
                phase = "query",
                path = path,
                authUid = auth.currentUser?.uid,
                queryUid = userId,
                throwable = e
            )
            Result.failure(e)
        }
    }

    override suspend fun markNotificationRead(notificationId: String): Result<Unit> {
        val path = "notifications/$notificationId"
        return try {
            requireUserId()
            if (notificationId.isBlank()) return Result.success(Unit)
            db.collection("notifications").document(notificationId)
                .update("read", true)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logSafeFirestoreDiagnostic(
                operation = "markNotificationRead",
                phase = "single_update",
                path = path,
                authUid = auth.currentUser?.uid,
                throwable = e
            )
            Result.failure(e)
        }
    }

    override suspend fun markAllNotificationsRead(userId: String): Result<Int> {
        val path = "notifications"
        var phase = "query"
        var batchSize = 0
        var typeSummary = ""
        var unsupportedTypes = false
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Unauthorized notification update." }
            val snap = db.collection("notifications")
                .whereEqualTo("userId", uid)
                .whereEqualTo("read", false)
                .limit(100)
                .get()
                .await()
            if (snap.isEmpty) return Result.success(0)
            batchSize = snap.size()
            val types = snap.documents.map { it.getString("type").orEmpty() }
            typeSummary = NotificationDiagnostics.safeTypeSummary(types)
            unsupportedTypes = NotificationDiagnostics.hasUnsupportedLiveType(types)

            phase = "batch_commit"
            val batch = db.batch()
            snap.documents.forEach { doc ->
                batch.update(doc.reference, "read", true)
            }
            batch.commit().await()
            Result.success(snap.size())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val extra = if (phase == "batch_commit") {
                "batchSize=$batchSize types=[$typeSummary] hasUnsupportedLiveType=$unsupportedTypes"
            } else {
                null
            }
            logSafeFirestoreDiagnostic(
                operation = "markAllNotificationsRead",
                phase = phase,
                path = path,
                authUid = auth.currentUser?.uid,
                queryUid = userId,
                extra = extra,
                throwable = e
            )
            Result.failure(e)
        }
    }

    suspend fun upsertFcmToken(
        userId: String,
        token: String,
        appVersion: String?,
        deviceLabel: String?
    ): Result<String> {
        var path = "users/$userId/fcmTokens"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Token UID mismatch." }
            val cleanToken = token.trim()
            val docId = NotificationLogic.tokenDocumentId(cleanToken)
            val ref = db.collection("users").document(uid).collection("fcmTokens").document(docId)
            path = ref.path
            db.runTransaction { tx ->
                val existing = tx.get(ref)
                if (existing.exists()) {
                    val updates = mutableMapOf<String, Any>(
                        "userId" to uid,
                        "token" to cleanToken,
                        "platform" to "ANDROID",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    appVersion?.takeIf { it.isNotBlank() }?.take(40)?.let { updates["appVersion"] = it }
                    deviceLabel?.takeIf { it.isNotBlank() }?.take(80)?.let { updates["deviceLabel"] = it }
                    tx.update(ref, updates)
                } else {
                    val payload = mutableMapOf<String, Any>(
                        "userId" to uid,
                        "token" to cleanToken,
                        "platform" to "ANDROID",
                        "createdAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                    appVersion?.takeIf { it.isNotBlank() }?.take(40)?.let { payload["appVersion"] = it }
                    deviceLabel?.takeIf { it.isNotBlank() }?.take(80)?.let { payload["deviceLabel"] = it }
                    tx.set(ref, payload)
                }
            }.await()
            Result.success(docId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun removeFcmToken(userId: String, token: String): Result<Unit> {
        var path = "users/$userId/fcmTokens"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Token UID mismatch." }
            val docId = NotificationLogic.tokenDocumentId(token)
            val ref = db.collection("users").document(uid).collection("fcmTokens").document(docId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    override fun observeNotificationPreferences(userId: String): Flow<NotificationPreferences> {
        val authUid = auth.currentUser?.uid
        if (authUid.isNullOrBlank() || authUid != userId) {
            val mismatch = IllegalStateException("Authenticated user does not match notification preferences UID.")
            logSafeFirestoreDiagnostic(
                operation = "observeNotificationPreferences",
                phase = "auth_guard",
                path = "users/$userId/notificationPreferences/default",
                authUid = authUid,
                queryUid = userId,
                throwable = mismatch
            )
            return flow { throw mismatch }
        }
        return db.collection("users")
            .document(userId)
            .collection("notificationPreferences")
            .document("default")
            .snapshots()
            .map { snapshot ->
                snapshot.toObject(
                    NotificationPreferences::class.java,
                    DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                ) ?: NotificationPreferences(userId = userId)
            }
            .catch { e ->
                if (e is CancellationException) throw e
                logSafeFirestoreDiagnostic(
                    operation = "observeNotificationPreferences",
                    phase = "snapshot_listener",
                    path = "users/$userId/notificationPreferences/default",
                    authUid = auth.currentUser?.uid,
                    queryUid = userId,
                    throwable = e
                )
                throw e
            }
    }

    override suspend fun saveNotificationPreferences(
        userId: String,
        prefs: NotificationPreferences
    ): Result<Unit> {
        val path = "users/$userId/notificationPreferences/default"
        return try {
            val uid = requireUserId()
            check(uid == userId) { "Preferences UID mismatch." }
            val payload = mapOf(
                "userId" to uid,
                "enabled" to prefs.enabled,
                "messages" to prefs.messages,
                "events" to prefs.events,
                "meetups" to prefs.meetups,
                "friendships" to prefs.friendships,
                "feedActivity" to prefs.feedActivity,
                // Policy: critical account security & safety notifications stay enabled server-side.
                "accountAndSafety" to true,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("users")
                .document(uid)
                .collection("notificationPreferences")
                .document("default")
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logSafeFirestoreDiagnostic(
                operation = "saveNotificationPreferences",
                phase = "write",
                path = path,
                authUid = auth.currentUser?.uid,
                queryUid = userId,
                throwable = e
            )
            Result.failure(e)
        }
    }
}
