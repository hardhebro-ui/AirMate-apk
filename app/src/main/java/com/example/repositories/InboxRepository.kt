package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.domain.MeetingStatus
import com.example.domain.MeetupLifecycle
import com.example.models.AppNotification
import com.example.models.Conversation
import com.example.models.Friendship
import com.example.models.MeetingRequest
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.Date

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
        hostName: String? = null,
        areaLabel: String? = null,
        expiresAtMillis: Long? = null
    ): Result<String> {
        var path = "meetings"
        return try {
            val uid = requireUserId()
            require(hostId.isNotBlank()) { "Missing host information." }
            require(uid != hostId) { "You cannot send a meetup request to yourself." }
            require(targetId.isNotBlank()) { "Missing target identifier." }
            val safeType = targetType.trim().uppercase()
            require(safeType in setOf("EVENT", "ACTIVITY", "PERSON")) { "Invalid meetup request type." }

            val meetingId = MeetupLifecycle.deterministicMeetingId(uid, hostId, safeType, targetId)
            val meetingRef = db.collection("meetings").document(meetingId)
            val activityRef = if (safeType == "ACTIVITY") db.collection("activities").document(targetId) else null
            path = meetingRef.path

            val effectiveExpiry = expiresAtMillis ?: (System.currentTimeMillis() + MeetupLifecycle.DEFAULT_MEETING_EXPIRY_MILLIS)
            require(effectiveExpiry > System.currentTimeMillis()) { "Meetup expiration must be in the future." }

            db.runTransaction { tx ->
                val existingSnap = tx.get(meetingRef)
                if (existingSnap.exists()) {
                    val existingStatus = MeetingStatus.fromRaw(existingSnap.getString("status") ?: "PENDING")
                    if (existingStatus.isActive) {
                        throw IllegalStateException("You already have an active meetup request for this.")
                    } else {
                        throw IllegalStateException("A previous meetup request for this already exists (${existingStatus.displayLabel}).")
                    }
                }

                if (activityRef != null) {
                    val activitySnap = tx.get(activityRef)
                    if (!activitySnap.exists()) {
                        throw IllegalStateException("This activity is no longer available.")
                    }
                    val actStatus = activitySnap.getString("status") ?: "OPEN"
                    val neededCount = activitySnap.getLong("neededCount") ?: 1L
                    val acceptedCount = activitySnap.getLong("acceptedCount") ?: 0L
                    val actExpiresMillis = activitySnap.getTimestamp("expiresAt")?.toDate()?.time
                    val decision = MeetupLifecycle.canCreateMeetingRequest(
                        requesterId = uid,
                        hostId = hostId,
                        existingStatus = null,
                        isBlocked = false,
                        targetStatus = actStatus,
                        targetEndTimeMillis = actExpiresMillis,
                        nowMillis = System.currentTimeMillis()
                    )
                    if (!decision.allowed) {
                        throw IllegalStateException(decision.reason ?: "Activity is no longer accepting requests.")
                    }
                    if (!MeetupLifecycle.canAcceptActivityCapacity(actStatus, neededCount, acceptedCount)) {
                        throw IllegalStateException("This activity is already full.")
                    }
                }

                val payload = mutableMapOf<String, Any?>(
                    "requesterId" to uid,
                    "hostId" to hostId,
                    "participantUids" to listOf(uid, hostId),
                    "targetType" to safeType,
                    "targetId" to targetId.take(128),
                    "title" to title.trim().ifBlank { "Meetup Request" }.take(100),
                    "status" to MeetingStatus.PENDING.name,
                    "message" to message.trim().ifBlank { "Would love to meet up!" }.take(400),
                    "requesterName" to requesterName?.trim()?.takeIf { it.isNotBlank() }?.take(80),
                    "hostName" to hostName?.trim()?.takeIf { it.isNotBlank() }?.take(80),
                    "areaLabel" to areaLabel?.trim()?.takeIf { it.isNotBlank() }?.take(100),
                    "requesterConfirmedCompleted" to false,
                    "hostConfirmedCompleted" to false,
                    "expiresAt" to Timestamp(Date(effectiveExpiry)),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                @Suppress("UNCHECKED_CAST")
                tx.set(meetingRef, payload.filterValues { it != null } as Map<String, Any>)
            }.await()

            Result.success(meetingId)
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
            val targetStatus = if (accept) MeetingStatus.ACCEPTED else MeetingStatus.DECLINED

            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) {
                    throw IllegalStateException("Meetup request not found.")
                }
                val requesterId = snap.getString("requesterId") ?: ""
                val hostId = snap.getString("hostId") ?: ""
                val currentStatus = MeetingStatus.fromRaw(snap.getString("status") ?: "PENDING")
                val expiresAtMillis = snap.getTimestamp("expiresAt")?.toDate()?.time
                val decision = MeetupLifecycle.canTransitionMeeting(
                    actorUid = uid,
                    requesterId = requesterId,
                    hostId = hostId,
                    currentStatus = currentStatus,
                    targetStatus = targetStatus,
                    expiresAtMillis = expiresAtMillis,
                    nowMillis = System.currentTimeMillis()
                )
                if (!decision.allowed) {
                    throw IllegalStateException(decision.reason ?: "Cannot update this meetup request.")
                }

                val targetType = snap.getString("targetType") ?: ""
                val targetId = snap.getString("targetId") ?: ""
                if (accept && targetType == "ACTIVITY" && targetId.isNotBlank()) {
                    val activityRef = db.collection("activities").document(targetId)
                    val actSnap = tx.get(activityRef)
                    if (actSnap.exists() && actSnap.getString("creatorId") == uid) {
                        val actStatus = actSnap.getString("status") ?: "OPEN"
                        val needed = actSnap.getLong("neededCount") ?: 1L
                        val accepted = actSnap.getLong("acceptedCount") ?: 0L
                        if (!MeetupLifecycle.canAcceptActivityCapacity(actStatus, needed, accepted)) {
                            throw IllegalStateException("This activity is already full or closed.")
                        }
                        val nextAccepted = accepted + 1L
                        val nextActStatus = if (nextAccepted >= needed) "FILLED" else "OPEN"
                        tx.update(
                            activityRef,
                            mapOf(
                                "acceptedCount" to nextAccepted,
                                "status" to nextActStatus,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                }

                tx.update(
                    ref,
                    mapOf(
                        "status" to targetStatus.name,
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

    suspend fun startMeeting(meetingId: String): Result<Unit> {
        val path = "meetings/$meetingId"
        return try {
            val uid = requireUserId()
            require(meetingId.isNotBlank()) { "Invalid meetup ID." }
            val ref = db.collection("meetings").document(meetingId)

            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Meetup not found.")
                val requesterId = snap.getString("requesterId") ?: ""
                val hostId = snap.getString("hostId") ?: ""
                val currentStatus = MeetingStatus.fromRaw(snap.getString("status") ?: "PENDING")
                val expiresAtMillis = snap.getTimestamp("expiresAt")?.toDate()?.time
                val decision = MeetupLifecycle.canTransitionMeeting(
                    actorUid = uid,
                    requesterId = requesterId,
                    hostId = hostId,
                    currentStatus = currentStatus,
                    targetStatus = MeetingStatus.IN_PROGRESS,
                    expiresAtMillis = expiresAtMillis,
                    nowMillis = System.currentTimeMillis()
                )
                if (!decision.allowed) {
                    throw IllegalStateException(decision.reason ?: "Cannot start this meetup.")
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to MeetingStatus.IN_PROGRESS.name,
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

    suspend fun confirmMeetingCompletion(
        meetingId: String,
        fallbackRequesterName: String? = null,
        fallbackHostName: String? = null
    ): Result<Boolean> {
        val path = "meetings/$meetingId"
        return try {
            val uid = requireUserId()
            require(meetingId.isNotBlank()) { "Invalid meetup ID." }
            val meetingRef = db.collection("meetings").document(meetingId)

            val becameCompleted = db.runTransaction { tx ->
                val snap = tx.get(meetingRef)
                if (!snap.exists()) throw IllegalStateException("Meetup not found.")
                val requesterId = snap.getString("requesterId") ?: ""
                val hostId = snap.getString("hostId") ?: ""
                val currentStatus = MeetingStatus.fromRaw(snap.getString("status") ?: "PENDING")
                val reqConfirmed = snap.getBoolean("requesterConfirmedCompleted") ?: false
                val hostConfirmed = snap.getBoolean("hostConfirmedCompleted") ?: false

                val outcome = MeetupLifecycle.evaluateMutualCompletion(
                    actorUid = uid,
                    requesterId = requesterId,
                    hostId = hostId,
                    currentStatus = currentStatus,
                    requesterConfirmed = reqConfirmed,
                    hostConfirmed = hostConfirmed
                )
                if (!outcome.allowed) {
                    throw IllegalStateException(outcome.reason ?: "Cannot confirm completion.")
                }

                val isRequester = uid == requesterId
                val meetingUpdates = mutableMapOf<String, Any>(
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (isRequester) {
                    meetingUpdates["requesterConfirmedCompleted"] = true
                    meetingUpdates["requesterConfirmedAt"] = FieldValue.serverTimestamp()
                } else {
                    meetingUpdates["hostConfirmedCompleted"] = true
                    meetingUpdates["hostConfirmedAt"] = FieldValue.serverTimestamp()
                }
                if (outcome.resultingStatus == MeetingStatus.COMPLETED) {
                    meetingUpdates["status"] = MeetingStatus.COMPLETED.name
                    meetingUpdates["completedAt"] = FieldValue.serverTimestamp()
                }

                if (outcome.shouldCreateFriendship) {
                    val sortedPair = MeetupLifecycle.canonicalParticipantPair(requesterId, hostId)
                    val friendshipId = "${sortedPair[0]}_${sortedPair[1]}"
                    val friendshipRef = db.collection("friendships").document(friendshipId)
                    val existingFriend = tx.get(friendshipRef)
                    tx.update(meetingRef, meetingUpdates)
                    if (!existingFriend.exists()) {
                        val reqName = snap.getString("requesterName")?.takeIf { it.isNotBlank() }
                            ?: fallbackRequesterName?.trim()?.takeIf { it.isNotBlank() }
                        val hostName = snap.getString("hostName")?.takeIf { it.isNotBlank() }
                            ?: fallbackHostName?.trim()?.takeIf { it.isNotBlank() }
                        val friendRaw = mutableMapOf<String, Any?>(
                            "requesterId" to requesterId,
                            "recipientId" to hostId,
                            "participantUids" to sortedPair,
                            "status" to "VERIFIED",
                            "sourceMeetingId" to meetingId,
                            "requesterName" to reqName?.take(80),
                            "recipientName" to hostName?.take(80),
                            "verifiedAt" to FieldValue.serverTimestamp(),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        @Suppress("UNCHECKED_CAST")
                        tx.set(friendshipRef, friendRaw.filterValues { it != null } as Map<String, Any>)
                    }
                    true
                } else {
                    tx.update(meetingRef, meetingUpdates)
                    false
                }
            }.await()
            Result.success(becameCompleted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun expireMeeting(meetingId: String): Result<Unit> {
        val path = "meetings/$meetingId"
        return try {
            val uid = requireUserId()
            require(meetingId.isNotBlank()) { "Invalid meetup ID." }
            val ref = db.collection("meetings").document(meetingId)

            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists()) throw IllegalStateException("Meetup not found.")
                val requesterId = snap.getString("requesterId") ?: ""
                val hostId = snap.getString("hostId") ?: ""
                val currentStatus = MeetingStatus.fromRaw(snap.getString("status") ?: "PENDING")
                val expiresAtMillis = snap.getTimestamp("expiresAt")?.toDate()?.time
                val decision = MeetupLifecycle.canTransitionMeeting(
                    actorUid = uid,
                    requesterId = requesterId,
                    hostId = hostId,
                    currentStatus = currentStatus,
                    targetStatus = MeetingStatus.EXPIRED,
                    expiresAtMillis = expiresAtMillis,
                    nowMillis = System.currentTimeMillis()
                )
                if (!decision.allowed) {
                    throw IllegalStateException(decision.reason ?: "Meetup has not expired yet.")
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to MeetingStatus.EXPIRED.name,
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
                val requesterId = snap.getString("requesterId") ?: ""
                val hostId = snap.getString("hostId") ?: ""
                val currentStatus = MeetingStatus.fromRaw(snap.getString("status") ?: "PENDING")
                val expiresAtMillis = snap.getTimestamp("expiresAt")?.toDate()?.time
                val decision = MeetupLifecycle.canTransitionMeeting(
                    actorUid = uid,
                    requesterId = requesterId,
                    hostId = hostId,
                    currentStatus = currentStatus,
                    targetStatus = MeetingStatus.CANCELLED,
                    expiresAtMillis = expiresAtMillis,
                    nowMillis = System.currentTimeMillis()
                )
                if (!decision.allowed) {
                    throw IllegalStateException(decision.reason ?: "This meetup request can no longer be cancelled.")
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to MeetingStatus.CANCELLED.name,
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
