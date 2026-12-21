package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.models.AppNotification
import com.example.models.Conversation
import com.example.models.Friendship
import com.example.models.MeetingRequest
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class InboxRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    fun observeConversations(userId: String): Flow<List<Conversation>> =
        db.collection("conversations")
            .whereArrayContains("participantUids", userId)
            .snapshots()
            .map { it.toObjects(Conversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }

    fun observeMeetingRequests(userId: String): Flow<List<MeetingRequest>> =
        db.collection("meetings")
            .whereArrayContains("participantUids", userId)
            .snapshots()
            .map { it.toObjects(MeetingRequest::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }

    fun observeFriendships(userId: String): Flow<List<Friendship>> =
        db.collection("friendships")
            .whereArrayContains("participantUids", userId)
            .snapshots()
            .map { it.toObjects(Friendship::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }

    fun observeNotifications(userId: String): Flow<List<AppNotification>> =
        db.collection("notifications")
            .whereEqualTo("userId", userId)
            .snapshots()
            .map { it.toObjects(AppNotification::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }

    suspend fun markNotificationRead(notificationId: String): Result<Unit> {
        val path = "notifications/$notificationId"
        return try {
            requireUserId()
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

    suspend fun createSelfNotification(title: String, body: String, type: String = "EVENT"): Result<Unit> {
        var path = "notifications"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("notifications").document()
            path = docRef.path
            docRef.set(
                mapOf(
                    "userId" to uid,
                    "type" to if (type in setOf("EVENT", "MEETUP", "FRIEND", "SYSTEM")) type else "SYSTEM",
                    "title" to title.take(100),
                    "body" to body.take(300),
                    "read" to false,
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun createMeetingRequest(
        hostId: String,
        targetType: String,
        targetId: String,
        title: String,
        message: String,
        requesterName: String? = null,
        hostName: String? = null
    ): Result<String> {
        var path = "meetings"
        return try {
            val uid = requireUserId()
            require(hostId.isNotBlank()) { "Missing host information." }
            require(uid != hostId) { "You cannot send a meetup request to yourself." }
            require(targetId.isNotBlank()) { "Missing target identifier." }
            val safeType = targetType.trim().uppercase()
            require(safeType in setOf("EVENT", "ACTIVITY", "PERSON")) { "Invalid meetup request type." }

            // Duplicate active request guard (PENDING or ACCEPTED for same requester/host/target)
            val existingSnap = db.collection("meetings")
                .whereArrayContains("participantUids", uid)
                .get()
                .await()
            val duplicateExists = existingSnap.documents.any { doc ->
                val status = doc.getString("status")
                doc.getString("requesterId") == uid &&
                    doc.getString("hostId") == hostId &&
                    doc.getString("targetType") == safeType &&
                    doc.getString("targetId") == targetId &&
                    status in setOf("PENDING", "ACCEPTED")
            }
            if (duplicateExists) {
                throw IllegalStateException("You already have an active meetup request for this.")
            }

            val docRef = db.collection("meetings").document()
            path = docRef.path
            val payload = mutableMapOf<String, Any?>(
                "requesterId" to uid,
                "hostId" to hostId,
                "participantUids" to listOf(uid, hostId),
                "targetType" to safeType,
                "targetId" to targetId.take(128),
                "title" to title.trim().ifBlank { "Meetup Request" }.take(100),
                "status" to "PENDING",
                "message" to message.trim().ifBlank { "Would love to meet up!" }.take(400),
                "requesterName" to requesterName?.trim()?.takeIf { it.isNotBlank() }?.take(80),
                "hostName" to hostName?.trim()?.takeIf { it.isNotBlank() }?.take(80),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            docRef.set(payload.filterValues { it != null } as Map<String, Any>).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun respondToMeetingRequest(meetingId: String, accept: Boolean): Result<Unit> {
        val path = "meetings/$meetingId"
        return try {
            val uid = requireUserId()
            require(meetingId.isNotBlank()) { "Invalid meetup request ID." }
            val ref = db.collection("meetings").document(meetingId)
            val newStatus = if (accept) "ACCEPTED" else "DECLINED"

            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) {
                    throw IllegalStateException("Meetup request not found.")
                }
                if (snap.getString("hostId") != uid) {
                    throw IllegalStateException("Only the recipient host can accept or decline this request.")
                }
                if (snap.getString("status") != "PENDING") {
                    throw IllegalStateException("This meetup request is no longer pending.")
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to newStatus,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun cancelMeetingRequest(meetingId: String): Result<Unit> {
        val path = "meetings/$meetingId"
        return try {
            val uid = requireUserId()
            require(meetingId.isNotBlank()) { "Invalid meetup request ID." }
            val ref = db.collection("meetings").document(meetingId)

            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) {
                    throw IllegalStateException("Meetup request not found.")
                }
                if (snap.getString("requesterId") != uid) {
                    throw IllegalStateException("Only the requester can cancel this meetup request.")
                }
                val status = snap.getString("status")
                if (status !in setOf("PENDING", "ACCEPTED")) {
                    throw IllegalStateException("This meetup request can no longer be cancelled.")
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to "CANCELLED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun submitReport(targetType: String, targetId: String, reason: String): Result<Unit> {
        var path = "reports"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("reports").document()
            path = docRef.path
            val safeType = if (targetType in setOf("USER", "EVENT", "ACTIVITY", "POST")) targetType else "EVENT"
            docRef.set(
                mapOf(
                    "reporterId" to uid,
                    "targetType" to safeType,
                    "targetId" to targetId.take(128).ifBlank { "unknown" },
                    "reason" to reason.trim().take(500).ifBlank { "Reported from AirMate app" },
                    "status" to "OPEN",
                    "createdAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }
}
