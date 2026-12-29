package com.example.repositories

import android.graphics.Bitmap
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.common.sanitizePublicPhotoUrl
import com.example.domain.EventCommentKind
import com.example.domain.EventInteractionPolicy
import com.example.domain.MeetupLifecycle
import com.example.location.LocationHelper
import com.example.models.CompanyActivity
import com.example.models.EventAttendee
import com.example.models.EventBannerDoc
import com.example.models.EventCategory
import com.example.models.EventComment
import com.example.models.EventInvitation
import com.example.models.EventMemory
import com.example.models.MediaType
import com.example.models.PostBookmark
import com.example.models.SocialEvent
import com.example.models.SocialPost
import com.example.models.UserAvailability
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.Date

data class PostsPage(
    val posts: List<SocialPost>,
    val lastSnapshot: DocumentSnapshot?,
    val hasMore: Boolean
)

data class PublicEventsSnapshotResult(
    val events: List<SocialEvent>,
    val rawDocCount: Int,
    val skippedMalformedCount: Int,
    val fromCache: Boolean,
    val hasPendingWrites: Boolean
)

data class EventCommentsPage(
    val comments: List<EventComment>,
    val hasMore: Boolean
)

data class EventMemoriesPage(
    val memories: List<EventMemory>,
    val hasMore: Boolean
)

class DiscoveryRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth,
    private val notificationDispatcher: NotificationDispatchRepository? = null
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before writing to Firestore.")

    companion object {
        const val DISCOVERY_LOG_TAG = "AirMateDiscovery"
        const val PUBLIC_EVENTS_LIMIT = 500L
    }

    private fun safeDeserializeEvent(doc: DocumentSnapshot): SocialEvent? {
        return try {
            doc.toObject(SocialEvent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                ?.takeIf { it.id.isNotBlank() || doc.id.isNotBlank() }
                ?.let { if (it.id.isBlank()) it.copy(id = doc.id) else it }
        } catch (e: Exception) {
            android.util.Log.w(
                DISCOVERY_LOG_TAG,
                "stage=event_deserialize_fallback docId=${doc.id} errorClass=${e.javaClass.simpleName}"
            )
            fallbackDeserializeEvent(doc)
        }
    }

    private fun fallbackDeserializeEvent(doc: DocumentSnapshot): SocialEvent? {
        val data = doc.data ?: return null
        val lat = (data["coarseLat"] as? Number)?.toDouble() ?: return null
        val lng = (data["coarseLng"] as? Number)?.toDouble() ?: return null
        if (!LocationHelper.isValidCoordinatePair(lat, lng)) return null
        val title = (data["title"] as? String)?.trim().orEmpty()
        if (title.isEmpty()) return null
        val startMillis = (data["startTimeMillis"] as? Number)?.toLong()
            ?: (data["startTimestamp"] as? Timestamp)?.toDate()?.time
        val endMillis = (data["endTimeMillis"] as? Number)?.toLong()
            ?: (data["endTimestamp"] as? Timestamp)?.toDate()?.time
        val startTs = data["startTimestamp"] as? Timestamp
        val endTs = data["endTimestamp"] as? Timestamp
        val startedAt = data["startedAt"] as? Timestamp
        val cancelledAt = data["cancelledAt"] as? Timestamp
        val createdAt = data["createdAt"] as? Timestamp
        val updatedAt = data["updatedAt"] as? Timestamp
        return SocialEvent(
            id = doc.id,
            hostId = (data["hostId"] as? String).orEmpty(),
            hostName = (data["hostName"] as? String)?.ifBlank { "AirMate Host" } ?: "AirMate Host",
            hostPhotoUrl = data["hostPhotoUrl"] as? String,
            title = title,
            description = (data["description"] as? String).orEmpty(),
            category = (data["category"] as? String)?.ifBlank { EventCategory.COFFEE.name } ?: EventCategory.COFFEE.name,
            areaLabel = (data["areaLabel"] as? String).orEmpty(),
            coarseLat = lat,
            coarseLng = lng,
            visibility = (data["visibility"] as? String)?.trim()?.uppercase()?.ifBlank { "PUBLIC" } ?: "PUBLIC",
            attendeeCount = (data["attendeeCount"] as? Number)?.toLong() ?: 1L,
            maxAttendees = (data["maxAttendees"] as? Number)?.toLong() ?: 20L,
            scheduledLabel = (data["scheduledLabel"] as? String)?.ifBlank { "Soon" } ?: "Soon",
            startTimeMillis = startMillis,
            endTimeMillis = endMillis,
            startTimestamp = startTs,
            endTimestamp = endTs,
            startedAt = startedAt,
            venueLabel = data["venueLabel"] as? String,
            contributionDetails = data["contributionDetails"] as? String,
            rules = data["rules"] as? String,
            hasBanner = data["hasBanner"] as? Boolean ?: false,
            bannerUrl = data["bannerUrl"] as? String,
            requiresApproval = data["requiresApproval"] as? Boolean ?: false,
            status = (data["status"] as? String)?.trim()?.uppercase()?.ifBlank { "ACTIVE" } ?: "ACTIVE",
            cancelledAt = cancelledAt,
            createdAt = createdAt,
            updatedAt = updatedAt
        )
    }

    // Aligned with firestore.rules: allow list when visibility == 'PUBLIC'
    // Single-field equality query requires no composite index; sorted newest-first client-side.
    fun observePublicEventsWithMeta(): Flow<PublicEventsSnapshotResult> {
        val hasAuth = auth.currentUser != null
        android.util.Log.i(
            DISCOVERY_LOG_TAG,
            "stage=public_events_query_start path=events filter=visibility==PUBLIC limit=$PUBLIC_EVENTS_LIMIT hasAuth=$hasAuth"
        )
        return db.collection("events")
            .whereEqualTo("visibility", "PUBLIC")
            .limit(PUBLIC_EVENTS_LIMIT)
            .snapshots()
            .map { snapshot ->
                var skipped = 0
                val parsed = snapshot.documents.mapNotNull { doc ->
                    val ev = safeDeserializeEvent(doc)
                    if (ev == null) skipped++
                    ev
                }.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                android.util.Log.i(
                    DISCOVERY_LOG_TAG,
                    "stage=public_events_snapshot path=events docCount=${snapshot.documents.size} parsedCount=${parsed.size} skippedMalformed=$skipped fromCache=${snapshot.metadata.isFromCache} hasPendingWrites=${snapshot.metadata.hasPendingWrites()} hasAuth=${auth.currentUser != null}"
                )
                PublicEventsSnapshotResult(
                    events = parsed,
                    rawDocCount = snapshot.documents.size,
                    skippedMalformedCount = skipped,
                    fromCache = snapshot.metadata.isFromCache,
                    hasPendingWrites = snapshot.metadata.hasPendingWrites()
                )
            }
    }

    fun observePublicEvents(): Flow<List<SocialEvent>> =
        observePublicEventsWithMeta().map { it.events }

    // Aligned with firestore.rules: allow list when hostId == request.auth.uid (includes PRIVATE events)
    fun observeMyHostedEvents(hostUid: String): Flow<List<SocialEvent>> {
        android.util.Log.i(
            DISCOVERY_LOG_TAG,
            "stage=hosted_events_query_start path=events filter=hostId==self limit=100 hasAuth=${auth.currentUser != null}"
        )
        return db.collection("events")
            .whereEqualTo("hostId", hostUid)
            .limit(100)
            .snapshots()
            .map { snapshot ->
                var skipped = 0
                val parsed = snapshot.documents.mapNotNull { doc ->
                    val ev = safeDeserializeEvent(doc)
                    if (ev == null) skipped++
                    ev
                }.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                android.util.Log.i(
                    DISCOVERY_LOG_TAG,
                    "stage=hosted_events_snapshot path=events docCount=${snapshot.documents.size} parsedCount=${parsed.size} skippedMalformed=$skipped fromCache=${snapshot.metadata.isFromCache} hasPendingWrites=${snapshot.metadata.hasPendingWrites()}"
                )
                parsed
            }
    }

    suspend fun getEventById(eventId: String): Result<SocialEvent?> {
        val path = "events/$eventId"
        return try {
            requireUserId()
            if (eventId.isBlank()) return Result.success(null)
            val snap = db.collection("events").document(eventId).get().await()
            val event = if (snap.exists()) {
                snap.toObject(SocialEvent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else {
                null
            }
            Result.success(event)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    // Aligned with firestore.rules: allow list when status == 'OPEN'
    fun observeOpenActivities(): Flow<List<CompanyActivity>> =
        db.collection("activities")
            .whereEqualTo("status", "OPEN")
            .limit(100)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(CompanyActivity::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    // Aligned with firestore.rules: allow list when optedIn == true
    fun observeOptedInPeople(): Flow<List<UserAvailability>> =
        db.collection("userAvailability")
            .whereEqualTo("optedIn", true)
            .limit(100)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(UserAvailability::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    // Aligned with firestore.rules: allow list when visibility == 'PUBLIC'
    // Ordered newest-first (composite index declared in firestore.indexes.json)
    fun observePublicPosts(pageSize: Long = 20L): Flow<PostsPage> =
        db.collection("posts")
            .whereEqualTo("visibility", "PUBLIC")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(pageSize)
            .snapshots()
            .map { snapshot ->
                val posts = snapshot.toObjects(SocialPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                PostsPage(
                    posts = posts,
                    lastSnapshot = snapshot.documents.lastOrNull(),
                    hasMore = snapshot.documents.size >= pageSize
                )
            }

    suspend fun loadMorePublicPosts(
        afterSnapshot: DocumentSnapshot,
        pageSize: Long = 20L
    ): Result<PostsPage> {
        val path = "posts"
        return try {
            requireUserId()
            val snapshot = db.collection("posts")
                .whereEqualTo("visibility", "PUBLIC")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .startAfter(afterSnapshot)
                .limit(pageSize)
                .get()
                .await()
            val posts = snapshot.toObjects(SocialPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            Result.success(
                PostsPage(
                    posts = posts,
                    lastSnapshot = snapshot.documents.lastOrNull(),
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
     * Checks which of the provided post IDs are liked by the current user via bounded one-shot reads
     * (avoids opening N real-time listeners per feed page).
     */
    suspend fun fetchLikedPostIds(postIds: List<String>): Result<Set<String>> {
        return try {
            val uid = requireUserId()
            val uniqueIds = postIds.filter { it.isNotBlank() }.distinct().take(50)
            if (uniqueIds.isEmpty()) return Result.success(emptySet())
            val liked = coroutineScope {
                uniqueIds.map { postId ->
                    async {
                        runCatching {
                            val snap = db.collection("posts")
                                .document(postId)
                                .collection("likes")
                                .document(uid)
                                .get()
                                .await()
                            if (snap.exists()) postId else null
                        }.getOrNull()
                    }
                }.awaitAll().filterNotNull().toSet()
            }
            Result.success(liked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "posts/likes")
            Result.failure(e)
        }
    }

    /**
     * Atomically toggles a single user's like on an eligible post and updates likesCount.
     * Prevents duplicate likes, negative counts, and liking deleted/unavailable posts.
     */
    suspend fun togglePostLike(postId: String): Result<Boolean> {
        val path = "posts/$postId/likes"
        return try {
            val uid = requireUserId()
            require(postId.isNotBlank()) { "Invalid post." }
            val postRef = db.collection("posts").document(postId)
            val likeRef = postRef.collection("likes").document(uid)

            val nowLiked = db.runTransaction { tx ->
                val postSnap = tx.get(postRef)
                if (!postSnap.exists()) {
                    throw IllegalStateException("This post is no longer available.")
                }
                val visibility = postSnap.getString("visibility") ?: "PUBLIC"
                val authorId = postSnap.getString("authorId") ?: ""
                if (visibility != "PUBLIC" && authorId != uid) {
                    throw IllegalStateException("You cannot like this post.")
                }
                val currentCount = (postSnap.getLong("likesCount") ?: 0L).coerceAtLeast(0L)
                val likeSnap = tx.get(likeRef)
                if (likeSnap.exists()) {
                    tx.delete(likeRef)
                    tx.update(
                        postRef,
                        mapOf(
                            "likesCount" to (currentCount - 1L).coerceAtLeast(0L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    false
                } else {
                    tx.set(
                        likeRef,
                        mapOf(
                            "postId" to postId,
                            "userId" to uid,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                    )
                    tx.update(
                        postRef,
                        mapOf(
                            "likesCount" to (currentCount + 1L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    true
                }
            }.await()

            if (nowLiked) {
                notificationDispatcher?.dispatchAsync(
                    eventType = DispatchEventType.POST_LIKE,
                    sourceIds = mapOf("postId" to postId),
                    idempotencyKey = "like_${postId}_$uid"
                )
            }

            Result.success(nowLiked)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    // --- Owner-only private post bookmarks (users/{uid}/bookmarks/{postId}) ---

    fun observeBookmarks(userId: String, limitCount: Long = 50L): Flow<List<PostBookmark>> =
        db.collection("users")
            .document(userId)
            .collection("bookmarks")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(limitCount)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(PostBookmark::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    suspend fun setPostBookmarked(postId: String, bookmarked: Boolean): Result<Unit> {
        var path = "users/unknown/bookmarks/$postId"
        return try {
            val uid = requireUserId()
            require(postId.isNotBlank()) { "Invalid post." }
            val ref = db.collection("users").document(uid).collection("bookmarks").document(postId)
            path = ref.path
            if (bookmarked) {
                val postSnap = db.collection("posts").document(postId).get().await()
                if (!postSnap.exists()) {
                    throw IllegalStateException("This post is no longer available.")
                }
                ref.set(
                    mapOf(
                        "userId" to uid,
                        "postId" to postId,
                        "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            } else {
                ref.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    /**
     * Fetches saved posts by ID cleanly, returning a map of postId -> SocialPost? (null if deleted/inaccessible).
     */
    suspend fun fetchPostsByIds(postIds: List<String>): Result<Map<String, SocialPost?>> {
        return try {
            requireUserId()
            val unique = postIds.filter { it.isNotBlank() }.distinct().take(50)
            if (unique.isEmpty()) return Result.success(emptyMap())
            val results = coroutineScope {
                unique.map { postId ->
                    async {
                        val post = runCatching {
                            val snap = db.collection("posts").document(postId).get().await()
                            if (snap.exists()) {
                                snap.toObject(SocialPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                            } else {
                                null
                            }
                        }.getOrNull()
                        postId to post
                    }
                }.awaitAll().toMap()
            }
            Result.success(results)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "posts")
            Result.failure(e)
        }
    }

    fun observeMyEventAttendance(eventId: String, userId: String): Flow<EventAttendee?> =
        db.collection("events")
            .document(eventId)
            .collection("attendees")
            .document(userId)
            .snapshots()
            .map { snap ->
                if (snap.exists()) {
                    snap.toObject(EventAttendee::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                } else {
                    null
                }
            }

    fun observeEventAttendees(eventId: String, hostView: Boolean): Flow<List<EventAttendee>> {
        val base = db.collection("events").document(eventId).collection("attendees")
        val query = if (hostView) base else base.whereEqualTo("status", "APPROVED")
        return query.snapshots().map { snap ->
            snap.toObjects(EventAttendee::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
    }

    // --- Event Banners (eventBanners/{eventId}, compressed Base64 JPEG <= 300 KB) ---

    suspend fun saveEventBanner(eventId: String, encoded: EncodedImage): Result<Bitmap?> {
        val path = "eventBanners/$eventId"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank()) { "Invalid event ID." }
            require(encoded.mimeType == Base64ImageHelper.MIME_JPEG) { "Banner must be JPEG." }
            require(encoded.byteSize in 1..Base64ImageHelper.BANNER_MAX_BYTES) {
                "Event banner must be 300 KB or smaller."
            }
            require(encoded.imageBase64.length <= Base64ImageHelper.BANNER_MAX_BASE64_CHARS) {
                "Encoded banner exceeds size limit."
            }
            require(
                encoded.width in 1..Base64ImageHelper.BANNER_MAX_WIDTH &&
                    encoded.height in 1..Base64ImageHelper.BANNER_MAX_HEIGHT
            ) {
                "Banner dimensions must be at most 1200x600 px."
            }
            val payload = mapOf(
                "eventId" to eventId,
                "hostId" to uid,
                "imageBase64" to encoded.imageBase64,
                "mimeType" to encoded.mimeType,
                "byteSize" to encoded.byteSize.toLong(),
                "width" to encoded.width.toLong(),
                "height" to encoded.height.toLong(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            db.collection("eventBanners").document(eventId).set(payload).await()
            val bitmap = Base64ImageHelper.decodeBase64ToBitmap(
                encoded.imageBase64,
                Base64ImageHelper.BANNER_MAX_BYTES
            )
            if (bitmap != null) {
                Base64ImageHelper.putCachedBannerBitmap(eventId, bitmap)
            }
            Result.success(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun getEventBannerBitmap(eventId: String, forceRefresh: Boolean = false): Result<Bitmap?> {
        val path = "eventBanners/$eventId"
        return try {
            requireUserId()
            if (eventId.isBlank()) return Result.success(null)
            if (!forceRefresh) {
                Base64ImageHelper.getCachedBannerBitmap(eventId)?.let { cached ->
                    return Result.success(cached)
                }
            }
            val snap = db.collection("eventBanners").document(eventId).get().await()
            if (!snap.exists()) {
                Base64ImageHelper.removeCachedBannerBitmap(eventId)
                return Result.success(null)
            }
            val doc = snap.toObject(EventBannerDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val bitmap = Base64ImageHelper.decodeBase64ToBitmap(
                doc?.imageBase64,
                Base64ImageHelper.BANNER_MAX_BYTES
            )
            if (bitmap != null) {
                Base64ImageHelper.putCachedBannerBitmap(eventId, bitmap)
            }
            Result.success(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun deleteEventBanner(eventId: String): Result<Unit> {
        val path = "eventBanners/$eventId"
        return try {
            requireUserId()
            if (eventId.isBlank()) return Result.success(Unit)
            db.collection("eventBanners").document(eventId).delete().await()
            Base64ImageHelper.removeCachedBannerBitmap(eventId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    // --- Event RSVP ---

    suspend fun joinOrRequestEvent(
        event: SocialEvent,
        displayName: String,
        photoUrl: String?
    ): Result<String> {
        var path = "events/${event.id}/attendees"
        return try {
            val uid = requireUserId()
            require(event.id.isNotBlank() && !event.sampleData) { "Cannot RSVP to a sample preview event." }
            require(event.hostId != uid) { "You are the host of this event." }

            val eventRef = db.collection("events").document(event.id)
            val attendeeRef = eventRef.collection("attendees").document(uid)
            path = attendeeRef.path
            val safePhoto = sanitizePublicPhotoUrl(photoUrl)

            val resultingStatus = db.runTransaction { tx ->
                val eventSnap = tx.get(eventRef)
                if (!eventSnap.exists()) {
                    throw IllegalStateException("This event no longer exists.")
                }
                val existingAtt = tx.get(attendeeRef)
                val liveHostId = eventSnap.getString("hostId") ?: event.hostId
                val liveStatus = eventSnap.getString("status") ?: "ACTIVE"
                val liveCount = eventSnap.getLong("attendeeCount") ?: 0L
                val liveMax = eventSnap.getLong("maxAttendees") ?: 1L
                val liveEndMillis = eventSnap.getLong("endTimeMillis")
                val requiresApproval = eventSnap.getBoolean("requiresApproval") ?: false

                val decision = MeetupLifecycle.canJoinEvent(
                    userId = uid,
                    hostId = liveHostId,
                    eventStatus = liveStatus,
                    attendeeCount = liveCount,
                    maxAttendees = liveMax,
                    endTimeMillis = liveEndMillis,
                    existingAttendeeStatus = if (existingAtt.exists()) existingAtt.getString("status") ?: "APPROVED" else null,
                    nowMillis = System.currentTimeMillis()
                )
                if (!decision.allowed) {
                    throw IllegalStateException(decision.reason ?: "Cannot join this event.")
                }

                val desiredStatus = if (requiresApproval) "REQUESTED" else "APPROVED"
                val payload = mutableMapOf<String, Any?>(
                    "eventId" to event.id,
                    "userId" to uid,
                    "displayName" to displayName.trim().ifBlank { "AirMate Member" }.take(80),
                    "photoUrl" to safePhoto,
                    "status" to desiredStatus,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                @Suppress("UNCHECKED_CAST")
                tx.set(attendeeRef, payload.filterValues { it != null } as Map<String, Any>)
                if (desiredStatus == "APPROVED") {
                    tx.update(
                        eventRef,
                        mapOf(
                            "attendeeCount" to liveCount + 1L,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                desiredStatus
            }.await()

            val joinKey = com.example.notifications.NotificationDispatchLogic.buildEventJoinIdempotencyKey(
                eventId = event.id,
                actorUid = uid,
                resultingStatus = resultingStatus,
                attemptMillis = System.currentTimeMillis()
            )
            if (notificationDispatcher != null) {
                android.util.Log.i(
                    "AirMateNotifDispatch",
                    "stage=event_join_committed status=$resultingStatus invoking_dispatch=true"
                )
                notificationDispatcher.dispatchAsync(
                    eventType = DispatchEventType.EVENT_JOIN,
                    sourceIds = mapOf("eventId" to event.id),
                    idempotencyKey = joinKey
                )
            } else {
                android.util.Log.w(
                    "AirMateNotifDispatch",
                    "stage=event_join_committed status=$resultingStatus invoking_dispatch=false reason=null_dispatcher"
                )
            }

            Result.success(resultingStatus)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun leaveEvent(eventId: String): Result<Unit> {
        var path = "events/$eventId/attendees"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank()) { "Invalid event ID." }
            val eventRef = db.collection("events").document(eventId)
            val attendeeRef = eventRef.collection("attendees").document(uid)
            path = attendeeRef.path

            db.runTransaction { tx ->
                val eventSnap = tx.get(eventRef)
                val attSnap = tx.get(attendeeRef)
                if (!attSnap.exists()) return@runTransaction
                val wasApproved = attSnap.getString("status") == "APPROVED"
                tx.delete(attendeeRef)
                if (wasApproved && eventSnap.exists()) {
                    val liveCount = eventSnap.getLong("attendeeCount") ?: 0L
                    if (liveCount > 0L) {
                        tx.update(
                            eventRef,
                            mapOf(
                                "attendeeCount" to liveCount - 1L,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                }
            }.await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_LEAVE,
                sourceIds = mapOf("eventId" to eventId),
                idempotencyKey = "leave_${eventId}_${System.currentTimeMillis() / 60_000L}"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun respondToEventAttendee(
        eventId: String,
        attendeeUid: String,
        approve: Boolean
    ): Result<Unit> {
        val path = "events/$eventId/attendees/$attendeeUid"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank() && attendeeUid.isNotBlank()) { "Invalid attendee details." }
            val eventRef = db.collection("events").document(eventId)
            val attendeeRef = eventRef.collection("attendees").document(attendeeUid)
            val newStatus = if (approve) "APPROVED" else "DECLINED"

            db.runTransaction { tx ->
                val eventSnap = tx.get(eventRef)
                if (!eventSnap.exists() || eventSnap.getString("hostId") != uid) {
                    throw IllegalStateException("Only the event host can manage attendee requests.")
                }
                val attSnap = tx.get(attendeeRef)
                if (!attSnap.exists()) {
                    throw IllegalStateException("Attendee record no longer exists.")
                }
                val oldStatus = attSnap.getString("status") ?: "REQUESTED"
                val liveStatus = eventSnap.getString("status") ?: "ACTIVE"
                val liveCount = eventSnap.getLong("attendeeCount") ?: 0L
                val liveMax = eventSnap.getLong("maxAttendees") ?: 1L

                if (oldStatus == newStatus) return@runTransaction

                if (approve) {
                    if (liveStatus != "ACTIVE") {
                        throw IllegalStateException("Cannot approve attendees for an inactive event.")
                    }
                    if (oldStatus != "APPROVED" && liveCount >= liveMax) {
                        throw IllegalStateException("This event is already at full capacity.")
                    }
                }

                tx.update(
                    attendeeRef,
                    mapOf(
                        "status" to newStatus,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )

                val delta = when {
                    oldStatus != "APPROVED" && newStatus == "APPROVED" -> 1L
                    oldStatus == "APPROVED" && newStatus != "APPROVED" -> -1L
                    else -> 0L
                }
                if (delta != 0L) {
                    val nextCount = (liveCount + delta).coerceIn(0L, liveMax)
                    tx.update(
                        eventRef,
                        mapOf(
                            "attendeeCount" to nextCount,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_RSVP_STATUS,
                sourceIds = mapOf(
                    "eventId" to eventId,
                    "attendeeUid" to attendeeUid
                ),
                idempotencyKey = "rsvp_${eventId}_${attendeeUid}_$newStatus"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Event Create / Edit / Cancel ---

    suspend fun createEvent(
        title: String,
        description: String,
        category: EventCategory,
        areaLabel: String,
        coarseLat: Double,
        coarseLng: Double,
        maxAttendees: Long,
        scheduledLabel: String,
        hostName: String,
        hostPhotoUrl: String?,
        requiresApproval: Boolean = false,
        visibility: String = "PUBLIC",
        startTimeMillis: Long? = null,
        endTimeMillis: Long? = null,
        venueLabel: String? = null,
        contributionDetails: String? = null,
        rules: String? = null,
        bannerImage: EncodedImage? = null,
        useVenuePinPrecision: Boolean = false
    ): Result<String> {
        var path = "events"
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim()
            require(cleanTitle.length in 3..100) { "Title must be between 3 and 100 characters." }
            require(coarseLat.isFinite() && coarseLng.isFinite()) { "Invalid coordinates." }
            val safeVisibility = if (visibility.equals("PRIVATE", ignoreCase = true)) "PRIVATE" else "PUBLIC"
            if (startTimeMillis != null && endTimeMillis != null) {
                require(endTimeMillis > startTimeMillis) { "End time must be after start time." }
            }
            val clampedLat = coarseLat.coerceIn(-90.0, 90.0)
            val clampedLng = coarseLng.coerceIn(-180.0, 180.0)
            val (safeLat, safeLng) = if (useVenuePinPrecision) {
                LocationHelper.coarsenEventPin(clampedLat, clampedLng)
            } else {
                LocationHelper.coarsen(clampedLat, clampedLng)
            }
            val docRef = db.collection("events").document()
            path = docRef.path
            val rawMap = mutableMapOf<String, Any?>(
                "hostId" to uid,
                "hostName" to hostName.ifBlank { "AirMate Host" }.take(80),
                "hostPhotoUrl" to sanitizePublicPhotoUrl(hostPhotoUrl),
                "title" to cleanTitle,
                "description" to description.trim().take(1000),
                "category" to category.name,
                "areaLabel" to areaLabel.trim().ifBlank { "Downtown Area" }.take(100),
                "coarseLat" to safeLat,
                "coarseLng" to safeLng,
                "visibility" to safeVisibility,
                "attendeeCount" to 1L,
                "maxAttendees" to maxAttendees.coerceIn(1L, 5000L),
                "scheduledLabel" to scheduledLabel.trim().ifBlank { "Soon" }.take(80),
                "startTimeMillis" to startTimeMillis,
                "endTimeMillis" to endTimeMillis,
                "startTimestamp" to startTimeMillis?.let { Timestamp(Date(it)) },
                "endTimestamp" to endTimeMillis?.let { Timestamp(Date(it)) },
                "venueLabel" to venueLabel?.trim()?.takeIf { it.isNotEmpty() }?.take(120),
                "contributionDetails" to contributionDetails?.trim()?.takeIf { it.isNotEmpty() }?.take(300),
                "rules" to rules?.trim()?.takeIf { it.isNotEmpty() }?.take(500),
                "hasBanner" to false,
                "requiresApproval" to requiresApproval,
                "status" to "ACTIVE",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            val payload = rawMap.filterValues { it != null } as Map<String, Any>
            android.util.Log.i(
                DISCOVERY_LOG_TAG,
                "stage=event_create_attempt path=$path eventId=${docRef.id} visibility=$safeVisibility status=ACTIVE lat=$safeLat lng=$safeLng hasBanner=${bannerImage != null}"
            )
            docRef.set(payload).await()
            android.util.Log.i(
                DISCOVERY_LOG_TAG,
                "stage=event_create_committed path=$path eventId=${docRef.id} visibility=$safeVisibility status=ACTIVE"
            )

            if (bannerImage != null) {
                val bannerRes = saveEventBanner(docRef.id, bannerImage)
                if (bannerRes.isSuccess) {
                    val flagUpdate = runCatching {
                        docRef.update(
                            mapOf(
                                "hasBanner" to true,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                    }
                    if (flagUpdate.isFailure) {
                        val retry = runCatching {
                            docRef.update(
                                mapOf(
                                    "hasBanner" to true,
                                    "updatedAt" to FieldValue.serverTimestamp()
                                )
                            ).await()
                        }
                        if (retry.isFailure) {
                            // Avoid leaving an orphaned banner doc with hasBanner == false
                            deleteEventBanner(docRef.id)
                            retry.exceptionOrNull()?.let { err ->
                                handleFirestoreError(err, OperationType.UPDATE, docRef.path)
                            }
                        }
                    }
                }
            }
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val fsCode = (generateSequence<Throwable>(e) { it.cause }
                .firstOrNull { it is com.google.firebase.firestore.FirebaseFirestoreException } as? com.google.firebase.firestore.FirebaseFirestoreException)
                ?.code?.name ?: "NONE"
            android.util.Log.e(
                DISCOVERY_LOG_TAG,
                "stage=event_create_failed path=$path firestoreCode=$fsCode errorClass=${e.javaClass.simpleName}"
            )
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateEvent(
        eventId: String,
        title: String,
        description: String,
        category: EventCategory,
        areaLabel: String,
        maxAttendees: Long,
        scheduledLabel: String,
        requiresApproval: Boolean,
        visibility: String,
        startTimeMillis: Long?,
        endTimeMillis: Long?,
        venueLabel: String?,
        contributionDetails: String?,
        rules: String?,
        newBanner: EncodedImage?,
        removeBanner: Boolean,
        currentHasBanner: Boolean,
        coarseLat: Double? = null,
        coarseLng: Double? = null
    ): Result<Unit> {
        val path = "events/$eventId"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank()) { "Invalid event ID." }
            val cleanTitle = title.trim()
            require(cleanTitle.length in 3..100) { "Title must be between 3 and 100 characters." }
            val safeVisibility = if (visibility.equals("PRIVATE", ignoreCase = true)) "PRIVATE" else "PUBLIC"
            if (startTimeMillis != null && endTimeMillis != null) {
                require(endTimeMillis > startTimeMillis) { "End time must be after start time." }
            }

            var finalHasBanner = currentHasBanner
            if (removeBanner) {
                deleteEventBanner(eventId).getOrThrow()
                finalHasBanner = false
            } else if (newBanner != null) {
                saveEventBanner(eventId, newBanner).getOrThrow()
                finalHasBanner = true
            }

            val eventRef = db.collection("events").document(eventId)
            val updates = mutableMapOf<String, Any>(
                "title" to cleanTitle,
                "description" to description.trim().take(1000),
                "category" to category.name,
                "areaLabel" to areaLabel.trim().ifBlank { "Downtown Area" }.take(100),
                "maxAttendees" to maxAttendees.coerceIn(1L, 5000L),
                "scheduledLabel" to scheduledLabel.trim().ifBlank { "Soon" }.take(80),
                "requiresApproval" to requiresApproval,
                "visibility" to safeVisibility,
                "hasBanner" to finalHasBanner,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (coarseLat != null && coarseLng != null && LocationHelper.isValidCoordinatePair(coarseLat, coarseLng)) {
                val (safeLat, safeLng) = LocationHelper.coarsenEventPin(coarseLat, coarseLng)
                updates["coarseLat"] = safeLat
                updates["coarseLng"] = safeLng
            }
            updates["startTimeMillis"] = startTimeMillis ?: FieldValue.delete()
            updates["endTimeMillis"] = endTimeMillis ?: FieldValue.delete()
            updates["startTimestamp"] = startTimeMillis?.let { Timestamp(Date(it)) } ?: FieldValue.delete()
            updates["endTimestamp"] = endTimeMillis?.let { Timestamp(Date(it)) } ?: FieldValue.delete()
            updates["venueLabel"] = venueLabel?.trim()?.takeIf { it.isNotEmpty() }?.take(120) ?: FieldValue.delete()
            updates["contributionDetails"] = contributionDetails?.trim()?.takeIf { it.isNotEmpty() }?.take(300) ?: FieldValue.delete()
            updates["rules"] = rules?.trim()?.takeIf { it.isNotEmpty() }?.take(500) ?: FieldValue.delete()

            db.runTransaction { tx ->
                val snap = tx.get(eventRef)
                if (!snap.exists() || snap.getString("hostId") != uid) {
                    throw IllegalStateException("Only the event host can edit this event.")
                }
                tx.update(eventRef, updates)
            }.await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_UPDATED,
                sourceIds = mapOf("eventId" to eventId),
                idempotencyKey = "upd_${eventId}_${System.currentTimeMillis() / 60_000L}"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun cancelEvent(eventId: String): Result<Unit> {
        val path = "events/$eventId"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank()) { "Invalid event ID." }
            val eventRef = db.collection("events").document(eventId)
            db.runTransaction { tx ->
                val snap = tx.get(eventRef)
                if (!snap.exists() || snap.getString("hostId") != uid) {
                    throw IllegalStateException("Only the event host can cancel this event.")
                }
                val currentStatus = snap.getString("status") ?: "ACTIVE"
                if (currentStatus == "COMPLETED") {
                    throw IllegalStateException("Completed events cannot be cancelled.")
                }
                if (currentStatus == "CANCELLED") {
                    // Preserve original server-controlled cancelledAt immutably for retention accuracy.
                    return@runTransaction
                }
                tx.update(
                    eventRef,
                    mapOf(
                        "status" to "CANCELLED",
                        "cancelledAt" to FieldValue.serverTimestamp(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_CANCELLED,
                sourceIds = mapOf("eventId" to eventId),
                idempotencyKey = "cancel_$eventId"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun completeEvent(eventId: String): Result<Unit> {
        val path = "events/$eventId"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank()) { "Invalid event ID." }
            val eventRef = db.collection("events").document(eventId)
            db.runTransaction { tx ->
                val snap = tx.get(eventRef)
                if (!snap.exists() || snap.getString("hostId") != uid) {
                    throw IllegalStateException("Only the event host can mark this event completed.")
                }
                val currentStatus = snap.getString("status") ?: "ACTIVE"
                if (currentStatus != "ACTIVE") {
                    throw IllegalStateException("Only active events can be marked completed.")
                }
                tx.update(
                    eventRef,
                    mapOf(
                        "status" to "COMPLETED",
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }.await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_COMPLETED,
                sourceIds = mapOf("eventId" to eventId),
                idempotencyKey = "complete_$eventId"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    /**
     * Marks an active event as started using a server timestamp (`FieldValue.serverTimestamp()`).
     * Enforced in `firestore.rules`: host-only, ACTIVE-only, immutable once set.
     */
    suspend fun startEvent(eventId: String): Result<Unit> {
        val path = "events/$eventId"
        return try {
            val uid = requireUserId()
            require(eventId.isNotBlank()) { "Invalid event ID." }
            val eventRef = db.collection("events").document(eventId)
            db.runTransaction { tx ->
                val snap = tx.get(eventRef)
                if (!snap.exists() || snap.getString("hostId") != uid) {
                    throw IllegalStateException("Only the event host can start this event.")
                }
                val currentStatus = snap.getString("status") ?: "ACTIVE"
                if (currentStatus != "ACTIVE") {
                    throw IllegalStateException("Only active events can be started.")
                }
                if (snap.getTimestamp("startedAt") != null) {
                    return@runTransaction
                }
                tx.update(
                    eventRef,
                    mapOf(
                        "startedAt" to FieldValue.serverTimestamp(),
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

    // --- Private Event Invitations (eventInvitations/${eventId}_${inviteeUid}) ---

    fun observeMyInvitations(inviteeUid: String): Flow<List<EventInvitation>> =
        db.collection("eventInvitations")
            .whereEqualTo("inviteeId", inviteeUid)
            .snapshots()
            .map { snap ->
                snap.toObjects(EventInvitation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
            }

    fun observeEventInvitations(eventId: String, hostId: String): Flow<List<EventInvitation>> =
        db.collection("eventInvitations")
            .whereEqualTo("eventId", eventId)
            .whereEqualTo("hostId", hostId)
            .snapshots()
            .map { snap ->
                snap.toObjects(EventInvitation::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
            }

    suspend fun inviteUserToEvent(
        event: SocialEvent,
        inviteeUid: String,
        hostName: String,
        inviteeName: String? = null
    ): Result<Unit> {
        val docId = "${event.id}_${inviteeUid}"
        val path = "eventInvitations/$docId"
        return try {
            val uid = requireUserId()
            require(event.hostId == uid) { "Only the event host can send invitations." }
            require(inviteeUid.isNotBlank() && inviteeUid != uid) { "You cannot invite yourself." }
            require(event.status == "ACTIVE") { "Cannot invite users to a cancelled or closed event." }
            require(docId.length <= 128) { "Invalid invitation ID." }

            val invRef = db.collection("eventInvitations").document(docId)
            val raw = mutableMapOf<String, Any?>(
                "eventId" to event.id,
                "eventTitle" to event.title.take(100),
                "hostId" to uid,
                "hostName" to hostName.ifBlank { event.hostName }.ifBlank { "Host" }.take(80),
                "inviteeId" to inviteeUid,
                "inviteeName" to inviteeName?.trim()?.takeIf { it.isNotEmpty() }?.take(80),
                "status" to "PENDING",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            invRef.set(raw.filterValues { it != null } as Map<String, Any>).await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_INVITATION,
                sourceIds = mapOf(
                    "eventId" to event.id,
                    "inviteeUid" to inviteeUid
                ),
                idempotencyKey = "inv_${docId}"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun respondToEventInvitation(eventId: String, accept: Boolean): Result<Unit> {
        var path = "eventInvitations"
        return try {
            val uid = requireUserId()
            val docId = "${eventId}_${uid}"
            path = "eventInvitations/$docId"
            val newStatus = if (accept) "ACCEPTED" else "DECLINED"
            db.collection("eventInvitations").document(docId)
                .update(
                    mapOf(
                        "status" to newStatus,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                .await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_INVITATION_RESPONSE,
                sourceIds = mapOf("eventId" to eventId),
                idempotencyKey = "inv_res_${docId}_$newStatus"
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun revokeEventInvitation(eventId: String, inviteeUid: String): Result<Unit> {
        val docId = "${eventId}_${inviteeUid}"
        val path = "eventInvitations/$docId"
        return try {
            requireUserId()
            db.collection("eventInvitations").document(docId).delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    // --- Pre-Start Conversation & Event Memories (events/{eventId}/comments + eventMemories) ---

    fun observeEventComments(eventId: String, limitCount: Long = 50L): Flow<List<EventComment>> =
        observeEventCommentsPage(eventId, limitCount).map { it.comments }

    fun observeEventCommentsPage(eventId: String, limitCount: Long = 50L): Flow<EventCommentsPage> {
        val safeLimit = limitCount.coerceIn(10L, 500L)
        return db.collection("events")
            .document(eventId)
            .collection("comments")
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .limit(safeLimit)
            .snapshots()
            .map { snap ->
                val list = snap.toObjects(EventComment::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                EventCommentsPage(
                    comments = list,
                    hasMore = snap.documents.size >= safeLimit && safeLimit < 500L
                )
            }
    }

    /**
     * Single-field query (`authorId == userId`) requiring zero composite indexes and zero N+1 calls.
     * Sorted newest-first client-side; expands limit cleanly for pagination.
     */
    fun observeMyEventMemories(userId: String, limitCount: Long = 30L): Flow<EventMemoriesPage> {
        val safeLimit = limitCount.coerceIn(10L, 300L)
        return db.collection("eventMemories")
            .whereEqualTo("authorId", userId)
            .limit(safeLimit)
            .snapshots()
            .map { snap ->
                val list = snap.toObjects(EventMemory::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    .sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
                EventMemoriesPage(
                    memories = list,
                    hasMore = snap.documents.size >= safeLimit && safeLimit < 300L
                )
            }
    }

    suspend fun addEventComment(
        eventId: String,
        authorName: String,
        text: String,
        kind: EventCommentKind = EventCommentKind.CONVERSATION
    ): Result<String> {
        var path = "events/$eventId/comments"
        return try {
            val uid = requireUserId()
            val clean = text.trim()
            require(clean.isNotEmpty()) { "Comment cannot be empty." }
            require(clean.length <= 500) { "Comment must be 500 characters or fewer." }
            val docRef = db.collection("events").document(eventId).collection("comments").document()
            path = docRef.path
            val payload = mapOf(
                "eventId" to eventId,
                "authorId" to uid,
                "authorName" to authorName.trim().ifBlank { "AirMate Member" }.take(80),
                "text" to clean,
                "kind" to kind.raw,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_COMMENT,
                sourceIds = mapOf(
                    "eventId" to eventId,
                    "commentId" to docRef.id
                ),
                idempotencyKey = "cmt_${docRef.id}"
            )
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    /**
     * Publishes a post-start Event Memory atomically to BOTH:
     * 1. `events/{eventId}/comments/{id}` with `kind = "MEMORY"` (event detail stream, moderation, private events)
     * 2. `eventMemories/{id}` (same ID; Profile -> Memories tab with zero N+1 queries)
     *
     * Final lifecycle/start-time enforcement happens on the Firestore server against `request.time`.
     */
    suspend fun publishEventMemory(
        event: SocialEvent,
        authorName: String,
        text: String
    ): Result<String> {
        var path = "events/${event.id}/comments"
        return try {
            val uid = requireUserId()
            require(event.id.isNotBlank() && !event.sampleData) { "Invalid event." }
            val clean = text.trim()
            require(clean.isNotEmpty()) { "Memory cannot be empty." }
            require(clean.length <= 500) { "Memory must be 500 characters or fewer." }
            require(!event.status.equals("CANCELLED", ignoreCase = true)) {
                EventInteractionPolicy.MEMORIES_CANCELLED_MESSAGE
            }
            val safeAuthorName = authorName.trim().ifBlank { "AirMate Member" }.take(80)
            val safeVisibility = if (event.visibility.equals("PRIVATE", ignoreCase = true)) "PRIVATE" else "PUBLIC"

            val commentRef = db.collection("events").document(event.id).collection("comments").document()
            val memoryRef = db.collection("eventMemories").document(commentRef.id)
            path = commentRef.path

            val commentPayload = mapOf(
                "eventId" to event.id,
                "authorId" to uid,
                "authorName" to safeAuthorName,
                "text" to clean,
                "kind" to EventCommentKind.MEMORY.raw,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            val memoryPayload = mapOf(
                "eventId" to event.id,
                "eventTitle" to event.title.trim().take(100),
                "authorId" to uid,
                "authorName" to safeAuthorName,
                "caption" to clean,
                "visibility" to safeVisibility,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )

            db.batch()
                .set(commentRef, commentPayload)
                .set(memoryRef, memoryPayload)
                .commit()
                .await()

            notificationDispatcher?.dispatchAsync(
                eventType = DispatchEventType.EVENT_COMMENT,
                sourceIds = mapOf(
                    "eventId" to event.id,
                    "commentId" to commentRef.id
                ),
                idempotencyKey = "mem_${commentRef.id}"
            )
            Result.success(commentRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateEventComment(
        eventId: String,
        commentId: String,
        text: String,
        syncEventMemory: Boolean = false
    ): Result<Unit> {
        val path = "events/$eventId/comments/$commentId"
        return try {
            val uid = requireUserId()
            val clean = text.trim()
            require(clean.isNotEmpty()) { "Comment cannot be empty." }
            require(clean.length <= 500) { "Comment must be 500 characters or fewer." }
            val commentRef = db.collection("events").document(eventId).collection("comments").document(commentId)
            if (syncEventMemory) {
                val memoryRef = db.collection("eventMemories").document(commentId)
                db.runTransaction { tx ->
                    val memSnap = tx.get(memoryRef)
                    tx.update(
                        commentRef,
                        mapOf(
                            "text" to clean,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                    if (memSnap.exists() && memSnap.getString("authorId") == uid) {
                        tx.update(
                            memoryRef,
                            mapOf(
                                "caption" to clean,
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        )
                    }
                }.await()
            } else {
                commentRef.update(
                    mapOf(
                        "text" to clean,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteEventComment(
        eventId: String,
        commentId: String,
        syncEventMemory: Boolean = false
    ): Result<Unit> {
        val path = "events/$eventId/comments/$commentId"
        return try {
            requireUserId()
            val commentRef = db.collection("events").document(eventId).collection("comments").document(commentId)
            if (syncEventMemory) {
                val memoryRef = db.collection("eventMemories").document(commentId)
                db.runTransaction { tx ->
                    val memSnap = tx.get(memoryRef)
                    tx.delete(commentRef)
                    if (memSnap.exists()) {
                        tx.delete(memoryRef)
                    }
                }.await()
            } else {
                commentRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    // --- Find Company Activities & Text-Only Feed Posts ---

    suspend fun createActivity(
        title: String,
        description: String,
        activityType: String,
        category: String,
        areaLabel: String,
        coarseLat: Double,
        coarseLng: Double,
        neededCount: Long,
        timeLabel: String,
        creatorName: String,
        creatorPhotoUrl: String?,
        scheduledTimeMillis: Long? = null,
        expiresAtMillis: Long? = null,
        useVenuePinPrecision: Boolean = false
    ): Result<String> {
        var path = "activities"
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim()
            require(cleanTitle.length in 3..100) { "Title must be between 3 and 100 characters." }
            require(coarseLat.isFinite() && coarseLng.isFinite()) { "Invalid coordinates." }
            val clampedLat = coarseLat.coerceIn(-90.0, 90.0)
            val clampedLng = coarseLng.coerceIn(-180.0, 180.0)
            val (safeLat, safeLng) = if (useVenuePinPrecision) {
                LocationHelper.coarsenEventPin(clampedLat, clampedLng)
            } else {
                LocationHelper.coarsen(clampedLat, clampedLng)
            }
            val docRef = db.collection("activities").document()
            path = docRef.path
            val normalizedCategory = category.trim().uppercase()
            val safeCategory = if (
                normalizedCategory in setOf(
                    "COFFEE", "DINNER", "PARTY", "FOOD", "SPORTS", "GAMING", "MOVIES", "TRAVEL", "WALKING"
                )
            ) normalizedCategory else "COFFEE"
            val effectiveExpiryMillis = expiresAtMillis ?: (System.currentTimeMillis() + 6L * 60L * 60L * 1000L)
            val rawMap = mutableMapOf<String, Any?>(
                "creatorId" to uid,
                "creatorName" to creatorName.ifBlank { "AirMate Member" }.take(80),
                "creatorPhotoUrl" to sanitizePublicPhotoUrl(creatorPhotoUrl),
                "title" to cleanTitle,
                "description" to description.trim().take(600),
                "activityType" to activityType.trim().ifBlank { "Hangout partner" }.take(60),
                "category" to safeCategory,
                "areaLabel" to areaLabel.trim().ifBlank { "Nearby Area" }.take(100),
                "coarseLat" to safeLat,
                "coarseLng" to safeLng,
                "status" to "OPEN",
                "neededCount" to neededCount.coerceIn(1L, 50L),
                "acceptedCount" to 0L,
                "timeLabel" to timeLabel.trim().ifBlank { "Today" }.take(80),
                "scheduledTimeMillis" to scheduledTimeMillis,
                "expiresAt" to Timestamp(Date(effectiveExpiryMillis)),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            docRef.set(rawMap.filterValues { it != null } as Map<String, Any>).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateActivity(
        activityId: String,
        title: String,
        description: String,
        activityType: String,
        category: String,
        areaLabel: String,
        neededCount: Long,
        timeLabel: String,
        coarseLat: Double? = null,
        coarseLng: Double? = null,
        useVenuePinPrecision: Boolean = false,
        expiresAtMillis: Long? = null
    ): Result<Unit> {
        val path = "activities/$activityId"
        return try {
            val uid = requireUserId()
            require(activityId.isNotBlank()) { "Invalid activity ID." }
            val cleanTitle = title.trim()
            require(cleanTitle.length in 3..100) { "Title must be between 3 and 100 characters." }
            val normalizedCategory = category.trim().uppercase()
            val safeCategory = if (
                normalizedCategory in setOf(
                    "COFFEE", "DINNER", "PARTY", "FOOD", "SPORTS", "GAMING", "MOVIES", "TRAVEL", "WALKING"
                )
            ) normalizedCategory else "COFFEE"
            val ref = db.collection("activities").document(activityId)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists() || snap.getString("creatorId") != uid) {
                    throw IllegalStateException("Only the creator can edit this activity.")
                }
                if (snap.getString("status") == "CLOSED") {
                    throw IllegalStateException("Closed activities cannot be edited.")
                }
                val accepted = snap.getLong("acceptedCount") ?: 0L
                val safeNeeded = neededCount.coerceIn(accepted.coerceAtLeast(1L), 50L)
                val updates = mutableMapOf<String, Any>(
                    "title" to cleanTitle,
                    "description" to description.trim().take(600),
                    "activityType" to activityType.trim().ifBlank { "Hangout partner" }.take(60),
                    "category" to safeCategory,
                    "areaLabel" to areaLabel.trim().ifBlank { "Nearby Area" }.take(100),
                    "neededCount" to safeNeeded,
                    "timeLabel" to timeLabel.trim().ifBlank { "Today" }.take(80),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (coarseLat != null && coarseLng != null && coarseLat.isFinite() && coarseLng.isFinite()) {
                    val clampedLat = coarseLat.coerceIn(-90.0, 90.0)
                    val clampedLng = coarseLng.coerceIn(-180.0, 180.0)
                    val (safeLat, safeLng) = if (useVenuePinPrecision) {
                        LocationHelper.coarsenEventPin(clampedLat, clampedLng)
                    } else {
                        LocationHelper.coarsen(clampedLat, clampedLng)
                    }
                    updates["coarseLat"] = safeLat
                    updates["coarseLng"] = safeLng
                }
                if (expiresAtMillis != null && expiresAtMillis > System.currentTimeMillis()) {
                    updates["expiresAt"] = Timestamp(Date(expiresAtMillis))
                }
                tx.update(ref, updates)
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun cancelActivity(activityId: String): Result<Unit> {
        val path = "activities/$activityId"
        return try {
            val uid = requireUserId()
            require(activityId.isNotBlank()) { "Invalid activity ID." }
            val ref = db.collection("activities").document(activityId)
            db.runTransaction { tx ->
                val snap = tx.get(ref)
                if (!snap.exists() || snap.getString("creatorId") != uid) {
                    throw IllegalStateException("Only the creator can close this activity.")
                }
                if (snap.getString("status") == "CLOSED") {
                    return@runTransaction
                }
                tx.update(
                    ref,
                    mapOf(
                        "status" to "CLOSED",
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

    suspend fun createPost(
        caption: String,
        mediaType: MediaType = MediaType.TEXT,
        locationLabel: String?,
        authorName: String,
        authorUsername: String,
        authorPhotoUrl: String?
    ): Result<String> {
        var path = "posts"
        return try {
            val uid = requireUserId()
            val cleanCaption = caption.trim()
            require(cleanCaption.isNotEmpty()) { "Post text cannot be empty." }
            val docRef = db.collection("posts").document()
            path = docRef.path
            val safeUsername = authorUsername.take(32).ifBlank { "airmate_${uid.take(4)}" }.let {
                if (it.length < 3) "${it}_u" else it
            }
            val rawMap = mutableMapOf<String, Any?>(
                "authorId" to uid,
                "authorName" to authorName.ifBlank { "AirMate Member" }.take(80),
                "authorUsername" to safeUsername,
                "authorPhotoUrl" to sanitizePublicPhotoUrl(authorPhotoUrl),
                "caption" to cleanCaption.take(1000),
                // Build 03B strict media policy: Feed posts are text-only.
                "mediaType" to MediaType.TEXT.name,
                "locationLabel" to locationLabel?.trim()?.takeIf { it.isNotBlank() }?.take(100),
                "visibility" to "PUBLIC",
                "likesCount" to 0L,
                "commentsCount" to 0L,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            val payload = rawMap.filterValues { it != null } as Map<String, Any>
            val userRef = db.collection("users").document(uid)
            db.runTransaction { tx ->
                val userSnap = tx.get(userRef)
                tx.set(docRef, payload)
                if (userSnap.exists()) {
                    val currentCount = (userSnap.getLong("postsCount") ?: 0L).coerceAtLeast(0L)
                    tx.update(
                        userRef,
                        mapOf(
                            "postsCount" to currentCount + 1L,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, path)
            Result.failure(e)
        }
    }

    /**
     * Observes text posts authored by a specific user ordered newest-first.
     * For another user, rules allow reading only PUBLIC posts; for the owner, all own posts.
     */
    fun observePostsByAuthor(authorId: String, limitCount: Long = 50L): Flow<List<SocialPost>> {
        val currentUid = auth.currentUser?.uid
        val base = db.collection("posts").whereEqualTo("authorId", authorId)
        val query = if (currentUid == authorId) {
            base
        } else {
            base.whereEqualTo("visibility", "PUBLIC")
        }
        return query
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(limitCount)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(SocialPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }
    }

    /**
     * Fetches PUBLIC posts authored by the given verified friend UIDs in bounded Firestore
     * whereIn chunks (max 30 UIDs per query), avoiding fan-out duplication.
     */
    suspend fun fetchPublicPostsByAuthors(
        authorIds: List<String>,
        perChunkLimit: Long = 30L
    ): Result<List<SocialPost>> {
        val path = "posts"
        return try {
            requireUserId()
            val chunks = com.example.feed.FeedLogic.chunkFriendUids(authorIds)
            if (chunks.isEmpty()) return Result.success(emptyList())
            val results = coroutineScope {
                chunks.map { chunk ->
                    async {
                        val snap = db.collection("posts")
                            .whereEqualTo("visibility", "PUBLIC")
                            .whereIn("authorId", chunk)
                            .orderBy("createdAt", Query.Direction.DESCENDING)
                            .limit(perChunkLimit)
                            .get()
                            .await()
                        snap.toObjects(SocialPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                    }
                }.awaitAll().flatten()
            }
            Result.success(com.example.feed.FeedLogic.mergeAndSortPosts(results))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    /**
     * Deletes a post owned by the current user and decrements users/{uid}.postsCount atomically.
     */
    suspend fun deletePost(postId: String): Result<Unit> {
        val path = "posts/$postId"
        return try {
            val uid = requireUserId()
            require(postId.isNotBlank()) { "Invalid post ID." }
            val postRef = db.collection("posts").document(postId)
            val userRef = db.collection("users").document(uid)
            db.runTransaction { tx ->
                val postSnap = tx.get(postRef)
                if (!postSnap.exists()) {
                    return@runTransaction
                }
                if (postSnap.getString("authorId") != uid) {
                    throw IllegalStateException("You can only delete your own posts.")
                }
                val userSnap = tx.get(userRef)
                tx.delete(postRef)
                if (userSnap.exists()) {
                    val currentCount = (userSnap.getLong("postsCount") ?: 0L).coerceAtLeast(0L)
                    tx.update(
                        userRef,
                        mapOf(
                            "postsCount" to (currentCount - 1L).coerceAtLeast(0L),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    /**
     * Lazily checks a bounded set of public events for the current user's APPROVED RSVP
     * so Profile -> Memories can surface joined & completed events without new collections
     * or Firestore rule changes.
     */
    suspend fun fetchApprovedJoinedEvents(
        userId: String,
        candidateEvents: List<SocialEvent>,
        maxChecks: Int = 30
    ): Result<List<SocialEvent>> {
        return try {
            val activeUid = requireUserId()
            check(activeUid == userId) { "Signed-in user changed." }
            val candidates = candidateEvents
                .filter { !it.sampleData && it.id.isNotBlank() && it.hostId != userId }
                .distinctBy { it.id }
                .take(maxChecks)
            if (candidates.isEmpty()) return Result.success(emptyList())
            val joined = coroutineScope {
                candidates.map { event ->
                    async {
                        val approved = runCatching {
                            val snap = db.collection("events")
                                .document(event.id)
                                .collection("attendees")
                                .document(userId)
                                .get()
                                .await()
                            snap.exists() && snap.getString("status") == "APPROVED"
                        }.getOrDefault(false)
                        if (approved) event else null
                    }
                }.awaitAll().filterNotNull()
            }
            Result.success(joined)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "events/attendees")
            Result.failure(e)
        }
    }
}
