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
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class DispatchHttpResult(
    val statusCode: Int,
    val bodyPreview: String
)

internal object NotificationDispatchHttpClient {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val HEALTH_TIMEOUT_MS = 6_000
    private const val MAX_PREVIEW_BYTES = 1024

    fun getHealth(endpoint: String): DispatchHttpResult {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = HEALTH_TIMEOUT_MS
            readTimeout = HEALTH_TIMEOUT_MS
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "AirMate-Android")
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val preview = readBounded(stream)
            DispatchHttpResult(statusCode = code, bodyPreview = preview)
        } finally {
            connection.disconnect()
        }
    }

    fun postDispatch(endpoint: String, idToken: String, jsonPayload: String): DispatchHttpResult {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            useCaches = false
            setRequestProperty("Authorization", "Bearer $idToken")
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "AirMate-Android")
        }
        return try {
            val bytes = jsonPayload.toByteArray(Charsets.UTF_8)
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { os ->
                os.write(bytes)
                os.flush()
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val preview = readBounded(stream)
            DispatchHttpResult(statusCode = code, bodyPreview = preview)
        } finally {
            connection.disconnect()
        }
    }

    private fun readBounded(stream: java.io.InputStream?): String = try {
        stream?.use { input ->
            val buffer = ByteArray(MAX_PREVIEW_BYTES)
            var total = 0
            while (total < MAX_PREVIEW_BYTES) {
                val read = input.read(buffer, total, MAX_PREVIEW_BYTES - total)
                if (read <= 0) break
                total += read
            }
            if (total > 0) String(buffer, 0, total, Charsets.UTF_8) else ""
        }.orEmpty()
    } catch (_: Exception) {
        ""
    }
}

/**
 * Centralized client dispatcher for the Cloudflare Workers Free notification backend.
 *
 * Guarantees:
 * - Never blocks or reverts the user's primary Firestore action.
 * - Sends only allowlisted event types, source document IDs, and deterministic idempotency keys.
 * - Enqueues WorkManager retry with exponential backoff only on transient network/5xx/429 failures.
 * - Refreshes the Firebase ID token once if a cached token returns HTTP 401.
 * - Degrades safely with a single configuration warning when AIRMATE_NOTIFICATION_WORKER_URL is unconfigured or invalid.
 * - Never logs Firebase ID tokens, FCM registration tokens, or raw credentials.
 */
