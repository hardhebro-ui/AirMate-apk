package com.example.repositories

import android.graphics.Bitmap
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.ImageProcessingPolicy
import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.common.sanitizePublicPhotoUrl
import com.example.domain.AvailabilityDuration
import com.example.location.LocationHelper
import com.example.models.BlockedUser
import com.example.models.ProfileImageDoc
import com.example.models.PublicProfile
import com.example.models.UserAccount
import com.example.models.UserAvailability
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date

interface ProfileImageStore {
    suspend fun saveProfileImage(uid: String, encoded: EncodedImage): Result<Bitmap?>
    suspend fun getProfileImageBitmap(uid: String, forceRefresh: Boolean = false): Result<Bitmap?>
    suspend fun deleteProfileImage(uid: String): Result<Unit>
}

class ProfileUploadTimeoutException(message: String) : IllegalStateException(message)

class UserRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) : ProfileImageStore {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in before accessing Firestore.")

    fun observeUserAccount(userId: String): Flow<UserAccount?> =
        db.collection("users").document(userId)
            .snapshots()
            .map { snapshot ->
                snapshot.toObject(UserAccount::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    fun observeMyAvailability(userId: String): Flow<UserAvailability?> =
        db.collection("userAvailability").document(userId)
            .snapshots()
            .map { snapshot ->
                snapshot.toObject(UserAvailability::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    suspend fun getUserAccount(userId: String): Result<UserAccount?> {
        val path = "users/$userId"
        return try {
            val activeUid = requireUserId()
            check(activeUid == userId) { "Signed-in user changed." }
            val snap = db.collection("users").document(userId).get().await()
            val account = if (snap.exists()) {
                snap.toObject(UserAccount::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else {
                null
            }
            Result.success(account)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun isUsernameAvailable(username: String, currentUserId: String): Result<Boolean> {
        val normalized = username.trim().lowercase()
        val path = "usernames/$normalized"
        return try {
            requireUserId()
            val snap = db.collection("usernames").document(normalized).get().await()
            val available = !snap.exists() || snap.getString("userId") == currentUserId
            Result.success(available)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun completeOnboardingProfile(
        user: FirebaseUser,
        fullName: String,
        username: String,
        dateOfBirth: String,
        city: String,
        photoUrl: String?,
        bio: String,
        gender: String?,
        interests: List<String>
    ): Result<UserAccount> {
        val uid = user.uid
        val normalizedUsername = username.trim().lowercase()
        val safeName = fullName.trim().take(80)
        val safeCity = city.trim().take(80)
        val safeBio = bio.trim().take(240)
        val safeGender = gender?.trim()?.takeIf { it.isNotEmpty() }?.take(40)
        val safeInterests = interests.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12)
        // Never persist file:// or content:// URIs; only validated HTTPS URLs may be stored in photoUrl.
        // Custom user-picked avatars are stored strictly as compressed Base64 JPEG in profileImages/{uid}.
        val publicPhotoUrl = sanitizePublicPhotoUrl(photoUrl)
        val userPath = "users/$uid"

        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Signed-in user changed." }

            val userRef = db.collection("users").document(uid)
            val publicRef = db.collection("publicProfiles").document(uid)
            val usernameRef = db.collection("usernames").document(normalizedUsername)

            db.runTransaction { tx ->
                val existingUserSnap = tx.get(userRef)
                val existingPublicSnap = tx.get(publicRef)
                val usernameSnap = tx.get(usernameRef)

                if (usernameSnap.exists() && usernameSnap.getString("userId") != uid) {
                    throw UsernameTakenException("That username is already taken.")
                }

                val previousUsername = existingUserSnap.getString("username")?.trim()?.lowercase()
                val oldUsernameRef = previousUsername
                    ?.takeIf { it.isNotEmpty() && it != normalizedUsername }
                    ?.let { db.collection("usernames").document(it) }
                val oldUsernameSnap = oldUsernameRef?.let { tx.get(it) }

                val userRaw = mutableMapOf<String, Any?>(
                    "userId" to uid,
                    "displayName" to safeName,
                    "username" to normalizedUsername,
                    "bio" to safeBio,
                    "email" to user.email?.take(254),
                    "photoUrl" to publicPhotoUrl,
                    "dateOfBirth" to dateOfBirth.trim(),
                    "city" to safeCity,
                    "gender" to safeGender,
                    "interests" to safeInterests,
                    "profileCompleted" to true,
                    "postsCount" to (existingUserSnap.getLong("postsCount") ?: 0L),
                    "friendsCount" to (existingUserSnap.getLong("friendsCount") ?: 0L),
                    "joinedEventsCount" to (existingUserSnap.getLong("joinedEventsCount") ?: 0L),
                    "hostedEventsCount" to (existingUserSnap.getLong("hostedEventsCount") ?: 0L),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!existingUserSnap.exists()) {
                    userRaw["createdAt"] = FieldValue.serverTimestamp()
                }
                @Suppress("UNCHECKED_CAST")
                val userPayload = userRaw.filterValues { it != null } as Map<String, Any>

                val publicRaw = mutableMapOf<String, Any?>(
                    "userId" to uid,
                    "displayName" to safeName,
                    "username" to normalizedUsername,
                    "bio" to safeBio,
                    "areaLabel" to safeCity,
                    "photoUrl" to publicPhotoUrl,
                    "interests" to safeInterests,
                    "discoverable" to true,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                if (!existingPublicSnap.exists()) {
                    publicRaw["createdAt"] = FieldValue.serverTimestamp()
                }
                @Suppress("UNCHECKED_CAST")
                val publicPayload = publicRaw.filterValues { it != null } as Map<String, Any>

                if (!usernameSnap.exists()) {
                    tx.set(
                        usernameRef,
                        mapOf(
                            "userId" to uid,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                if (oldUsernameRef != null && oldUsernameSnap != null && oldUsernameSnap.exists() &&
                    oldUsernameSnap.getString("userId") == uid
                ) {
                    tx.delete(oldUsernameRef)
                }

                if (existingUserSnap.exists()) {
                    tx.update(userRef, userPayload - "userId")
                } else {
                    tx.set(userRef, userPayload)
                }
                if (existingPublicSnap.exists()) {
                    tx.update(publicRef, publicPayload - "userId")
                } else {
                    tx.set(publicRef, publicPayload)
                }
                Unit
            }.await()

            Result.success(
                UserAccount(
                    id = uid,
                    userId = uid,
                    displayName = safeName,
                    username = normalizedUsername,
                    bio = safeBio,
                    email = user.email,
                    photoUrl = publicPhotoUrl,
                    dateOfBirth = dateOfBirth.trim(),
                    city = safeCity,
                    gender = safeGender,
                    interests = safeInterests,
                    profileCompleted = true
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: UsernameTakenException) {
            Result.failure(e)
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, userPath)
            Result.failure(e)
        }
    }

    fun observePublicProfile(userId: String): Flow<PublicProfile?> =
        db.collection("publicProfiles").document(userId)
            .snapshots()
            .map { snapshot ->
                snapshot.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    suspend fun getPublicProfile(userId: String): Result<PublicProfile?> {
        val path = "publicProfiles/$userId"
        return try {
            requireUserId()
            if (userId.isBlank()) return Result.success(null)
            val snap = db.collection("publicProfiles").document(userId).get().await()
            val profile = if (snap.exists()) {
                snap.toObject(PublicProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            } else {
                null
            }
            Result.success(profile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun updateProfileDetails(
        uid: String,
        displayName: String,
        bio: String,
        city: String,
        interests: List<String>
    ): Result<Unit> {
        val userPath = "users/$uid"
        val safeName = displayName.trim().take(80)
        val safeBio = bio.trim().take(240)
        val safeCity = city.trim().take(80)
        val safeInterests = interests.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(12)
        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Signed-in user changed." }
            require(safeName.length >= 2) { "Display name must be at least 2 characters." }
            require(safeCity.length >= 2) { "City must be at least 2 characters." }

            val userRef = db.collection("users").document(uid)
            val publicRef = db.collection("publicProfiles").document(uid)
            db.runTransaction { tx ->
                val userSnap = tx.get(userRef)
                val publicSnap = tx.get(publicRef)
                if (!userSnap.exists()) {
                    throw IllegalStateException("Profile not found.")
                }
                tx.update(
                    userRef,
                    mapOf(
                        "displayName" to safeName,
                        "bio" to safeBio,
                        "city" to safeCity,
                        "interests" to safeInterests,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
                if (publicSnap.exists()) {
                    tx.update(
                        publicRef,
                        mapOf(
                            "displayName" to safeName,
                            "bio" to safeBio,
                            "areaLabel" to safeCity,
                            "interests" to safeInterests,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                Unit
            }.await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, userPath)
            Result.failure(e)
        }
    }

    suspend fun updateDiscoverable(uid: String, discoverable: Boolean): Result<Unit> {
        val path = "publicProfiles/$uid"
        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Signed-in user changed." }
            val publicRef = db.collection("publicProfiles").document(uid)
            publicRef.update(
                mapOf(
                    "discoverable" to discoverable,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun lookupUserIdByUsername(username: String): Result<String?> {
        val normalized = username.trim().removePrefix("@").lowercase()
        val path = "usernames/$normalized"
        return try {
            requireUserId()
            require(normalized.length in 3..20 && normalized.all { it.isLetterOrDigit() || it == '_' }) {
                "Enter a valid username (3–20 letters, numbers, or underscores)."
            }
            val snap = db.collection("usernames").document(normalized).get().await()
            val uid = if (snap.exists()) snap.getString("userId") else null
            Result.success(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    override suspend fun saveProfileImage(uid: String, encoded: EncodedImage): Result<Bitmap?> {
        val path = "profileImages/$uid"
        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Signed-in user changed." }
            require(encoded.mimeType == Base64ImageHelper.MIME_JPEG) { "Profile photo must be JPEG." }
            require(encoded.byteSize in 1..Base64ImageHelper.PROFILE_MAX_BYTES) {
                "Profile photo must be 150 KB or smaller."
            }
            require(
                ImageProcessingPolicy.isValidEncodedBase64(
                    base64 = encoded.imageBase64,
                    byteSize = encoded.byteSize,
                    maxBytes = Base64ImageHelper.PROFILE_MAX_BYTES,
                    maxBase64Chars = Base64ImageHelper.PROFILE_MAX_BASE64_CHARS
                )
            ) {
                "Encoded profile photo failed size or format validation."
            }
            require(
                ImageProcessingPolicy.isValidEncodedDimensions(
                    width = encoded.width,
                    height = encoded.height,
                    maxWidth = Base64ImageHelper.PROFILE_MAX_WIDTH,
                    maxHeight = Base64ImageHelper.PROFILE_MAX_HEIGHT
                )
            ) {
                "Profile photo dimensions must be at most 512x512 px."
            }
            val payload = mapOf(
                "uid" to uid,
                "imageBase64" to encoded.imageBase64,
                "mimeType" to encoded.mimeType,
                "byteSize" to encoded.byteSize.toLong(),
                "width" to encoded.width.toLong(),
                "height" to encoded.height.toLong(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            // Bound wait time so weak/offline mobile data does not spin forever in the preview dialog.
            val completed = withTimeoutOrNull(PROFILE_IMAGE_UPLOAD_TIMEOUT_MS) {
                db.collection("profileImages").document(uid).set(payload).await()
                true
            }
            if (completed == null) {
                throw ProfileUploadTimeoutException(
                    "Upload timed out. Check your internet connection and tap Retry. Your previous photo was kept."
                )
            }
            val bitmap = Base64ImageHelper.decodeBase64ToBitmap(
                encoded.imageBase64,
                Base64ImageHelper.PROFILE_MAX_BYTES
            )
            if (bitmap != null) {
                Base64ImageHelper.putCachedProfileBitmap(uid, bitmap)
            } else {
                // Never leave a stale bitmap cached after a successful server overwrite.
                Base64ImageHelper.removeCachedProfileBitmap(uid)
            }
            Result.success(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    override suspend fun getProfileImageBitmap(uid: String, forceRefresh: Boolean): Result<Bitmap?> {
        val path = "profileImages/$uid"
        return try {
            requireUserId()
            if (uid.isBlank()) return Result.success(null)
            if (!forceRefresh) {
                Base64ImageHelper.getCachedProfileBitmap(uid)?.let { cached ->
                    return Result.success(cached)
                }
            }
            val snap = db.collection("profileImages").document(uid).get().await()
            if (!snap.exists()) {
                Base64ImageHelper.removeCachedProfileBitmap(uid)
                return Result.success(null)
            }
            val doc = snap.toObject(ProfileImageDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val bitmap = Base64ImageHelper.decodeBase64ToBitmap(
                doc?.imageBase64,
                Base64ImageHelper.PROFILE_MAX_BYTES
            )
            if (bitmap != null) {
                Base64ImageHelper.putCachedProfileBitmap(uid, bitmap)
            } else {
                Base64ImageHelper.removeCachedProfileBitmap(uid)
            }
            Result.success(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    override suspend fun deleteProfileImage(uid: String): Result<Unit> {
        val path = "profileImages/$uid"
        return try {
            val activeUid = requireUserId()
            check(activeUid == uid) { "Signed-in user changed." }
            val completed = withTimeoutOrNull(PROFILE_IMAGE_UPLOAD_TIMEOUT_MS) {
                db.collection("profileImages").document(uid).delete().await()
                true
            }
            if (completed == null) {
                throw ProfileUploadTimeoutException(
                    "Remove request timed out. Check your internet connection and try again."
                )
            }
            Base64ImageHelper.removeCachedProfileBitmap(uid)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    private companion object {
        const val PROFILE_IMAGE_UPLOAD_TIMEOUT_MS = 25_000L
    }

    suspend fun updateAvailability(
        displayName: String,
        photoUrl: String?,
        optedIn: Boolean,
        areaLabel: String,
        coarseLat: Double,
        coarseLng: Double,
        mood: String,
        note: String,
        duration: AvailabilityDuration = AvailabilityDuration.HOUR_1
    ): Result<Unit> {
        var path = "userAvailability/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            path = "userAvailability/$uid"
            require(coarseLat.isFinite() && coarseLng.isFinite()) { "Invalid coordinates." }
            val (safeLat, safeLng) = LocationHelper.coarsen(
                coarseLat.coerceIn(-90.0, 90.0),
                coarseLng.coerceIn(-180.0, 180.0)
            )
            val safePublicPhotoUrl = sanitizePublicPhotoUrl(photoUrl)
            val docRef = db.collection("userAvailability").document(uid)
            val rawMap = mutableMapOf<String, Any?>(
                "userId" to uid,
                "displayName" to displayName.ifBlank { "AirMate Member" }.take(80),
                "photoUrl" to safePublicPhotoUrl,
                "optedIn" to optedIn,
                "areaLabel" to areaLabel.ifBlank { "Nearby Area" }.take(100),
                "coarseLat" to safeLat,
                "coarseLng" to safeLng,
                "mood" to mood.take(40),
                "note" to note.take(160),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (optedIn) {
                val safeMinutes = duration.minutes.coerceIn(15L, AvailabilityDuration.MAX_DURATION_MINUTES)
                // Subtract 5s safety margin to avoid failing strict server <= request.time + 240m check on slight clock skew
                val marginMillis = if (safeMinutes == AvailabilityDuration.MAX_DURATION_MINUTES) 30_000L else 0L
                val expiresMillis = System.currentTimeMillis() + (safeMinutes * 60_000L) - marginMillis
                rawMap["durationMinutes"] = safeMinutes
                rawMap["expiresAt"] = Timestamp(Date(expiresMillis))
            }
            @Suppress("UNCHECKED_CAST")
            val payload = rawMap.filterValues { it != null } as Map<String, Any>
            docRef.set(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    // --- Owner-scoped safety block list (users/{uid}/blockedUsers/{blockedUid}) ---

    fun observeBlockedUsers(userId: String): Flow<List<BlockedUser>> =
        db.collection("users").document(userId)
            .collection("blockedUsers")
            .snapshots()
            .map { snapshot ->
                snapshot.toObjects(BlockedUser::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            }

    suspend fun blockUser(
        targetUid: String,
        displayName: String? = null,
        reason: String? = null
    ): Result<Unit> {
        var path = "users/unknown/blockedUsers/$targetUid"
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank() && targetUid != uid) { "Cannot block this user." }
            val ref = db.collection("users").document(uid)
                .collection("blockedUsers").document(targetUid)
            path = ref.path
            val rawMap = mutableMapOf<String, Any?>(
                "blockerId" to uid,
                "blockedUserId" to targetUid,
                "blockedDisplayName" to displayName?.trim()?.takeIf { it.isNotEmpty() }?.take(80),
                "reason" to reason?.trim()?.takeIf { it.isNotEmpty() }?.take(300),
                "createdAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            ref.set(rawMap.filterValues { it != null } as Map<String, Any>).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun unblockUser(targetUid: String): Result<Unit> {
        var path = "users/unknown/blockedUsers/$targetUid"
        return try {
            val uid = requireUserId()
            require(targetUid.isNotBlank()) { "Invalid user ID." }
            val ref = db.collection("users").document(uid)
                .collection("blockedUsers").document(targetUid)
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
}

class UsernameTakenException(message: String) : IllegalStateException(message)
