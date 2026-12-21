package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.models.CompanyActivity
import com.example.models.EventCategory
import com.example.models.MediaType
import com.example.models.SocialEvent
import com.example.models.SocialPost
import com.example.models.UserAvailability
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class DiscoveryRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before writing to Firestore.")

    // Aligned with firestore.rules: allow list when visibility == 'PUBLIC'
    fun observePublicEvents(): Flow<List<SocialEvent>> =
        db.collection("events")
            .whereEqualTo("visibility", "PUBLIC")
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(SocialEvent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    // Aligned with firestore.rules: allow list when status == 'OPEN'
    fun observeOpenActivities(): Flow<List<CompanyActivity>> =
        db.collection("activities")
            .whereEqualTo("status", "OPEN")
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(CompanyActivity::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    // Aligned with firestore.rules: allow list when optedIn == true
    fun observeOptedInPeople(): Flow<List<UserAvailability>> =
        db.collection("userAvailability")
            .whereEqualTo("optedIn", true)
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(UserAvailability::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    // Aligned with firestore.rules: allow list when visibility == 'PUBLIC'
    fun observePublicPosts(): Flow<List<SocialPost>> =
        db.collection("posts")
            .whereEqualTo("visibility", "PUBLIC")
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(SocialPost::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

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
        hostPhotoUrl: String?
    ): Result<String> {
        var path = "events"
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim()
            require(cleanTitle.length in 3..100) { "Title must be between 3 and 100 characters." }
            val docRef = db.collection("events").document()
            path = docRef.path
            val rawMap = mutableMapOf<String, Any?>(
                "hostId" to uid,
                "hostName" to hostName.ifBlank { "AirMate Host" }.take(80),
                "hostPhotoUrl" to hostPhotoUrl?.takeIf { it.isNotBlank() }?.take(500),
                "title" to cleanTitle,
                "description" to description.trim().take(1000),
                "category" to category.name,
                "areaLabel" to areaLabel.trim().ifBlank { "Downtown Area" }.take(100),
                "coarseLat" to coarseLat.coerceIn(-90.0, 90.0),
                "coarseLng" to coarseLng.coerceIn(-180.0, 180.0),
                "visibility" to "PUBLIC",
                "attendeeCount" to 1L,
                "maxAttendees" to maxAttendees.coerceIn(1L, 5000L),
                "scheduledLabel" to scheduledLabel.trim().ifBlank { "Soon" }.take(80),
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
        creatorPhotoUrl: String?
    ): Result<String> {
        var path = "activities"
        return try {
            val uid = requireUserId()
            val cleanTitle = title.trim()
            require(cleanTitle.length in 3..100) { "Title must be between 3 and 100 characters." }
            val docRef = db.collection("activities").document()
            path = docRef.path
            val safeCategory = if (category in setOf("COFFEE", "PARTY", "FOOD", "SPORTS", "GAMING", "MOVIES", "TRAVEL", "WALKING")) category else "COFFEE"
            val rawMap = mutableMapOf<String, Any?>(
                "creatorId" to uid,
                "creatorName" to creatorName.ifBlank { "AirMate Member" }.take(80),
                "creatorPhotoUrl" to creatorPhotoUrl?.takeIf { it.isNotBlank() }?.take(500),
                "title" to cleanTitle,
                "description" to description.trim().take(600),
                "activityType" to activityType.trim().ifBlank { "Hangout partner" }.take(60),
                "category" to safeCategory,
                "areaLabel" to areaLabel.trim().ifBlank { "Nearby Area" }.take(100),
                "coarseLat" to coarseLat.coerceIn(-90.0, 90.0),
                "coarseLng" to coarseLng.coerceIn(-180.0, 180.0),
                "status" to "OPEN",
                "neededCount" to neededCount.coerceIn(1L, 50L),
                "timeLabel" to timeLabel.trim().ifBlank { "Today" }.take(80),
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

    suspend fun createPost(
        caption: String,
        mediaType: MediaType,
        locationLabel: String?,
        authorName: String,
        authorUsername: String,
        authorPhotoUrl: String?
    ): Result<String> {
        var path = "posts"
        return try {
            val uid = requireUserId()
            val cleanCaption = caption.trim()
            require(cleanCaption.isNotEmpty()) { "Caption cannot be empty." }
            val docRef = db.collection("posts").document()
            path = docRef.path
            val safeUsername = authorUsername.take(32).ifBlank { "airmate_${uid.take(4)}" }.let {
                if (it.length < 3) "${it}_u" else it
            }
            val rawMap = mutableMapOf<String, Any?>(
                "authorId" to uid,
                "authorName" to authorName.ifBlank { "AirMate Member" }.take(80),
                "authorUsername" to safeUsername,
                "authorPhotoUrl" to authorPhotoUrl?.takeIf { it.isNotBlank() }?.take(500),
                "caption" to cleanCaption.take(1000),
                "mediaType" to mediaType.name,
                "locationLabel" to locationLabel?.trim()?.takeIf { it.isNotBlank() }?.take(100),
                "visibility" to "PUBLIC",
                "likesCount" to 0L,
                "commentsCount" to 0L,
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
}
