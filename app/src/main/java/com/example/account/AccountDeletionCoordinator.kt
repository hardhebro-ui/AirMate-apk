package com.example.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Executes AirMate's permanent account deletion in a safe, idempotent, retryable sequence:
 * 1. Fresh reauthentication (handled before invoking [executeDeletion], verified non-blank UID).
 * 2. Remove all FCM tokens (stops push delivery immediately).
 * 3. Clean up private subcollections (blockedUsers, bookmarks, notificationPreferences).
 * 4. Delete user's own notifications (paginated).
 * 5. Clean up posts, activities, legacy eventMemories, and hosted events
 *    (events with approved attendees are cancelled/anonymized rather than deleted).
 * 6. Delete user's pending outbound meetup requests & host invitations; decline/cancel active meetups.
 * 7. Remove userAvailability, profileImages, username reservation, publicProfiles, and users/{uid}.
 * 8. Clear local preferences, bitmap caches, active notifications, and pending WorkManager tasks.
 * 9. Delete Firebase Authentication account ONLY after all data cleanups above succeed.
 * 10. Clear credential state and sign out locally.
 */
class AccountDeletionCoordinator(
    private val dataSource: AccountDeletionDataSource
) {
    private val mutex = Mutex()
    private val _state = MutableStateFlow<AccountDeletionState>(AccountDeletionState.Idle)
    val state: StateFlow<AccountDeletionState> = _state.asStateFlow()

    private val completedSteps = mutableSetOf<AccountDeletionStep>()
    private var accumulatedSummary = AccountDeletionSummary()
    private var lockedUid: String? = null

    fun resetErrorIfIdle() {
        val cur = _state.value
        if (cur is AccountDeletionState.Error || cur is AccountDeletionState.Idle) {
            _state.value = AccountDeletionState.Idle
        }
    }

    /**
     * Marks state as reauthenticating while preventing concurrent deletion runs.
     */
    fun markReauthenticating() {
        if (!mutex.isLocked) {
            _state.value = AccountDeletionState.Reauthenticating
        }
    }

    fun recordReauthFailure(outcome: DeletionReauthOutcome.Failure) {
        _state.value = AccountDeletionState.Error(
            message = outcome.message,
            code = outcome.code,
            failedStep = AccountDeletionStep.REAUTHENTICATE,
            completedSteps = completedSteps.toSet(),
            partialSummary = accumulatedSummary,
            canRetry = outcome.code != AccountDeletionErrorCode.USER_MISMATCH,
            requiresRecentLogin = outcome.code == AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
        )
    }

    fun recordReauthCancelled() {
        _state.value = AccountDeletionState.Error(
            message = "Verification was cancelled. Your account was not deleted.",
            code = AccountDeletionErrorCode.CANCELLED,
            failedStep = AccountDeletionStep.REAUTHENTICATE,
            completedSteps = completedSteps.toSet(),
            partialSummary = accumulatedSummary,
            canRetry = true,
            requiresRecentLogin = false
        )
    }

    /**
     * Runs the full deletion pipeline after fresh reauthentication has already succeeded.
     * Passing [forceRetryAfterReauth] = true re-runs only incomplete steps (safe and idempotent).
     */
    suspend fun executeDeletion(
        expectedUid: String,
        onBeforeDataCleanup: (() -> Unit)? = null
    ): AccountDeletionState {
        if (!mutex.tryLock()) {
            return AccountDeletionState.Error(
                message = "Account deletion is already in progress.",
                code = AccountDeletionErrorCode.ALREADY_IN_PROGRESS,
                failedStep = AccountDeletionStep.REAUTHENTICATE,
                completedSteps = completedSteps.toSet(),
                partialSummary = accumulatedSummary,
                canRetry = false
            )
        }
        try {
            val activeUid = dataSource.currentUserId()
            if (activeUid.isNullOrBlank() || expectedUid.isBlank()) {
                val err = AccountDeletionState.Error(
                    message = "You must be signed in to delete your account.",
                    code = AccountDeletionErrorCode.NOT_SIGNED_IN,
                    failedStep = AccountDeletionStep.REAUTHENTICATE,
                    completedSteps = emptySet(),
                    partialSummary = AccountDeletionSummary(),
                    canRetry = false,
                    requiresRecentLogin = true
                )
                _state.value = err
                return err
            }
            if (activeUid != expectedUid) {
                val err = AccountDeletionState.Error(
                    message = "Signed-in account changed. Please verify your identity again.",
                    code = AccountDeletionErrorCode.USER_MISMATCH,
                    failedStep = AccountDeletionStep.REAUTHENTICATE,
                    completedSteps = emptySet(),
                    partialSummary = AccountDeletionSummary(),
                    canRetry = false,
                    requiresRecentLogin = true
                )
                _state.value = err
                return err
            }

            if (lockedUid != activeUid) {
                completedSteps.clear()
                accumulatedSummary = AccountDeletionSummary()
                lockedUid = activeUid
            }

            completedSteps.add(AccountDeletionStep.REAUTHENTICATE)
            onBeforeDataCleanup?.invoke()

            // Step 2: FCM tokens
            if (AccountDeletionStep.REMOVE_FCM_TOKENS !in completedSteps) {
                updateProgress(AccountDeletionStep.REMOVE_FCM_TOKENS)
                val res = dataSource.removeAllFcmTokens(activeUid)
                val count = res.getOrElse { return emitFailure(AccountDeletionStep.REMOVE_FCM_TOKENS, it) }
                accumulatedSummary = accumulatedSummary.copy(fcmTokensRemoved = count)
                completedSteps.add(AccountDeletionStep.REMOVE_FCM_TOKENS)
            }

            // Step 3: Private subcollections under users/{uid}
            if (AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS)
                val res = dataSource.cleanupPrivateSubcollections(activeUid)
                val cleaned = res.getOrElse {
                    return emitFailure(AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS, it)
                }
                accumulatedSummary = accumulatedSummary.copy(
                    blockedUsersRemoved = cleaned.blockedUsersRemoved,
                    bookmarksRemoved = cleaned.bookmarksRemoved,
                    notificationPreferencesRemoved = cleaned.notificationPreferencesRemoved,
                    skippedPreferencesDueToRules = cleaned.skippedPreferencesDueToRules
                )
                completedSteps.add(AccountDeletionStep.CLEANUP_PRIVATE_SUBCOLLECTIONS)
            }

            // Step 4: Notifications owned by uid
            if (AccountDeletionStep.CLEANUP_NOTIFICATIONS !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_NOTIFICATIONS)
                val res = dataSource.deleteUserNotifications(activeUid)
                val count = res.getOrElse { return emitFailure(AccountDeletionStep.CLEANUP_NOTIFICATIONS, it) }
                accumulatedSummary = accumulatedSummary.copy(notificationsRemoved = count)
                completedSteps.add(AccountDeletionStep.CLEANUP_NOTIFICATIONS)
            }

            // Step 5: User-authored posts, activities, legacy memories, and hosted events
            if (AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS)
                val res = dataSource.cleanupUserContentAndEvents(activeUid)
                val content = res.getOrElse {
                    return emitFailure(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS, it)
                }
                accumulatedSummary = accumulatedSummary.copy(
                    postsRemoved = content.postsRemoved,
                    activitiesRemoved = content.activitiesRemoved,
                    eventsDeleted = content.eventsDeleted,
                    eventsCancelledAndAnonymized = content.eventsCancelledAndAnonymized,
                    eventMemoriesRemoved = content.eventMemoriesRemoved
                )
                completedSteps.add(AccountDeletionStep.CLEANUP_CONTENT_AND_EVENTS)
            }

            // Step 6: Outbound pending invitations & active meetings
            if (AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES)
                val res = dataSource.cleanupMeetupsAndHostInvitations(activeUid)
                val meetups = res.getOrElse {
                    return emitFailure(AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES, it)
                }
                accumulatedSummary = accumulatedSummary.copy(
                    hostInvitationsRemoved = meetups.hostInvitationsRemoved,
                    pendingMeetingsDeleted = meetups.pendingMeetingsDeleted,
                    meetingsUpdated = meetups.meetingsUpdated
                )
                completedSteps.add(AccountDeletionStep.CLEANUP_MEETUPS_AND_INVITES)
            }

            // Step 7: Optional server-side cross-collection cleanup (invitee invitations, comments on other events, post likes)
            if (AccountDeletionStep.CLEANUP_CROSS_COLLECTION !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_CROSS_COLLECTION)
                val res = dataSource.cleanupCrossCollectionReferences(activeUid)
                val cross = res.getOrElse {
                    return emitFailure(AccountDeletionStep.CLEANUP_CROSS_COLLECTION, it)
                }
                accumulatedSummary = accumulatedSummary.copy(
                    inviteeInvitationsRemoved = cross.inviteeInvitationsRemoved,
                    eventCommentsRemoved = cross.eventCommentsRemoved,
                    postLikesRemoved = cross.postLikesRemoved,
                    skippedCrossCollectionDueToDeployment = cross.skippedBecauseNotDeployed
                )
                completedSteps.add(AccountDeletionStep.CLEANUP_CROSS_COLLECTION)
            }

            // Step 8: Availability, profile photo, username reservation, public profile, private account
            if (AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY)
                val res = dataSource.cleanupProfilesAndIdentity(activeUid)
                val profile = res.getOrElse {
                    return emitFailure(AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY, it)
                }
                accumulatedSummary = accumulatedSummary.copy(
                    availabilityRemoved = profile.availabilityRemoved,
                    profileImageRemoved = profile.profileImageRemoved,
                    usernameReleased = profile.usernameReleased,
                    publicProfileRemoved = profile.publicProfileRemoved,
                    privateAccountRemoved = profile.privateAccountRemoved
                )
                completedSteps.add(AccountDeletionStep.CLEANUP_PROFILES_AND_IDENTITY)
            }

            // Step 8: Local preferences, caches, active notifications, pending WorkManager work
            if (AccountDeletionStep.CLEANUP_LOCAL_DATA !in completedSteps) {
                updateProgress(AccountDeletionStep.CLEANUP_LOCAL_DATA)
                val res = dataSource.clearLocalUserData(activeUid)
                res.getOrElse { return emitFailure(AccountDeletionStep.CLEANUP_LOCAL_DATA, it) }
                accumulatedSummary = accumulatedSummary.copy(localDataCleared = true)
                completedSteps.add(AccountDeletionStep.CLEANUP_LOCAL_DATA)
            }

            // Step 9: Delete Firebase Auth account strictly LAST among remote mutations
            if (AccountDeletionStep.DELETE_AUTH_ACCOUNT !in completedSteps) {
                updateProgress(AccountDeletionStep.DELETE_AUTH_ACCOUNT)
                val res = dataSource.deleteFirebaseAuthAccount(activeUid)
                res.getOrElse { return emitFailure(AccountDeletionStep.DELETE_AUTH_ACCOUNT, it) }
                accumulatedSummary = accumulatedSummary.copy(authAccountDeleted = true)
                completedSteps.add(AccountDeletionStep.DELETE_AUTH_ACCOUNT)
            }

            // Step 10: Sign out locally and clear Credential Manager state
            updateProgress(AccountDeletionStep.SIGN_OUT)
            dataSource.signOutLocally()
            accumulatedSummary = accumulatedSummary.copy(signedOut = true)
            completedSteps.add(AccountDeletionStep.SIGN_OUT)

            val done = AccountDeletionState.Success(accumulatedSummary)
            _state.value = done
            return done
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            mutex.unlock()
        }
    }

    private fun updateProgress(step: AccountDeletionStep) {
        _state.value = AccountDeletionState.Deleting(
            currentStep = step,
            completedSteps = completedSteps.toSet()
        )
    }

    private fun emitFailure(step: AccountDeletionStep, throwable: Throwable): AccountDeletionState.Error {
        if (throwable is CancellationException) throw throwable
        val code = dataSource.classifyFailure(throwable, step)
        val err = AccountDeletionState.Error(
            message = dataSource.friendlyMessage(code, step, throwable),
            code = code,
            failedStep = step,
            completedSteps = completedSteps.toSet(),
            partialSummary = accumulatedSummary,
            canRetry = true,
            requiresRecentLogin = code == AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
        )
        _state.value = err
        return err
    }

    /**
     * Thread-safe snapshot used when UI wants to clear retry state on explicit dismissal
     * after non-destructive cancellation.
     */
    suspend fun reset() {
        mutex.withLock {
            completedSteps.clear()
            accumulatedSummary = AccountDeletionSummary()
            lockedUid = null
            _state.value = AccountDeletionState.Idle
        }
    }
}
