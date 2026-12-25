package com.example.notifications

import com.example.models.AppNotification
import com.example.models.NotificationPreferences
import java.security.MessageDigest

enum class NotificationTargetType {
    CONVERSATION,
    MEETING,
    EVENT,
    POST,
    FRIENDSHIP,
    PROFILE,
    SETTINGS,
    INBOX_ALERTS
}

data class NotificationTapPayload(
    val targetType: NotificationTargetType,
    val targetId: String,
    val secondaryId: String? = null,
    val notificationId: String? = null,
    val titleHint: String? = null
)

object NotificationLogic {
    const val EXTRA_TARGET_TYPE = "airmate_target_type"
    const val EXTRA_TARGET_ID = "airmate_target_id"
    const val EXTRA_SECONDARY_ID = "airmate_secondary_id"
    const val EXTRA_NOTIFICATION_ID = "airmate_notification_id"
    const val EXTRA_TITLE_HINT = "airmate_title_hint"
    const val PAGE_SIZE = 25L

    /**
     * Produces a safe, deterministic Firestore document ID for an FCM registration token
     * so raw tokens are never exposed in document paths or affected by special characters.
     */
    fun tokenDocumentId(token: String): String {
        val clean = token.trim()
        require(clean.length >= 10) { "Invalid FCM registration token." }
        val digest = MessageDigest.getInstance("SHA-256").digest(clean.toByteArray(Charsets.UTF_8))
        return "tok_" + digest.take(16).joinToString("") { "%02x".format(it) }
    }

    fun channelIdForType(type: String?): String = when (type?.uppercase()) {
        "MESSAGE" -> NotificationChannels.MESSAGES
        "EVENT", "MEETUP" -> NotificationChannels.EVENTS_MEETUPS
        "FRIEND", "FEED" -> NotificationChannels.SOCIAL_ACTIVITY
        "SAFETY", "SYSTEM" -> NotificationChannels.IMPORTANT_UPDATES
        else -> NotificationChannels.IMPORTANT_UPDATES
    }

    /**
     * Mirrors the server-side preference policy so UI/unit tests share identical semantics.
     * Critical account security and safety notices cannot be silenced by non-critical toggles.
     */
    fun isTypeAllowedByPreferences(
        type: String?,
        category: String?,
        prefs: NotificationPreferences
    ): Boolean {
        val upperType = type?.uppercase().orEmpty()
        val upperCategory = category?.uppercase().orEmpty()
        if (upperType == "SAFETY" || upperCategory in setOf("ACCOUNT_SECURITY", "SAFETY_UPDATE")) {
            return true
        }
        if (!prefs.enabled) return false
        return when (upperType) {
            "MESSAGE" -> prefs.messages
            "EVENT" -> prefs.events
            "MEETUP" -> prefs.meetups
            "FRIEND" -> prefs.friendships
            "FEED" -> prefs.feedActivity
            else -> true
        }
    }

    fun parseTargetType(raw: String?): NotificationTargetType = when (raw?.uppercase()) {
        "CONVERSATION" -> NotificationTargetType.CONVERSATION
        "MEETING" -> NotificationTargetType.MEETING
        "EVENT" -> NotificationTargetType.EVENT
        "POST" -> NotificationTargetType.POST
        "FRIENDSHIP" -> NotificationTargetType.FRIENDSHIP
        "PROFILE" -> NotificationTargetType.PROFILE
        "SETTINGS" -> NotificationTargetType.SETTINGS
        else -> NotificationTargetType.INBOX_ALERTS
    }

    fun payloadFromDataMap(data: Map<String, String>): NotificationTapPayload? {
        val rawType = data["targetType"] ?: data["type"] ?: return null
        val targetId = (data["targetId"] ?: "").trim()
        val mapped = when (rawType.uppercase()) {
            "CONVERSATION", "MESSAGE" -> NotificationTargetType.CONVERSATION
            "MEETING", "MEETUP" -> NotificationTargetType.MEETING
            "EVENT" -> NotificationTargetType.EVENT
            "POST", "FEED" -> NotificationTargetType.POST
            "FRIENDSHIP", "FRIEND" -> NotificationTargetType.FRIENDSHIP
            "PROFILE" -> NotificationTargetType.PROFILE
            "SETTINGS", "SAFETY", "SYSTEM" -> NotificationTargetType.SETTINGS
            else -> NotificationTargetType.INBOX_ALERTS
        }
        if (mapped in setOf(
                NotificationTargetType.CONVERSATION,
                NotificationTargetType.MEETING,
                NotificationTargetType.EVENT,
                NotificationTargetType.POST
            ) && targetId.isBlank()
        ) {
            return NotificationTapPayload(
                targetType = NotificationTargetType.INBOX_ALERTS,
                targetId = "",
                notificationId = data["notificationId"]
            )
        }
        return NotificationTapPayload(
            targetType = mapped,
            targetId = targetId,
            secondaryId = data["secondaryId"]?.takeIf { it.isNotBlank() },
            notificationId = data["notificationId"]?.takeIf { it.isNotBlank() },
            titleHint = data["actorName"]?.takeIf { it.isNotBlank() } ?: data["title"]?.takeIf { it.isNotBlank() }
        )
    }

    fun payloadFromNotification(notification: AppNotification): NotificationTapPayload {
        val targetId = notification.targetId.orEmpty().trim()
        val targetType = when {
            !notification.targetType.isNullOrBlank() -> parseTargetType(notification.targetType)
            notification.type.equals("MESSAGE", true) -> NotificationTargetType.CONVERSATION
            notification.type.equals("MEETUP", true) -> NotificationTargetType.MEETING
            notification.type.equals("EVENT", true) -> NotificationTargetType.EVENT
            notification.type.equals("FEED", true) -> NotificationTargetType.POST
            notification.type.equals("FRIEND", true) -> NotificationTargetType.FRIENDSHIP
            notification.type.equals("SAFETY", true) -> NotificationTargetType.SETTINGS
            else -> NotificationTargetType.INBOX_ALERTS
        }
        return NotificationTapPayload(
            targetType = targetType,
            targetId = targetId,
            secondaryId = notification.secondaryId?.takeIf { it.isNotBlank() },
            notificationId = notification.id.takeIf { it.isNotBlank() },
            titleHint = notification.actorName?.takeIf { it.isNotBlank() }
        )
    }

    fun stableAndroidNotificationId(key: String): Int {
        val safe = key.ifBlank { "airmate_default" }
        return safe.hashCode() and 0x7fffffff
    }

    fun typeLabel(type: String?): String = when (type?.uppercase()) {
        "MESSAGE" -> "Message"
        "EVENT" -> "Event"
        "MEETUP" -> "Meetup"
        "FRIEND" -> "Friendship"
        "FEED" -> "Feed"
        "SAFETY" -> "Safety"
        "SYSTEM" -> "Update"
        else -> "Alert"
    }

    fun formatRelativeTime(timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        if (timestampMillis <= 0L) return "Just now"
        val diff = (nowMillis - timestampMillis).coerceAtLeast(0L)
        val minutes = diff / 60_000L
        val hours = diff / 3_600_000L
        val days = diff / 86_400_000L
        return when {
            minutes < 1 -> "Just now"
            minutes < 60 -> "${minutes}m ago"
            hours < 24 -> "${hours}h ago"
            days < 7 -> "${days}d ago"
            else -> "${days / 7}w ago"
        }
    }
}
