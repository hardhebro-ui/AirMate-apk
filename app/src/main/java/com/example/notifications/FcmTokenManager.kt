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
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

object FcmTokenManager {
    private const val TAG = "AirMateFcm"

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

    /**
     * Fetches the current device FCM registration token and associates it with the signed-in UID.
     * Safe to call repeatedly; uses a deterministic SHA-256 doc ID per device token.
     */
    suspend fun syncCurrentTokenForUser(context: Context, userId: String) {
        if (userId.isBlank()) return
        if (Firebase.auth.currentUser?.uid != userId) return
        try {
            val token = withContext(Dispatchers.IO) {
                FirebaseMessaging.getInstance().token.await()
            }
            if (token.isBlank()) return
            val repo = NotificationRepository(
                SaathFirestoreProvider.getInstance(context.applicationContext),
                Firebase.auth
            )
            repo.upsertFcmToken(
                userId = userId,
                token = token,
                appVersion = appVersionName(context),
                deviceLabel = deviceLabel()
            ).onSuccess { docId ->
                Log.i(TAG, "FCM token registered ($docId)")
            }.onFailure { err ->
                Log.w(TAG, "FCM token registration failed: ${err.javaClass.simpleName}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "FCM token unavailable: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Persists a rotated token provided by FirebaseMessagingService.onNewToken.
     */
    suspend fun persistRotatedToken(context: Context, token: String) {
        val uid = Firebase.auth.currentUser?.uid ?: return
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
            )
            Log.i(TAG, "Rotated FCM token synced")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to sync rotated FCM token: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Removes this device's FCM token before signing out so notifications stop going to a logged-out device.
     */
    suspend fun removeCurrentTokenBeforeSignOut(context: Context) {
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
            Log.i(TAG, "FCM token removed on sign-out")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "FCM token cleanup skipped: ${e.javaClass.simpleName}")
        }
    }
}
