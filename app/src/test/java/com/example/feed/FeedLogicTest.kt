package com.example.feed

import com.example.models.Friendship
import com.example.models.SocialPost
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class FeedLogicTest {

    @Test
    fun extractVerifiedFriendUids_returnsDistinctOtherVerifiedUsers() {
        val friendships = listOf(
            Friendship(id = "1", participantUids = listOf("me", "alice"), status = "VERIFIED"),
            Friendship(id = "2", participantUids = listOf("bob", "me"), status = "verified"),
            Friendship(id = "3", participantUids = listOf("me", "charlie"), status = "PENDING"),
            Friendship(id = "4", participantUids = listOf("me", "alice"), status = "VERIFIED"),
            Friendship(id = "5", participantUids = listOf("me", " "), status = "VERIFIED")
        )

        val result = FeedLogic.extractVerifiedFriendUids(friendships, currentUserId = "me")
        assertEquals(listOf("alice", "bob"), result)
    }

    @Test
    fun extractVerifiedFriendUids_blankCurrentUserReturnsEmpty() {
        val friendships = listOf(
            Friendship(id = "1", participantUids = listOf("me", "alice"), status = "VERIFIED")
        )
        assertTrue(FeedLogic.extractVerifiedFriendUids(friendships, currentUserId = " ").isEmpty())
    }

    @Test
    fun chunkFriendUids_respectsFirestoreWhereInLimit() {
        assertTrue(FeedLogic.chunkFriendUids(emptyList()).isEmpty())

        val underLimit = (1..12).map { "u$it" }
        val singleChunk = FeedLogic.chunkFriendUids(underLimit)
        assertEquals(1, singleChunk.size)
        assertEquals(12, singleChunk[0].size)

        val overLimit = (1..65).map { "u$it" } + listOf("u1", " ")
        val chunks = FeedLogic.chunkFriendUids(overLimit)
        assertEquals(3, chunks.size)
        assertEquals(30, chunks[0].size)
        assertEquals(30, chunks[1].size)
        assertEquals(5, chunks[2].size)
    }

    @Test
    fun mergeAndSortPosts_deduplicatesFiltersBlockedAndSortsNewestFirst() {
        val p1 = SocialPost(
            id = "p1",
            authorId = "alice",
            caption = "old",
            createdAt = Timestamp(Date(1_000L))
        )
        val p2 = SocialPost(
            id = "p2",
            authorId = "blocked_user",
            caption = "hidden",
            createdAt = Timestamp(Date(3_000L))
        )
        val p3 = SocialPost(
            id = "p3",
            authorId = "bob",
            caption = "new",
            createdAt = Timestamp(Date(5_000L))
        )
        val p1Updated = p1.copy(caption = "old_updated", likesCount = 4L)

        val result = FeedLogic.mergeAndSortPosts(
            posts = listOf(p1, p2, p3, p1Updated),
            blockedUserIds = setOf("blocked_user")
        )
        assertEquals(listOf("p3", "p1"), result.map { it.id })
        assertEquals(4L, result.last().likesCount)
    }

    @Test
    fun formatRelativePostTime_formatsExpectedRanges() {
        val now = 10 * 24 * 60 * 60 * 1000L

        val justNow = SocialPost(createdAt = Timestamp(Date(now - 20_000L)))
        assertEquals("Just now", FeedLogic.formatRelativePostTime(justNow, now))

        val minsAgo = SocialPost(createdAt = Timestamp(Date(now - 5 * 60_000L)))
        assertEquals("5m ago", FeedLogic.formatRelativePostTime(minsAgo, now))

        val hoursAgo = SocialPost(createdAt = Timestamp(Date(now - 3 * 3_600_000L)))
        assertEquals("3h ago", FeedLogic.formatRelativePostTime(hoursAgo, now))

        val daysAgo = SocialPost(createdAt = Timestamp(Date(now - 2 * 86_400_000L)))
        assertEquals("2d ago", FeedLogic.formatRelativePostTime(daysAgo, now))

        val missingTs = SocialPost(createdAt = null)
        assertEquals("Just now", FeedLogic.formatRelativePostTime(missingTs, now))

        val sample = SocialPost(sampleData = true, sampleTimeLabel = "2h ago")
        assertEquals("2h ago", FeedLogic.formatRelativePostTime(sample, now))
    }
}
