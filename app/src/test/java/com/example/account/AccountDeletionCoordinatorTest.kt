package com.example.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AccountDeletionCoordinatorTest {

    private class FakeAccountDeletionDataSource(
        var activeUid: String? = "uid_alice"
    ) : AccountDeletionDataSource {

        val callLog = mutableListOf<String>()
        val seenUids = mutableListOf<String>()
        val failuresByStep = mutableMapOf<AccountDeletionStep, Throwable>()
        val errorCodeOverride = mutableMapOf<AccountDeletionStep, AccountDeletionErrorCode>()
        var blockOnStep: AccountDeletionStep? = null
        var stepEntered = CompletableDeferred<Unit>()
        var releaseBlockedStep = CompletableDeferred<Unit>()

        var fcmTokensRemoved = 2
        var subcollectionResult = SubcollectionCleanupResult(
            blockedUsersRemoved = 1,
            bookmarksRemoved = 3,
            notificationPreferencesRemoved = true,
            skippedPreferencesDueToRules = false
        )
        var notificationsRemoved = 7
        var contentResult = ContentCleanupResult(
            postsRemoved = 4,
            activitiesRemoved = 2,
            eventsDeleted = 1,
            eventsCancelledAndAnonymized = 2,
            eventMemoriesRemoved = 3
        )
        var meetupsResult = MeetupsCleanupResult(
            hostInvitationsRemoved = 2,
            pendingMeetingsDeleted = 1,
            meetingsUpdated = 2
        )
        var crossCollectionResult = CrossCollectionCleanupResult(
            inviteeInvitationsRemoved = 3,
            eventCommentsRemoved = 5,
            postLikesRemoved = 4,
            skippedBecauseNotDeployed = false
        )
        var profileResult = ProfileCleanupResult(
            availabilityRemoved = true,
            profileImageRemoved = true,
            usernameReleased = true,
            publicProfileRemoved = true,
            privateAccountRemoved = true
        )

        override fun currentUserId(): String? = activeUid

        private suspend fun maybeBlock(step: AccountDeletionStep) {
            if (blockOnStep == step) {
                if (!stepEntered.isCompleted) stepEntered.complete(Unit)
                releaseBlockedStep.await()
            }
        }

        private fun record(step: AccountDeletionStep, uid: String): Result<Unit> {
            callLog.add(step.name)
            seenUids.add(uid)
            failuresByStep[step]?.let { return Result.failure(it) }
            return Result.success(Unit)
        }

        override suspend fun removeAllFcmTokens(uid: String): Result<Int> {
            maybeBlock(AccountDeletionStep.REMOVE_FCM_TOKENS)
            return record(AccountDeletionStep.REMOVE_FCM_TOKENS, uid).map { fcmTokensRemoved }
        }

        override suspend fun cleanupPrivateSubcollections(uid: String): Result<SubcollectionCleanupResult> {
            maybeBlock(AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS)
            return record(AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS, uid).map { subcollectionResult }
        }

        override suspend fun deleteUserNotifications(uid: String): Result<Int> {
            maybeBlock(AccountDeletionStep.CLEANUP_NOTIFICATIONS)
            return record(AccountDeletionStep.CLEANUP_NOTIFICATIONS, uid).map { notificationsRemoved }
        }

        override suspend fun cleanupUserContentAndEvents(uid: String): Result<ContentCleanupResult> {
            maybeBlock(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS)
            return record(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS, uid).map { contentResult }
        }

        override suspend fun cleanupMeetupsAndHostInvitations(uid: String): Result<MeetupsCleanupResult> {
            maybeBlock(AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES)
            return record(AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES, uid).map { meetupsResult }
        }

        override suspend fun cleanupCrossCollectionReferences(uid: String): Result<CrossCollectionCleanupResult> {
            maybeBlock(AccountDeletionStep.CLEANUP_CROSS_COLLECTION)
            return record(AccountDeletionStep.CLEANUP_CROSS_COLLECTION, uid).map { crossCollectionResult }
        }

        override suspend fun cleanupProfilesAndIdentity(uid: String): Result<ProfileCleanupResult> {
            maybeBlock(AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY)
            return record(AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY, uid).map { profileResult }
        }

        override suspend fun clearLocalUserData(uid: String): Result<Unit> {
            maybeBlock(AccountDeletionStep.CLEANUP_LOCAL_DATA)
            return record(AccountDeletionStep.CLEANUP_LOCAL_DATA, uid)
        }

        override suspend fun deleteFirebaseAuthAccount(uid: String): Result<Unit> {
            maybeBlock(AccountDeletionStep.DELETE_AUTH_ACCOUNT)
            return record(AccountDeletionStep.DELETE_AUTH_ACCOUNT, uid)
        }

        override suspend fun signOutLocally(): Result<Unit> {
            callLog.add(AccountDeletionStep.SIGN_OUT.name)
            return Result.success(Unit)
        }

        override fun classifyFailure(
            throwable: Throwable,
            step: AccountDeletionStep
        ): AccountDeletionErrorCode {
            errorCodeOverride[step]?.let { return it }
            return when {
                throwable is IOException -> AccountDeletionErrorCode.NETWORK_ERROR
                step == AccountDeletionStep.DELETE_AUTH_ACCOUNT -> AccountDeletionErrorCode.AUTH_DELETE_FAILED
                else -> AccountDeletionErrorCode.PARTIAL_CLEANUP_FAILED
            }
        }

        override fun friendlyMessage(
            code: AccountDeletionErrorCode,
            step: AccountDeletionStep,
            throwable: Throwable
        ): String = "Simulated $code at ${step.name}"
    }

    @Test
    fun executeDeletion_runsCompleteSequenceWithAuthDeletedStrictlyLast() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        val coordinator = AccountDeletionCoordinator(fake)
        var beforeCleanupCalled = false

        val result = coordinator.executeDeletion(
            expectedUid = "uid_alice",
            onBeforeDataCleanup = {
                beforeCleanupCalled = true
                fake.callLog.add("CANCEL_LISTENERS")
            }
        )

        assertTrue(beforeCleanupCalled)
        assertTrue(result is AccountDeletionState.Success)
        assertEquals(
            listOf(
                "CANCEL_LISTENERS",
                AccountDeletionStep.REMOVE_FCM_TOKENS.name,
                AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS.name,
                AccountDeletionStep.CLEANUP_NOTIFICATIONS.name,
                AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS.name,
                AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES.name,
                AccountDeletionStep.CLEANUP_CROSS_COLLECTION.name,
                AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY.name,
                AccountDeletionStep.CLEANUP_LOCAL_DATA.name,
                AccountDeletionStep.DELETE_AUTH_ACCOUNT.name,
                AccountDeletionStep.SIGN_OUT.name
            ),
            fake.callLog
        )
        // Every data mutation strictly targets the verified user UID only.
        assertTrue(fake.seenUids.isNotEmpty())
        assertTrue(fake.seenUids.all { it == "uid_alice" })

        val summary = (result as AccountDeletionState.Success).summary
        assertEquals(2, summary.fcmTokensRemoved)
        assertEquals(1, summary.blockedUsersRemoved)
        assertEquals(3, summary.bookmarksRemoved)
        assertTrue(summary.notificationPreferencesRemoved)
        assertFalse(summary.skippedPreferencesDueToRules)
        assertEquals(7, summary.notificationsRemoved)
        assertEquals(4, summary.postsRemoved)
        assertEquals(2, summary.activitiesRemoved)
        assertEquals(1, summary.eventsDeleted)
        // Shared events preserved & anonymized instead of deleted.
        assertEquals(2, summary.eventsCancelledAndAnonymized)
        assertEquals(3, summary.eventMemoriesRemoved)
        assertEquals(2, summary.hostInvitationsRemoved)
        assertEquals(1, summary.pendingMeetingsDeleted)
        assertEquals(2, summary.meetingsUpdated)
        assertEquals(3, summary.inviteeInvitationsRemoved)
        assertEquals(5, summary.eventCommentsRemoved)
        assertEquals(4, summary.postLikesRemoved)
        assertFalse(summary.skippedCrossCollectionDueToDeployment)
        assertTrue(summary.availabilityRemoved)
        assertTrue(summary.profileImageRemoved)
        assertTrue(summary.usernameReleased)
        assertTrue(summary.publicProfileRemoved)
        assertTrue(summary.privateAccountRemoved)
        assertTrue(summary.localDataCleared)
        assertTrue(summary.authAccountDeleted)
        assertTrue(summary.signedOut)
    }

    @Test
    fun executeDeletion_abortsOnUidMismatchWithoutTouchingAnyData() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_bob")
        val coordinator = AccountDeletionCoordinator(fake)

        val result = coordinator.executeDeletion(expectedUid = "uid_alice")

        assertTrue(result is AccountDeletionState.Error)
        val err = result as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.USER_MISMATCH, err.code)
        assertFalse(err.canRetry)
        assertTrue(err.requiresRecentLogin)
        assertTrue(fake.callLog.isEmpty())
        assertTrue(fake.seenUids.isEmpty())
    }

    @Test
    fun executeDeletion_abortsWhenSignedOutOrBlankExpectedUid() = runTest {
        val fakeSignedOut = FakeAccountDeletionDataSource(activeUid = null)
        val coordinatorSignedOut = AccountDeletionCoordinator(fakeSignedOut)
        val res1 = coordinatorSignedOut.executeDeletion(expectedUid = "uid_alice")
        assertEquals(AccountDeletionErrorCode.NOT_SIGNED_IN, (res1 as AccountDeletionState.Error).code)
        assertTrue(fakeSignedOut.callLog.isEmpty())

        val fakeSignedIn = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        val coordinatorBlank = AccountDeletionCoordinator(fakeSignedIn)
        val res2 = coordinatorBlank.executeDeletion(expectedUid = "   ")
        assertEquals(AccountDeletionErrorCode.NOT_SIGNED_IN, (res2 as AccountDeletionState.Error).code)
        assertTrue(fakeSignedIn.callLog.isEmpty())
    }

    @Test
    fun reauthOutcomes_mapCancellationInvalidCredentialsMismatchAndRecentLogin() {
        val coordinator = AccountDeletionCoordinator(FakeAccountDeletionDataSource())

        coordinator.markReauthenticating()
        assertTrue(coordinator.state.value is AccountDeletionState.Reauthenticating)

        coordinator.recordReauthCancelled()
        val cancelled = coordinator.state.value as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.CANCELLED, cancelled.code)
        assertEquals(AccountDeletionStep.REAUTHENTICATE, cancelled.failedStep)
        assertTrue(cancelled.canRetry)
        assertFalse(cancelled.requiresRecentLogin)

        // Email wrong password
        coordinator.recordReauthFailure(
            DeletionReauthOutcome.Failure("Incorrect password.", AccountDeletionErrorCode.INVALID_CREDENTIALS)
        )
        val wrongPass = coordinator.state.value as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.INVALID_CREDENTIALS, wrongPass.code)
        assertTrue(wrongPass.canRetry)

        // Google account mismatch
        coordinator.recordReauthFailure(
            DeletionReauthOutcome.Failure("Account mismatch.", AccountDeletionErrorCode.USER_MISMATCH)
        )
        val mismatch = coordinator.state.value as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.USER_MISMATCH, mismatch.code)
        assertFalse(mismatch.canRetry)

        // Recent login required
        coordinator.recordReauthFailure(
            DeletionReauthOutcome.Failure("Re-verify identity.", AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED)
        )
        val recentLogin = coordinator.state.value as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED, recentLogin.code)
        assertTrue(recentLogin.requiresRecentLogin)
        assertTrue(recentLogin.canRetry)
    }

    @Test
    fun partialFailure_skipsCompletedStepsOnRetryAndNeverDeletesAuthEarly() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.failuresByStep[AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS] = IOException("offline")
        val coordinator = AccountDeletionCoordinator(fake)

        val firstAttempt = coordinator.executeDeletion(expectedUid = "uid_alice")
        assertTrue(firstAttempt is AccountDeletionState.Error)
        val err = firstAttempt as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.NETWORK_ERROR, err.code)
        assertEquals(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS, err.failedStep)
        assertTrue(err.canRetry)
        assertFalse(fake.callLog.contains(AccountDeletionStep.DELETE_AUTH_ACCOUNT.name))
        assertFalse(fake.callLog.contains(AccountDeletionStep.SIGN_OUT.name))
        assertTrue(err.completedSteps.contains(AccountDeletionStep.REMOVE_FCM_TOKENS))
        assertTrue(err.completedSteps.contains(AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS))
        assertTrue(err.completedSteps.contains(AccountDeletionStep.CLEANUP_NOTIFICATIONS))
        assertFalse(err.completedSteps.contains(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS))

        // Clear fault & call log, then retry.
        fake.failuresByStep.clear()
        fake.callLog.clear()

        val retryAttempt = coordinator.executeDeletion(expectedUid = "uid_alice")
        assertTrue(retryAttempt is AccountDeletionState.Success)
        // Steps 2, 3, 4 must NOT be repeated.
        assertEquals(
            listOf(
                AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS.name,
                AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES.name,
                AccountDeletionStep.CLEANUP_CROSS_COLLECTION.name,
                AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY.name,
                AccountDeletionStep.CLEANUP_LOCAL_DATA.name,
                AccountDeletionStep.DELETE_AUTH_ACCOUNT.name,
                AccountDeletionStep.SIGN_OUT.name
            ),
            fake.callLog
        )
        // Accumulated summary preserves counts from first run + retry run.
        val summary = (retryAttempt as AccountDeletionState.Success).summary
        assertEquals(2, summary.fcmTokensRemoved)
        assertEquals(7, summary.notificationsRemoved)
        assertEquals(4, summary.postsRemoved)
        assertTrue(summary.authAccountDeleted)
        assertTrue(summary.signedOut)
    }

    @Test
    fun localCleanupFailure_blocksFirebaseAuthDeletion() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.failuresByStep[AccountDeletionStep.CLEANUP_LOCAL_DATA] = IllegalStateException("disk error")
        val coordinator = AccountDeletionCoordinator(fake)

        val res = coordinator.executeDeletion(expectedUid = "uid_alice")
        assertTrue(res is AccountDeletionState.Error)
        assertEquals(AccountDeletionStep.CLEANUP_LOCAL_DATA, (res as AccountDeletionState.Error).failedStep)
        assertFalse(fake.callLog.contains(AccountDeletionStep.DELETE_AUTH_ACCOUNT.name))
        assertFalse(fake.callLog.contains(AccountDeletionStep.SIGN_OUT.name))
    }

    @Test
    fun authDeletionFailure_keepsSignedInAndRetriesOnlyAuthAndSignOut() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.failuresByStep[AccountDeletionStep.DELETE_AUTH_ACCOUNT] = RuntimeException("transient auth error")
        val coordinator = AccountDeletionCoordinator(fake)

        val first = coordinator.executeDeletion(expectedUid = "uid_alice") as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.AUTH_DELETE_FAILED, first.code)
        assertEquals(AccountDeletionStep.DELETE_AUTH_ACCOUNT, first.failedStep)
        assertTrue(first.partialSummary.localDataCleared)
        assertFalse(first.partialSummary.authAccountDeleted)
        assertFalse(first.partialSummary.signedOut)
        assertFalse(fake.callLog.contains(AccountDeletionStep.SIGN_OUT.name))

        fake.failuresByStep.clear()
        fake.callLog.clear()

        val retry = coordinator.executeDeletion(expectedUid = "uid_alice") as AccountDeletionState.Success
        assertEquals(
            listOf(
                AccountDeletionStep.DELETE_AUTH_ACCOUNT.name,
                AccountDeletionStep.SIGN_OUT.name
            ),
            fake.callLog
        )
        assertTrue(retry.summary.authAccountDeleted)
        assertTrue(retry.summary.signedOut)
    }

    @Test
    fun recentLoginRequiredDuringAuthDeletion_preservesProgressAcrossResetErrorIfIdle() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.failuresByStep[AccountDeletionStep.DELETE_AUTH_ACCOUNT] = RuntimeException("stale session")
        fake.errorCodeOverride[AccountDeletionStep.DELETE_AUTH_ACCOUNT] =
            AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
        val coordinator = AccountDeletionCoordinator(fake)

        val first = coordinator.executeDeletion(expectedUid = "uid_alice") as AccountDeletionState.Error
        assertEquals(AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED, first.code)
        assertTrue(first.requiresRecentLogin)
        assertTrue(first.canRetry)

        // UI returns to CONFIRM_AND_REAUTH using resetErrorIfIdle() (must keep completedSteps).
        coordinator.resetErrorIfIdle()
        assertEquals(AccountDeletionState.Idle, coordinator.state.value)

        fake.failuresByStep.clear()
        fake.errorCodeOverride.clear()
        fake.callLog.clear()

        val second = coordinator.executeDeletion(expectedUid = "uid_alice") as AccountDeletionState.Success
        assertEquals(
            listOf(
                AccountDeletionStep.DELETE_AUTH_ACCOUNT.name,
                AccountDeletionStep.SIGN_OUT.name
            ),
            fake.callLog
        )
        assertTrue(second.summary.authAccountDeleted)
        assertTrue(second.summary.privateAccountRemoved)
    }

    @Test
    fun skippedPreferencesDueToRules_completesDeletionAndSetsFlag() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.subcollectionResult = SubcollectionCleanupResult(
            blockedUsersRemoved = 0,
            bookmarksRemoved = 1,
            notificationPreferencesRemoved = false,
            skippedPreferencesDueToRules = true
        )
        val coordinator = AccountDeletionCoordinator(fake)

        val res = coordinator.executeDeletion(expectedUid = "uid_alice") as AccountDeletionState.Success
        assertTrue(res.summary.skippedPreferencesDueToRules)
        assertFalse(res.summary.notificationPreferencesRemoved)
        assertTrue(res.summary.authAccountDeleted)
    }

    @Test
    fun concurrentExecuteDeletion_rejectsSecondInvocationWithAlreadyInProgress() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.blockOnStep = AccountDeletionStep.REMOVE_FCM_TOKENS
        val coordinator = AccountDeletionCoordinator(fake)

        val firstDeferred = async { coordinator.executeDeletion(expectedUid = "uid_alice") }
        fake.stepEntered.await()

        val second = coordinator.executeDeletion(expectedUid = "uid_alice")
        assertTrue(second is AccountDeletionState.Error)
        assertEquals(AccountDeletionErrorCode.ALREADY_IN_PROGRESS, (second as AccountDeletionState.Error).code)
        assertFalse(second.canRetry)

        fake.releaseBlockedStep.complete(Unit)
        val first = firstDeferred.await()
        assertTrue(first is AccountDeletionState.Success)
    }

    @Test
    fun reset_clearsCompletedStepsForFreshRun() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.failuresByStep[AccountDeletionStep.CLEANUP_NOTIFICATIONS] = IOException("timeout")
        val coordinator = AccountDeletionCoordinator(fake)

        coordinator.executeDeletion(expectedUid = "uid_alice")
        coordinator.reset()
        assertEquals(AccountDeletionState.Idle, coordinator.state.value)

        fake.failuresByStep.clear()
        fake.callLog.clear()
        val result = coordinator.executeDeletion(expectedUid = "uid_alice")
        assertTrue(result is AccountDeletionState.Success)
        // Because reset() cleared completedSteps, REMOVE_FCM_TOKENS runs again.
        assertTrue(fake.callLog.contains(AccountDeletionStep.REMOVE_FCM_TOKENS.name))
    }

    @Test
    fun parseCrossCollectionCleanupResponse_parsesCountsAndHasMore() {
        val parsed = FirestoreAccountDeletionDataSource.parseCrossCollectionCleanupResponse(
            """{"ok":true,"hasMore":true,"deleted":{"inviteeInvitations":3,"eventComments":7,"postLikes":2}}"""
        )
        assertTrue(parsed.hasMore)
        assertEquals(3, parsed.inviteeInvitations)
        assertEquals(7, parsed.eventComments)
        assertEquals(2, parsed.postLikes)

        val empty = FirestoreAccountDeletionDataSource.parseCrossCollectionCleanupResponse("{}")
        assertFalse(empty.hasMore)
        assertEquals(0, empty.inviteeInvitations)
        assertEquals(0, empty.eventComments)
        assertEquals(0, empty.postLikes)
    }

    @Test
    fun skippedCrossCollectionCleanup_completesCleanlyWhenRouteNotDeployed() = runTest {
        val fake = FakeAccountDeletionDataSource(activeUid = "uid_alice")
        fake.crossCollectionResult = CrossCollectionCleanupResult(skippedBecauseNotDeployed = true)
        val coordinator = AccountDeletionCoordinator(fake)

        val res = coordinator.executeDeletion(expectedUid = "uid_alice") as AccountDeletionState.Success
        assertTrue(res.summary.skippedCrossCollectionDueToDeployment)
        assertTrue(res.summary.authAccountDeleted)
    }

    @Test
    fun hasSharedAttendees_treatsSoloHostEventAsDeletableAndSharedEventAsPreserved() {
        assertFalse(
            FirestoreAccountDeletionDataSource.hasSharedAttendees(
                attendeeCount = 0L,
                hasApprovedAttendeeDoc = false
            )
        )
        assertFalse(
            FirestoreAccountDeletionDataSource.hasSharedAttendees(
                attendeeCount = 1L,
                hasApprovedAttendeeDoc = false
            )
        )
        assertTrue(
            FirestoreAccountDeletionDataSource.hasSharedAttendees(
                attendeeCount = 1L,
                hasApprovedAttendeeDoc = true
            )
        )
        assertTrue(
            FirestoreAccountDeletionDataSource.hasSharedAttendees(
                attendeeCount = 2L,
                hasApprovedAttendeeDoc = false
            )
        )
    }

    @Test
    fun cancelledAtActionForAnonymize_matchesFirestoreCancelledAtRule() {
        assertEquals(
            FirestoreAccountDeletionDataSource.CancelledAtAction.SET_SERVER_TIMESTAMP,
            FirestoreAccountDeletionDataSource.cancelledAtActionForAnonymize(
                status = "ACTIVE",
                hasExistingCancelledAt = false
            )
        )
        // Legacy pre-Task-6 CANCELLED event missing cancelledAt must backfill serverTimestamp().
        assertEquals(
            FirestoreAccountDeletionDataSource.CancelledAtAction.SET_SERVER_TIMESTAMP,
            FirestoreAccountDeletionDataSource.cancelledAtActionForAnonymize(
                status = "CANCELLED",
                hasExistingCancelledAt = false
            )
        )
        // Existing cancelledAt on CANCELLED event must stay strictly immutable.
        assertEquals(
            FirestoreAccountDeletionDataSource.CancelledAtAction.KEEP_EXISTING,
            FirestoreAccountDeletionDataSource.cancelledAtActionForAnonymize(
                status = "CANCELLED",
                hasExistingCancelledAt = true
            )
        )
        // Non-CANCELLED event with stray cancelledAt must delete it.
        assertEquals(
            FirestoreAccountDeletionDataSource.CancelledAtAction.DELETE_FIELD,
            FirestoreAccountDeletionDataSource.cancelledAtActionForAnonymize(
                status = "COMPLETED",
                hasExistingCancelledAt = true
            )
        )
        assertEquals(
            FirestoreAccountDeletionDataSource.CancelledAtAction.KEEP_EXISTING,
            FirestoreAccountDeletionDataSource.cancelledAtActionForAnonymize(
                status = "COMPLETED",
                hasExistingCancelledAt = false
            )
        )
    }
}
