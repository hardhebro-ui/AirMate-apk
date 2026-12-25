package com.example.messaging

import com.example.models.ChatMessage
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class ChatLogicTest {

    @Test
    fun canonicalDirectConversationId_isSymmetricAndPrefixed() {
        val idAB = ChatLogic.canonicalDirectConversationId("alice_1", "bob_2")
        val idBA = ChatLogic.canonicalDirectConversationId("bob_2", "alice_1")
        assertEquals("dm_alice_1_bob_2", idAB)
        assertEquals(idAB, idBA)
        assertEquals(listOf("alice_1", "bob_2"), ChatLogic.canonicalParticipantPair("bob_2", "alice_1"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun canonicalDirectConversationId_rejectsSelfChat() {
        ChatLogic.canonicalDirectConversationId("alice_1", "alice_1")
    }

    @Test(expected = IllegalArgumentException::class)
    fun canonicalDirectConversationId_rejectsBlankUid() {
        ChatLogic.canonicalDirectConversationId("   ", "bob_2")
    }

    @Test
    fun validateMessageText_enforcesEmptyWhitespaceAndLengthBounds() {
        assertNotNull(ChatLogic.validateMessageText(""))
        assertNotNull(ChatLogic.validateMessageText("   \n\t  "))
        assertNull(ChatLogic.validateMessageText("Hello!"))
        assertNull(ChatLogic.validateMessageText("a".repeat(ChatLogic.MAX_MESSAGE_LENGTH)))
        assertNotNull(ChatLogic.validateMessageText("a".repeat(ChatLogic.MAX_MESSAGE_LENGTH + 1)))
    }

    @Test
    fun normalizeLastMessagePreview_collapsesWhitespaceAndCapsLength() {
        assertEquals("Hi there neighbor", ChatLogic.normalizeLastMessagePreview("  Hi\n\tthere   neighbor  "))
        val huge = "x".repeat(ChatLogic.MAX_PREVIEW_LENGTH + 80)
        assertEquals(ChatLogic.MAX_PREVIEW_LENGTH, ChatLogic.normalizeLastMessagePreview(huge).length)
    }

    @Test
    fun counterpartUid_returnsOtherParticipantOrNull() {
        assertEquals("bob", ChatLogic.counterpartUid(listOf("alice", "bob"), "alice"))
        assertEquals("alice", ChatLogic.counterpartUid(listOf("alice", "bob"), "bob"))
        assertNull(ChatLogic.counterpartUid(listOf("alice"), "alice"))
        assertNull(ChatLogic.counterpartUid(emptyList(), "alice"))
    }

    @Test
    fun mergeMessages_deduplicatesByIdOrdersChronologicallyAndPreservesFailed() {
        val t1 = Timestamp(Date(1_000L))
        val t2 = Timestamp(Date(2_000L))

        val older = listOf(
            ChatMessage(
                id = "msg_1",
                conversationId = "dm_a_b",
                senderId = "bob",
                participantUids = listOf("alice", "bob"),
                text = "Earlier hello",
                createdAt = t1
            )
        )
        val remote = listOf(
            ChatMessage(
                id = "msg_2",
                conversationId = "dm_a_b",
                senderId = "alice",
                participantUids = listOf("alice", "bob"),
                text = "Confirmed reply",
                createdAt = t2
            )
        )
        val pending = listOf(
            // Already confirmed in remote -> MUST be deduplicated
            PendingChatMessage(
                id = "msg_2",
                conversationId = "dm_a_b",
                senderId = "alice",
                text = "Confirmed reply",
                createdAtMillis = 1_900L,
                status = MessageDeliveryStatus.SENDING
            ),
            // Failed message -> MUST stay visible in order
            PendingChatMessage(
                id = "msg_failed",
                conversationId = "dm_a_b",
                senderId = "alice",
                text = "Needs retry",
                createdAtMillis = 3_000L,
                status = MessageDeliveryStatus.FAILED,
                errorMessage = "Offline"
            )
        )

        val merged = ChatLogic.mergeMessages(remote, older, pending, currentUserId = "alice")
        assertEquals(listOf("msg_1", "msg_2", "msg_failed"), merged.map { it.id })
        assertFalse(merged[0].isMine)
        assertTrue(merged[1].isMine)
        assertEquals(MessageDeliveryStatus.SENT, merged[1].status)
        assertTrue(merged[2].isMine)
        assertEquals(MessageDeliveryStatus.FAILED, merged[2].status)
        assertEquals("Offline", merged[2].errorMessage)
    }

    @Test
    fun formatMessageTimestamp_handlesMissingTimestampGracefully() {
        assertEquals("Sending…", ChatLogic.formatMessageTimestamp(0L))
        assertTrue(ChatLogic.formatMessageTimestamp(System.currentTimeMillis()).isNotBlank())
    }
}
