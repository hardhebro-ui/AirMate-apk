package com.example.models

import androidx.annotation.DrawableRes
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class EventCategory(val displayName: String) {
    BIRTHDAY("Birthday"),
    PARTY("Party"),
    FOOD("Food"),
    GAMING("Gaming"),
    SPORTS("Sports"),
    MOVIES("Movies"),
    MUSIC("Music"),
    COFFEE("Coffee"),
    TRAVEL("Travel");

    companion object {
        fun fromRaw(raw: String): EventCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: COFFEE
    }
}

enum class ActivityCategory(val displayName: String) {
    COFFEE("Coffee"),
    DINNER("Dinner"),
    PARTY("Party"),
    FOOD("Food"),
    SPORTS("Sports"),
    GAMING("Gaming"),
    MOVIES("Movies"),
    TRAVEL("Travel"),
    WALKING("Walking");

    companion object {
        fun fromRaw(raw: String): ActivityCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: COFFEE
    }
}

enum class MediaType {
    TEXT, PHOTO, VIDEO;

    companion object {
        fun fromRaw(raw: String): MediaType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: TEXT
    }
}

enum class DistanceFilter(val km: Int, val label: String) {
    KM_1(1, "1 km"),
    KM_5(5, "5 km"),
    KM_10(10, "10 km"),
    KM_25(25, "25 km")
}

@Keep
@IgnoreExtraProperties
data class UserAccount(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val username: String = "",
    val bio: String = "",
    val email: String? = null,
    val photoUrl: String? = null,
    val dateOfBirth: String? = null,
    val city: String? = null,
    val gender: String? = null,
    val interests: List<String> = emptyList(),
    val profileCompleted: Boolean = false,
    val postsCount: Long = 0L,
    val friendsCount: Long = 0L,
    val joinedEventsCount: Long = 0L,
    val hostedEventsCount: Long = 0L,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class PublicProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val username: String = "",
    val bio: String = "",
    val areaLabel: String = "Nearby",
    val photoUrl: String? = null,
    val interests: List<String> = emptyList(),
    val discoverable: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UsernameReservation(
    @DocumentId val id: String = "",
    val userId: String = "",
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class SocialEvent(
    @DocumentId val id: String = "",
    val hostId: String = "",
    val hostName: String = "",
    val hostPhotoUrl: String? = null,
    val title: String = "",
    val description: String = "",
    val category: String = EventCategory.COFFEE.name,
    val areaLabel: String = "",
    val coarseLat: Double = 37.7749,
    val coarseLng: Double = -122.4194,
    val visibility: String = "PUBLIC",
    val attendeeCount: Long = 1L,
    val maxAttendees: Long = 20L,
    val scheduledLabel: String = "Soon",
    val startTimeMillis: Long? = null,
    val endTimeMillis: Long? = null,
    val startTimestamp: Timestamp? = null,
    val endTimestamp: Timestamp? = null,
    /** Server-stamped timestamp when the host explicitly starts the event (immutable once set). */
    val startedAt: Timestamp? = null,
    val venueLabel: String? = null,
    val contributionDetails: String? = null,
    val rules: String? = null,
    val hasBanner: Boolean = false,
    val bannerUrl: String? = null,
    val requiresApproval: Boolean = false,
    val status: String = "ACTIVE",
    /** Server-stamped timestamp when the event transitions to CANCELLED (immutable while cancelled). */
    val cancelledAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    // Client-only metadata for separating demo preview data from live Firestore records
    val sampleData: Boolean = false,
    @DrawableRes val sampleBannerRes: Int? = null,
    val distanceKm: Double = 1.2
)

@Keep
@IgnoreExtraProperties
data class ProfileImageDoc(
    @DocumentId val id: String = "",
    val uid: String = "",
    val imageBase64: String = "",
    val mimeType: String = "image/jpeg",
    val byteSize: Long = 0L,
    val width: Long = 0L,
    val height: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EventBannerDoc(
    @DocumentId val id: String = "",
    val eventId: String = "",
    val hostId: String = "",
    val imageBase64: String = "",
    val mimeType: String = "image/jpeg",
    val byteSize: Long = 0L,
    val width: Long = 0L,
    val height: Long = 0L,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EventInvitation(
    @DocumentId val id: String = "",
    val eventId: String = "",
    val eventTitle: String = "",
    val hostId: String = "",
    val hostName: String = "",
    val inviteeId: String = "",
    val inviteeName: String? = null,
    val status: String = "PENDING",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EventComment(
    @DocumentId val id: String = "",
    val eventId: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val text: String = "",
    /** Optional discriminator: "CONVERSATION" (Pre-Start) or "MEMORY" (post-start). Null for legacy comments. */
    val kind: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class EventAttendee(
    @DocumentId val id: String = "",
    val eventId: String = "",
    val userId: String = "",
    val displayName: String = "",
    val photoUrl: String? = null,
    val status: String = "APPROVED",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class CompanyActivity(
    @DocumentId val id: String = "",
    val creatorId: String = "",
    val creatorName: String = "",
    val creatorPhotoUrl: String? = null,
    val title: String = "",
    val description: String = "",
    val activityType: String = "Coffee partner",
    val category: String = ActivityCategory.COFFEE.name,
    val areaLabel: String = "",
    val coarseLat: Double = 37.7749,
    val coarseLng: Double = -122.4194,
    val status: String = "OPEN",
    val neededCount: Long = 1L,
    val acceptedCount: Long = 0L,
    val timeLabel: String = "Today",
    val scheduledTimeMillis: Long? = null,
    val expiresAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    val distanceKm: Double = 0.8
)

@Keep
@IgnoreExtraProperties
data class UserAvailability(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "",
    val photoUrl: String? = null,
    val optedIn: Boolean = false,
    val areaLabel: String = "",
    val coarseLat: Double = 37.7749,
    val coarseLng: Double = -122.4194,
    val mood: String = "Coffee",
    val note: String = "",
    val durationMinutes: Long? = null,
    val expiresAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null,
    val sampleData: Boolean = false,
    val sampleAvatarInitials: String = "SA",
    val sampleAvatarColorHex: Long = 0xFF008F81,
    val distanceKm: Double = 0.6
)

sealed interface MapMarkerItem {
    val key: String
    val lat: Double
    val lng: Double
    val distanceKm: Double
    val title: String
    val categoryName: String

    data class EventMarker(val event: SocialEvent) : MapMarkerItem {
        override val key: String = "event_${event.id}"
        override val lat: Double = event.coarseLat
        override val lng: Double = event.coarseLng
        override val distanceKm: Double = event.distanceKm
        override val title: String = event.title
        override val categoryName: String = event.category
    }

    data class ActivityMarker(val activity: CompanyActivity) : MapMarkerItem {
        override val key: String = "activity_${activity.id}"
        override val lat: Double = activity.coarseLat
        override val lng: Double = activity.coarseLng
        override val distanceKm: Double = activity.distanceKm
        override val title: String = activity.title
        override val categoryName: String = activity.category
    }

    data class PersonMarker(val availability: UserAvailability) : MapMarkerItem {
        override val key: String = "person_${availability.userId}"
        override val lat: Double = availability.coarseLat
        override val lng: Double = availability.coarseLng
        override val distanceKm: Double = availability.distanceKm
        override val title: String = availability.displayName
        override val categoryName: String = "PEOPLE"
    }
}
