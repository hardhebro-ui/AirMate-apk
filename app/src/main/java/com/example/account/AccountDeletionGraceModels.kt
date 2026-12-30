package com.example.account

import androidx.compose.runtime.Immutable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class GraceDeletionStatus {
    NONE,
    PENDING,
    PROCESSING,
    RESTORED,
    COMPLETED;

    companion object {
        fun fromWire(raw: String?): GraceDeletionStatus = when (raw?.trim()?.uppercase(Locale.US)) {
            "PENDING" -> PENDING
            "PROCESSING" -> PROCESSING
            "RESTORED" -> RESTORED
            "COMPLETED" -> COMPLETED
            else -> NONE
        }
    }
}

@Immutable
data class GraceDeletionInfo(
    val status: GraceDeletionStatus = GraceDeletionStatus.NONE,
    val serverNow: String? = null,
    val requestedAt: String? = null,
    val scheduledDeletionAt: String? = null,
    val restoredAt: String? = null,
    val completedAt: String? = null,
    val remainingSeconds: Long = 0L,
    val canRestore: Boolean = false,
    val graceDays: Int = 7,
    val alreadyPending: Boolean = false,
    val alreadyRestored: Boolean = false,
    val emailStatus: String? = null
)

enum class GraceErrorType {
    UNAUTHORIZED,
    RECENT_LOGIN_REQUIRED,
    DISABLED,
    ALREADY_PROCESSING,
    GRACE_EXPIRED,
    ALREADY_COMPLETED,
    NOT_FOUND,
    NETWORK_ERROR,
    UNCONFIGURED,
    BACKEND_OUTDATED,
    TEMPORARY_FAILURE,
    USER_MISMATCH,
    CANCELLED,
    VALIDATION
}

sealed interface GraceApiResult<out T> {
    data class Success<T>(val value: T) : GraceApiResult<T>
    data class Failure(
        val type: GraceErrorType,
        val message: String,
        val retryable: Boolean
    ) : GraceApiResult<Nothing>
}

sealed interface GraceDeletionRequestState {
    data object Idle : GraceDeletionRequestState
    data object Reauthenticating : GraceDeletionRequestState
    data object Submitting : GraceDeletionRequestState
    data class Scheduled(val info: GraceDeletionInfo) : GraceDeletionRequestState
    data class Error(
        val type: GraceErrorType,
        val message: String,
        val canRetry: Boolean = true,
        val requiresRecentLogin: Boolean = false
    ) : GraceDeletionRequestState
}

sealed interface RecoveryActionState {
    data object Idle : RecoveryActionState
    data object Restoring : RecoveryActionState
    data class Error(
        val message: String,
        val canRetry: Boolean = true,
        val terminal: Boolean = false
    ) : RecoveryActionState
}

sealed interface DeletionGateState {
    data object Checking : DeletionGateState
    data object AllowApp : DeletionGateState
    data class PendingRecovery(
        val info: GraceDeletionInfo,
        val actionState: RecoveryActionState = RecoveryActionState.Idle
    ) : DeletionGateState
    data class BlockedProcessing(val info: GraceDeletionInfo) : DeletionGateState
    data object CompletedDeletion : DeletionGateState
    data class Error(val message: String) : DeletionGateState
}

interface AccountDeletionGateway {
    fun currentUserId(): String?
    suspend fun fetchStatus(): GraceApiResult<GraceDeletionInfo>
    suspend fun requestDeletion(): GraceApiResult<GraceDeletionInfo>
    suspend fun restoreAccount(): GraceApiResult<GraceDeletionInfo>
}

/**
 * Pure-JVM helpers for parsing Worker responses, mapping safe user messages,
 * deciding gate routing, and formatting remaining grace-period time.
 */
object GraceDeletionLogic {

