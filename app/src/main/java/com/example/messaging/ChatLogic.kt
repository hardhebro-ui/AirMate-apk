package com.example.messaging

import com.example.models.ChatMessage
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class MessageDeliveryStatus {
    SENDING,
    SENT,
    FAILED
}

data class DisplayChatMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val text: String,
    val timestampMillis: Long,
    val isMine: Boolean,
    val status: MessageDeliveryStatus,
    val errorMessage: String? = null
)

data class PendingChatMessage(
    val id: String,
    val conversationId: String,
    val senderId: String,
    val text: String,
    val createdAtMillis: Long,
    val status: MessageDeliveryStatus,
    val errorMessage: String? = null
)

object ChatLogic {
    const val MAX_MESSAGE_LENGTH = 1000
    const val MAX_TITLE_LENGTH = 100
    const val MAX_PREVIEW_LENGTH = 500
    const val PAGE_SIZE = 30L

    /**
     * Canonical deterministic ID for a 1:1 direct conversation between two users.
     * Prevents duplicate conversation documents regardless of who initiates the chat.
     */
    fun canonicalDirectConversationId(uidA: String, uidB: String): String {
        val cleanA = uidA.trim()
        val cleanB = uidB.trim()
        require(cleanA.isNotEmpty() && cleanB.isNotEmpty()) { "Both participant IDs are required." }
        require(cleanA != cleanB) { "Cannot start a conversation with yourself." }
        val sorted = listOf(cleanA, cleanB).sorted()
        return "dm_${sorted[0]}_${sorted[1]}"
    }

    fun canonicalParticipantPair(uidA: String, uidB: String): List<String> {
        val cleanA = uidA.trim()
        val cleanB = uidB.trim()
        require(cleanA.isNotEmpty() && cleanB.isNotEmpty() && cleanA != cleanB) {
            "Two distinct participant IDs are required."
        }
        return listOf(cleanA, cleanB).sorted()
    }

    fun generateClientMessageId(): String =
        "msg_${UUID.randomUUID().toString().replace("-", "")}"

    fun validateMessageText(raw: String): String? {
        val trimmed = raw.trim()
        return when {
            trimmed.isEmpty() -> "Message cannot be empty."
            trimmed.length > MAX_MESSAGE_LENGTH -> "Message must be $MAX_MESSAGE_LENGTH characters or fewer."
            else -> null
        }
    }

    fun normalizeLastMessagePreview(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ").take(MAX_PREVIEW_LENGTH)

    fun counterpartUid(participantUids: List<String>, currentUserId: String): String? =
        participantUids.firstOrNull { it.isNotBlank() && it != currentUserId }

    /**
     * Merges remote confirmed Firestore messages with local pending/failed messages,
     * deduplicating by stable client message ID and returning messages in chronological order.
     */
    fun mergeMessages(
        remote: List<ChatMessage>,
        olderRemote: List<ChatMessage>,
        pending: List<PendingChatMessage>,
        currentUserId: String
    ): List<DisplayChatMessage> {
        val remoteById = linkedMapOf<String, ChatMessage>()
        olderRemote.forEach { if (it.id.isNotBlank()) remoteById[it.id] = it }
        remote.forEach { if (it.id.isNotBlank()) remoteById[it.id] = it }

        val confirmedDisplay = remoteById.values.map { msg ->
            DisplayChatMessage(
                id = msg.id,
                conversationId = msg.conversationId,
                senderId = msg.senderId,
                text = msg.text,
                timestampMillis = msg.createdAt?.toDate()?.time ?: 0L,
                isMine = msg.senderId == currentUserId,
                status = MessageDeliveryStatus.SENT
            )
        }

        val pendingDisplay = pending
            .filter { it.id !in remoteById }
            .map { p ->
                DisplayChatMessage(
                    id = p.id,
                    conversationId = p.conversationId,
                    senderId = p.senderId,
                    text = p.text,
                    timestampMillis = p.createdAtMillis,
                    isMine = p.senderId == currentUserId,
                    status = p.status,
                    errorMessage = p.errorMessage
                )
            }

        return (confirmedDisplay + pendingDisplay)
            .sortedWith(compareBy<DisplayChatMessage> { if (it.timestampMillis == 0L) Long.MAX_VALUE else it.timestampMillis }.thenBy { it.id })
    }

    fun formatMessageTimestamp(timestampMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
        if (timestampMillis <= 0L) return "Sending…"
        val msgCal = Calendar.getInstance().apply { timeInMillis = timestampMillis }
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val sameDay = msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR) &&
            msgCal.get(Calendar.DAY_OF_YEAR) == nowCal.get(Calendar.DAY_OF_YEAR)
        return if (sameDay) {
            SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(timestampMillis))
        } else {
            val sameYear = msgCal.get(Calendar.YEAR) == nowCal.get(Calendar.YEAR)
            val pattern = if (sameYear) "MMM d, h:mm a" else "MMM d yyyy, h:mm a"
            SimpleDateFormat(pattern, Locale.getDefault()).format(Date(timestampMillis))
        }
    }
}
