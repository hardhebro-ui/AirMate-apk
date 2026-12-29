package com.example.domain

import com.example.models.EventComment
import com.example.models.SocialEvent
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class EventInteractionPolicyTest {

    private val baseNow = 1_750_000_000_000L
    private val min = 60_000L
    private val hour = 60L * min

    private fun ts(millis: Long): Timestamp = Timestamp(Date(millis))

    private fun event(
        id: String = "evt_1",
        status: String = "ACTIVE",
        startedAtMillis: Long? = null,
        startTimestampMillis: Long? = null,
        startTimeMillis: Long? = null,
        endTimestampMillis: Long? = null,
        endTimeMillis: Long? = null,
        sampleData: Boolean = false
    ): SocialEvent = SocialEvent(
        id = id,
        hostId = "host_1",
        title = "Coffee Meetup",
        status = status,
        startedAt = startedAtMillis?.let(::ts),
        startTimestamp = startTimestampMillis?.let(::ts),
        startTimeMillis = startTimeMillis,
        endTimestamp = endTimestampMillis?.let(::ts),
        endTimeMillis = endTimeMillis,
        sampleData = sampleData
    )

    private fun comment(
        id: String,
        authorId: String = "user_1",
        text: String = "Note $id",
        kind: String? = null,
        createdAtMillis: Long? = null
    ): EventComment = EventComment(
        id = id,
        eventId = "evt_1",
        authorId = authorId,
        authorName = "Member",
        text = text,
        kind = kind,
        createdAt = createdAtMillis?.let(::ts)
    )

    // 1. Comment created before event start
    @Test
    fun commentCreatedBeforeEventStart_classifiedAsPreStartConversation() {
        val ev = event(startTimestampMillis = baseNow + 2 * hour)
        val c = comment(id = "c1", kind = null, createdAtMillis = baseNow + 1 * hour)
        assertEquals(EventCommentKind.CONVERSATION, EventInteractionPolicy.classifyComment(c, ev))

        val explicit = comment(id = "c2", kind = "CONVERSATION", createdAtMillis = baseNow)
        assertEquals(EventCommentKind.CONVERSATION, EventInteractionPolicy.classifyComment(explicit, ev))
    }

    // 2. Comment created after event start (legacy untyped vs explicit CONVERSATION)
    @Test
    fun commentCreatedAfterEventStart_respectsExplicitKindAndLegacyTimestamp() {
        val start = baseNow - 30 * min
        val ev = event(startTimestampMillis = start)

        val legacyAfterStart = comment(id = "c_legacy_after", kind = null, createdAtMillis = baseNow - 5 * min)
        assertEquals(EventCommentKind.MEMORY, EventInteractionPolicy.classifyComment(legacyAfterStart, ev))

        val explicitConversationAfterStart = comment(
            id = "c_conv_after",
            kind = "CONVERSATION",
            createdAtMillis = baseNow - 5 * min
        )
        assertEquals(
            EventCommentKind.CONVERSATION,
            EventInteractionPolicy.classifyComment(explicitConversationAfterStart, ev)
        )
    }

    // 3. Pre-start comments remain separate after event starts (never moved or dropped)
    @Test
    fun preStartCommentsRemainSeparateAfterEventStarts() {
        val start = baseNow - 1 * hour
        val ev = event(startedAtMillis = start, startTimestampMillis = start)
        val c1 = comment(id = "c1", text = "Where are we meeting?", createdAtMillis = start - 3 * hour)
        val c2 = comment(id = "c2", text = "Running 5m late", kind = "CONVERSATION", createdAtMillis = start - 10 * min)
        val m1 = comment(id = "m1", text = "Great latte art!", kind = "MEMORY", createdAtMillis = start + 20 * min)

        val split = EventInteractionPolicy.partitionComments(listOf(m1, c2, c1), ev)
        assertEquals(listOf("c1", "c2"), split.conversation.map { it.id })
        assertEquals(listOf("m1"), split.memories.map { it.id })
    }

    // 4. Event Memory publication before start is rejected
    @Test
    fun memoryPublicationBeforeStart_isBlockedWithClearExplanation() {
        val ev = event(startTimestampMillis = baseNow + 90 * min, endTimestampMillis = baseNow + 4 * hour)
        val hostAccess = EventInteractionPolicy.evaluateAccess(ev, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertFalse(hostAccess.isEventStarted)
        assertTrue(hostAccess.canPostConversation)
        assertFalse(hostAccess.canPublishMemory)
        assertTrue(hostAccess.canStartEvent)
        assertEquals(EventInteractionStage.PRE_START, hostAccess.stage)
        assertEquals(EventInteractionPolicy.MEMORIES_LOCKED_MESSAGE, hostAccess.memoryUnavailableReason)

        val attendeeAccess = EventInteractionPolicy.evaluateAccess(ev, isHost = false, isApprovedAttendee = true, nowMillis = baseNow)
        assertTrue(attendeeAccess.canPostConversation)
        assertFalse(attendeeAccess.canPublishMemory)
        assertFalse(attendeeAccess.canStartEvent)
    }

    // 5. Event Memory publication after start is accepted for eligible users
    @Test
    fun memoryPublicationAfterStart_isAllowedForHostAndApprovedAttendees() {
        val ev = event(startTimestampMillis = baseNow - 15 * min, endTimestampMillis = baseNow + 2 * hour)
        val hostAccess = EventInteractionPolicy.evaluateAccess(ev, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertTrue(hostAccess.isEventStarted)
        assertFalse(hostAccess.canPostConversation)
        assertTrue(hostAccess.canPublishMemory)
        assertFalse(hostAccess.canStartEvent)
        assertNull(hostAccess.memoryUnavailableReason)
        assertEquals(EventInteractionStage.STARTED, hostAccess.stage)

        val attendeeAccess = EventInteractionPolicy.evaluateAccess(ev, isHost = false, isApprovedAttendee = true, nowMillis = baseNow)
        assertTrue(attendeeAccess.canPublishMemory)
    }

    // 6. Event status transitions (CANCELLED, COMPLETED after start, COMPLETED/CLOSED before start)
    @Test
    fun eventStatusTransitions_handleCancelledCompletedAndClosedProperly() {
        val cancelledAfterStart = event(status = "CANCELLED", startedAtMillis = baseNow - hour, startTimestampMillis = baseNow - hour)
        val cancelAccess = EventInteractionPolicy.evaluateAccess(cancelledAfterStart, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertEquals(EventInteractionStage.CANCELLED, cancelAccess.stage)
        assertFalse(cancelAccess.isEventStarted)
        assertFalse(cancelAccess.canPublishMemory)
        assertFalse(cancelAccess.canPostConversation)
        assertFalse(cancelAccess.canStartEvent)

        val completedAfterStart = event(status = "COMPLETED", startedAtMillis = baseNow - 2 * hour, startTimestampMillis = baseNow - 2 * hour)
        val completedAccess = EventInteractionPolicy.evaluateAccess(completedAfterStart, isHost = false, isApprovedAttendee = true, nowMillis = baseNow)
        assertEquals(EventInteractionStage.ENDED_AFTER_START, completedAccess.stage)
        assertTrue(completedAccess.isEventStarted)
        assertTrue(completedAccess.canPublishMemory)

        val completedNeverStarted = event(status = "COMPLETED", startTimestampMillis = baseNow + 2 * hour)
        val neverStartedAccess = EventInteractionPolicy.evaluateAccess(completedNeverStarted, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertEquals(EventInteractionStage.ENDED_NEVER_STARTED, neverStartedAccess.stage)
        assertFalse(neverStartedAccess.isEventStarted)
        assertFalse(neverStartedAccess.canPublishMemory)
        assertFalse(neverStartedAccess.canStartEvent)
    }

    // 7. Invalid or missing startedAt / startTimestamp never unlocks memories
    @Test
    fun missingOrInvalidStartTimestamps_neverTreatEventAsStarted() {
        assertFalse(EventInteractionPolicy.isEventStarted("ACTIVE", null, null, null, baseNow))
        assertFalse(EventInteractionPolicy.isEventStarted("ACTIVE", 0L, 0L, -100L, baseNow))

        val evNoStart = event(startedAtMillis = null, startTimestampMillis = null, startTimeMillis = null)
        val access = EventInteractionPolicy.evaluateAccess(evNoStart, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertFalse(access.isEventStarted)
        assertFalse(access.canPublishMemory)
        assertTrue(access.canPostConversation)
        assertEquals(EventInteractionPolicy.MEMORIES_LOCKED_MESSAGE, access.memoryUnavailableReason)

        // Legacy comment with no event start timestamp stays in Pre-Start Conversation
        val c = comment(id = "c_no_start", kind = null, createdAtMillis = baseNow)
        assertEquals(EventCommentKind.CONVERSATION, EventInteractionPolicy.classifyComment(c, evNoStart))
    }

    // 8. Manipulated client timestamps: startedAt takes precedence over forged startTimeMillis,
    //    and missing createdAt stays conservative (never promoted to MEMORY)
    @Test
    fun trustworthyStartPriority_prefersServerStartedAtOverClientMillis() {
        val futureServerStart = baseNow + 60 * min
        val evWithForgedLocalMillis = event(
            startedAtMillis = futureServerStart,
            startTimestampMillis = futureServerStart,
            startTimeMillis = baseNow - 60 * min // spoofed past local value
        )
        assertEquals(futureServerStart, EventInteractionPolicy.resolveTrustworthyStartMillis(evWithForgedLocalMillis))
        assertFalse(EventInteractionPolicy.isEventStarted(evWithForgedLocalMillis, nowMillis = baseNow))

        val lifecycle = EventLifecycle.evaluate(evWithForgedLocalMillis, nowMillis = baseNow)
        assertEquals(EventLifecycleState.STARTING_SOON, lifecycle.state)

        // Legacy comment with missing/zero timestamp stays CONVERSATION
        val nullTsComment = comment(id = "c_null", kind = null, createdAtMillis = null)
        assertEquals(EventCommentKind.CONVERSATION, EventInteractionPolicy.classifyComment(nullTsComment, event(startTimestampMillis = baseNow - hour)))
    }

    // 9. Unauthorized memory publication rejected for non-participants and sample events
    @Test
    fun unauthorizedUserOrSampleEvent_cannotPublishMemoryOrComment() {
        val started = event(startTimestampMillis = baseNow - 30 * min)
        val strangerAccess = EventInteractionPolicy.evaluateAccess(started, isHost = false, isApprovedAttendee = false, nowMillis = baseNow)
        assertFalse(strangerAccess.canPublishMemory)
        assertFalse(strangerAccess.canPostConversation)
        assertEquals(EventInteractionPolicy.MEMORIES_PARTICIPANT_ONLY_MESSAGE, strangerAccess.memoryUnavailableReason)

        val sampleStarted = event(startTimestampMillis = baseNow - 30 * min, sampleData = true)
        val sampleAccess = EventInteractionPolicy.evaluateAccess(sampleStarted, isHost = true, isApprovedAttendee = true, nowMillis = baseNow)
        assertFalse(sampleAccess.canPublishMemory)
        assertFalse(sampleAccess.canPostConversation)
    }

    // 10. Historical comments remain accessible in chronological order with tie-breaker by id
    @Test
    fun historicalComments_remainChronologicalAndDeterministic() {
        val start = baseNow - 2 * hour
        val ev = event(startTimestampMillis = start)
        val list = listOf(
            comment(id = "b", createdAtMillis = start - 30 * min),
            comment(id = "a", createdAtMillis = start - 30 * min),
            comment(id = "earliest", createdAtMillis = start - 90 * min),
            comment(id = "pending", createdAtMillis = null)
        )
        val split = EventInteractionPolicy.partitionComments(list, ev)
        assertEquals(listOf("earliest", "a", "b", "pending"), split.conversation.map { it.id })
        assertTrue(split.memories.isEmpty())
    }

    // 11. Profile Memories only surfaces started events (excludes upcoming, unstarted, cancelled, sample)
    @Test
    fun profileMemoriesFilter_excludesUpcomingUnstartedCancelledAndSampleEvents() {
        val upcoming = event(id = "upcoming", startTimestampMillis = baseNow + 3 * hour)
        val noStart = event(id = "no_start")
        val cancelled = event(id = "cancelled", status = "CANCELLED", startedAtMillis = baseNow - hour)
        val sample = event(id = "sample", startTimestampMillis = baseNow - hour, sampleData = true)
        val startedRecent = event(id = "started_recent", startedAtMillis = baseNow - 30 * min)
        val startedOlder = event(id = "started_older", startTimestampMillis = baseNow - 5 * hour)
        val duplicateRecent = event(id = "started_recent", startedAtMillis = baseNow - 30 * min)

        val result = EventInteractionPolicy.filterStartedEventsForMemories(
            listOf(upcoming, noStart, cancelled, sample, startedOlder, startedRecent, duplicateRecent),
            nowMillis = baseNow
        )
        assertEquals(listOf("started_recent", "started_older"), result.map { it.id })
    }

    // 12. Real-time host Start Event transitions immediately from PRE_START to STARTED
    @Test
    fun hostStartingEvent_transitionsToStartedAndPreservesHistory() {
        val scheduledTomorrow = event(startTimestampMillis = baseNow + 24 * hour)
        val preStartComment = comment(id = "pre_1", text = "Bring jackets!", createdAtMillis = baseNow - 10 * min)

        val beforeStart = EventInteractionPolicy.evaluateAccess(scheduledTomorrow, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertEquals(EventInteractionStage.PRE_START, beforeStart.stage)
        assertTrue(beforeStart.canStartEvent)
        assertFalse(beforeStart.canPublishMemory)

        val startedNow = scheduledTomorrow.copy(startedAt = ts(baseNow))
        val afterStart = EventInteractionPolicy.evaluateAccess(startedNow, isHost = true, isApprovedAttendee = false, nowMillis = baseNow)
        assertEquals(EventInteractionStage.STARTED, afterStart.stage)
        assertFalse(afterStart.canStartEvent)
        assertTrue(afterStart.canPublishMemory)

        val split = EventInteractionPolicy.partitionComments(listOf(preStartComment), startedNow)
        assertEquals(listOf("pre_1"), split.conversation.map { it.id })
        assertTrue(split.memories.isEmpty())
    }

    // 13. Comment kind parsing is safe and handles null/blank/case-insensitive/unknown values
    @Test
    fun commentKindParsing_handlesLegacyAndUnknownValuesSafely() {
        assertNull(EventCommentKind.fromRaw(null))
        assertNull(EventCommentKind.fromRaw("   "))
        assertNull(EventCommentKind.fromRaw("SOMETHING_ELSE"))
        assertEquals(EventCommentKind.CONVERSATION, EventCommentKind.fromRaw("conversation"))
        assertEquals(EventCommentKind.MEMORY, EventCommentKind.fromRaw("MEMORY"))

        // Unknown kind falls back conservatively to timestamp classification
        val futureEvent = event(startTimestampMillis = baseNow + hour)
        val unknownFuture = comment(id = "u1", kind = "LEGACY_UNKNOWN", createdAtMillis = baseNow)
        assertEquals(EventCommentKind.CONVERSATION, EventInteractionPolicy.classifyComment(unknownFuture, futureEvent))
    }
}
