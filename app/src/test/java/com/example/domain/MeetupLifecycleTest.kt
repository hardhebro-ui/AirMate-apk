package com.example.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetupLifecycleTest {

    private val now = 1_750_000_000_000L

    @Test
    fun deterministicIds_preventDuplicatesAndSortPairs() {
        val m1 = MeetupLifecycle.deterministicMeetingId("alice", "bob", "ACTIVITY", "act1")
        val m2 = MeetupLifecycle.deterministicMeetingId("alice", "bob", "activity", "act1")
        val m3 = MeetupLifecycle.deterministicMeetingId("alice", "bob", "ACTIVITY", "act2")
        val m4 = MeetupLifecycle.deterministicMeetingId("bob", "alice", "ACTIVITY", "act1")
        assertEquals(m1, m2)
        assertTrue(m1.startsWith("mr_"))
        assertNotEquals(m1, m3)
        assertNotEquals(m1, m4)

        val f1 = MeetupLifecycle.deterministicFriendshipId("uid_z", "uid_a")
        val f2 = MeetupLifecycle.deterministicFriendshipId("uid_a", "uid_z")
        assertEquals("uid_a_uid_z", f1)
        assertEquals(f1, f2)
    }

    @Test
    fun canJoinEvent_enforcesCapacityDuplicateEndedCancelledAndBlock() {
        assertTrue(
            MeetupLifecycle.canJoinEvent(
                userId = "bob",
                hostId = "alice",
                eventStatus = "ACTIVE",
                attendeeCount = 2L,
                maxAttendees = 5L,
                endTimeMillis = now + 60_000L,
                existingAttendeeStatus = null,
                nowMillis = now
            ).allowed
        )
        // Host cannot join own event
        assertFalse(
            MeetupLifecycle.canJoinEvent(
                userId = "alice",
                hostId = "alice",
                eventStatus = "ACTIVE",
                attendeeCount = 1L,
                maxAttendees = 5L,
                endTimeMillis = null,
                existingAttendeeStatus = null,
                nowMillis = now
            ).allowed
        )
        // Duplicate RSVP denied
        assertFalse(
            MeetupLifecycle.canJoinEvent(
                userId = "bob",
                hostId = "alice",
                eventStatus = "ACTIVE",
                attendeeCount = 2L,
                maxAttendees = 5L,
                endTimeMillis = null,
                existingAttendeeStatus = "APPROVED",
                nowMillis = now
            ).allowed
        )
        // Full capacity denied
        assertFalse(
            MeetupLifecycle.canJoinEvent(
                userId = "bob",
                hostId = "alice",
                eventStatus = "ACTIVE",
                attendeeCount = 5L,
                maxAttendees = 5L,
                endTimeMillis = null,
                existingAttendeeStatus = null,
                nowMillis = now
            ).allowed
        )
        // Completed / cancelled / closed / ended denied
        for (status in listOf("CANCELLED", "CLOSED", "COMPLETED")) {
            assertFalse(
                MeetupLifecycle.canJoinEvent(
                    userId = "bob",
                    hostId = "alice",
                    eventStatus = status,
                    attendeeCount = 1L,
                    maxAttendees = 5L,
                    endTimeMillis = null,
                    existingAttendeeStatus = null,
                    nowMillis = now
                ).allowed
            )
        }
        assertFalse(
            MeetupLifecycle.canJoinEvent(
                userId = "bob",
                hostId = "alice",
                eventStatus = "ACTIVE",
                attendeeCount = 1L,
                maxAttendees = 5L,
                endTimeMillis = now - 1_000L,
                existingAttendeeStatus = null,
                nowMillis = now
            ).allowed
        )
        // Blocked user denied
        assertFalse(
            MeetupLifecycle.canJoinEvent(
                userId = "bob",
                hostId = "alice",
                eventStatus = "ACTIVE",
                attendeeCount = 1L,
                maxAttendees = 5L,
                endTimeMillis = null,
                existingAttendeeStatus = null,
                isBlocked = true,
                nowMillis = now
            ).allowed
        )
    }

    @Test
    fun canCreateMeetingRequest_enforcesSelfDuplicateBlockAndTargetState() {
        assertTrue(
            MeetupLifecycle.canCreateMeetingRequest(
                requesterId = "bob",
                hostId = "alice",
                existingStatus = null,
                isBlocked = false,
                targetStatus = "OPEN",
                targetEndTimeMillis = now + 10_000L,
                nowMillis = now
            ).allowed
        )
        assertFalse(
            MeetupLifecycle.canCreateMeetingRequest(
                requesterId = "alice",
                hostId = "alice",
                existingStatus = null,
                isBlocked = false
            ).allowed
        )
        assertFalse(
            MeetupLifecycle.canCreateMeetingRequest(
                requesterId = "bob",
                hostId = "alice",
                existingStatus = null,
                isBlocked = true
            ).allowed
        )
        for (active in listOf(MeetingStatus.PENDING, MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS, MeetingStatus.COMPLETED)) {
            assertFalse(
                MeetupLifecycle.canCreateMeetingRequest(
                    requesterId = "bob",
                    hostId = "alice",
                    existingStatus = active,
                    isBlocked = false
                ).allowed
            )
        }
        for (closed in listOf("CANCELLED", "CLOSED", "COMPLETED", "FILLED")) {
            assertFalse(
                MeetupLifecycle.canCreateMeetingRequest(
                    requesterId = "bob",
                    hostId = "alice",
                    existingStatus = null,
                    isBlocked = false,
                    targetStatus = closed
                ).allowed
            )
        }
        assertFalse(
            MeetupLifecycle.canCreateMeetingRequest(
                requesterId = "bob",
                hostId = "alice",
                existingStatus = null,
                isBlocked = false,
                targetStatus = "OPEN",
                targetEndTimeMillis = now - 5_000L,
                nowMillis = now
            ).allowed
        )
    }

    @Test
    fun meetingTransitions_enforceRoleLifecycleExpiryAndTerminals() {
        val future = now + 60_000L
        val past = now - 60_000L

        // Requester cannot self-accept
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("bob", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.ACCEPTED, future, now).allowed
        )
        // Host can accept non-expired PENDING
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.ACCEPTED, future, now).allowed
        )
        // Host cannot accept expired PENDING
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.ACCEPTED, past, now).allowed
        )
        // Host cannot accept when blocked
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.ACCEPTED, future, now, isBlocked = true).allowed
        )
        // Cannot skip ACCEPTED -> COMPLETED directly
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.ACCEPTED, MeetingStatus.COMPLETED, future, now).allowed
        )
        // Either participant can move ACCEPTED -> IN_PROGRESS
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("bob", "bob", "alice", MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS, future, now).allowed
        )
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS, future, now).allowed
        )
        // Outsider denied
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("charlie", "bob", "alice", MeetingStatus.ACCEPTED, MeetingStatus.IN_PROGRESS, future, now).allowed
        )
        // Only requester cancels PENDING; either cancels ACCEPTED / IN_PROGRESS
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("bob", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.CANCELLED, future, now).allowed
        )
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.CANCELLED, future, now).allowed
        )
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", MeetingStatus.ACCEPTED, MeetingStatus.CANCELLED, future, now).allowed
        )
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("bob", "bob", "alice", MeetingStatus.IN_PROGRESS, MeetingStatus.CANCELLED, future, now).allowed
        )
        // Expiry allowed only once past expiresAt
        assertFalse(
            MeetupLifecycle.canTransitionMeeting("bob", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.EXPIRED, future, now).allowed
        )
        assertTrue(
            MeetupLifecycle.canTransitionMeeting("bob", "bob", "alice", MeetingStatus.PENDING, MeetingStatus.EXPIRED, past, now).allowed
        )
        // Terminal states cannot transition
        for (term in listOf(MeetingStatus.COMPLETED, MeetingStatus.DECLINED, MeetingStatus.CANCELLED, MeetingStatus.EXPIRED)) {
            assertFalse(
                MeetupLifecycle.canTransitionMeeting("alice", "bob", "alice", term, MeetingStatus.CANCELLED, future, now).allowed
            )
        }
    }

    @Test
    fun mutualCompletion_unlocksVerifiedFriendshipOnlyOnSecondIndependentConfirmation() {
        // Cannot confirm before IN_PROGRESS
        val premature = MeetupLifecycle.evaluateMutualCompletion(
            actorUid = "bob",
            requesterId = "bob",
            hostId = "alice",
            currentStatus = MeetingStatus.ACCEPTED,
            requesterConfirmed = false,
            hostConfirmed = false
        )
        assertFalse(premature.allowed)
        assertFalse(premature.shouldCreateFriendship)

        // First confirmation stays IN_PROGRESS and does NOT create friendship
        val first = MeetupLifecycle.evaluateMutualCompletion(
            actorUid = "bob",
            requesterId = "bob",
            hostId = "alice",
            currentStatus = MeetingStatus.IN_PROGRESS,
            requesterConfirmed = false,
            hostConfirmed = false
        )
        assertTrue(first.allowed)
        assertTrue(first.requesterConfirmedCompleted)
        assertFalse(first.hostConfirmedCompleted)
        assertEquals(MeetingStatus.IN_PROGRESS, first.resultingStatus)
        assertFalse(first.shouldCreateFriendship)

        // Duplicate confirmation by same participant denied
        val dup = MeetupLifecycle.evaluateMutualCompletion(
            actorUid = "bob",
            requesterId = "bob",
            hostId = "alice",
            currentStatus = MeetingStatus.IN_PROGRESS,
            requesterConfirmed = true,
            hostConfirmed = false
        )
        assertFalse(dup.allowed)
        assertFalse(dup.shouldCreateFriendship)

        // Second independent confirmation completes and unlocks friendship
        val second = MeetupLifecycle.evaluateMutualCompletion(
            actorUid = "alice",
            requesterId = "bob",
            hostId = "alice",
            currentStatus = MeetingStatus.IN_PROGRESS,
            requesterConfirmed = true,
            hostConfirmed = false
        )
        assertTrue(second.allowed)
        assertTrue(second.requesterConfirmedCompleted)
        assertTrue(second.hostConfirmedCompleted)
        assertEquals(MeetingStatus.COMPLETED, second.resultingStatus)
        assertTrue(second.shouldCreateFriendship)

        // Friendship eligibility checks
        assertTrue(
            MeetupLifecycle.isEligibleForVerifiedFriendship("bob", "alice", MeetingStatus.COMPLETED, true, true, isBlocked = false)
        )
        assertFalse(
            MeetupLifecycle.isEligibleForVerifiedFriendship("bob", "alice", MeetingStatus.IN_PROGRESS, true, false, isBlocked = false)
        )
        assertFalse(
            MeetupLifecycle.isEligibleForVerifiedFriendship("bob", "alice", MeetingStatus.COMPLETED, true, true, isBlocked = true)
        )
        assertFalse(
            MeetupLifecycle.isEligibleForVerifiedFriendship("bob", "bob", MeetingStatus.COMPLETED, true, true, isBlocked = false)
        )
    }

    @Test
    fun activityCapacity_andAvailabilityExpiryWorkCorrectly() {
        assertTrue(MeetupLifecycle.canAcceptActivityCapacity("OPEN", neededCount = 2L, acceptedCount = 1L))
        assertFalse(MeetupLifecycle.canAcceptActivityCapacity("OPEN", neededCount = 2L, acceptedCount = 2L))
        assertFalse(MeetupLifecycle.canAcceptActivityCapacity("CLOSED", neededCount = 2L, acceptedCount = 0L))
        assertFalse(MeetupLifecycle.canAcceptActivityCapacity("FILLED", neededCount = 2L, acceptedCount = 2L))

        assertTrue(MeetupLifecycle.isAvailabilityActive(optedIn = true, expiresAtMillis = now + 90_000L, nowMillis = now))
        assertFalse(MeetupLifecycle.isAvailabilityActive(optedIn = false, expiresAtMillis = now + 90_000L, nowMillis = now))
        assertFalse(MeetupLifecycle.isAvailabilityActive(optedIn = true, expiresAtMillis = now - 1_000L, nowMillis = now))
        assertFalse(MeetupLifecycle.isAvailabilityActive(optedIn = true, expiresAtMillis = null, nowMillis = now))

        assertEquals(2L, MeetupLifecycle.remainingMinutes(now + 90_000L, now))
        assertEquals(0L, MeetupLifecycle.remainingMinutes(now - 1_000L, now))
        assertEquals(240L, AvailabilityDuration.MAX_DURATION_MINUTES)
    }
}
