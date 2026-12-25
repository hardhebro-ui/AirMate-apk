package com.example.notifications

import java.security.MessageDigest

enum class DispatchEventType {
    CHAT_MESSAGE,
    EVENT_JOIN,
    EVENT_LEAVE,
    EVENT_RSVP_STATUS,
    EVENT_UPDATED,
    EVENT_CANCELLED,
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

object NotificationDispatchLogic {
    private const val DISPATCH_PATH = "/v1/notifications/dispatch"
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