    private fun extractString(json: String, key: String): String? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"([^\"]{0,256})\"")
        return pattern.find(json)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }

    private fun extractBoolean(json: String, key: String): Boolean? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(true|false)")
        return when (pattern.find(json)?.groupValues?.getOrNull(1)) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun extractLong(json: String, key: String): Long? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)")
        return pattern.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    fun parseGraceDeletionInfo(rawJson: String?): GraceDeletionInfo? {
        val body = rawJson?.trim().orEmpty()
        if (body.isEmpty() || !body.startsWith("{")) return null
        val ok = extractBoolean(body, "ok") ?: return null
        if (!ok) return null
        val statusStr = extractString(body, "status") ?: return null
        val status = GraceDeletionStatus.fromWire(statusStr)
        val graceDays = (extractLong(body, "graceDays") ?: 7L).toInt().coerceIn(1, 30)
        val remaining = (extractLong(body, "remainingSeconds") ?: 0L).coerceAtLeast(0L)
        return GraceDeletionInfo(
            status = status,
            serverNow = extractString(body, "serverNow"),
            requestedAt = extractString(body, "requestedAt"),
            scheduledDeletionAt = extractString(body, "scheduledDeletionAt"),
            restoredAt = extractString(body, "restoredAt"),
            completedAt = extractString(body, "completedAt"),
            remainingSeconds = remaining,
            canRestore = extractBoolean(body, "canRestore") ?: false,
            graceDays = graceDays,
            alreadyPending = extractBoolean(body, "alreadyPending") ?: false,
            alreadyRestored = extractBoolean(body, "alreadyRestored") ?: false,
            emailStatus = extractString(body, "emailStatus")
        )
    }

    fun mapHttpError(statusCode: Int, rawBody: String?): GraceApiResult.Failure {
        val body = rawBody.orEmpty()
        val errorCode = extractString(body, "errorCode")?.uppercase(Locale.US).orEmpty()
        val retryableFromBody = extractBoolean(body, "retryable") ?: false

        return when {
            errorCode == "RECENT_LOGIN_REQUIRED" -> GraceApiResult.Failure(
                type = GraceErrorType.RECENT_LOGIN_REQUIRED,
                message = "Please verify your identity again before continuing.",
                retryable = false
            )
            errorCode == "DELETION_GRACE_DISABLED" -> GraceApiResult.Failure(
                type = GraceErrorType.DISABLED,
                message = "Account deletion requests are temporarily unavailable. Please try again later.",
                retryable = false
            )
            errorCode == "DELETION_ALREADY_PROCESSING" -> GraceApiResult.Failure(
                type = GraceErrorType.ALREADY_PROCESSING,
                message = "Your account deletion is already being finalized and can no longer be changed.",
                retryable = false
            )
            errorCode == "DELETION_GRACE_EXPIRED" -> GraceApiResult.Failure(
                type = GraceErrorType.GRACE_EXPIRED,
                message = "The 7-day recovery window has expired, so this account can no longer be restored.",
                retryable = false
            )
            errorCode == "DELETION_ALREADY_COMPLETED" -> GraceApiResult.Failure(
                type = GraceErrorType.ALREADY_COMPLETED,
                message = "This account has already been permanently deleted.",
                retryable = false
            )
            errorCode == "DELETION_REQUEST_NOT_FOUND" -> GraceApiResult.Failure(
                type = GraceErrorType.NOT_FOUND,
                message = "No pending account deletion request was found.",
                retryable = false
            )
            errorCode == "GRACE_PERIOD_REQUIRED" -> GraceApiResult.Failure(
                type = GraceErrorType.VALIDATION,
                message = "Please update AirMate to request account deletion with the 7-day grace period.",
                retryable = false
            )
            statusCode == 401 -> GraceApiResult.Failure(
                type = GraceErrorType.UNAUTHORIZED,
                message = "Your session expired. Please sign in again.",
                retryable = false
            )
            statusCode == 404 -> GraceApiResult.Failure(
                type = GraceErrorType.BACKEND_OUTDATED,
                message = "Account deletion service is not available on the server yet. Please try again shortly.",
                retryable = true
            )
            statusCode == 429 || statusCode in 500..599 -> GraceApiResult.Failure(
                type = GraceErrorType.TEMPORARY_FAILURE,
                message = "The server is temporarily unavailable. Please check your connection and try again.",
                retryable = true
            )
            else -> GraceApiResult.Failure(
                type = GraceErrorType.VALIDATION,
                message = "We couldn't complete that request right now. Please try again.",
                retryable = retryableFromBody
            )
        }
    }

    fun decideGateState(info: GraceDeletionInfo): DeletionGateState = when (info.status) {
        GraceDeletionStatus.NONE,
        GraceDeletionStatus.RESTORED -> DeletionGateState.AllowApp
        GraceDeletionStatus.PENDING -> DeletionGateState.PendingRecovery(info = info)
        GraceDeletionStatus.PROCESSING -> DeletionGateState.BlockedProcessing(info = info)
        GraceDeletionStatus.COMPLETED -> DeletionGateState.CompletedDeletion
    }

    fun formatRemainingTime(remainingSeconds: Long): String {
        if (remainingSeconds <= 0L) return "Deadline passed"
        val totalMinutes = remainingSeconds / 60L
        val days = totalMinutes / (60L * 24L)
        val hours = (totalMinutes % (60L * 24L)) / 60L
        val minutes = totalMinutes % 60L

        return when {
            days > 0L -> {
                val dayLabel = if (days == 1L) "1 day" else "$days days"
                if (hours > 0L) {
                    val hrLabel = if (hours == 1L) "1 hour" else "$hours hours"
                    "$dayLabel, $hrLabel remaining"
                } else {
                    "$dayLabel remaining"
                }
            }
            hours > 0L -> {
                val hrLabel = if (hours == 1L) "1 hour" else "$hours hours"
                val minLabel = if (minutes == 1L) "1 min" else "$minutes mins"
                if (minutes > 0L) "$hrLabel, $minLabel remaining" else "$hrLabel remaining"
            }
            minutes > 0L -> {
                val minLabel = if (minutes == 1L) "1 minute" else "$minutes minutes"
                "$minLabel remaining"
            }
            else -> "Less than 1 minute remaining"
        }
    }

    fun formatDeadlineDisplay(isoString: String?, timeZone: TimeZone = TimeZone.getDefault()): String {
        if (isoString.isNullOrBlank()) return "Unavailable"
        val parsers = listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")
        var parsed: Date? = null
        for (pattern in parsers) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply {
                    this.timeZone = TimeZone.getTimeZone("UTC")
                }
                parsed = fmt.parse(isoString.trim())
                if (parsed != null) break
            } catch (_: Exception) {
                // Try next ISO format
            }
        }
        if (parsed == null) return isoString
        val out = SimpleDateFormat("MMM d, yyyy 'at' h:mm a z", Locale.US).apply {
            this.timeZone = timeZone
        }
        return out.format(parsed)
    }

    fun formatEmailStatusNotice(emailStatus: String?): String = when (emailStatus?.trim()?.uppercase(Locale.US)) {
        "SENT" -> "We sent a confirmation email with your scheduled deletion date."
        "EMAIL_DISABLED", "DISABLED" ->
            "Email notifications are currently disabled. You can sign back in before the deadline to check status or restore your account."
        "WAITING_FOR_CONFIGURATION", "NOT_CONFIGURED", "PENDING", "QUEUED_RETRYABLE" ->
            "Email notifications are queued and will be sent once the server email provider is active."
        "DRY_RUN" ->
            "Email delivery is currently in server dry-run mode, so no email was sent."
        else -> "You can sign back in before the deadline to restore your account."
    }
}
