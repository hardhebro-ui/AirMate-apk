package com.example.common

import java.net.URI

/**
 * Validates that a photo URL is a safe remote HTTPS URL before writing it to any public
 * Firestore document. Rejects local file://, content://, /data/... paths, and HTTP URLs.
 */
fun sanitizePublicPhotoUrl(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 500 } ?: return null
    if (trimmed.any { it.isWhitespace() }) return null
    return try {
        val uri = URI(trimmed)
        val scheme = uri.scheme?.lowercase()
        val host = uri.host
        if (scheme == "https" && !host.isNullOrBlank() && host.contains('.')) {
            trimmed
        } else {
            null
        }
    } catch (_: Exception) {
        null
    }
}
