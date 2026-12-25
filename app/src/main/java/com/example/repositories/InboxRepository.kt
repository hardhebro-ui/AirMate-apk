package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.domain.MeetingStatus
import com.example.domain.MeetupLifecycle
import com.example.messaging.ChatLogic
import com.example.models.AppNotification
import com.example.models.ChatMessage
import com.example.models.Conversation
import com.example.models.Friendship
import com.example.models.MeetingRequest
import com.example.notifications.DispatchEventType
import com.example.notifications.NotificationDispatchRepository
import com.google.firebase.Timestamp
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
import java.util.Date

data class MessagesPage(
    val messages: List<ChatMessage>,
    val oldestSnapshot: DocumentSnapshot?,
    val hasMore: Boolean
)

class InboxRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val notificationDispatcher: NotificationDispatchRepository? = null
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing Firestore.")

    fun observeConversations(userId: String): Flow<List<Conversation>> =
        db.collection("conversations")
            .whereArrayContains("participantUids", userId)
            .limit(50)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(Conversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.updatedAt?.toDate()?.time ?: it.createdAt?.toDate()?.time ?: 0L }
            }

    /**
     * Reuses an existing canonical 1:1 conversation or creates one atomically.
     * Does not auto-create friendships and enforces canonical sorted IDs to prevent duplicates.
     */
    suspend fun getOrCreateDirectConversation(
        otherUid: String,
        title: String
    ): Result<Conversation> {
        var path = "conversations"
        return try {
            val uid = requireUserId()
            require(otherUid.isNotBlank() && otherUid != uid) { "Cannot start a conversation with this user." }
            val conversationId = ChatLogic.canonicalDirectConversationId(uid, otherUid)
            val pair = ChatLogic.canonicalParticipantPair(uid, otherUid)
            val safeTitle = title.trim().ifBlank { "AirMate Chat" }.take(ChatLogic.MAX_TITLE_LENGTH)
            val convRef = db.collection("conversations").document(conversationId)
            path = convRef.path

            val existing = convRef.get().await()
            if (existing.exists()) {
                val conv = existing.toObject(Conversation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    ?: throw IllegalStateException("Conversation could not be loaded.")
                check(uid in conv.participantUids) { "You do not have access to this conversation." }
                return Result.success(conv.copy(id = conversationId))
            }

            db.runTransaction { tx ->
                val snap = tx.get(convRef)
                if (!snap.exists()) {
                    tx.set(
                        convRef,
                        mapOf(
                            "participantUids" to pair,
                            "title" to safeTitle,
                            "lastMessage" to "",
                            "lastSenderId" to uid,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.await()

            Result.success(
                Conversation(
                    id = conversationId,
                    participantUids = pair,
                    title = safeTitle,
                    lastMessage = "",
                    lastSenderId = uid
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeLatestMessages(
        conversationId: String,
        pageSize: Long = ChatLogic.PAGE_SIZE
    ): Flow<MessagesPage> =
        db.collection("conversations")
            .document(conversationId)
            .collection("messages")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(pageSize)
            .snapshots()
            .map { snapshot ->
                val messages = snapshot.toObjects(ChatMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                MessagesPage(
                    messages = messages,
                    oldestSnapshot = snapshot.documents.lastOrNull(),
                    hasMore = snapshot.documents.size >= pageSize
                )
            }

    suspend fun loadOlderMessages(
        conversationId: String,
        afterSnapshot: DocumentSnapshot,
        pageSize: Long = ChatLogic.PAGE_SIZE
    ): Result<MessagesPage> {
        val path = "conversations/$conversationId/messages"
        return try {
            requireUserId()
            require(conversationId.isNotBlank()) { "Invalid conversation." }
            val snapshot = db.collection("conversations")
                .document(conversationId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .startAfter(afterSnapshot)
                .limit(pageSize)
                .get()
                .await()
            val messages = snapshot.toObjects(ChatMessage::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            Result.success(
                MessagesPage(
                    messages = messages,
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

    /**
     * Atomically writes a chat message using a stable clientMessageId (idempotent retries)
     * and updates parent conversation preview metadata.
     */
    suspend fun sendMessage(
        conversationId: String,
        clientMessageId: String,
        rawText: String
    ): Result<Unit> {
        val path = "conversations/$conversationId/messages/$clientMessageId"
        return try {
            val uid = requireUserId()
            require(conversationId.isNotBlank() && clientMessageId.isNotBlank()) { "Invalid message reference." }
            val validationError = ChatLogic.validateMessageText(rawText)
            if (validationError != null) {
                return Result.failure(IllegalArgumentException(validationError))
            }
            val cleanText = rawText.trim()
            val preview = ChatLogic.normalizeLastMessagePreview(cleanText)

            val convRef = db.collection("conversations").document(conversationId)
            val msgRef = convRef.collection("messages").document(clientMessageId)

            db.runTransaction { tx ->
                val convSnap = tx.get(convRef)
                if (!convSnap.exists()) {
                    throw IllegalStateException("This conversation is no longer available.")
                }
                @Suppress("UNCHECKED_CAST")
                val participants = (convSnap.get("participantUids") as? List<String>).orEmpty()
                if (uid !in participants) {
                    throw IllegalStateException("You are not a participant in this conversation.")
                }
                val existingMsg = tx.get(msgRef)
                if (existingMsg.exists()) {
                    // Idempotent retry: already persisted.
                    return@runTransaction
                }
                tx.set(
                    msgRef,
                    mapOf(
                        "conversationId" to conversationId,
                        "senderId" to uid,
                        "participantUids" to participants,
                        "text" to cleanText,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                )
                tx.update(
                    convRef,
                    mapOf(
                        "lastMessage" to preview,
                        "lastSenderId" to uid,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()

            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.CHAT_MESSAGE,
                sourceIds = mapOf(
                    "conversationId" to conversationId,
                    "messageId" to clientMessageId
                ),
                idempotencyKey = clientMessageId
            )

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    fun observeMeetingRequests(userId: String): Flow<List<MeetingRequest>> =
        db.collection("meetings")
            .whereArrayContains("participantUids", userId)
            .limit(100)
            .snapshots()
            .map { it.toObjects(MeetingRequest::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }

    fun observeFriendships(userId: String): Flow<List<Friendship>> =
        db.collection("friendships")
            .whereArrayContains("participantUids", userId)
            .limit(100)
            .snapshots()
            .map { it.toObjects(Friendship::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }

    fun observeNotifications(userId: String): Flow<List<AppNotification>> =
        db.collection("notifications")
            .whereEqualTo("userId", userId)
            .limit(50)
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

            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.MEETUP_REQUEST,
                sourceIds = mapOf("meetingId" to meetingId),
                idempotencyKey = "req_$meetingId"
            )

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
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.MEETUP_STATUS,
                sourceIds = mapOf("meetingId" to meetingId),
                idempotencyKey = targetStatus.name
            )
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
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.MEETUP_STATUS,
                sourceIds = mapOf("meetingId" to meetingId),
                idempotencyKey = MeetingStatus.IN_PROGRESS.name
            )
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

            val outcomePair = db.runTransaction { tx ->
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
                    true to friendshipId
                } else {
                    tx.update(meetingRef, meetingUpdates)
                    false to null
                }
            }.await()
            val (becameCompleted, createdFriendshipId) = outcomePair
            if (becameCompleted && !createdFriendshipId.isNullOrBlank()) {
                notificationDispatcher?.dispatchAsync(
                    eventType = DispatchEventType.FRIENDSHIP_VERIFIED,
                    sourceIds = mapOf("friendshipId" to createdFriendshipId),
                    idempotencyKey = "friend_$createdFriendshipId"
                )
            }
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
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.MEETUP_STATUS,
                sourceIds = mapOf("meetingId" to meetingId),
                idempotencyKey = MeetingStatus.EXPIRED.name
            )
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
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.MEETUP_STATUS,
                sourceIds = mapOf("meetingId" to meetingId),
                idempotencyKey = MeetingStatus.CANCELLED.name
            )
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
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.SAFETY_REPORT_ACK,
                sourceIds = mapOf("reportId" to docRef.id),
                idempotencyKey = "rep_${docRef.id}"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }
}
