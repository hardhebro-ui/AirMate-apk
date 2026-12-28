package com.example.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventLifecycleTest {

    private val baseNow = 1_700_000_000_000L
    private val min = 60_000L
    private val hour = 60L * min

    @Test
    fun cancelledClosedAndCompletedStatusesOverrideTime() {
        val cancelled = EventLifecycle.evaluate(
            status = "CANCELLED",
            startTimeMillis = baseNow + 5 * hour,
            endTimeMillis = baseNow + 7 * hour,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.CANCELLED, cancelled.state)
        assertFalse(cancelled.isJoinable)
        assertTrue(cancelled.isTerminal)

        val closed = EventLifecycle.evaluate(
            status = "CLOSED",
            startTimeMillis = baseNow + 5 * hour,
            endTimeMillis = baseNow + 7 * hour,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.CLOSED, closed.state)
        assertFalse(closed.isJoinable)

        val completed = EventLifecycle.evaluate(
            status = "COMPLETED",
            startTimeMillis = baseNow + 5 * hour,
            endTimeMillis = baseNow + 7 * hour,
            attendeeCount = 5,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.ENDED, completed.state)
        assertEquals("Event completed", completed.detailLabel)
        assertTrue(completed.isTerminal)
    }

    @Test
    fun timePhasesTransitionFromComingSoonToStartingSoonToLiveToOngoingToEnded() {
        val comingSoon = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow + 5 * hour,
            endTimeMillis = baseNow + 7 * hour,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.COMING_SOON, comingSoon.state)
        assertTrue(comingSoon.isJoinable)
        assertEquals("Starts in 5h", comingSoon.detailLabel)

        val startingSoon = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow + 45 * min,
            endTimeMillis = baseNow + 2 * hour,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.STARTING_SOON, startingSoon.state)
        assertEquals("Starts in 45m", startingSoon.detailLabel)

        val live = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow - 10 * min,
            endTimeMillis = baseNow + 90 * min,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.LIVE, live.state)
        assertTrue(live.isLiveOrOngoing)
        assertTrue(live.detailLabel.contains("10m ago"))

        val ongoing = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow - 45 * min,
            endTimeMillis = baseNow + 75 * min,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.ONGOING, ongoing.state)
        assertTrue(ongoing.isLiveOrOngoing)
        assertTrue(ongoing.detailLabel.contains("1h 15m left"))

        val ended = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow - 3 * hour,
            endTimeMillis = baseNow - 5 * min,
            attendeeCount = 2,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.ENDED, ended.state)
        assertEquals("Event ended", ended.detailLabel)
        assertFalse(ended.isJoinable)
        assertTrue(ended.isTerminal)
    }

    @Test
    fun fullCapacityPreventsJoiningWhileNotEnded() {
        val fullUpcoming = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow + 4 * hour,
            endTimeMillis = baseNow + 6 * hour,
            attendeeCount = 10,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.FULL, fullUpcoming.state)
        assertFalse(fullUpcoming.isJoinable)
        assertFalse(fullUpcoming.isTerminal)

        val endedEvenIfFull = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow - 4 * hour,
            endTimeMillis = baseNow - 1 * hour,
            attendeeCount = 10,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.ENDED, endedEvenIfFull.state)
    }

    @Test
    fun missingEndTimeFallsBackToDefaultThreeHourDuration() {
        val stillOngoing = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow - 2 * hour,
            endTimeMillis = null,
            attendeeCount = 1,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.ONGOING, stillOngoing.state)

        val expiredByDefault = EventLifecycle.evaluate(
            status = "ACTIVE",
            startTimeMillis = baseNow - 4 * hour,
            endTimeMillis = null,
            attendeeCount = 1,
            maxAttendees = 10,
            nowMillis = baseNow
        )
        assertEquals(EventLifecycleState.ENDED, expiredByDefault.state)
    }

    @Test
    fun formatDurationCompact_handlesMinutesHoursDays() {
        assertEquals("1m", EventLifecycle.formatDurationCompact(10_000L))
        assertEquals("45m", EventLifecycle.formatDurationCompact(45 * min))
        assertEquals("2h", EventLifecycle.formatDurationCompact(2 * hour))
        assertEquals("1h 30m", EventLifecycle.formatDurationCompact(90 * min))
        assertEquals("3d", EventLifecycle.formatDurationCompact(72 * hour))
    }
}
