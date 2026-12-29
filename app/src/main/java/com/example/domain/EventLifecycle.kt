package com.example.domain

import com.example.models.SocialEvent

enum class EventLifecycleState(
    val label: String,
    val badgeText: String,
    val isJoinable: Boolean,
    val isTerminal: Boolean
) {
    COMING_SOON(
        label = "Coming Soon",
        badgeText = "COMING SOON",
        isJoinable = true,
        isTerminal = false
    ),
    STARTING_SOON(
        label = "Starting Soon",
        badgeText = "STARTING SOON",
        isJoinable = true,
        isTerminal = false
    ),
    LIVE(
        label = "Live Now",
        badgeText = "LIVE",
        isJoinable = true,
        isTerminal = false
    ),
    ONGOING(
        label = "Ongoing",
        badgeText = "ONGOING",
        isJoinable = true,
        isTerminal = false
    ),
    FULL(
        label = "Full",
        badgeText = "FULL",
        isJoinable = false,
        isTerminal = false
    ),
    ENDED(
        label = "Ended",
        badgeText = "ENDED",
        isJoinable = false,
        isTerminal = true
    ),
    CLOSED(
        label = "Closed",
        badgeText = "CLOSED",
        isJoinable = false,
        isTerminal = true
    ),
    CANCELLED(
        label = "Cancelled",
        badgeText = "CANCELLED",
        isJoinable = false,
        isTerminal = true
    )
}

data class EventLifecycleInfo(
    val state: EventLifecycleState,
    val label: String = state.label,
    val badgeText: String = state.badgeText,
    val detailLabel: String,
    val isJoinable: Boolean = state.isJoinable,
    val isTerminal: Boolean = state.isTerminal,
    val isLiveOrOngoing: Boolean = state == EventLifecycleState.LIVE || state == EventLifecycleState.ONGOING
)

object EventLifecycle {
    const val STARTING_SOON_WINDOW_MILLIS: Long = 2L * 60L * 60L * 1000L   // 2 hours
    const val LIVE_WINDOW_MILLIS: Long = 30L * 60L * 1000L                 // first 30 min
    const val DEFAULT_DURATION_MILLIS: Long = 3L * 60L * 60L * 1000L       // fallback 3h when end unset

    fun resolveStartMillis(event: SocialEvent): Long? {
        val started = event.startedAt?.toDate()?.time
        if (started != null && started > 0L) return started
        val raw = event.startTimeMillis
        if (raw != null && raw > 0L) return raw
        return event.startTimestamp?.toDate()?.time?.takeIf { it > 0L }
    }

    fun resolveEndMillis(event: SocialEvent): Long? {
        val raw = event.endTimeMillis
        if (raw != null && raw > 0L) return raw
        return event.endTimestamp?.toDate()?.time?.takeIf { it > 0L }
    }

    fun evaluate(
        event: SocialEvent,
        nowMillis: Long = System.currentTimeMillis()
    ): EventLifecycleInfo = evaluate(
        status = event.status,
        startTimeMillis = resolveStartMillis(event),
        endTimeMillis = resolveEndMillis(event),
        attendeeCount = event.attendeeCount,
        maxAttendees = event.maxAttendees,
        scheduledLabel = event.scheduledLabel,
        nowMillis = nowMillis
    )

    fun evaluate(
        status: String,
        startTimeMillis: Long?,
        endTimeMillis: Long?,
        attendeeCount: Long,
        maxAttendees: Long,
        scheduledLabel: String = "Soon",
        nowMillis: Long = System.currentTimeMillis()
    ): EventLifecycleInfo {
        val normalizedStatus = status.trim().uppercase()
        when (normalizedStatus) {
            "CANCELLED" -> return EventLifecycleInfo(
                state = EventLifecycleState.CANCELLED,
                detailLabel = "Cancelled by host"
            )
            "CLOSED" -> return EventLifecycleInfo(
                state = EventLifecycleState.CLOSED,
                detailLabel = "RSVPs closed by host"
            )
            "COMPLETED" -> return EventLifecycleInfo(
                state = EventLifecycleState.ENDED,
                detailLabel = "Event completed"
            )
        }

        val start = startTimeMillis?.takeIf { it > 0L }
        val explicitEnd = endTimeMillis?.takeIf { it > 0L }
        val effectiveEnd = explicitEnd ?: start?.plus(DEFAULT_DURATION_MILLIS)

        // Check time-based end first so expired active events show ENDED immediately.
        if (effectiveEnd != null && nowMillis >= effectiveEnd) {
            return EventLifecycleInfo(
                state = EventLifecycleState.ENDED,
                detailLabel = "Event ended"
            )
        }

        val isFull = maxAttendees > 0L && attendeeCount >= maxAttendees

        // Determine time phase for active events.
        if (start != null) {
            val untilStart = start - nowMillis
            if (untilStart > STARTING_SOON_WINDOW_MILLIS) {
                return if (isFull) {
                    EventLifecycleInfo(
                        state = EventLifecycleState.FULL,
                        detailLabel = "Full • Starts in ${formatDurationCompact(untilStart)}"
                    )
                } else {
                    EventLifecycleInfo(
                        state = EventLifecycleState.COMING_SOON,
                        detailLabel = "Starts in ${formatDurationCompact(untilStart)}"
                    )
                }
            }
            if (untilStart > 0L) {
                return if (isFull) {
                    EventLifecycleInfo(
                        state = EventLifecycleState.FULL,
                        detailLabel = "Full • Starts in ${formatDurationCompact(untilStart)}"
                    )
                } else {
                    EventLifecycleInfo(
                        state = EventLifecycleState.STARTING_SOON,
                        detailLabel = "Starts in ${formatDurationCompact(untilStart)}"
                    )
                }
            }

            // Event has started and has not reached effectiveEnd.
            val elapsed = (nowMillis - start).coerceAtLeast(0L)
            val remainingText = explicitEnd?.let { " • ${formatDurationCompact(it - nowMillis)} left" }.orEmpty()
            return when {
                isFull -> EventLifecycleInfo(
                    state = EventLifecycleState.FULL,
                    detailLabel = "All spots taken$remainingText"
                )
                elapsed < LIVE_WINDOW_MILLIS -> EventLifecycleInfo(
                    state = EventLifecycleState.LIVE,
                    detailLabel = if (elapsed < 60_000L) {
                        "Just started$remainingText"
                    } else {
                        "Started ${formatDurationCompact(elapsed)} ago$remainingText"
                    }
                )
                else -> EventLifecycleInfo(
                    state = EventLifecycleState.ONGOING,
                    detailLabel = "In progress$remainingText"
                )
            }
        }

        // Fallback when no start timestamp is set.
        return if (isFull) {
            EventLifecycleInfo(
                state = EventLifecycleState.FULL,
                detailLabel = "All spots taken"
            )
        } else {
            EventLifecycleInfo(
                state = EventLifecycleState.COMING_SOON,
                detailLabel = scheduledLabel.ifBlank { "Upcoming" }
            )
        }
    }

    fun formatDurationCompact(millis: Long): String {
        val safe = millis.coerceAtLeast(0L)
        val totalMinutes = (safe + 59_999L) / 60_000L
        return when {
            totalMinutes < 60L -> "${totalMinutes.coerceAtLeast(1L)}m"
            totalMinutes < 24L * 60L -> {
                val hours = totalMinutes / 60L
                val mins = totalMinutes % 60L
                if (mins == 0L) "${hours}h" else "${hours}h ${mins}m"
            }
            else -> {
                val days = totalMinutes / (24L * 60L)
                "${days}d"
            }
        }
    }
}
