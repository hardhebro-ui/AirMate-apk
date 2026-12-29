package com.example.models

import androidx.annotation.DrawableRes
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

@Keep
@IgnoreExtraProperties
data class SocialPost(
    @DocumentId val id: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorUsername: String = "",
    val authorPhotoUrl: String? = null,
    val caption: String = "",
    val mediaType: String = MediaType.TEXT.name,
    val mediaUrl: String? = null,
    val locationLabel: String? = null,
    val visibility: String = "PUBLIC",
    val likesCount: Long = 0L,
    val commentsCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    @DrawableRes val sampleImageRes: Int? = null,
    val sampleTimeLabel: String = "Just now",
    val sampleAvatarColorHex: Long = 0xFF008F81
)

@Keep
@IgnoreExtraProperties
data class EventMemory(
    @DocumentId val id: String = "",
    val eventId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val caption: String = "",
    val mediaUrl: String? = null,
    val visibility: String = "PUBLIC",
    val eventTitle: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    @DrawableRes val sampleImageRes: Int? = null,
    val sampleEventTitle: String = ""
)

@Keep
@IgnoreExtraProperties
data class MeetingRequest(
    @DocumentId val id: String = "",
    val requesterId: String = "",
    val hostId: String = "",
    val participantUids: List<String> = emptyList(),
    val targetType: String = "ACTIVITY",
    val targetId: String = "",
    val title: String = "",
    val status: String = "PENDING",
    val message: String = "",
    val requesterName: String? = null,
    val hostName: String? = null,
    val areaLabel: String? = null,
    val requesterConfirmedCompleted: Boolean = false,
    val hostConfirmedCompleted: Boolean = false,
    val requesterConfirmedAt: Timestamp? = null,
    val hostConfirmedAt: Timestamp? = null,
    val completedAt: Timestamp? = null,
    val expiresAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    val sampleCounterpartName: String = ""
)

@Keep
@IgnoreExtraProperties
data class Friendship(
    @DocumentId val id: String = "",
    val requesterId: String = "",
    val recipientId: String = "",
    val participantUids: List<String> = emptyList(),
    val status: String = "VERIFIED",
    val sourceMeetingId: String? = null,
    val requesterName: String? = null,
    val recipientName: String? = null,
    val verifiedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    val sampleDisplayName: String = "",
    val sampleUsername: String = ""
)

@Keep
@IgnoreExtraProperties
data class BlockedUser(
    @DocumentId val id: String = "",
    val blockerId: String = "",
    val blockedUserId: String = "",
    val blockedDisplayName: String? = null,
    val reason: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class Conversation(
    @DocumentId val id: String = "",
    val participantUids: List<String> = emptyList(),
    val title: String = "",
    val lastMessage: String = "",
    val lastSenderId: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    val sampleTimeLabel: String = "",
    val sampleUnreadCount: Int = 0
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val conversationId: String = "",
    val senderId: String = "",
    val participantUids: List<String> = emptyList(),
    val text: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PostLike(
    @DocumentId val id: String = "",
    val postId: String = "",
    val userId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PostBookmark(
    @DocumentId val id: String = "",
    val userId: String = "",
    val postId: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AppNotification(
    @DocumentId val id: String = "",
    val userId: String = "",
    val type: String = "EVENT",
    val category: String? = null,
    val title: String = "",
    val body: String = "",
    val actorId: String? = null,
    val actorName: String? = null,
    val targetType: String? = null,
    val targetId: String? = null,
    val secondaryId: String? = null,
    val dedupeKey: String? = null,
    val read: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    val sampleData: Boolean = false,
    val sampleTimeLabel: String = ""
)

@Keep
@IgnoreExtraProperties
data class FcmTokenRecord(
    @DocumentId val id: String = "",
    val userId: String = "",
    val token: String = "",
    val platform: String = "ANDROID",
    val appVersion: String? = null,
    val deviceLabel: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class NotificationPreferences(
    val userId: String = "",
    val enabled: Boolean = true,
    val messages: Boolean = true,
    val events: Boolean = true,
    val meetups: Boolean = true,
    val friendships: Boolean = true,
    val feedActivity: Boolean = true,
    val accountAndSafety: Boolean = true,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserReport(
    @DocumentId val id: String = "",
    val reporterId: String = "",
    val targetType: String = "EVENT",
    val targetId: String = "",
    val reason: String = "",
    val status: String = "OPEN",
    @ServerTimestamp val createdAt: Timestamp? = null
)
