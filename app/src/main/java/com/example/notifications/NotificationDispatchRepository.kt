package com.example.notifications

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.BuildConfig
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object NotificationDispatchHttpClient {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000

    fun postDispatch(endpoint: String, idToken: String, jsonPayload: String): Int {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            useCaches = false
            setRequestProperty("Authorization", "Bearer $idToken")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val bytes = jsonPayload.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }
}

/**
 * Centralized client dispatcher for the Cloudflare Workers Free notification backend.
 *
 * Guarantees:
 * - Never blocks or reverts the user's primary Firestore action.
 * - Sends only allowlisted event types, source document IDs, and deterministic idempotency keys.
 * - Enqueues WorkManager retry with exponential backoff only on transient network/5xx/429 failures.
 * - Degrades safely with a single configuration warning when AIRMATE_NOTIFICATION_WORKER_URL is unconfigured or invalid.
 * - Never logs Firebase ID tokens or raw credentials.
 */
class NotificationDispatchRepository(
    context: Context,
    private val auth: FirebaseAuth,
    private val workerBaseUrlProvider: () -> String = { BuildConfig.AIRMATE_NOTIFICATION_WORKER_URL }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val missingUrlWarningLogged = AtomicBoolean(false)

    fun dispatchAsync(
        eventType: DispatchEventType,
        sourceIds: Map<String, String>,
        idempotencyKey: String = ""
    ) {
        val endpoint = NotificationDispatchLogic.buildDispatchEndpoint(workerBaseUrlProvider())
        if (endpoint == null) {
            if (missingUrlWarningLogged.compareAndSet(false, true)) {
                Log.w(TAG, "Push notification dispatch disabled: Worker URL is missing or invalid.")
            }
            return
        }

        val actorUid = auth.currentUser?.uid ?: return
        val request = NotificationDispatchRequest(
            eventType = eventType,
            sourceIds = sourceIds,
            idempotencyKey = NotificationDispatchLogic.sanitizeIdempotencyKey(idempotencyKey)
        )

        scope.launch {
            try {
                dispatchOnceOrEnqueueRetry(endpoint, actorUid, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Notification dispatch skipped (${eventType.name}): ${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun dispatchOnceOrEnqueueRetry(
        endpoint: String,
        actorUid: String,
        request: NotificationDispatchRequest
    ) {
        val user = auth.currentUser ?: return
        if (user.uid != actorUid) return

        val idToken = try {
            user.getIdToken(false).await()?.token
        } catch (_: IOException) {
            enqueueRetry(actorUid, request)
            return
        } catch (_: Exception) {
            return
        }
        if (idToken.isNullOrBlank()) return

        val statusCode = try {
            NotificationDispatchHttpClient.postDispatch(
                endpoint = endpoint,
                idToken = idToken,
                jsonPayload = NotificationDispatchLogic.toSafeJsonPayload(request)
            )
        } catch (_: IOException) {
            enqueueRetry(actorUid, request)
            return
        }

        when {
            statusCode in 200..299 -> Unit
            NotificationDispatchLogic.shouldRetryHttpStatus(statusCode) -> {
                enqueueRetry(actorUid, request)
            }
            else -> {
                Log.w(TAG, "Permanent dispatch rejection (HTTP $statusCode, event=${request.eventType.name})")
            }
        }
    }

    private fun enqueueRetry(actorUid: String, request: NotificationDispatchRequest) {
        val inputData = Data.Builder()
            .putString(NotificationDispatchWorker.KEY_EVENT_TYPE, request.eventType.name)
            .putString(
                NotificationDispatchWorker.KEY_SOURCE_IDS,
                NotificationDispatchLogic.encodeSourceIdsJson(request.sourceIds)
            )
            .putString(NotificationDispatchWorker.KEY_IDEMPOTENCY_KEY, request.idempotencyKey)
            .putString(NotificationDispatchWorker.KEY_ACTOR_UID, actorUid)
            .build()

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val workRequest = OneTimeWorkRequestBuilder<NotificationDispatchWorker>()
            .setInputData(inputData)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
            .build()

        val uniqueName = NotificationDispatchLogic.buildUniqueWorkName(request)
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            uniqueName,
            ExistingWorkPolicy.KEEP,
            workRequest
        )
    }

    companion object {
        private const val TAG = "AirMateNotifDispatch"
    }
}
