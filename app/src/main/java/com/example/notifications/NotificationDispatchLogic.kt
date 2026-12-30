package com.example.notifications

import java.security.MessageDigest

enum class DispatchEventType {
    CHAT_MESSAGE,
    EVENT_JOIN,
    EVENT_LEAVE,
    EVENT_RSVP_STATUS,
    EVENT_UPDATED,
    EVENT_CANCELLED,
    EVENT_COMPLETED,
    EVENT_INVITATION,
    EVENT_INVITATION_RESPONSE,
    EVENT_COMMENT,
    MEETUP_REQUEST,
    MEETUP_STATUS,
    FRIENDSHIP_VERIFIED,
    POST_LIKE,
    SAFETY_REPORT_ACK
}

data class NotificationDispatchRequest(
    val eventType: DispatchEventType,
    val sourceIds: Map<String, String>,
    val idempotencyKey: String = ""
)

enum class WorkerHealthStatus {
    CHECKING,
    ONLINE,
    OFFLINE,
    UNCONFIGURED
}

sealed class SelfTestPushResult {
    data object Sent : SelfTestPushResult()
    data object AlreadySentRecently : SelfTestPushResult()
    data object NoTokens : SelfTestPushResult()
    data object BackendNeedsRedeploy : SelfTestPushResult()
    data object Unconfigured : SelfTestPushResult()
    data object AuthRequired : SelfTestPushResult()
    data class Failed(val message: String) : SelfTestPushResult()
}

object NotificationDispatchLogic {
    private const val DISPATCH_PATH = "/v1/notifications/dispatch"
    private const val HEALTH_PATH = "/health"
    private const val TEST_PATH = "/v1/notifications/test"
    private const val ACCOUNT_CLEANUP_PATH = "/v1/account/cleanup"
    private const val ACCOUNT_DELETION_REQUEST_PATH = "/v1/account/deletion/request"
    private const val ACCOUNT_DELETION_STATUS_PATH = "/v1/account/deletion/status"
    private const val ACCOUNT_DELETION_CANCEL_PATH = "/v1/account/deletion/cancel"
    const val MAX_RETRY_ATTEMPTS = 4

    /**
     * Validates and normalizes the public HTTPS Cloudflare Worker base URL.
     * Returns null when unconfigured, placeholder, non-HTTPS, contains credentials/query/fragment,
     * or includes a path suffix (such as /health or /v1/notifications/dispatch) so the app degrades safely.
     */
    fun normalizeWorkerBaseUrl(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        if (clean.isBlank()) return null
        if (clean.startsWith("YOUR_", ignoreCase = true)) return null
        if (!clean.startsWith("https://", ignoreCase = true)) return null
        if (clean.contains("?") || clean.contains("#")) return null
        if (clean.any { it.isWhitespace() || it <= ' ' }) return null
        val trimmed = clean.trimEnd('/')
        val hostPart = trimmed.substring(8)
        if (hostPart.isBlank()) return null
        if (hostPart.contains('/') || hostPart.contains('\\') || hostPart.contains('@')) return null
        val hostOnly = hostPart.substringBefore(':')
        if (hostOnly.isBlank() || hostOnly.startsWith('.') || hostOnly.endsWith('.')) return null
        return "https://$hostPart"
    }

