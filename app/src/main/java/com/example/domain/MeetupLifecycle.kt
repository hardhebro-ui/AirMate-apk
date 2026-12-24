package com.example.domain

import java.security.MessageDigest

enum class MeetingStatus(val displayLabel: String) {
    PENDING("Pending"),
    ACCEPTED("Accepted"),
    IN_PROGRESS("In Progress"),
    COMPLETED("Completed"),
    DECLINED("Declined"),
    CANCELLED("Cancelled"),
    EXPIRED("Expired");

    val isActive: Boolean
        get() = this == PENDING || this == ACCEPTED || this == IN_PROGRESS

    val isTerminal: Boolean
        get() = this == COMPLETED || this == DECLINED || this == CANCELLED || this == EXPIRED

    companion object {
        fun fromRaw(raw: String): MeetingStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

enum class AvailabilityDuration(val minutes: Long, val label: String) {
    MIN_30(30L, "30 min"),
    HOUR_1(60L, "1 hour"),
    HOUR_2(120L, "2 hours"),
    HOUR_4(240L, "4 hours");

    companion object {
        const val MAX_DURATION_MINUTES: Long = 240L
        fun fromMinutes(minutes: Long?): AvailabilityDuration =
            entries.firstOrNull { it.minutes == minutes } ?: HOUR_1
    }
}

data class TransitionDecision(
    val allowed: Boolean,
    val reason: String? = null
)

data class MutualCompletionOutcome(
    val allowed: Boolean,
    val requesterConfirmedCompleted: Boolean,
    val hostConfirmedCompleted: Boolean,
    val resultingStatus: MeetingStatus,
    val shouldCreateFriendship: Boolean,
    val reason: String? = null
)

object MeetupLifecycle {
    const val DEFAULT_MEETING_EXPIRY_MILLIS: Long = 24L * 60L * 60L * 1000L

    fun deterministicMeetingId(
        requesterId: String,
        hostId: String,
        targetType: String,
        targetId: String
    ): String {
        val raw = "${targetType.trim().uppercase()}|${targetId.trim()}|${requesterId.trim()}|${hostId.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return "mr_$hex"
    }

    fun canonicalParticipantPair(uidA: String, uidB: String): List<String> =
        if (uidA <= uidB) listOf(uidA, uidB) else listOf(uidB, uidA)

    fun deterministicFriendshipId(uidA: String, uidB: String): String {
        val pair = canonicalParticipantPair(uidA.trim(), uidB.trim())
        return "${pair[0]}_${pair[1]}"
    }

    fun isMeetingExpired(
        status: MeetingStatus,
        expiresAtMillis: Long?,
        nowMillis: Long
    ): Boolean {
        if (status != MeetingStatus.PENDING && status != MeetingStatus.ACCEPTED) return false
        return expiresAtMillis != null && expiresAtMillis > 0L && nowMillis > expiresAtMillis
    }

    fun canCreateMeetingRequest(
        requesterId: String,
        hostId: String,
        existingStatus: MeetingStatus?,
        isBlocked: Boolean,
        targetStatus: String? = null,
        targetEndTimeMillis: Long? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): TransitionDecision {
        if (requesterId.isBlank() || hostId.isBlank()) {
            return TransitionDecision(false, "Participant information is missing.")
        }
        if (requesterId == hostId) {
            return TransitionDecision(false, "You cannot send a meetup request to yourself.")
        }
        if (isBlocked) {
            return TransitionDecision(false, "You cannot interact with this user.")
        }
        if (targetStatus != null && targetStatus in setOf("CANCELLED", "CLOSED", "COMPLETED", "FILLED")) {
            return TransitionDecision(false, "This item is no longer accepting meetup requests.")
        }
        if (targetEndTimeMillis != null && targetEndTimeMillis > 0L && nowMillis > targetEndTimeMillis) {
            return TransitionDecision(false, "This activity has already expired.")
        }
        if (existingStatus != null) {
            return when (existingStatus) {
                MeetingStatus.PENDING,
                MeetingStatus.ACCEPTED,
                MeetingStatus.IN_PROGRESS ->
                    TransitionDecision(false, "You already have an active meetup request for this.")
                MeetingStatus.COMPLETED ->
                    TransitionDecision(false, "This meetup has already been completed.")
                MeetingStatus.DECLINED,
                MeetingStatus.CANCELLED,
                MeetingStatus.EXPIRED ->
                    TransitionDecision(true, null)
            }
        }
        return TransitionDecision(true)
    }

    fun canTransitionMeeting(
        actorUid: String,
        requesterId: String,
        hostId: String,
        currentStatus: MeetingStatus,
        targetStatus: MeetingStatus,
        expiresAtMillis: Long?,
        nowMillis: Long,
        isBlocked: Boolean = false
    ): TransitionDecision {
        val isRequester = actorUid == requesterId
        val isHost = actorUid == hostId
        if (!isRequester && !isHost) {
            return TransitionDecision(false, "Only participants can update this meetup.")
        }
        if (currentStatus.isTerminal) {
            return TransitionDecision(false, "This meetup is already ${currentStatus.displayLabel.lowercase()}.")
        }
        val expired = isMeetingExpired(currentStatus, expiresAtMillis, nowMillis)

        return when (targetStatus) {
            MeetingStatus.ACCEPTED -> when {
                !isHost -> TransitionDecision(false, "Only the host can accept this request.")
                currentStatus != MeetingStatus.PENDING ->
                    TransitionDecision(false, "Only pending requests can be accepted.")
                expired -> TransitionDecision(false, "This meetup request has expired.")
                isBlocked -> TransitionDecision(false, "You cannot accept a request from a blocked user.")
                else -> TransitionDecision(true)
            }
            MeetingStatus.DECLINED -> when {
                !isHost -> TransitionDecision(false, "Only the host can decline this request.")
                currentStatus != MeetingStatus.PENDING ->
                    TransitionDecision(false, "Only pending requests can be declined.")
                else -> TransitionDecision(true)
            }
            MeetingStatus.IN_PROGRESS -> when {
                currentStatus != MeetingStatus.ACCEPTED ->
                    TransitionDecision(false, "Only accepted meetups can be marked in progress.")
                expired -> TransitionDecision(false, "This meetup has expired.")
                isBlocked -> TransitionDecision(false, "Interaction blocked.")
                else -> TransitionDecision(true)
            }
            MeetingStatus.CANCELLED -> when {
                currentStatus == MeetingStatus.PENDING && !isRequester ->
                    TransitionDecision(false, "Only the requester can cancel a pending request.")
                currentStatus in setOf(MeetingStatus.PENDING, MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS) ->
                    TransitionDecision(true)
                else -> TransitionDecision(false, "This meetup can no longer be cancelled.")
            }
            MeetingStatus.EXPIRED -> when {
                currentStatus !in setOf(MeetingStatus.PENDING, MeetingStatus.ACCEPTED) ->
                    TransitionDecision(false, "Only pending or accepted meetups can expire.")
                !expired -> TransitionDecision(false, "This meetup has not reached its expiration time yet.")
                else -> TransitionDecision(true)
            }
            MeetingStatus.COMPLETED ->
                TransitionDecision(false, "Use mutual completion confirmation to complete a meetup.")
            MeetingStatus.PENDING ->
                TransitionDecision(false, "Cannot transition back to pending.")
        }
    }

    fun evaluateMutualCompletion(
        actorUid: String,
        requesterId: String,
        hostId: String,
        currentStatus: MeetingStatus,
        requesterConfirmed: Boolean,
        hostConfirmed: Boolean,
        isBlocked: Boolean = false
    ): MutualCompletionOutcome {
        val isRequester = actorUid == requesterId
        val isHost = actorUid == hostId
        if (!isRequester && !isHost) {
            return MutualCompletionOutcome(
                allowed = false,
                requesterConfirmedCompleted = requesterConfirmed,
                hostConfirmedCompleted = hostConfirmed,
                resultingStatus = currentStatus,
                shouldCreateFriendship = false,
                reason = "Only meetup participants can confirm completion."
            )
        }
        if (isBlocked) {
            return MutualCompletionOutcome(
                allowed = false,
                requesterConfirmedCompleted = requesterConfirmed,
                hostConfirmedCompleted = hostConfirmed,
                resultingStatus = currentStatus,
                shouldCreateFriendship = false,
                reason = "Cannot complete a meetup with a blocked user."
            )
        }
        if (currentStatus == MeetingStatus.COMPLETED) {
            return MutualCompletionOutcome(
                allowed = false,
                requesterConfirmedCompleted = requesterConfirmed,
                hostConfirmedCompleted = hostConfirmed,
                resultingStatus = currentStatus,
                shouldCreateFriendship = false,
                reason = "This meetup has already been completed."
            )
        }
        if (currentStatus != MeetingStatus.IN_PROGRESS) {
            return MutualCompletionOutcome(
                allowed = false,
                requesterConfirmedCompleted = requesterConfirmed,
                hostConfirmedCompleted = hostConfirmed,
                resultingStatus = currentStatus,
                shouldCreateFriendship = false,
                reason = "Start the meetup first before confirming completion."
            )
        }
        if ((isRequester && requesterConfirmed) || (isHost && hostConfirmed)) {
            return MutualCompletionOutcome(
                allowed = false,
                requesterConfirmedCompleted = requesterConfirmed,
                hostConfirmedCompleted = hostConfirmed,
                resultingStatus = currentStatus,
                shouldCreateFriendship = false,
                reason = "You have already confirmed completion. Waiting for the other participant."
            )
        }

        val newReqConfirmed = requesterConfirmed || isRequester
        val newHostConfirmed = hostConfirmed || isHost
        val bothConfirmed = newReqConfirmed && newHostConfirmed
        return MutualCompletionOutcome(
            allowed = true,
            requesterConfirmedCompleted = newReqConfirmed,
            hostConfirmedCompleted = newHostConfirmed,
            resultingStatus = if (bothConfirmed) MeetingStatus.COMPLETED else MeetingStatus.IN_PROGRESS,
            shouldCreateFriendship = bothConfirmed,
            reason = null
        )
    }

    fun isEligibleForVerifiedFriendship(
        requesterId: String,
        hostId: String,
        status: MeetingStatus,
        requesterConfirmed: Boolean,
        hostConfirmed: Boolean,
        isBlocked: Boolean = false
    ): Boolean {
        if (requesterId.isBlank() || hostId.isBlank() || requesterId == hostId) return false
        if (isBlocked) return false
        return status == MeetingStatus.COMPLETED && requesterConfirmed && hostConfirmed
    }

    fun canJoinEvent(
        userId: String,
        hostId: String,
        eventStatus: String,
        attendeeCount: Long,
        maxAttendees: Long,
        endTimeMillis: Long?,
        existingAttendeeStatus: String?,
        isBlocked: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): TransitionDecision {
        if (userId.isBlank()) return TransitionDecision(false, "Please sign in first.")
        if (userId == hostId) return TransitionDecision(false, "You are the host of this event.")
        if (isBlocked) return TransitionDecision(false, "You cannot join this host's event.")
        if (existingAttendeeStatus != null) {
            return when (existingAttendeeStatus) {
                "APPROVED" -> TransitionDecision(false, "You have already joined this event.")
                "REQUESTED" -> TransitionDecision(false, "Your join request is already pending host approval.")
                "DECLINED" -> TransitionDecision(false, "Your request for this event was declined by the host.")
                else -> TransitionDecision(false, "You already have an RSVP record for this event.")
            }
        }
        if (eventStatus != "ACTIVE") {
            return TransitionDecision(
                false,
                when (eventStatus) {
                    "CANCELLED" -> "This event has been cancelled."
                    "COMPLETED" -> "This event has already ended."
                    else -> "This event is no longer accepting RSVPs."
                }
            )
        }
        if (endTimeMillis != null && endTimeMillis > 0L && nowMillis > endTimeMillis) {
            return TransitionDecision(false, "This event has already ended.")
        }
        if (attendeeCount >= maxAttendees) {
            return TransitionDecision(false, "This event is full.")
        }
        return TransitionDecision(true)
    }

    fun canAcceptActivityCapacity(
        status: String,
        neededCount: Long,
        acceptedCount: Long
    ): Boolean = status == "OPEN" && neededCount > 0L && acceptedCount < neededCount

    fun isAvailabilityActive(
        optedIn: Boolean,
        expiresAtMillis: Long?,
        nowMillis: Long
    ): Boolean = optedIn && expiresAtMillis != null && expiresAtMillis > nowMillis

    fun remainingMinutes(expiresAtMillis: Long?, nowMillis: Long): Long {
        if (expiresAtMillis == null || expiresAtMillis <= nowMillis) return 0L
        return ((expiresAtMillis - nowMillis) + 59_999L) / 60_000L
    }
}
