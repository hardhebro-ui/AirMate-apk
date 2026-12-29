package com.example.notifications

import android.content.Context
import android.os.Build
import android.util.Log
import com.example.repositories.NotificationRepository
import com.example.repositories.SaathFirestoreProvider
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

sealed class FcmSyncStatus {
    data object Idle : FcmSyncStatus()
    data object Syncing : FcmSyncStatus()
    data class Registered(val docPrefix: String, val syncedAtMillis: Long) : FcmSyncStatus()
    data class Unavailable(val reason: String) : FcmSyncStatus()
}

object FcmTokenManager {
    private const val TAG = "AirMateFcm"
    private const val SYNC_THROTTLE_MS = 10 * 60_000L

    private val _syncStatus = MutableStateFlow<FcmSyncStatus>(FcmSyncStatus.Idle)
    val syncStatus: StateFlow<FcmSyncStatus> = _syncStatus.asStateFlow()

    @Volatile
    private var lastSyncedUid: String? = null

    @Volatile
    private var lastSyncedTokenDocId: String? = null

    @Volatile
    private var lastSyncedAtMillis: Long = 0L

    private fun appVersionName(context: Context): String? = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Exception) {
        null
    }

    private fun deviceLabel(): String {
        val brand = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        return "$brand $model".trim().ifBlank { "Android device" }.take(80)
    }

    private fun resetThrottle() {
        lastSyncedUid = null
        lastSyncedTokenDocId = null
        lastSyncedAtMillis = 0L
        _syncStatus.value = FcmSyncStatus.Idle
    }

    fun resetLocalState() {
        resetThrottle()
    }

    /**
     * Fetches the current device FCM registration token and associates it with the signed-in UID.
     * Safe to call on launch and ON_RESUME: uses a deterministic SHA-256 doc ID per device token
     * and skips redundant Firestore writes for the same UID + token within 10 minutes.
     */
    suspend fun syncCurrentTokenForUser(
        context: Context,
        userId: String,
        force: Boolean = false
    ) {
        if (userId.isBlank()) return
        if (Firebase.auth.currentUser?.uid != userId) return
        if (force || _syncStatus.value !is FcmSyncStatus.Registered) {
            _syncStatus.value = FcmSyncStatus.Syncing
        }
        try {
            val token = withContext(Dispatchers.IO) {
                FirebaseMessaging.getInstance().token.await()
            }
            if (token.isBlank()) {
                Log.w(TAG, "stage=token_empty FCM returned blank token")
                resetThrottle()
                _syncStatus.value = FcmSyncStatus.Unavailable("FCM returned an empty token.")
                return
            }
            val docId = NotificationLogic.tokenDocumentId(token)
            val now = System.currentTimeMillis()
            if (!force &&
                lastSyncedUid == userId &&
                lastSyncedTokenDocId == docId &&
                now - lastSyncedAtMillis < SYNC_THROTTLE_MS
            ) {
                _syncStatus.value = FcmSyncStatus.Registered(docId.take(12), lastSyncedAtMillis)
                return
            }

            val repo = NotificationRepository(
                SaathFirestoreProvider.getInstance(context.applicationContext),
                Firebase.auth
            )
            repo.upsertFcmToken(
                userId = userId,
                token = token,
                appVersion = appVersionName(context),
                deviceLabel = deviceLabel()
            ).onSuccess { savedDocId ->
                lastSyncedUid = userId
                lastSyncedTokenDocId = savedDocId
                lastSyncedAtMillis = now
                _syncStatus.value = FcmSyncStatus.Registered(savedDocId.take(12), now)
                Log.i(TAG, "stage=token_registered docPrefix=${savedDocId.take(12)}")
            }.onFailure { err ->
                resetThrottle()
                _syncStatus.value = FcmSyncStatus.Unavailable("Couldn't save device token.")
                Log.w(TAG, "stage=token_register_failed err=${err.javaClass.simpleName}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            resetThrottle()
            _syncStatus.value = FcmSyncStatus.Unavailable("Push token unavailable on this device.")
            Log.w(TAG, "stage=token_unavailable err=${e.javaClass.simpleName}")
        }
    }

    /**
     * Persists a rotated token provided by FirebaseMessagingService.onNewToken.
     */
    suspend fun persistRotatedToken(context: Context, token: String) {
        val uid = Firebase.auth.currentUser?.uid ?: run {
            Log.i(TAG, "stage=token_rotated_skipped no_signed_in_user")
            return
        }
        if (token.isBlank()) return
        try {
            val repo = NotificationRepository(
                SaathFirestoreProvider.getInstance(context.applicationContext),
                Firebase.auth
            )
            repo.upsertFcmToken(
                userId = uid,
                token = token,
                appVersion = appVersionName(context),
                deviceLabel = deviceLabel()
            ).onSuccess { savedDocId ->
                lastSyncedUid = uid
                lastSyncedTokenDocId = savedDocId
                val syncedAt = System.currentTimeMillis()
                lastSyncedAtMillis = syncedAt
                _syncStatus.value = FcmSyncStatus.Registered(savedDocId.take(12), syncedAt)
                Log.i(TAG, "stage=token_rotated_synced docPrefix=${savedDocId.take(12)}")
            }.onFailure { err ->
                resetThrottle()
                _syncStatus.value = FcmSyncStatus.Unavailable("Couldn't save rotated device token.")
                Log.w(TAG, "stage=token_rotated_failed err=${err.javaClass.simpleName}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            resetThrottle()
            Log.w(TAG, "stage=token_rotated_exception err=${e.javaClass.simpleName}")
        }
    }

    /**
     * Removes this device's FCM token before signing out so notifications stop going to a logged-out device.
     */
    suspend fun removeCurrentTokenBeforeSignOut(context: Context) {
        resetThrottle()
        val uid = Firebase.auth.currentUser?.uid ?: return
        try {
            val token = withContext(Dispatchers.IO) {
                FirebaseMessaging.getInstance().token.await()
            }
            if (token.isBlank()) return
            val repo = NotificationRepository(
                SaathFirestoreProvider.getInstance(context.applicationContext),
                Firebase.auth
            )
            repo.removeFcmToken(uid, token)
            Log.i(TAG, "stage=token_removed_on_signout")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "stage=token_cleanup_skipped err=${e.javaClass.simpleName}")
        }
    }
}
