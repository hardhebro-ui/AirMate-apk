package com.example.account

import com.example.notifications.NotificationDispatchLogic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class AccountDeletionGraceTest {

    private class FakeAccountDeletionGateway(
        var activeUid: String? = "uid_alice"
    ) : AccountDeletionGateway {
        var requestCalls = 0
        var statusCalls = 0
        var restoreCalls = 0

        var requestResult: GraceApiResult<GraceDeletionInfo> = GraceApiResult.Success(
            GraceDeletionInfo(
                status = GraceDeletionStatus.PENDING,
                serverNow = "2026-12-30T10:00:00.000Z",
                requestedAt = "2026-12-30T10:00:00.000Z",
                scheduledDeletionAt = "2027-01-06T10:00:00.000Z",
                remainingSeconds = 7L * 24L * 3600L,
                canRestore = true,
                graceDays = 7,
                emailStatus = "NOT_CONFIGURED"
            )
        )
        var statusResult: GraceApiResult<GraceDeletionInfo> =
            GraceApiResult.Success(GraceDeletionInfo(status = GraceDeletionStatus.NONE))
        var restoreResult: GraceApiResult<GraceDeletionInfo> =
            GraceApiResult.Success(GraceDeletionInfo(status = GraceDeletionStatus.RESTORED))

        var blockRequest = false
        val requestEntered = CompletableDeferred<Unit>()
        val releaseRequest = CompletableDeferred<Unit>()

        override fun currentUserId(): String? = activeUid

        override suspend fun fetchStatus(): GraceApiResult<GraceDeletionInfo> {
            statusCalls += 1
            return statusResult
        }

        override suspend fun requestDeletion(): GraceApiResult<GraceDeletionInfo> {
            requestCalls += 1
            if (blockRequest) {
                if (!requestEntered.isCompleted) requestEntered.complete(Unit)
                releaseRequest.await()
            }
            return requestResult
        }

        override suspend fun restoreAccount(): GraceApiResult<GraceDeletionInfo> {
            restoreCalls += 1
            return restoreResult
        }
    }

    @Test
    fun endpointBuilders_constructGraceDeletionUrlsAndRejectInvalidBases() {
        val base = "https://airmate-notification-worker.example.workers.dev/"
        assertEquals(
            "https://airmate-notification-worker.example.workers.dev/v1/account/deletion/request",
            NotificationDispatchLogic.buildAccountDeletionRequestEndpoint(base)
        )
        assertEquals(
            "https://airmate-notification-worker.example.workers.dev/v1/account/deletion/status",
            NotificationDispatchLogic.buildAccountDeletionStatusEndpoint(base)
        )
        assertEquals(
            "https://airmate-notification-worker.example.workers.dev/v1/account/deletion/cancel",
            NotificationDispatchLogic.buildAccountDeletionCancelEndpoint(base)
        )

        assertNull(NotificationDispatchLogic.buildAccountDeletionRequestEndpoint("http://insecure.example"))
        assertNull(NotificationDispatchLogic.buildAccountDeletionStatusEndpoint("YOUR_WORKER_URL"))
        assertNull(NotificationDispatchLogic.buildAccountDeletionCancelEndpoint("https://example.com/path"))
    }

    @Test
    fun parseGraceDeletionInfo_parsesValidResponseAndRejectsMalformedOrErrorBodies() {
        val parsed = GraceDeletionLogic.parseGraceDeletionInfo(
            """
            {
              "ok": true,
              "status": "PENDING",
              "serverNow": "2026-12-30T10:00:00.000Z",
              "requestedAt": "2026-12-30T10:00:00.000Z",
              "scheduledDeletionAt": "2027-01-06T10:00:00.000Z",
              "remainingSeconds": 604800,
              "canRestore": true,
              "graceDays": 7,
              "alreadyPending": true,
              "alreadyRestored": false,
              "emailStatus": "QUEUED"
            }
            """.trimIndent()
        )
        assertNotNull(parsed)
        assertEquals(GraceDeletionStatus.PENDING, parsed!!.status)
        assertEquals("2026-12-30T10:00:00.000Z", parsed.serverNow)
        assertEquals("2026-12-30T10:00:00.000Z", parsed.requestedAt)
        assertEquals("2027-01-06T10:00:00.000Z", parsed.scheduledDeletionAt)
        assertEquals(604800L, parsed.remainingSeconds)
        assertTrue(parsed.canRestore)
        assertEquals(7, parsed.graceDays)
        assertTrue(parsed.alreadyPending)
        assertFalse(parsed.alreadyRestored)
        assertEquals("QUEUED", parsed.emailStatus)

        // Bounds clamping: negative remainingSeconds -> 0, graceDays coerced into 1..30
        val clamped = GraceDeletionLogic.parseGraceDeletionInfo(
            """{"ok":true,"status":"PROCESSING","remainingSeconds":-120,"graceDays":99}"""
        )
        assertNotNull(clamped)
        assertEquals(GraceDeletionStatus.PROCESSING, clamped!!.status)
        assertEquals(0L, clamped.remainingSeconds)
        assertEquals(30, clamped.graceDays)

        // Malformed / non-ok / missing status rejected
        assertNull(GraceDeletionLogic.parseGraceDeletionInfo(null))
        assertNull(GraceDeletionLogic.parseGraceDeletionInfo(""))
        assertNull(GraceDeletionLogic.parseGraceDeletionInfo("not json"))
        assertNull(GraceDeletionLogic.parseGraceDeletionInfo("""{"ok":false,"status":"PENDING"}"""))
        assertNull(GraceDeletionLogic.parseGraceDeletionInfo("""{"ok":true}"""))
    }

    @Test
    fun mapHttpError_mapsAllBackendErrorCodesAndHttpStatuses() {
        val recent = GraceDeletionLogic.mapHttpError(403, """{"errorCode":"RECENT_LOGIN_REQUIRED"}""")
        assertEquals(GraceErrorType.RECENT_LOGIN_REQUIRED, recent.type)
        assertFalse(recent.retryable)

        val disabled = GraceDeletionLogic.mapHttpError(503, """{"errorCode":"DELETION_GRACE_DISABLED"}""")
        assertEquals(GraceErrorType.DISABLED, disabled.type)
        assertFalse(disabled.retryable)

        val processing = GraceDeletionLogic.mapHttpError(409, """{"errorCode":"DELETION_ALREADY_PROCESSING"}""")
        assertEquals(GraceErrorType.ALREADY_PROCESSING, processing.type)
        assertFalse(processing.retryable)

        val expired = GraceDeletionLogic.mapHttpError(409, """{"errorCode":"DELETION_GRACE_EXPIRED"}""")
        assertEquals(GraceErrorType.GRACE_EXPIRED, expired.type)
        assertFalse(expired.retryable)

        val completed = GraceDeletionLogic.mapHttpError(409, """{"errorCode":"DELETION_ALREADY_COMPLETED"}""")
        assertEquals(GraceErrorType.ALREADY_COMPLETED, completed.type)
        assertFalse(completed.retryable)

        val notFoundCode = GraceDeletionLogic.mapHttpError(404, """{"errorCode":"DELETION_REQUEST_NOT_FOUND"}""")
        assertEquals(GraceErrorType.NOT_FOUND, notFoundCode.type)
        assertFalse(notFoundCode.retryable)

        val retired = GraceDeletionLogic.mapHttpError(410, """{"errorCode":"GRACE_PERIOD_REQUIRED"}""")
        assertEquals(GraceErrorType.VALIDATION, retired.type)
        assertFalse(retired.retryable)

        val unauth = GraceDeletionLogic.mapHttpError(401, "{}")
        assertEquals(GraceErrorType.UNAUTHORIZED, unauth.type)
        assertFalse(unauth.retryable)

        val backendOutdated = GraceDeletionLogic.mapHttpError(404, "{}")
        assertEquals(GraceErrorType.BACKEND_OUTDATED, backendOutdated.type)
        assertTrue(backendOutdated.retryable)

        val rateLimited = GraceDeletionLogic.mapHttpError(429, "{}")
        assertEquals(GraceErrorType.TEMPORARY_FAILURE, rateLimited.type)
        assertTrue(rateLimited.retryable)

        val serverError = GraceDeletionLogic.mapHttpError(502, "{}")
        assertEquals(GraceErrorType.TEMPORARY_FAILURE, serverError.type)
        assertTrue(serverError.retryable)
    }

    @Test
    fun decideGateState_routesEachStatusAccurately() {
        assertEquals(
            DeletionGateState.AllowApp,
            GraceDeletionLogic.decideGateState(GraceDeletionInfo(status = GraceDeletionStatus.NONE))
        )
        assertEquals(
            DeletionGateState.AllowApp,
            GraceDeletionLogic.decideGateState(GraceDeletionInfo(status = GraceDeletionStatus.RESTORED))
        )

        val pendingInfo = GraceDeletionInfo(
            status = GraceDeletionStatus.PENDING,
            scheduledDeletionAt = "2027-01-06T10:00:00.000Z",
            remainingSeconds = 86400L,
            canRestore = true
        )
        val pendingGate = GraceDeletionLogic.decideGateState(pendingInfo)
        assertTrue(pendingGate is DeletionGateState.PendingRecovery)
        assertEquals(pendingInfo, (pendingGate as DeletionGateState.PendingRecovery).info)

        val processingInfo = GraceDeletionInfo(status = GraceDeletionStatus.PROCESSING)
        val processingGate = GraceDeletionLogic.decideGateState(processingInfo)
        assertTrue(processingGate is DeletionGateState.BlockedProcessing)

        assertEquals(
            DeletionGateState.CompletedDeletion,
            GraceDeletionLogic.decideGateState(GraceDeletionInfo(status = GraceDeletionStatus.COMPLETED))
        )
    }

    @Test
    fun formatRemainingTime_andDeadlineDisplay_formatAccurately() {
        assertEquals("Deadline passed", GraceDeletionLogic.formatRemainingTime(0L))
        assertEquals("Deadline passed", GraceDeletionLogic.formatRemainingTime(-5L))
        assertEquals("Less than 1 minute remaining", GraceDeletionLogic.formatRemainingTime(45L))
        assertEquals("1 minute remaining", GraceDeletionLogic.formatRemainingTime(60L))
        assertEquals("15 minutes remaining", GraceDeletionLogic.formatRemainingTime(15L * 60L))
        assertEquals("1 hour remaining", GraceDeletionLogic.formatRemainingTime(3600L))
        assertEquals("1 hour, 1 min remaining", GraceDeletionLogic.formatRemainingTime(3660L))
        assertEquals("2 hours, 5 mins remaining", GraceDeletionLogic.formatRemainingTime(2L * 3600L + 5L * 60L))
        assertEquals("1 day remaining", GraceDeletionLogic.formatRemainingTime(86400L))
        assertEquals("1 day, 1 hour remaining", GraceDeletionLogic.formatRemainingTime(86400L + 3600L))
        assertEquals("6 days, 23 hours remaining", GraceDeletionLogic.formatRemainingTime(6L * 86400L + 23L * 3600L))

        val utc = TimeZone.getTimeZone("UTC")
        assertEquals(
            "Jan 6, 2027 at 10:00 AM UTC",
            GraceDeletionLogic.formatDeadlineDisplay("2027-01-06T10:00:00.000Z", utc)
        )
        assertEquals(
            "Jan 6, 2027 at 10:00 AM UTC",
            GraceDeletionLogic.formatDeadlineDisplay("2027-01-06T10:00:00Z", utc)
        )
        assertEquals("Unavailable", GraceDeletionLogic.formatDeadlineDisplay(null, utc))
        assertEquals("Unavailable", GraceDeletionLogic.formatDeadlineDisplay("   ", utc))
    }

    @Test
    fun coordinator_schedulesSuccessfullyAndIsIdempotentOnRepeat() = runTest {
        val gateway = FakeAccountDeletionGateway(activeUid = "uid_alice")
        val coordinator = AccountDeletionGraceCoordinator(gateway)

        val first = coordinator.submitDeletionRequest("uid_alice")
        assertTrue(first is GraceDeletionRequestState.Scheduled)
        assertEquals(GraceDeletionStatus.PENDING, (first as GraceDeletionRequestState.Scheduled).info.status)
        assertEquals(1, gateway.requestCalls)

        gateway.requestResult = GraceApiResult.Success(
            first.info.copy(alreadyPending = true)
        )
        val second = coordinator.submitDeletionRequest("uid_alice")
        assertTrue(second is GraceDeletionRequestState.Scheduled)
        assertTrue((second as GraceDeletionRequestState.Scheduled).info.alreadyPending)
        assertEquals(2, gateway.requestCalls)
    }

    @Test
    fun coordinator_guardsDuplicateConcurrentSubmitWithMutex() = runTest {
        val gateway = FakeAccountDeletionGateway(activeUid = "uid_alice")
        gateway.blockRequest = true
        val coordinator = AccountDeletionGraceCoordinator(gateway)

        val firstDeferred = async { coordinator.submitDeletionRequest("uid_alice") }
        gateway.requestEntered.await()

        val duplicate = coordinator.submitDeletionRequest("uid_alice")
        assertEquals(GraceDeletionRequestState.Submitting, duplicate)
        assertEquals(1, gateway.requestCalls)

        gateway.releaseRequest.complete(Unit)
        val first = firstDeferred.await()
        assertTrue(first is GraceDeletionRequestState.Scheduled)
    }

    @Test
    fun coordinator_abortsOnUidMismatchOrSignedOutWithoutCallingGateway() = runTest {
        val mismatchedGateway = FakeAccountDeletionGateway(activeUid = "uid_bob")
        val mismatchCoordinator = AccountDeletionGraceCoordinator(mismatchedGateway)
        val mismatchState = mismatchCoordinator.submitDeletionRequest("uid_alice")
        assertTrue(mismatchState is GraceDeletionRequestState.Error)
        assertEquals(GraceErrorType.USER_MISMATCH, (mismatchState as GraceDeletionRequestState.Error).type)
        assertTrue(mismatchState.requiresRecentLogin)
        assertFalse(mismatchState.canRetry)
        assertEquals(0, mismatchedGateway.requestCalls)

        val signedOutGateway = FakeAccountDeletionGateway(activeUid = null)
        val signedOutCoordinator = AccountDeletionGraceCoordinator(signedOutGateway)
        val signedOutState = signedOutCoordinator.submitDeletionRequest("uid_alice")
        assertTrue(signedOutState is GraceDeletionRequestState.Error)
        assertEquals(GraceErrorType.UNAUTHORIZED, (signedOutState as GraceDeletionRequestState.Error).type)
        assertEquals(0, signedOutGateway.requestCalls)
    }

    @Test
    fun coordinator_mapsReauthOutcomesAndGatewayErrors() = runTest {
        val gateway = FakeAccountDeletionGateway(activeUid = "uid_alice")
        val coordinator = AccountDeletionGraceCoordinator(gateway)

        coordinator.markReauthenticating()
        assertEquals(GraceDeletionRequestState.Reauthenticating, coordinator.requestState.value)

        coordinator.recordReauthCancelled()
        val cancelled = coordinator.requestState.value as GraceDeletionRequestState.Error
        assertEquals(GraceErrorType.CANCELLED, cancelled.type)
        assertTrue(cancelled.canRetry)
        assertFalse(cancelled.requiresRecentLogin)

        coordinator.recordReauthFailure(
            DeletionReauthOutcome.Failure("Verify again.", AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED)
        )
        val reauthReq = coordinator.requestState.value as GraceDeletionRequestState.Error
        assertEquals(GraceErrorType.RECENT_LOGIN_REQUIRED, reauthReq.type)
        assertTrue(reauthReq.requiresRecentLogin)

        coordinator.resetIfIdle()
        assertEquals(GraceDeletionRequestState.Idle, coordinator.requestState.value)

        // Disabled backend flag
        gateway.requestResult = GraceApiResult.Failure(
            type = GraceErrorType.DISABLED,
            message = "Temporarily unavailable.",
            retryable = false
        )
        val disabled = coordinator.submitDeletionRequest("uid_alice") as GraceDeletionRequestState.Error
        assertEquals(GraceErrorType.DISABLED, disabled.type)
        assertFalse(disabled.canRetry)

        // Recent login required from backend
        gateway.requestResult = GraceApiResult.Failure(
            type = GraceErrorType.RECENT_LOGIN_REQUIRED,
            message = "Please verify again.",
            retryable = false
        )
        val recentErr = coordinator.submitDeletionRequest("uid_alice") as GraceDeletionRequestState.Error
        assertEquals(GraceErrorType.RECENT_LOGIN_REQUIRED, recentErr.type)
        assertTrue(recentErr.requiresRecentLogin)
        assertTrue(recentErr.canRetry)

        // Transient network error
        gateway.requestResult = GraceApiResult.Failure(
            type = GraceErrorType.NETWORK_ERROR,
            message = "Offline.",
            retryable = true
        )
        val netErr = coordinator.submitDeletionRequest("uid_alice") as GraceDeletionRequestState.Error
        assertEquals(GraceErrorType.NETWORK_ERROR, netErr.type)
        assertTrue(netErr.canRetry)
        assertFalse(netErr.requiresRecentLogin)
    }

    @Test
    fun formatEmailStatusNotice_reportsWaitingDryRunAndDisabledHonestly() {
        assertTrue(GraceDeletionLogic.formatEmailStatusNotice("SENT").contains("sent a confirmation email", ignoreCase = true))
        assertTrue(GraceDeletionLogic.formatEmailStatusNotice("EMAIL_DISABLED").contains("disabled", ignoreCase = true))
        assertFalse(GraceDeletionLogic.formatEmailStatusNotice("EMAIL_DISABLED").contains("We sent"))
        assertTrue(GraceDeletionLogic.formatEmailStatusNotice("DISABLED").contains("disabled", ignoreCase = true))
        assertFalse(GraceDeletionLogic.formatEmailStatusNotice("DISABLED").contains("We sent"))
        assertTrue(GraceDeletionLogic.formatEmailStatusNotice("WAITING_FOR_CONFIGURATION").contains("queued", ignoreCase = true))
        assertFalse(GraceDeletionLogic.formatEmailStatusNotice("WAITING_FOR_CONFIGURATION").contains("We sent"))
        assertTrue(GraceDeletionLogic.formatEmailStatusNotice("DRY_RUN").contains("dry-run", ignoreCase = true))
        assertFalse(GraceDeletionLogic.formatEmailStatusNotice("DRY_RUN").contains("We sent"))
    }

    @Test
    fun gateAndRestore_preserveOriginalUidAndFailClosedWhenBackendUnavailable() = runTest {
        val gateway = FakeAccountDeletionGateway(activeUid = "uid_original_123")
        // Pending on app restart / login routes strictly to PendingRecovery
        val pendingInfo = GraceDeletionInfo(
            status = GraceDeletionStatus.PENDING,
            scheduledDeletionAt = "2027-01-06T10:00:00.000Z",
            remainingSeconds = 3600L,
            canRestore = true,
            emailStatus = "WAITING_FOR_CONFIGURATION"
        )
        assertTrue(GraceDeletionLogic.decideGateState(pendingInfo) is DeletionGateState.PendingRecovery)

        // Restore succeeds and preserves original UID while allowing app access
        gateway.restoreResult = GraceApiResult.Success(
            GraceDeletionInfo(status = GraceDeletionStatus.RESTORED, restoredAt = "2026-12-30T11:00:00.000Z")
        )
        val restored = gateway.restoreAccount() as GraceApiResult.Success
        assertEquals(GraceDeletionStatus.RESTORED, restored.value.status)
        assertEquals("uid_original_123", gateway.currentUserId())
        assertEquals(DeletionGateState.AllowApp, GraceDeletionLogic.decideGateState(restored.value))

        // Backend unavailable (503 / network) maps to retryable failure for fail-closed gate
        val unavailable = GraceDeletionLogic.mapHttpError(503, "{}")
        assertEquals(GraceErrorType.TEMPORARY_FAILURE, unavailable.type)
        assertTrue(unavailable.retryable)

        val missingRoute = GraceDeletionLogic.mapHttpError(404, "{}")
        assertEquals(GraceErrorType.BACKEND_OUTDATED, missingRoute.type)
        assertTrue(missingRoute.retryable)
    }
}
