package com.example.domain

import com.example.models.EventComment
import com.example.models.SocialEvent

/**
 * Explicit discriminator stored on `events/{eventId}/comments/{commentId}`.
 * Legacy comments written before Task 4 have `kind == null` and are classified
 * conservatively using creation timestamp vs. trustworthy event start timestamp.
 */
enum class EventCommentKind(val raw: String) {
    CONVERSATION("CONVERSATION"),
    MEMORY("MEMORY");

    companion object {
        fun fromRaw(raw: String?): EventCommentKind? {
            if (raw.isNullOrBlank()) return null
            return entries.firstOrNull { it.raw.equals(raw.trim(), ignoreCase = true) }
        }
    }
}

enum class EventInteractionStage {
    PRE_START,
    STARTED,
    ENDED_AFTER_START,
    ENDED_NEVER_STARTED,
    CANCELLED
}

data class EventInteractionAccess(
    val stage: EventInteractionStage,
    val isEventStarted: Boolean,
    val effectiveStartMillis: Long?,
    val canPostConversation: Boolean,
    val canPublishMemory: Boolean,
    val canStartEvent: Boolean,
    val memoryUnavailableReason: String?
)

data class ClassifiedEventComments(
    val conversation: List<EventComment>,
    val memories: List<EventComment>
)

/**
 * Pure-JVM policy separating Pre-Start Conversation from Event Memories.
 *
 * Mirror rules are enforced server-side in `firestore.rules` using `request.time`
 * so changing the local device clock cannot bypass pre-start memory restrictions.
 */
object EventInteractionPolicy {
    const val MEMORIES_LOCKED_MESSAGE: String =
        "Memories become available once the event starts."
    const val MEMORIES_CANCELLED_MESSAGE: String =
        "This event was cancelled, so memories cannot be published."
    const val MEMORIES_MISSING_START_MESSAGE: String =
        "Memories become available once the event starts."
    const val MEMORIES_PARTICIPANT_ONLY_MESSAGE: String =
        "Only the host and approved attendees can publish memories."
    const val MEMORIES_ENDED_NEVER_STARTED_MESSAGE: String =
        "This event closed before it started, so memories are unavailable."

    /**
     * Resolves the most trustworthy start timestamp in epoch millis:
     * 1. Server-stamped `startedAt` (set only when host starts the event at server `request.time`)
     * 2. `startTimestamp` (Firestore Timestamp)
     * 3. `startTimeMillis` (fallback legacy numeric millis)
     *
     * Returns `null` if no positive, valid timestamp exists.
     */
    fun resolveTrustworthyStartMillis(
        startedAtMillis: Long?,
        startTimestampMillis: Long?,
        startTimeMillis: Long?
    ): Long? {
        if (startedAtMillis != null && startedAtMillis > 0L) return startedAtMillis
        if (startTimestampMillis != null && startTimestampMillis > 0L) return startTimestampMillis
        if (startTimeMillis != null && startTimeMillis > 0L) return startTimeMillis
        return null
    }

    fun resolveTrustworthyStartMillis(event: SocialEvent): Long? =
        resolveTrustworthyStartMillis(
            startedAtMillis = event.startedAt?.toDate()?.time,
            startTimestampMillis = event.startTimestamp?.toDate()?.time,
            startTimeMillis = event.startTimeMillis
        )

    /**
     * Returns true ONLY if the event is not cancelled and has a trustworthy start timestamp
     * that is at or before [nowMillis].
     *
     * Joining, opening, commenting, or missing/invalid timestamps NEVER mark an event as started.
     */
    fun isEventStarted(
        status: String,
        startedAtMillis: Long?,
        startTimestampMillis: Long?,
        startTimeMillis: Long?,
        nowMillis: Long
    ): Boolean {
        val normalizedStatus = status.trim().uppercase()
        if (normalizedStatus == "CANCELLED") return false
        val start = resolveTrustworthyStartMillis(
            startedAtMillis = startedAtMillis,
            startTimestampMillis = startTimestampMillis,
            startTimeMillis = startTimeMillis
        ) ?: return false
        return nowMillis >= start
    }

