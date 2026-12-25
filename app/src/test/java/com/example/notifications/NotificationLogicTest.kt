package com.example.notifications

import com.example.models.AppNotification
import com.example.models.NotificationPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationLogicTest {

    @Test
    fun tokenDocumentId_isDeterministicAndSafe() {
        val raw = "fcm_sample_token_abcdefghijklmnopqrstuvwxyz:APA91b"
        val id1 = NotificationLogic.tokenDocumentId("  $raw  ")
        val id2 = NotificationLogic.tokenDocumentId(raw)
        val id3 = NotificationLogic.tokenDocumentId("fcm_other_token_0123456789")

        assertEquals(id1, id2)
        assertNotEquals(id1, id3)
        assertTrue(id1.matches(Regex("^tok_[a-f0-9]{32}$")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun tokenDocumentId_rejectsShortToken() {
        NotificationLogic.tokenDocumentId("short")
    }

    @Test
    fun channelIdForType_mapsAllKnownCategories() {
        assertEquals(NotificationChannels.MESSAGES, NotificationLogic.channelIdForType("MESSAGE"))
        assertEquals(NotificationChannels.EVENTS_MEETUPS, NotificationLogic.channelIdForType("EVENT"))
        assertEquals(NotificationChannels.EVENTS_MEETUPS, NotificationLogic.channelIdForType("MEETUP"))
        assertEquals(NotificationChannels.SOCIAL_ACTIVITY, NotificationLogic.channelIdForType("FRIEND"))
        assertEquals(NotificationChannels.SOCIAL_ACTIVITY, NotificationLogic.channelIdForType("FEED"))
        assertEquals(NotificationChannels.IMPORTANT_UPDATES, NotificationLogic.channelIdForType("SAFETY"))
        assertEquals(NotificationChannels.IMPORTANT_UPDATES, NotificationLogic.channelIdForType("SYSTEM"))
        assertEquals(NotificationChannels.IMPORTANT_UPDATES, NotificationLogic.channelIdForType(null))
    }

    @Test
    fun isTypeAllowedByPreferences_enforcesMasterCategoryAndSafetyOverride() {
        val allOn = NotificationPreferences()
        assertTrue(NotificationLogic.isTypeAllowedByPreferences("MESSAGE", "CHAT_MESSAGE", allOn))

        val messagesOff = allOn.copy(messages = false)
        assertFalse(NotificationLogic.isTypeAllowedByPreferences("MESSAGE", "CHAT_MESSAGE", messagesOff))
        assertTrue(NotificationLogic.isTypeAllowedByPreferences("EVENT", "EVENT_JOIN", messagesOff))

        val masterOff = allOn.copy(enabled = false, accountAndSafety = false)
        assertFalse(NotificationLogic.isTypeAllowedByPreferences("MEETUP", "MEETUP_REQUEST", masterOff))
        assertFalse(NotificationLogic.isTypeAllowedByPreferences("FEED", "POST_LIKE", masterOff))
        assertTrue(NotificationLogic.isTypeAllowedByPreferences("SAFETY", "SAFETY_UPDATE", masterOff))
        assertTrue(NotificationLogic.isTypeAllowedByPreferences("SYSTEM", "ACCOUNT_SECURITY", masterOff))
    }

    @Test
    fun payloadFromDataMap_mapsTargetsAndFallsBackWhenTargetIdMissing() {
        assertNull(NotificationLogic.payloadFromDataMap(emptyMap()))

        val dmPayload = NotificationLogic.payloadFromDataMap(
            mapOf(
                "type" to "MESSAGE",
                "targetType" to "CONVERSATION",
                "targetId" to "dm_alice_bob",
                "secondaryId" to "msg_1",
                "notificationId" to "notif_1",
                "actorName" to "Alice"
            )
        )
        assertNotNull(dmPayload)
        assertEquals(NotificationTargetType.CONVERSATION, dmPayload!!.targetType)
        assertEquals("dm_alice_bob", dmPayload.targetId)
        assertEquals("msg_1", dmPayload.secondaryId)
        assertEquals("notif_1", dmPayload.notificationId)
        assertEquals("Alice", dmPayload.titleHint)

        // Missing targetId on deep-link types degrades safely to INBOX_ALERTS
        val missingTarget = NotificationLogic.payloadFromDataMap(
            mapOf(
                "targetType" to "EVENT",
                "targetId" to "   ",
                "notificationId" to "notif_2"
            )
        )
        assertNotNull(missingTarget)
        assertEquals(NotificationTargetType.INBOX_ALERTS, missingTarget!!.targetType)
        assertEquals("notif_2", missingTarget.notificationId)
    }

    @Test
    fun payloadFromNotification_infersTargetTypeFromRecordType() {
        val notif = AppNotification(
            id = "notif_meetup_1",
            userId = "bob",
            type = "MEETUP",
            title = "Meetup accepted",
            body = "Alice accepted Coffee Walk.",
            targetId = "meet_42",
            actorName = "Alice"
        )
        val payload = NotificationLogic.payloadFromNotification(notif)
        assertEquals(NotificationTargetType.MEETING, payload.targetType)
        assertEquals("meet_42", payload.targetId)
        assertEquals("notif_meetup_1", payload.notificationId)
        assertEquals("Alice", payload.titleHint)

        val safety = notif.copy(id = "notif_safety", type = "SAFETY", targetType = null, targetId = "rep_1")
        assertEquals(NotificationTargetType.SETTINGS, NotificationLogic.payloadFromNotification(safety).targetType)
    }

    @Test
    fun stableAndroidNotificationId_isNonNegativeAndDeterministic() {
        val id1 = NotificationLogic.stableAndroidNotificationId("notif_abc")
        val id2 = NotificationLogic.stableAndroidNotificationId("notif_abc")
        assertEquals(id1, id2)
        assertTrue(id1 >= 0)
        assertTrue(NotificationLogic.stableAndroidNotificationId("") >= 0)
    }

    @Test
    fun formatRelativeTime_formatsBucketsCleanly() {
        val now = 1_700_000_000_000L
        assertEquals("Just now", NotificationLogic.formatRelativeTime(0L, now))
        assertEquals("Just now", NotificationLogic.formatRelativeTime(now - 20_000L, now))
        assertEquals("5m ago", NotificationLogic.formatRelativeTime(now - 5 * 60_000L, now))
        assertEquals("3h ago", NotificationLogic.formatRelativeTime(now - 3 * 3_600_000L, now))
        assertEquals("2d ago", NotificationLogic.formatRelativeTime(now - 2 * 86_400_000L, now))
        assertEquals("2w ago", NotificationLogic.formatRelativeTime(now - 14 * 86_400_000L, now))
    }
}
