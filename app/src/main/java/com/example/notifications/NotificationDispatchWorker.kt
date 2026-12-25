package com.example.notifications

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.BuildConfig
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.tasks.await
import java.io.IOException

/**
 * WorkManager retry worker for transient notification dispatch failures.
 * Always refreshes the Firebase ID token before retrying and aborts immediately
 * if the user signed out or switched accounts.
 */
class NotificationDispatchWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val endpoint = NotificationDispatchLogic.buildDispatchEndpoint(
            BuildConfig.AIRMATE_NOTIFICATION_WORKER_URL
        ) ?: run {
            Log.w(TAG, "Queued notification dispatch disabled: Worker URL is missing or invalid.")
            return Result.failure()
        }

        val rawEventType = inputData.getString(KEY_EVENT_TYPE).orEmpty()
        val eventType = runCatching { DispatchEventType.valueOf(rawEventType) }.getOrNull()
            ?: return Result.failure()
        val expectedUid = inputData.getString(KEY_ACTOR_UID).orEmpty()
        val idempotencyKey = inputData.getString(KEY_IDEMPOTENCY_KEY).orEmpty()
        val encodedSourceIds = inputData.getString(KEY_SOURCE_IDS).orEmpty()

        val currentUser = Firebase.auth.currentUser
        if (currentUser == null || (expectedUid.isNotBlank() && currentUser.uid != expectedUid)) {
            Log.i(TAG, "Skipping queued notification dispatch: auth session changed.")
            return Result.failure()
        }

        val idToken = try {
            currentUser.getIdToken(true).await()?.token
        } catch (e: IOException) {
            return if (runAttemptCount < NotificationDispatchLogic.MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure()
            }
        } catch (_: Exception) {
            return Result.failure()
        }

        if (idToken.isNullOrBlank()) {
            return Result.failure()
        }

        val request = NotificationDispatchRequest(
            eventType = eventType,
            sourceIds = NotificationDispatchLogic.decodeSourceIds(encodedSourceIds),
            idempotencyKey = idempotencyKey
        )

        val statusCode = try {
            NotificationDispatchHttpClient.postDispatch(
                endpoint = endpoint,
                idToken = idToken,
                jsonPayload = NotificationDispatchLogic.toSafeJsonPayload(request)
            )
        } catch (_: IOException) {
            return if (runAttemptCount < NotificationDispatchLogic.MAX_RETRY_ATTEMPTS) {
                Result.retry()
            } else {
                Result.failure()
            }
        }

        return when {
            statusCode in 200..299 -> Result.success()
            NotificationDispatchLogic.shouldRetryHttpStatus(statusCode) &&
                runAttemptCount < NotificationDispatchLogic.MAX_RETRY_ATTEMPTS -> Result.retry()
            else -> {
                Log.w(TAG, "Notification dispatch stopped (HTTP $statusCode, event=${eventType.name})")
                Result.failure()
            }
        }
    }

    companion object {
        private const val TAG = "AirMateNotifWork"
        const val KEY_EVENT_TYPE = "event_type"
        const val KEY_SOURCE_IDS = "source_ids"
        const val KEY_IDEMPOTENCY_KEY = "idempotency_key"
        const val KEY_ACTOR_UID = "actor_uid"
    }
}