    fun isEventStarted(
        event: SocialEvent,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean = isEventStarted(
        status = event.status,
        startedAtMillis = event.startedAt?.toDate()?.time,
        startTimestampMillis = event.startTimestamp?.toDate()?.time,
        startTimeMillis = event.startTimeMillis,
        nowMillis = nowMillis
    )

    fun evaluateAccess(
        status: String,
        startedAtMillis: Long?,
        startTimestampMillis: Long?,
        startTimeMillis: Long?,
        endTimestampMillis: Long?,
        endTimeMillis: Long?,
        isHost: Boolean,
        isApprovedAttendee: Boolean,
        isSampleData: Boolean = false,
        nowMillis: Long = System.currentTimeMillis()
    ): EventInteractionAccess {
        val normalizedStatus = status.trim().uppercase()
        val effectiveStart = resolveTrustworthyStartMillis(
            startedAtMillis = startedAtMillis,
            startTimestampMillis = startTimestampMillis,
            startTimeMillis = startTimeMillis
        )
        val effectiveEnd = endTimestampMillis?.takeIf { it > 0L }
            ?: endTimeMillis?.takeIf { it > 0L }
        val isEligibleParticipant = !isSampleData && (isHost || isApprovedAttendee)

        if (normalizedStatus == "CANCELLED") {
            return EventInteractionAccess(
                stage = EventInteractionStage.CANCELLED,
                isEventStarted = false,
                effectiveStartMillis = effectiveStart,
                canPostConversation = false,
                canPublishMemory = false,
                canStartEvent = false,
                memoryUnavailableReason = MEMORIES_CANCELLED_MESSAGE
            )
        }

        val started = effectiveStart != null && nowMillis >= effectiveStart
        val isTerminal = normalizedStatus == "COMPLETED" ||
            normalizedStatus == "CLOSED" ||
            (effectiveEnd != null && nowMillis >= effectiveEnd)

        if (!started) {
            if (isTerminal) {
                return EventInteractionAccess(
                    stage = EventInteractionStage.ENDED_NEVER_STARTED,
                    isEventStarted = false,
                    effectiveStartMillis = effectiveStart,
                    canPostConversation = false,
                    canPublishMemory = false,
                    canStartEvent = false,
                    memoryUnavailableReason = MEMORIES_ENDED_NEVER_STARTED_MESSAGE
                )
            }
            val reason = when {
                effectiveStart == null -> MEMORIES_MISSING_START_MESSAGE
                else -> MEMORIES_LOCKED_MESSAGE
            }
            return EventInteractionAccess(
                stage = EventInteractionStage.PRE_START,
                isEventStarted = false,
                effectiveStartMillis = effectiveStart,
                canPostConversation = isEligibleParticipant,
                canPublishMemory = false,
                canStartEvent = !isSampleData && isHost && normalizedStatus == "ACTIVE",
                memoryUnavailableReason = reason
            )
        }

        val stage = if (isTerminal) EventInteractionStage.ENDED_AFTER_START else EventInteractionStage.STARTED
        return EventInteractionAccess(
            stage = stage,
            isEventStarted = true,
            effectiveStartMillis = effectiveStart,
            // Pre-Start Conversation remains historical & readable after start; new posts go to Event Memories.
            canPostConversation = false,
            canPublishMemory = isEligibleParticipant,
            canStartEvent = false,
            memoryUnavailableReason = if (isEligibleParticipant) null else MEMORIES_PARTICIPANT_ONLY_MESSAGE
        )
    }

    fun evaluateAccess(
        event: SocialEvent,
        isHost: Boolean,
        isApprovedAttendee: Boolean,
        nowMillis: Long = System.currentTimeMillis()
    ): EventInteractionAccess = evaluateAccess(
        status = event.status,
        startedAtMillis = event.startedAt?.toDate()?.time,
        startTimestampMillis = event.startTimestamp?.toDate()?.time,
        startTimeMillis = event.startTimeMillis,
        endTimestampMillis = event.endTimestamp?.toDate()?.time,
        endTimeMillis = event.endTimeMillis,
        isHost = isHost,
        isApprovedAttendee = isApprovedAttendee,
        isSampleData = event.sampleData,
        nowMillis = nowMillis
    )

    /**
     * Classifies a comment into [EventCommentKind.CONVERSATION] or [EventCommentKind.MEMORY]
     * without mutating or deleting any stored Firestore records.
     *
     * Rules:
     * - Explicit `kind == "CONVERSATION"` always stays in Pre-Start Conversation.
     * - Explicit `kind == "MEMORY"` belongs to Event Memories (enforced on write by server rules).
     * - Legacy comments with `kind == null`:
     *   - If event has a valid start timestamp AND comment has a timestamp `>= start`: MEMORY.
     *   - Otherwise (created before start, missing start timestamp, or missing comment timestamp): CONVERSATION.
     */
    fun classifyComment(
        kindRaw: String?,
        createdAtMillis: Long?,
        eventStartMillis: Long?
    ): EventCommentKind {
        when (EventCommentKind.fromRaw(kindRaw)) {
            EventCommentKind.CONVERSATION -> return EventCommentKind.CONVERSATION
            EventCommentKind.MEMORY -> return EventCommentKind.MEMORY
            null -> Unit
        }
        val validStart = eventStartMillis?.takeIf { it > 0L } ?: return EventCommentKind.CONVERSATION
        val validCreated = createdAtMillis?.takeIf { it > 0L } ?: return EventCommentKind.CONVERSATION
        return if (validCreated >= validStart) {
            EventCommentKind.MEMORY
        } else {
            EventCommentKind.CONVERSATION
        }
    }

    fun classifyComment(comment: EventComment, event: SocialEvent?): EventCommentKind =
        classifyComment(
            kindRaw = comment.kind,
            createdAtMillis = comment.createdAt?.toDate()?.time,
            eventStartMillis = event?.let { resolveTrustworthyStartMillis(it) }
        )

    /**
     * Splits comments chronologically into Pre-Start Conversation and Event Memories.
     * Existing pre-start comments are NEVER dropped or moved into memories.
     */
    fun partitionComments(
        comments: List<EventComment>,
        event: SocialEvent?
    ): ClassifiedEventComments {
        val startMillis = event?.let { resolveTrustworthyStartMillis(it) }
        val ordered = comments.sortedWith(
            compareBy<EventComment>(
                { it.createdAt?.toDate()?.time ?: Long.MAX_VALUE },
                { it.id }
            )
        )
        val conversation = ArrayList<EventComment>()
        val memories = ArrayList<EventComment>()
        for (comment in ordered) {
            when (
                classifyComment(
                    kindRaw = comment.kind,
                    createdAtMillis = comment.createdAt?.toDate()?.time,
                    eventStartMillis = startMillis
                )
            ) {
                EventCommentKind.CONVERSATION -> conversation.add(comment)
                EventCommentKind.MEMORY -> memories.add(comment)
            }
        }
        return ClassifiedEventComments(
            conversation = conversation,
            memories = memories
        )
    }

    /**
     * Filters hosted/joined events for the Profile Memories tab so only events that have
     * actually started are surfaced as eligible for Event Memories.
     */
    fun filterStartedEventsForMemories(
        events: List<SocialEvent>,
        nowMillis: Long = System.currentTimeMillis()
    ): List<SocialEvent> = events
        .filter { it.id.isNotBlank() && !it.sampleData && isEventStarted(it, nowMillis) }
        .distinctBy { it.id }
        .sortedByDescending {
            resolveTrustworthyStartMillis(it) ?: it.createdAt?.toDate()?.time ?: 0L
        }
}
