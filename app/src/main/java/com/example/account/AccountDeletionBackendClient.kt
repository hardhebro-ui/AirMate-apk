package com.example.account

import com.example.BuildConfig
import com.example.notifications.NotificationDispatchLogic
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTPS client communicating strictly with AirMate's authenticated Cloudflare Worker
 * 7-day account deletion endpoints.
 *
 * Security invariants:
 * - Never sends client-supplied UID, email, deadline, or status (POST body is strictly "{}").
 * - Always attaches a verified Firebase ID token over HTTPS.
 * - Never logs tokens, emails, or raw response bodies.
 */
class HttpAccountDeletionBackendClient(
    private val auth: FirebaseAuth = Firebase.auth,
    private val workerBaseUrlProvider: () -> String = { BuildConfig.AIRMATE_NOTIFICATION_WORKER_URL }
) : AccountDeletionGateway {

    override fun currentUserId(): String? = auth.currentUser?.uid

    override suspend fun fetchStatus(): GraceApiResult<GraceDeletionInfo> {
        val endpoint = NotificationDispatchLogic.buildAccountDeletionStatusEndpoint(workerBaseUrlProvider())
            ?: return GraceApiResult.Failure(
                type = GraceErrorType.UNCONFIGURED,
                message = "Account status service is not configured.",
                retryable = false
            )
        return execute(
            endpoint = endpoint,
            method = "GET",
            forceRefreshToken = false
        )
    }

    override suspend fun requestDeletion(): GraceApiResult<GraceDeletionInfo> {
        val endpoint = NotificationDispatchLogic.buildAccountDeletionRequestEndpoint(workerBaseUrlProvider())
            ?: return GraceApiResult.Failure(
                type = GraceErrorType.UNCONFIGURED,
                message = "Account deletion service is not configured.",
                retryable = false
            )
        return execute(
            endpoint = endpoint,
            method = "POST",
            forceRefreshToken = true
        )
    }

    override suspend fun restoreAccount(): GraceApiResult<GraceDeletionInfo> {
        val endpoint = NotificationDispatchLogic.buildAccountDeletionCancelEndpoint(workerBaseUrlProvider())
            ?: return GraceApiResult.Failure(
                type = GraceErrorType.UNCONFIGURED,
                message = "Account recovery service is not configured.",
                retryable = false
            )
        return execute(
            endpoint = endpoint,
            method = "POST",
            forceRefreshToken = true
        )
    }

    private suspend fun execute(
        endpoint: String,
        method: String,
        forceRefreshToken: Boolean
    ): GraceApiResult<GraceDeletionInfo> = withContext(Dispatchers.IO) {
        val user = auth.currentUser
            ?: return@withContext GraceApiResult.Failure(
                type = GraceErrorType.UNAUTHORIZED,
                message = "You must be signed in to continue.",
                retryable = false
            )

        val token = try {
            user.getIdToken(forceRefreshToken).await().token
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            return@withContext GraceApiResult.Failure(
                type = GraceErrorType.NETWORK_ERROR,
                message = "Unable to verify your session. Please check your connection and try again.",
                retryable = true
            )
        }

        if (token.isNullOrBlank()) {
            return@withContext GraceApiResult.Failure(
                type = GraceErrorType.UNAUTHORIZED,
                message = "Your session expired. Please sign in again.",
                retryable = false
            )
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15_000
                readTimeout = 15_000
                useCaches = false
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
                if (method == "POST") {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { out ->
                        out.write("{}".toByteArray(Charsets.UTF_8))
                    }
                }
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

            if (code in 200..299) {
                val info = GraceDeletionLogic.parseGraceDeletionInfo(body)
                    ?: return@withContext GraceApiResult.Failure(
                        type = GraceErrorType.TEMPORARY_FAILURE,
                        message = "Received an unexpected response from the server. Please try again.",
                        retryable = true
                    )
                GraceApiResult.Success(info)
            } else {
                GraceDeletionLogic.mapHttpError(code, body)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            GraceApiResult.Failure(
                type = GraceErrorType.NETWORK_ERROR,
                message = "Couldn't reach AirMate right now. Please check your internet connection and try again.",
                retryable = true
            )
        } catch (_: Exception) {
            GraceApiResult.Failure(
                type = GraceErrorType.TEMPORARY_FAILURE,
                message = "Something went wrong while contacting the server. Please try again.",
                retryable = true
            )
        } finally {
            conn?.disconnect()
        }
    }
}