    fun buildDispatchEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$DISPATCH_PATH"
    }

    fun buildHealthEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$HEALTH_PATH"
    }

    fun buildTestEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$TEST_PATH"
    }

    fun buildAccountCleanupEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$ACCOUNT_CLEANUP_PATH"
    }

    fun buildAccountDeletionRequestEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$ACCOUNT_DELETION_REQUEST_PATH"
    }

    fun buildAccountDeletionStatusEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$ACCOUNT_DELETION_STATUS_PATH"
    }

    fun buildAccountDeletionCancelEndpoint(rawBaseUrl: String?): String? {
        val base = normalizeWorkerBaseUrl(rawBaseUrl) ?: return null
        return "$base$ACCOUNT_DELETION_CANCEL_PATH"
    }

    fun parseHealthResponse(statusCode: Int, rawBody: String?): WorkerHealthStatus {
        if (statusCode !in 200..299) return WorkerHealthStatus.OFFLINE
        val compact = rawBody?.replace("\\s+".toRegex(), "").orEmpty()
        return if (compact.contains("\"ok\":true")) {
            WorkerHealthStatus.ONLINE
        } else {
            WorkerHealthStatus.OFFLINE
        }
    }

    /**
     * Returns true only for temporary network/rate-limit/server errors.
     * Permanent auth or validation errors (400, 401, 403, 404, 409, 413, 415) never loop.
     */
    fun shouldRetryHttpStatus(statusCode: Int): Boolean =
        statusCode == 408 || statusCode == 429 || statusCode in 500..599

    fun isPermanentFailureStatus(statusCode: Int): Boolean =
        statusCode in 400..499 && statusCode != 408 && statusCode != 429

    fun sanitizeIdempotencyKey(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        return clean.filter { it.isLetterOrDigit() || it == '_' || it == ':' || it == '-' }.take(128)
    }

    /**
     * Generates a safe, bounded idempotency key for a single event-join attempt.
     * Ensures leave+rejoin notifies the host again while WorkManager retries reuse the same key.
     */
    fun buildEventJoinIdempotencyKey(
        eventId: String,
        actorUid: String,
        resultingStatus: String,
        attemptMillis: Long
    ): String {
        val safeEvent = eventId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(40)
        val safeUid = actorUid.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(40)
        val safeStatus = resultingStatus.uppercase().filter { it.isLetter() }.take(12)
        val safeTs = attemptMillis.coerceAtLeast(0L).toString()
        return sanitizeIdempotencyKey("join_${safeEvent}_${safeUid}_${safeStatus}_$safeTs")
    }

    /**
     * Extracts only safe diagnostic statuses and error codes from a Worker JSON response.
     * Never returns raw tokens, user IDs, or arbitrary response bodies.
     */
    fun parseSafeDispatchSummary(statusCode: Int, rawBody: String?): String {
        val body = rawBody?.trim().orEmpty()
        if (body.isEmpty()) return "http=$statusCode"
        val statusMatches = Regex("\"status\"\\s*:\\s*\"([A-Z0-9_]{1,32})\"")
            .findAll(body)
            .map { it.groupValues[1] }
            .distinct()
            .take(5)
            .toList()
        val errorCode = Regex("\"errorCode\"\\s*:\\s*\"([A-Za-z0-9_]{1,48})\"")
            .find(body)
            ?.groupValues
            ?.getOrNull(1)
        val errorCodesList = Regex("\"errorCodes\"\\s*:\\s*\\[([^\\]]{0,160})\\]")
            .findAll(body)
            .flatMap { m ->
                Regex("\"([A-Za-z0-9_]{1,48})\"").findAll(m.groupValues[1]).map { it.groupValues[1] }
            }
            .distinct()
            .take(5)
            .toList()
        val tokenCounts = Regex("\"tokenCount\"\\s*:\\s*(\\d+)")
            .findAll(body)
            .map { it.groupValues[1] }
            .take(3)
            .toList()

        val parts = mutableListOf("http=$statusCode")
        if (statusMatches.isNotEmpty()) parts.add("outcomes=${statusMatches.joinToString(",")}")
        if (tokenCounts.isNotEmpty()) parts.add("tokens=${tokenCounts.joinToString(",")}")
        if (errorCode != null) parts.add("errorCode=$errorCode")
        if (errorCodesList.isNotEmpty()) parts.add("errorCodes=${errorCodesList.joinToString(",")}")
        return parts.joinToString(" ")
    }

    /**
     * Produces a deterministic WorkManager unique work name so immediate attempts and retries
     * share the same queue slot and idempotency identity.
     */
    fun buildUniqueWorkName(request: NotificationDispatchRequest): String {
        val canonicalSource = request.sourceIds.entries
            .sortedBy { it.key }
            .joinToString("&") { "${it.key}=${it.value.trim()}" }
        val seed = "${request.eventType.name}|$canonicalSource|${sanitizeIdempotencyKey(request.idempotencyKey)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        val hex = digest.take(12).joinToString("") { "%02x".format(it) }
        return "airmate_notif_$hex"
    }

    /**
     * Serializes the minimal allowlisted dispatch payload without relying on Android org.json
     * so unit tests execute cleanly on pure JVM. Never allows recipient/token/title/body fields.
     */
    fun toSafeJsonPayload(request: NotificationDispatchRequest): String {
        val forbiddenKeys = setOf(
            "recipientUid", "recipientId", "token", "fcmToken", "tokens",
            "title", "body", "message", "collection", "path"
        )
        val filteredSourceIds = request.sourceIds
            .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() && k !in forbiddenKeys }
            .entries
            .sortedBy { it.key }
            .joinToString(",") { (k, v) ->
                "\"${escapeJson(k)}\":\"${escapeJson(v.trim().take(128))}\""
            }
        val idem = sanitizeIdempotencyKey(request.idempotencyKey)
        val idemPart = if (idem.isNotEmpty()) ",\"idempotencyKey\":\"${escapeJson(idem)}\"" else ""
        return "{\"eventType\":\"${request.eventType.name}\",\"sourceIds\":{$filteredSourceIds}$idemPart}"
    }

    fun encodeSourceIdsJson(sourceIds: Map<String, String>): String {
        val entries = sourceIds
            .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
            .entries
            .sortedBy { it.key }
            .joinToString("\n") { (k, v) -> "${k.replace("\n", "")}=${v.replace("\n", "")}" }
        return entries
    }

    fun decodeSourceIds(encoded: String): Map<String, String> {
        if (encoded.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        encoded.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                val key = line.substring(0, idx).trim()
                val value = line.substring(idx + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) {
                    out[key] = value
                }
            }
        }
        return out
    }

    private fun escapeJson(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }
}
