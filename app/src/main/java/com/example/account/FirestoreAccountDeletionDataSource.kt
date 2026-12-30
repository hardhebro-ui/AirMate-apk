package com.example.account

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.work.WorkManager
import com.example.BuildConfig
import com.example.common.Base64ImageHelper
import com.example.notifications.FcmTokenManager
import com.example.notifications.NotificationDispatchLogic
import com.example.preferences.AppPreferencesRepository
import com.example.repositories.SaathFirestoreProvider
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Production Firebase implementation of [AccountDeletionDataSource].
 *
 * Security & integrity invariants:
 * - Always resolves the named database via [SaathFirestoreProvider.getInstance].
 * - Never deletes another user's profile, messages, shared conversations, friendships,
 *   completed meetings, or safety reports.
 * - Hosted events with approved attendees are cancelled (if active) and anonymized
 *   rather than deleted so attendees preserve lifecycle context.
 * - Never logs passwords, raw FCM tokens, or ID tokens.
 */
class FirestoreAccountDeletionDataSource(
    context: Context,
    private val db: FirebaseFirestore = SaathFirestoreProvider.getInstance(context.applicationContext),
    private val auth: FirebaseAuth = Firebase.auth,
    private val preferencesRepository: AppPreferencesRepository = AppPreferencesRepository(context.applicationContext),
    private val credentialManager: CredentialManager = CredentialManager.create(context.applicationContext),
    private val workerBaseUrlProvider: () -> String = { BuildConfig.AIRMATE_NOTIFICATION_WORKER_URL }
) : AccountDeletionDataSource {

    private val appContext = context.applicationContext

    override fun currentUserId(): String? = auth.currentUser?.uid

    override suspend fun removeAllFcmTokens(uid: String): Result<Int> = runSafe("fcmTokens") {
        val count = deleteQueryBatches(
            query = db.collection("users").document(uid).collection("fcmTokens")
        )
        FcmTokenManager.resetLocalState()
        count
    }

    override suspend fun cleanupPrivateSubcollections(uid: String): Result<SubcollectionCleanupResult> =
        runSafe("privateSubcollections") {
            val userRef = db.collection("users").document(uid)
            val blockedRemoved = deleteQueryBatches(userRef.collection("blockedUsers"))
            val bookmarksRemoved = deleteQueryBatches(userRef.collection("bookmarks"))

            var prefsRemoved = false
            var skippedPrefs = false
            try {
                val prefRef = userRef.collection("notificationPreferences").document("default")
                if (prefRef.get().await().exists()) {
                    prefRef.delete().await()
                    prefsRemoved = true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                    // Older deployed rules may still have allow delete: if false on notificationPreferences.
                    Log.w(TAG, "stage=prefs_delete_skipped code=PERMISSION_DENIED")
                    skippedPrefs = true
                } else {
                    throw e
                }
            }

            SubcollectionCleanupResult(
                blockedUsersRemoved = blockedRemoved,
                bookmarksRemoved = bookmarksRemoved,
                notificationPreferencesRemoved = prefsRemoved,
                skippedPreferencesDueToRules = skippedPrefs
            )
        }

    override suspend fun deleteUserNotifications(uid: String): Result<Int> = runSafe("notifications") {
        deleteQueryBatches(
            query = db.collection("notifications").whereEqualTo("userId", uid)
        )
    }

    override suspend fun cleanupUserContentAndEvents(uid: String): Result<ContentCleanupResult> {
        var substage = "posts_delete"
        return runSafe("contentAndEvents", substageProvider = { substage }) {
            val postsRemoved = deleteQueryBatches(
                query = db.collection("posts").whereEqualTo("authorId", uid)
            )
            substage = "activities_delete"
            val activitiesRemoved = deleteQueryBatches(
                query = db.collection("activities").whereEqualTo("creatorId", uid)
            )
            substage = "event_memories_delete"
            val memoriesRemoved = deleteQueryBatches(
                query = db.collection("eventMemories").whereEqualTo("authorId", uid)
            )

            var eventsDeleted = 0
            var eventsCancelledAndAnonymized = 0
            var lastEventDoc: com.google.firebase.firestore.DocumentSnapshot? = null
            while (true) {
                substage = "events_list"
                var query = db.collection("events")
                    .whereEqualTo("hostId", uid)
                    .limit(BATCH_SIZE.toLong())
                val cursor = lastEventDoc
                if (cursor != null) {
                    query = query.startAfter(cursor)
                }
                val snap = query.get().await()
                if (snap.isEmpty) break

                for (doc in snap.documents) {
                    val eventId = doc.id
                    val eventRef = doc.reference
                    val status = doc.getString("status") ?: "ACTIVE"
                    val attendeeCount = (doc.getLong("attendeeCount") ?: 0L)
                    substage = "event_attendees_check"
                    val approvedAttendees = eventRef.collection("attendees")
                        .whereEqualTo("status", "APPROVED")
                        .limit(1)
                        .get()
                        .await()
                    val shared = hasSharedAttendees(
                        attendeeCount = attendeeCount,
                        hasApprovedAttendeeDoc = !approvedAttendees.isEmpty
                    )

                    if (shared) {
                        // Preserve shared event integrity for attendees; anonymize host identity & remove banner.
                        val hasExistingCancelledAt = doc.get("cancelledAt") != null
                        val cancelledAtAction = cancelledAtActionForAnonymize(
                            status = status,
                            hasExistingCancelledAt = hasExistingCancelledAt
                        )
                        val alreadyAnonymized = doc.getString("hostName") == DELETED_MEMBER_LABEL &&
                            doc.getString("hostPhotoUrl").isNullOrEmpty() &&
                            doc.getBoolean("hasBanner") != true &&
                            status != "ACTIVE" &&
                            cancelledAtAction == CancelledAtAction.KEEP_EXISTING
                        if (!alreadyAnonymized) {
                            substage = "event_banner_delete"
                            deleteDocIfExists(db.collection("eventBanners").document(eventId))
                            val updates = mutableMapOf<String, Any>(
                                "hostName" to DELETED_MEMBER_LABEL,
                                "hostPhotoUrl" to FieldValue.delete(),
                                "hasBanner" to false,
                                "bannerUrl" to FieldValue.delete(),
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                            when (cancelledAtAction) {
                                CancelledAtAction.SET_SERVER_TIMESTAMP -> {
                                    if (status == "ACTIVE") {
                                        updates["status"] = "CANCELLED"
                                    }
                                    updates["cancelledAt"] = FieldValue.serverTimestamp()
                                }
                                CancelledAtAction.DELETE_FIELD -> {
                                    updates["cancelledAt"] = FieldValue.delete()
                                }
                                CancelledAtAction.KEEP_EXISTING -> Unit
                            }
                            substage = "event_anonymize_update"
                            eventRef.update(updates).await()
                            eventsCancelledAndAnonymized++
                        }
                    } else {
                        // Safe to delete event and host-owned sub-resources when no other approved attendees exist.
                        substage = "event_banner_delete"
                        deleteDocIfExists(db.collection("eventBanners").document(eventId))
                        substage = "event_invitations_delete"
                        deleteQueryBatches(
                            db.collection("eventInvitations")
                                .whereEqualTo("eventId", eventId)
                                .whereEqualTo("hostId", uid)
                        )
                        substage = "event_attendees_delete"
                        deleteQueryBatches(eventRef.collection("attendees"))
                        substage = "event_comments_delete"
                        deleteQueryBatches(eventRef.collection("comments"))
                        substage = "event_delete"
                        eventRef.delete().await()
                        eventsDeleted++
                    }
                }
                if (snap.size() < BATCH_SIZE) break
                lastEventDoc = snap.documents.last()
            }

            ContentCleanupResult(
                postsRemoved = postsRemoved,
                activitiesRemoved = activitiesRemoved,
                eventsDeleted = eventsDeleted,
                eventsCancelledAndAnonymized = eventsCancelledAndAnonymized,
                eventMemoriesRemoved = memoriesRemoved
            )
        }
    }

    override suspend fun cleanupMeetupsAndHostInvitations(uid: String): Result<MeetupsCleanupResult> =
        runSafe("meetupsAndInvites") {
            val hostInvitesRemoved = deleteQueryBatches(
                query = db.collection("eventInvitations").whereEqualTo("hostId", uid)
            )

            var pendingDeleted = 0
            var meetingsUpdated = 0
            val snap = db.collection("meetings")
                .whereArrayContains("participantUids", uid)
                .limit(200)
                .get()
                .await()

            for (doc in snap.documents) {
                val status = doc.getString("status") ?: continue
                val requesterId = doc.getString("requesterId")
                val hostId = doc.getString("hostId")
                when {
                    status == "PENDING" && requesterId == uid -> {
                        doc.reference.delete().await()
                        pendingDeleted++
                    }
                    status == "PENDING" && hostId == uid -> {
                        doc.reference.update(
                            mapOf(
                                "status" to "DECLINED",
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                        meetingsUpdated++
                    }
                    status == "ACCEPTED" || status == "IN_PROGRESS" -> {
                        doc.reference.update(
                            mapOf(
                                "status" to "CANCELLED",
                                "updatedAt" to FieldValue.serverTimestamp()
                            )
                        ).await()
                        meetingsUpdated++
                    }
                    // COMPLETED, DECLINED, CANCELLED, EXPIRED preserved as immutable shared history.
                }
            }

            MeetupsCleanupResult(
                hostInvitationsRemoved = hostInvitesRemoved,
                pendingMeetingsDeleted = pendingDeleted,
                meetingsUpdated = meetingsUpdated
            )
        }

    override suspend fun cleanupCrossCollectionReferences(uid: String): Result<CrossCollectionCleanupResult> =
        runSafe("crossCollectionCleanup") {
            val endpoint = NotificationDispatchLogic.buildAccountCleanupEndpoint(workerBaseUrlProvider())
                ?: return@runSafe CrossCollectionCleanupResult(skippedBecauseNotDeployed = true)

            val user = auth.currentUser
                ?: throw IllegalStateException("No signed-in account found for cleanup.")
            if (user.uid != uid) {
                throw SecurityException("Signed-in account changed before cross-collection cleanup.")
            }

            // Force a fresh token so auth_time reflects the recent reauthentication step.
            val idToken = user.getIdToken(true).await().token
                ?: throw IllegalStateException("Unable to verify session token for cleanup.")

            var totalInvites = 0
            var totalComments = 0
            var totalLikes = 0

            withContext(Dispatchers.IO) {
                for (pass in 1..MAX_CROSS_COLLECTION_PASSES) {
                    val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        doOutput = true
                        setRequestProperty("Authorization", "Bearer $idToken")
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    try {
                        conn.outputStream.use { out -> out.write("{}".toByteArray(Charsets.UTF_8)) }
                        val code = conn.responseCode
                        val body = runCatching {
                            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                        }.getOrDefault("")

                        // Route not yet deployed to production Worker -> degrade gracefully without blocking deletion.
                        if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                            Log.i(TAG, "stage=cross_collection outcome=route_not_deployed")
                            return@withContext CrossCollectionCleanupResult(
                                inviteeInvitationsRemoved = totalInvites,
                                eventCommentsRemoved = totalComments,
                                postLikesRemoved = totalLikes,
                                skippedBecauseNotDeployed = true
                            )
                        }

                        if (code == HttpURLConnection.HTTP_UNAUTHORIZED ||
                            (code == HttpURLConnection.HTTP_FORBIDDEN && body.contains("RECENT_LOGIN_REQUIRED"))
                        ) {
                            throw FirebaseAuthRecentLoginRequiredException(
                                "ERROR_REQUIRES_RECENT_LOGIN",
                                "Recent verification required for cleanup."
                            )
                        }

                        if (code !in 200..299) {
                            throw IOException("Cross-collection cleanup returned HTTP $code")
                        }

                        val parsed = parseCrossCollectionCleanupResponse(body)
                        totalInvites += parsed.inviteeInvitations
                        totalComments += parsed.eventComments
                        totalLikes += parsed.postLikes
                        if (!parsed.hasMore) break
                    } finally {
                        conn.disconnect()
                    }
                }
            }

            CrossCollectionCleanupResult(
                inviteeInvitationsRemoved = totalInvites,
                eventCommentsRemoved = totalComments,
                postLikesRemoved = totalLikes,
                skippedBecauseNotDeployed = false
            )
        }

    override suspend fun cleanupProfilesAndIdentity(uid: String): Result<ProfileCleanupResult> =
        runSafe("profilesAndIdentity") {
            val userRef = db.collection("users").document(uid)
            val publicRef = db.collection("publicProfiles").document(uid)

            val privateSnap = userRef.get().await()
            val publicSnap = publicRef.get().await()

            val usernames = listOfNotNull(
                privateSnap.getString("username"),
                publicSnap.getString("username")
            ).map { it.trim().lowercase() }.filter { it.length >= 3 }.distinct()

            val availabilityRemoved = deleteDocIfExists(db.collection("userAvailability").document(uid))
            val profileImageRemoved = deleteDocIfExists(db.collection("profileImages").document(uid))

            var usernameReleased = false
            for (username in usernames) {
                val uRef = db.collection("usernames").document(username)
                val uSnap = uRef.get().await()
                if (uSnap.exists() && uSnap.getString("userId") == uid) {
                    uRef.delete().await()
                    usernameReleased = true
                }
            }

            val publicProfileRemoved = if (publicSnap.exists()) {
                publicRef.delete().await()
                true
            } else {
                false
            }

            val privateAccountRemoved = if (privateSnap.exists()) {
                userRef.delete().await()
                true
            } else {
                false
            }

            ProfileCleanupResult(
                availabilityRemoved = availabilityRemoved,
                profileImageRemoved = profileImageRemoved,
                usernameReleased = usernameReleased,
                publicProfileRemoved = publicProfileRemoved,
                privateAccountRemoved = privateAccountRemoved
            )
        }

    override suspend fun clearLocalUserData(uid: String): Result<Unit> = runSafe("localData") {
        // Cancel pending notification dispatch retries so no background requests fire after deletion.
        runCatching { WorkManager.getInstance(appContext).cancelAllWork() }
        runCatching { NotificationManagerCompat.from(appContext).cancelAll() }
        Base64ImageHelper.clearAllCaches()
        FcmTokenManager.resetLocalState()
        preferencesRepository.clearUserPreferences()
    }

    override suspend fun deleteFirebaseAuthAccount(uid: String): Result<Unit> = runSafe("deleteAuth") {
        val user = auth.currentUser
            ?: throw IllegalStateException("No signed-in account found to delete.")
        if (user.uid != uid) {
            throw SecurityException("Signed-in account changed before deletion finished.")
        }
        user.delete().await()
        Log.i(TAG, "stage=auth_account_deleted outcome=success")
    }

    override suspend fun signOutLocally(): Result<Unit> = withContext(NonCancellable) {
        try {
            runCatching { credentialManager.clearCredentialState(ClearCredentialStateRequest()) }
            auth.signOut()
            Log.i(TAG, "stage=post_delete_signout outcome=complete")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "stage=post_delete_signout outcome=warn err=${e.javaClass.simpleName}")
            Result.success(Unit)
        }
    }

    override fun classifyFailure(
        throwable: Throwable,
        step: AccountDeletionStep
    ): AccountDeletionErrorCode {
        val root = (throwable as? AccountDeletionSubstageException)?.cause ?: throwable
        return when (root) {
            is FirebaseAuthRecentLoginRequiredException -> AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
            is FirebaseNetworkException, is IOException -> AccountDeletionErrorCode.NETWORK_ERROR
            is SecurityException -> AccountDeletionErrorCode.USER_MISMATCH
            is FirebaseAuthException -> when (root.errorCode) {
                "ERROR_REQUIRES_RECENT_LOGIN" -> AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
                "ERROR_NETWORK_REQUEST_FAILED" -> AccountDeletionErrorCode.NETWORK_ERROR
                "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> AccountDeletionErrorCode.INVALID_CREDENTIALS
                "ERROR_USER_MISMATCH" -> AccountDeletionErrorCode.USER_MISMATCH
                else -> if (step == AccountDeletionStep.DELETE_AUTH_ACCOUNT) {
                    AccountDeletionErrorCode.AUTH_DELETE_FAILED
                } else {
                    AccountDeletionErrorCode.UNKNOWN
                }
            }
            is FirebaseFirestoreException -> when (root.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED -> AccountDeletionErrorCode.PERMISSION_DENIED
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> AccountDeletionErrorCode.NETWORK_ERROR
                else -> AccountDeletionErrorCode.PARTIAL_CLEANUP_FAILED
            }
            else -> if (step == AccountDeletionStep.DELETE_AUTH_ACCOUNT) {
                AccountDeletionErrorCode.AUTH_DELETE_FAILED
            } else {
                AccountDeletionErrorCode.PARTIAL_CLEANUP_FAILED
            }
        }
    }

    override fun friendlyMessage(
        code: AccountDeletionErrorCode,
        step: AccountDeletionStep,
        throwable: Throwable
    ): String {
        val substage = (throwable as? AccountDeletionSubstageException)?.substage
        val refSuffix = if (!substage.isNullOrBlank()) " (ref: $substage)" else ""
        return when (code) {
            AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED ->
                "For your security, please verify your identity again before deleting your sign-in account. Already-deleted items will be skipped when you retry."
            AccountDeletionErrorCode.INVALID_CREDENTIALS ->
                "The password or sign-in credential was incorrect. Please try again."
            AccountDeletionErrorCode.USER_MISMATCH ->
                "The account you verified does not match your currently signed-in account."
            AccountDeletionErrorCode.NETWORK_ERROR ->
                "Connection interrupted during \"${step.label}\"$refSuffix. Your sign-in account has not been deleted. Reconnect and tap Retry to resume safely."
            AccountDeletionErrorCode.PERMISSION_DENIED ->
                "Permission denied during \"${step.label}\"$refSuffix. Your sign-in account was kept intact so no data is orphaned. Please try again later."
            AccountDeletionErrorCode.AUTH_DELETE_FAILED ->
                "Your data cleanup completed, but deleting your sign-in account failed. Tap Retry to finish deleting your account."
            AccountDeletionErrorCode.CANCELLED ->
                "Verification was cancelled. Your account was not deleted."
            AccountDeletionErrorCode.ALREADY_IN_PROGRESS ->
                "Account deletion is already running."
            AccountDeletionErrorCode.NOT_SIGNED_IN ->
                "You must be signed in to delete your account."
            AccountDeletionErrorCode.PARTIAL_CLEANUP_FAILED,
            AccountDeletionErrorCode.UNKNOWN ->
                "Could not complete \"${step.label}\"$refSuffix. Your sign-in account is still active. Tap Retry to continue safely."
        }
    }

    private suspend fun deleteDocIfExists(ref: DocumentReference): Boolean {
        val snap = ref.get().await()
        if (!snap.exists()) return false
        ref.delete().await()
        return true
    }

    /**
     * Deletes all documents matched by [query] in bounded batches until exhausted.
     * Safe for retry/idempotency: re-running against an empty collection returns 0.
     */
    private suspend fun deleteQueryBatches(query: Query): Int {
        var totalDeleted = 0
        while (true) {
            val snap = query.limit(BATCH_SIZE.toLong()).get().await()
            if (snap.isEmpty) break
            val batch = db.batch()
            for (doc in snap.documents) {
                batch.delete(doc.reference)
            }
            batch.commit().await()
            totalDeleted += snap.size()
            if (snap.size() < BATCH_SIZE) break
        }
        return totalDeleted
    }

    private suspend fun <T> runSafe(
        stage: String,
        substageProvider: (() -> String)? = null,
        block: suspend () -> T
    ): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: Exception) {
        val substage = substageProvider?.invoke()
        val fsCode = (e as? FirebaseFirestoreException)?.code?.name
        Log.w(
            TAG,
            "stage=$stage substage=${substage ?: stage} outcome=failed class=${e.javaClass.simpleName} fsCode=${fsCode ?: "NONE"}"
        )
        if (!substage.isNullOrBlank()) {
            Result.failure(AccountDeletionSubstageException(substage, e))
        } else {
            Result.failure(e)
        }
    }

    internal class AccountDeletionSubstageException(
        val substage: String,
        cause: Throwable
    ) : RuntimeException("Account deletion failed at $substage", cause)

    internal enum class CancelledAtAction {
        SET_SERVER_TIMESTAMP,
        DELETE_FIELD,
        KEEP_EXISTING
    }

    internal data class ParsedCrossCollectionCleanup(
        val hasMore: Boolean,
        val inviteeInvitations: Int,
        val eventComments: Int,
        val postLikes: Int
    )

    companion object {
        private const val TAG = "AirMateAccountDelete"
        private const val BATCH_SIZE = 50
        private const val MAX_CROSS_COLLECTION_PASSES = 10
        private const val DELETED_MEMBER_LABEL = "Deleted member"

        /**
         * Events in AirMate start with attendeeCount = 1L (the host), so only events with
         * attendeeCount > 1L or at least one APPROVED attendee document are shared.
         */
        internal fun hasSharedAttendees(
            attendeeCount: Long,
            hasApprovedAttendeeDoc: Boolean
        ): Boolean = attendeeCount > 1L || hasApprovedAttendeeDoc

        /**
         * Matches firestore.rules isValidCancelledAtOnUpdate(ex, inc):
         * - ACTIVE -> transitions to CANCELLED with serverTimestamp()
         * - legacy CANCELLED missing cancelledAt -> backfills cancelledAt = serverTimestamp()
         * - CANCELLED with existing cancelledAt -> preserves existing timestamp immutably
         * - non-CANCELLED with stray cancelledAt -> removes cancelledAt
         */
        internal fun cancelledAtActionForAnonymize(
            status: String,
            hasExistingCancelledAt: Boolean
        ): CancelledAtAction = when {
            status == "ACTIVE" -> CancelledAtAction.SET_SERVER_TIMESTAMP
            status == "CANCELLED" && !hasExistingCancelledAt -> CancelledAtAction.SET_SERVER_TIMESTAMP
            status == "CANCELLED" -> CancelledAtAction.KEEP_EXISTING
            hasExistingCancelledAt -> CancelledAtAction.DELETE_FIELD
            else -> CancelledAtAction.KEEP_EXISTING
        }

        internal fun parseCrossCollectionCleanupResponse(rawJson: String): ParsedCrossCollectionCleanup {
            val hasMore = Regex("\"hasMore\"\\s*:\\s*true").containsMatchIn(rawJson)
            fun extractInt(field: String): Int =
                Regex("\"$field\"\\s*:\\s*(\\d+)").find(rawJson)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            return ParsedCrossCollectionCleanup(
                hasMore = hasMore,
                inviteeInvitations = extractInt("inviteeInvitations"),
                eventComments = extractInt("eventComments"),
                postLikes = extractInt("postLikes")
            )
        }
    }
}
