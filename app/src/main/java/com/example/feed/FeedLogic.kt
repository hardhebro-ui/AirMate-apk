package com.example.feed

import com.example.models.Friendship
import com.example.models.SocialPost
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object FeedLogic {
    const val MAX_WHERE_IN_CHUNK = 30

    /**
     * Returns distinct verified friend UIDs (excluding the current user) from friendships.
     * Unverified or malformed friendship records are ignored.
     */
    fun extractVerifiedFriendUids(
        friendships: List<Friendship>,
        currentUserId: String
    ): List<String> {
        if (currentUserId.isBlank()) return emptyList()
        return friendships
            .asSequence()
            .filter { it.status.equals("VERIFIED", ignoreCase = true) }
            .flatMap { it.participantUids.asSequence() }
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != currentUserId }
            .distinct()
            .toList()
    }

    /**
     * Splits UIDs into bounded chunks compatible with Firestore's whereIn limit (30 values).
     */
    fun chunkFriendUids(
        friendUids: List<String>,
        chunkSize: Int = MAX_WHERE_IN_CHUNK
    ): List<List<String>> {
        val safeChunkSize = chunkSize.coerceIn(1, MAX_WHERE_IN_CHUNK)
        val clean = friendUids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return emptyList()
        return clean.chunked(safeChunkSize)
    }

    /**
     * Merges, deduplicates, filters blocked authors, and sorts posts newest-first.
     */
    fun mergeAndSortPosts(
        posts: List<SocialPost>,
        blockedUserIds: Set<String> = emptySet()
    ): List<SocialPost> {
        val byId = linkedMapOf<String, SocialPost>()
        posts.forEach { post ->
            if (post.id.isNotBlank() && post.authorId !in blockedUserIds) {
                byId[post.id] = post
            }
        }
        return byId.values.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }
    }

    /**
     * Formats a post timestamp for human display without relying on sampleTimeLabel.
     */
    fun formatRelativePostTime(
        post: SocialPost,
        nowMillis: Long = System.currentTimeMillis()
    ): String {
        if (post.sampleData) return post.sampleTimeLabel.ifBlank { "Sample" }
        val tsMillis = post.createdAt?.toDate()?.time ?: return "Just now"
        val diff = (nowMillis - tsMillis).coerceAtLeast(0L)
        val minuteMs = 60_000L
        val hourMs = 60 * minuteMs
        val dayMs = 24 * hourMs
        return when {
            diff < minuteMs -> "Just now"
            diff < hourMs -> "${diff / minuteMs}m ago"
            diff < dayMs -> "${diff / hourMs}h ago"
            diff < 7 * dayMs -> "${diff / dayMs}d ago"
            else -> {
                val postCal = Calendar.getInstance().apply { timeInMillis = tsMillis }
                val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
                val pattern = if (postCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)) {
                    "MMM d"
                } else {
                    "MMM d, yyyy"
                }
                SimpleDateFormat(pattern, Locale.getDefault()).format(Date(tsMillis))
            }
        }
    }
}