class NotificationDispatchRepository(
    context: Context,
    private val auth: FirebaseAuth,
    private val workerBaseUrlProvider: () -> String = { BuildConfig.AIRMATE_NOTIFICATION_WORKER_URL }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val missingUrlWarningLogged = AtomicBoolean(false)

    suspend fun checkWorkerHealth(): WorkerHealthStatus {
        val endpoint = NotificationDispatchLogic.buildHealthEndpoint(workerBaseUrlProvider())
            ?: return WorkerHealthStatus.UNCONFIGURED
        return withContext(Dispatchers.IO) {
            try {
                val res = NotificationDispatchHttpClient.getHealth(endpoint)
                NotificationDispatchLogic.parseHealthResponse(res.statusCode, res.bodyPreview)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                WorkerHealthStatus.OFFLINE
            }
        }
    }

    suspend fun sendSelfTestPush(): SelfTestPushResult {
        val endpoint = NotificationDispatchLogic.buildTestEndpoint(workerBaseUrlProvider())
            ?: return SelfTestPushResult.Unconfigured
        val user = auth.currentUser ?: return SelfTestPushResult.AuthRequired
        val actorUid = user.uid

        return withContext(Dispatchers.IO) {
            val idToken = runCatching { user.getIdToken(false).await()?.token }.getOrNull()
            if (idToken.isNullOrBlank()) return@withContext SelfTestPushResult.AuthRequired

            var result = try {
                NotificationDispatchHttpClient.postDispatch(endpoint, idToken, "{}")
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                return@withContext SelfTestPushResult.Failed("Couldn't reach the push notification service.")
            }

            if (result.statusCode == 401) {
                val refreshedUser = auth.currentUser
                if (refreshedUser != null && refreshedUser.uid == actorUid) {
                    val refreshedToken = runCatching { refreshedUser.getIdToken(true).await()?.token }.getOrNull()
                    if (!refreshedToken.isNullOrBlank()) {
                        result = try {
                            NotificationDispatchHttpClient.postDispatch(endpoint, refreshedToken, "{}")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: IOException) {
                            return@withContext SelfTestPushResult.Failed("Couldn't reach the push notification service.")
                        }
                    }
                }
            }

            val summary = NotificationDispatchLogic.parseSafeDispatchSummary(result.statusCode, result.bodyPreview)
            when {
                result.statusCode == 404 -> SelfTestPushResult.BackendNeedsRedeploy
                result.statusCode == 401 -> SelfTestPushResult.AuthRequired
                result.statusCode in 200..299 && summary.contains("NO_TOKENS") -> SelfTestPushResult.NoTokens
                result.statusCode in 200..299 && summary.contains("DUPLICATE_SKIPPED") -> SelfTestPushResult.AlreadySentRecently
                result.statusCode in 200..299 && (summary.contains("FAILED") || summary.contains("PARTIAL_FAILURE")) ->
                    SelfTestPushResult.Failed("Push delivery reported an error ($summary).")
                result.statusCode in 200..299 -> SelfTestPushResult.Sent
                else -> SelfTestPushResult.Failed("Push backend returned $summary.")
            }
        }
    }

    fun dispatchAsync(
        eventType: DispatchEventType,
        sourceIds: Map<String, String>,
        idempotencyKey: String = ""
    ) {
        val endpoint = NotificationDispatchLogic.buildDispatchEndpoint(workerBaseUrlProvider())
        if (endpoint == null) {
            if (missingUrlWarningLogged.compareAndSet(false, true)) {
                Log.w(TAG, "stage=config_missing Push notification dispatch disabled: Worker URL is missing or invalid.")
            }
            return
        }

        val actorUid = auth.currentUser?.uid ?: run {
            Log.w(TAG, "stage=auth_missing Skipping dispatch (${eventType.name}): no signed-in user.")
            return
        }
        val request = NotificationDispatchRequest(
            eventType = eventType,
            sourceIds = sourceIds,
            idempotencyKey = NotificationDispatchLogic.sanitizeIdempotencyKey(idempotencyKey)
        )

        Log.i(TAG, "stage=dispatch_invoked event=${eventType.name}")

        scope.launch {
            try {
                dispatchOnceOrEnqueueRetry(endpoint, actorUid, request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "stage=dispatch_exception event=${eventType.name} err=${e.javaClass.simpleName}")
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
            Log.w(TAG, "stage=token_io_error event=${request.eventType.name}; enqueueing retry")
            enqueueRetry(actorUid, request)
            return
        } catch (e: Exception) {
            Log.w(TAG, "stage=token_error event=${request.eventType.name} err=${e.javaClass.simpleName}")
            return
        }
        if (idToken.isNullOrBlank()) {
            Log.w(TAG, "stage=token_empty event=${request.eventType.name}")
            return
        }

        val jsonPayload = NotificationDispatchLogic.toSafeJsonPayload(request)
        var result = try {
            NotificationDispatchHttpClient.postDispatch(
                endpoint = endpoint,
                idToken = idToken,
                jsonPayload = jsonPayload
            )
        } catch (_: IOException) {
            Log.w(TAG, "stage=network_io_error event=${request.eventType.name}; enqueueing retry")
            enqueueRetry(actorUid, request)
            return
        }

        // Single forced refresh retry if a cached Firebase ID token was rejected as 401.
        if (result.statusCode == 401) {
            val refreshedUser = auth.currentUser
            if (refreshedUser != null && refreshedUser.uid == actorUid) {
                val refreshedToken = runCatching { refreshedUser.getIdToken(true).await()?.token }.getOrNull()
                if (!refreshedToken.isNullOrBlank()) {
                    Log.i(TAG, "stage=token_refresh_retry event=${request.eventType.name}")
                    result = try {
                        NotificationDispatchHttpClient.postDispatch(
                            endpoint = endpoint,
                            idToken = refreshedToken,
                            jsonPayload = jsonPayload
                        )
                    } catch (_: IOException) {
                        Log.w(TAG, "stage=network_io_error_after_refresh event=${request.eventType.name}; enqueueing retry")
                        enqueueRetry(actorUid, request)
                        return
                    }
                }
            }
        }

        val summary = NotificationDispatchLogic.parseSafeDispatchSummary(result.statusCode, result.bodyPreview)
        when {
            result.statusCode in 200..299 -> {
                if (summary.contains("NO_TOKENS") || summary.contains("FAILED") || summary.contains("PARTIAL_FAILURE")) {
                    Log.w(TAG, "stage=worker_attention event=${request.eventType.name} $summary")
                } else {
                    Log.i(TAG, "stage=worker_ok event=${request.eventType.name} $summary")
                }
            }
            NotificationDispatchLogic.shouldRetryHttpStatus(result.statusCode) -> {
                Log.w(TAG, "stage=worker_retryable event=${request.eventType.name} $summary; enqueueing retry")
                enqueueRetry(actorUid, request)
            }
            else -> {
                Log.w(TAG, "stage=worker_rejected event=${request.eventType.name} $summary")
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
