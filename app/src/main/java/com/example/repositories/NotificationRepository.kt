package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

data class NotificationsPage(
    val notifications: List<AppNotification>,
    val oldestSnapshot: DocumentSnapshot?,
    val hasMore: Boolean
)

class NotificationRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing notifications.")

    fun observeLatestNotifications(
        userId: String,
        pageSize: Long = NotificationLogic.PAGE_SIZE
    ): Flow<NotificationsPage> =
        db.collection("notifications")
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

    suspend fun loadOlderNotifications(
        userId: String,
        afterSnapshot: DocumentSnapshot,
        pageSize: Long = NotificationLogic.PAGE_SIZE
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
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun markNotificationRead(notificationId: String): Result<Unit> {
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
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun markAllNotificationsRead(userId: String): Result<Int> {
        val path = "notifications"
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
            val batch = db.batch()
            snap.documents.forEach { doc ->
                batch.update(doc.reference, "read", true)
            }
            batch.commit().await()
            Result.success(snap.size())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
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

    fun observeNotificationPreferences(userId: String): Flow<NotificationPreferences> =
        db.collection("users")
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

    suspend fun saveNotificationPreferences(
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
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }
}
