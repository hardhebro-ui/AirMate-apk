package com.example.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDispatchLogicTest {

    @Test
    fun normalizeWorkerBaseUrl_acceptsHttpsOriginAndRejectsBlankPlaceholderOrHttp() {
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl(null))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl(""))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("   "))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("YOUR_WORKER_URL"))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("YOUR_CLOUDFLARE_WORKER_URL"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint("YOUR_CLOUDFLARE_WORKER_URL"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint(""))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("http://airmate-notification-worker.hardhebro.workers.dev"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint("http://airmate-notification-worker.hardhebro.workers.dev"))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("https://evil.dev?foo=bar"))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("https://evil.dev#frag"))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("https://user:pass@evil.dev"))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("https://bad host.workers.dev"))
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("https://.workers.dev"))

        assertEquals(
            "https://airmate-notification-worker.hardhebro.workers.dev",
            NotificationDispatchLogic.normalizeWorkerBaseUrl("  HTTPS://airmate-notification-worker.hardhebro.workers.dev/// ")
        )
        assertEquals(
            "https://airmate-notification-worker.hardhebro.workers.dev/v1/notifications/dispatch",
            NotificationDispatchLogic.buildDispatchEndpoint("https://airmate-notification-worker.hardhebro.workers.dev")
        )
        assertEquals(
            "https://airmate-notification-worker.hardhebro.workers.dev/v1/notifications/dispatch",
            NotificationDispatchLogic.buildDispatchEndpoint("https://airmate-notification-worker.hardhebro.workers.dev/")
        )
    }

    @Test
    fun buildDispatchEndpoint_rejectsHealthAndUnexpectedPathSuffixes() {
        assertNull(NotificationDispatchLogic.normalizeWorkerBaseUrl("https://airmate-notification-worker.hardhebro.workers.dev/health"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint("https://airmate-notification-worker.hardhebro.workers.dev/health"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint("https://airmate-notification-worker.hardhebro.workers.dev/health/"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint("https://airmate-notification-worker.hardhebro.workers.dev/v1/notifications/dispatch"))
        assertNull(NotificationDispatchLogic.buildDispatchEndpoint("https://airmate-notification-worker.hardhebro.workers.dev/api"))
    }

    @Test
    fun shouldRetryHttpStatus_retriesOnlyTransientErrors() {
        assertTrue(NotificationDispatchLogic.shouldRetryHttpStatus(408))
        assertTrue(NotificationDispatchLogic.shouldRetryHttpStatus(429))
        assertTrue(NotificationDispatchLogic.shouldRetryHttpStatus(500))
        assertTrue(NotificationDispatchLogic.shouldRetryHttpStatus(503))

        assertFalse(NotificationDispatchLogic.shouldRetryHttpStatus(400))
        assertFalse(NotificationDispatchLogic.shouldRetryHttpStatus(401))
        assertFalse(NotificationDispatchLogic.shouldRetryHttpStatus(403))
        assertFalse(NotificationDispatchLogic.shouldRetryHttpStatus(404))
        assertFalse(NotificationDispatchLogic.shouldRetryHttpStatus(409))

        assertTrue(NotificationDispatchLogic.isPermanentFailureStatus(401))
        assertTrue(NotificationDispatchLogic.isPermanentFailureStatus(403))
        assertFalse(NotificationDispatchLogic.isPermanentFailureStatus(429))
    }

    @Test
    fun buildUniqueWorkName_isDeterministicRegardlessOfMapOrder() {
        val req1 = NotificationDispatchRequest(
            eventType = DispatchEventType.CHAT_MESSAGE,
            sourceIds = linkedMapOf("conversationId" to "dm_1", "messageId" to "msg_9"),
            idempotencyKey = "msg_9"
        )
        val req2 = NotificationDispatchRequest(
            eventType = DispatchEventType.CHAT_MESSAGE,
            sourceIds = linkedMapOf("messageId" to "msg_9", "conversationId" to "dm_1"),
            idempotencyKey = "msg_9"
        )
        val req3 = req1.copy(sourceIds = mapOf("conversationId" to "dm_1", "messageId" to "msg_10"))

        val name1 = NotificationDispatchLogic.buildUniqueWorkName(req1)
        val name2 = NotificationDispatchLogic.buildUniqueWorkName(req2)
        val name3 = NotificationDispatchLogic.buildUniqueWorkName(req3)

        assertEquals(name1, name2)
        assertNotEquals(name1, name3)
        assertTrue(name1.startsWith("airmate_notif_"))
    }

    @Test
    fun toSafeJsonPayload_stripsForbiddenKeysAndEscapesSpecialChars() {
        val req = NotificationDispatchRequest(
            eventType = DispatchEventType.CHAT_MESSAGE,
            sourceIds = mapOf(
                "conversationId" to "dm_alice_bob",
                "messageId" to "msg_1",
                "recipientUid" to "should_be_stripped",
                "token" to "should_be_stripped",
                "title" to "spoof",
                "body" to "spoof"
            ),
            idempotencyKey = "msg_1"
        )
        val json = NotificationDispatchLogic.toSafeJsonPayload(req)
        assertTrue(json.contains("\"eventType\":\"CHAT_MESSAGE\""))
        assertTrue(json.contains("\"conversationId\":\"dm_alice_bob\""))
        assertTrue(json.contains("\"messageId\":\"msg_1\""))
        assertTrue(json.contains("\"idempotencyKey\":\"msg_1\""))
        assertFalse(json.contains("recipientUid"))
        assertFalse(json.contains("token"))
        assertFalse(json.contains("title"))
        assertFalse(json.contains("body"))
    }

    @Test
    fun encodeAndDecodeSourceIds_roundTripsCleanly() {
        val orig = mapOf("eventId" to "ev_123", "attendeeUid" to "bob_456")
        val encoded = NotificationDispatchLogic.encodeSourceIdsJson(orig)
        val decoded = NotificationDispatchLogic.decodeSourceIds(encoded)
        assertEquals(orig, decoded)
    }

    @Test
    fun buildEventJoinIdempotencyKey_distinguishesRejoinAndStaysSafeAndBounded() {
        val k1 = NotificationDispatchLogic.buildEventJoinIdempotencyKey(
            eventId = "ev_123",
            actorUid = "uid_bob",
            resultingStatus = "approved",
            attemptMillis = 1700000001000L
        )
        val k1Retry = NotificationDispatchLogic.buildEventJoinIdempotencyKey(
            eventId = "ev_123",
            actorUid = "uid_bob",
            resultingStatus = "approved",
            attemptMillis = 1700000001000L
        )
        val k2Rejoin = NotificationDispatchLogic.buildEventJoinIdempotencyKey(
            eventId = "ev_123",
            actorUid = "uid_bob",
            resultingStatus = "approved",
            attemptMillis = 1700000050000L
        )
        assertEquals(k1, k1Retry)
        assertNotEquals(k1, k2Rejoin)
        assertTrue(k1.length <= 128)
        assertTrue(k1.matches(Regex("^[a-zA-Z0-9_:-]{1,128}$")))
    }

    @Test
    fun parseSafeDispatchSummary_extractsSafeStatusesAndErrorCodesWithoutSecrets() {
        val okNoTokens = NotificationDispatchLogic.parseSafeDispatchSummary(
            200,
            """{"ok":true,"outcomes":[{"status":"NO_TOKENS","tokenCount":0,"errorCodes":["NO_TOKENS"]}]}"""
        )
        assertTrue(okNoTokens.contains("http=200"))
        assertTrue(okNoTokens.contains("outcomes=NO_TOKENS"))
        assertTrue(okNoTokens.contains("tokens=0"))
        assertTrue(okNoTokens.contains("errorCodes=NO_TOKENS"))

        val fcmFail = NotificationDispatchLogic.parseSafeDispatchSummary(
            200,
            """{"ok":true,"outcomes":[{"status":"FAILED","tokenCount":1,"errorCodes":["PERMISSION_DENIED"]}]}"""
        )
        assertTrue(fcmFail.contains("outcomes=FAILED"))
        assertTrue(fcmFail.contains("errorCodes=PERMISSION_DENIED"))

        val backendErr = NotificationDispatchLogic.parseSafeDispatchSummary(
            502,
            """{"ok":false,"error":"Firestore read failed","errorCode":"PERMISSION_DENIED","token":"SUPER_SECRET"}"""
        )
        assertTrue(backendErr.contains("http=502"))
        assertTrue(backendErr.contains("errorCode=PERMISSION_DENIED"))
        assertFalse(backendErr.contains("SUPER_SECRET"))
    }

    @Test
    fun buildHealthAndTestEndpoints_andParseHealthResponse() {
        assertEquals(
            "https://airmate-notification-worker.hardhebro.workers.dev/health",
            NotificationDispatchLogic.buildHealthEndpoint("https://airmate-notification-worker.hardhebro.workers.dev/")
        )
        assertEquals(
            "https://airmate-notification-worker.hardhebro.workers.dev/v1/notifications/test",
            NotificationDispatchLogic.buildTestEndpoint("https://airmate-notification-worker.hardhebro.workers.dev")
        )
        assertNull(NotificationDispatchLogic.buildHealthEndpoint("YOUR_CLOUDFLARE_WORKER_URL"))
        assertNull(NotificationDispatchLogic.buildTestEndpoint("http://insecure.workers.dev"))

        assertEquals(
            WorkerHealthStatus.ONLINE,
            NotificationDispatchLogic.parseHealthResponse(200, """{"ok": true, "service": "airmate-notification-worker"}""")
        )
        assertEquals(
            WorkerHealthStatus.OFFLINE,
            NotificationDispatchLogic.parseHealthResponse(200, """{"ok": false}""")
        )
        assertEquals(
            WorkerHealthStatus.OFFLINE,
            NotificationDispatchLogic.parseHealthResponse(503, """{"ok": true}""")
        )
    }

    @Test
    fun eventCompleted_serializesCleanPayloadAndUniqueWorkName() {
        val req = NotificationDispatchRequest(
            eventType = DispatchEventType.EVENT_COMPLETED,
            sourceIds = mapOf("eventId" to "ev_789"),
            idempotencyKey = "complete_ev_789"
        )
        val json = NotificationDispatchLogic.toSafeJsonPayload(req)
        assertTrue(json.contains("\"eventType\":\"EVENT_COMPLETED\""))
        assertTrue(json.contains("\"eventId\":\"ev_789\""))
        assertTrue(json.contains("\"idempotencyKey\":\"complete_ev_789\""))

        val workName = NotificationDispatchLogic.buildUniqueWorkName(req)
        assertTrue(workName.startsWith("airmate_notif_"))
        val cancelReq = req.copy(eventType = DispatchEventType.EVENT_CANCELLED, idempotencyKey = "cancel_ev_789")
        assertNotEquals(workName, NotificationDispatchLogic.buildUniqueWorkName(cancelReq))
    }
}
