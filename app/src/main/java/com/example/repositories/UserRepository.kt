package com.example.repositories

import com.example.common.OperationType
import com.example.common.handleFirestoreError
import com.example.models.UserAccount
import com.example.models.UserAvailability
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

class UserRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth
) {
    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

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
        val safePhotoUrl = photoUrl?.trim()?.takeIf { it.isNotEmpty() }?.take(500)
        // Store only non-local URLs in publicProfiles so other devices never receive dead file:// URIs
        val publicPhotoUrl = safePhotoUrl?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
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
                    "photoUrl" to safePhotoUrl,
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
                    photoUrl = safePhotoUrl,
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

    suspend fun updateAvailability(
        displayName: String,
        photoUrl: String?,
        optedIn: Boolean,
        areaLabel: String,
        coarseLat: Double,
        coarseLng: Double,
        mood: String,
        note: String
    ): Result<Unit> {
        var path = "userAvailability/${auth.currentUser?.uid ?: "unauthenticated"}"
        return try {
            val uid = requireUserId()
            path = "userAvailability/$uid"
            val docRef = db.collection("userAvailability").document(uid)
            val rawMap = mutableMapOf<String, Any?>(
                "userId" to uid,
                "displayName" to displayName.ifBlank { "AirMate Member" }.take(80),
                "photoUrl" to photoUrl?.takeIf { it.isNotBlank() }?.take(500),
                "optedIn" to optedIn,
                "areaLabel" to areaLabel.ifBlank { "Nearby Area" }.take(100),
                "coarseLat" to coarseLat.coerceIn(-90.0, 90.0),
                "coarseLng" to coarseLng.coerceIn(-180.0, 180.0),
                "mood" to mood.take(40),
                "note" to note.take(160),
                "updatedAt" to FieldValue.serverTimestamp()
            )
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
}

class UsernameTakenException(message: String) : IllegalStateException(message)
