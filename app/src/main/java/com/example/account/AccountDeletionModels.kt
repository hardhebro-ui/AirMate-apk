package com.example.account

import androidx.compose.runtime.Immutable

/**
 * Deterministic, retryable stages of AirMate's account deletion workflow.
 * Firebase Auth is deleted strictly AFTER all required Firestore and local cleanups succeed.
 */
enum class AccountDeletionStep(val label: String, val order: Int) {
    REAUTHENTICATE("Verifying your identity", 1),
    REMOVE_FCM_TOKENS("Disabling push notifications", 2),
    CLEANUP_PRIVATE_SUBCOLLECTIONS("Removing saved items, blocks, and preferences", 3),
    CLEANUP_NOTIFICATIONS("Removing your notifications", 4),
    CLEANUP_CONTENT_AND_EVENTS("Cleaning up posts, activities, and events", 5),
    CLEANUP_MEETUPS_AND_INVITES("Updating active meetup requests and invitations", 6),
    CLEANUP_CROSS_COLLECTION("Removing comments, likes, and invitations", 7),
    CLEANUP_PROFILES_AND_IDENTITY("Removing your profile, photo, and username", 8),
    CLEANUP_LOCAL_DATA("Clearing local preferences, caches, and pending work", 9),
    DELETE_AUTH_ACCOUNT("Deleting your sign-in account", 10),
    SIGN_OUT("Signing out securely", 11);

    companion object {
        val totalCount: Int = entries.size
    }
}

@Immutable
data class AccountDeletionSummary(
    val fcmTokensRemoved: Int = 0,
    val blockedUsersRemoved: Int = 0,
    val bookmarksRemoved: Int = 0,
    val notificationPreferencesRemoved: Boolean = false,
    val notificationsRemoved: Int = 0,
    val postsRemoved: Int = 0,
    val activitiesRemoved: Int = 0,
    val eventsDeleted: Int = 0,
    val eventsCancelledAndAnonymized: Int = 0,
    val eventMemoriesRemoved: Int = 0,
    val hostInvitationsRemoved: Int = 0,
    val pendingMeetingsDeleted: Int = 0,
    val meetingsUpdated: Int = 0,
    val inviteeInvitationsRemoved: Int = 0,
    val eventCommentsRemoved: Int = 0,
    val postLikesRemoved: Int = 0,
    val skippedCrossCollectionDueToDeployment: Boolean = false,
    val availabilityRemoved: Boolean = false,
    val profileImageRemoved: Boolean = false,
    val usernameReleased: Boolean = false,
    val publicProfileRemoved: Boolean = false,
    val privateAccountRemoved: Boolean = false,
    val localDataCleared: Boolean = false,
    val authAccountDeleted: Boolean = false,
    val signedOut: Boolean = false,
    val skippedPreferencesDueToRules: Boolean = false
)

enum class AccountDeletionErrorCode {
    ALREADY_IN_PROGRESS,
    NOT_SIGNED_IN,
    RECENT_LOGIN_REQUIRED,
    INVALID_CREDENTIALS,
    USER_MISMATCH,
    CANCELLED,
    NETWORK_ERROR,
    PERMISSION_DENIED,
    PARTIAL_CLEANUP_FAILED,
    AUTH_DELETE_FAILED,
    UNKNOWN
}

sealed interface AccountDeletionState {
    data object Idle : AccountDeletionState
    data object Reauthenticating : AccountDeletionState
    data class Deleting(
        val currentStep: AccountDeletionStep,
        val completedSteps: Set<AccountDeletionStep>
    ) : AccountDeletionState
    data class Success(val summary: AccountDeletionSummary) : AccountDeletionState
    data class Error(
        val message: String,
        val code: AccountDeletionErrorCode,
        val failedStep: AccountDeletionStep,
        val completedSteps: Set<AccountDeletionStep>,
        val partialSummary: AccountDeletionSummary,
        val canRetry: Boolean = true,
        val requiresRecentLogin: Boolean = false
    ) : AccountDeletionState
}

/**
 * Result wrapper for Auth/Firestore cleanup steps inside AccountDeletionCoordinator.
 * Allows deterministic unit testing without live Firebase network calls.
 */
sealed interface DeletionReauthOutcome {
    data object Success : DeletionReauthOutcome
    data object Cancelled : DeletionReauthOutcome
    data class Failure(
        val message: String,
        val code: AccountDeletionErrorCode
    ) : DeletionReauthOutcome
}

data class SubcollectionCleanupResult(
    val blockedUsersRemoved: Int,
    val bookmarksRemoved: Int,
    val notificationPreferencesRemoved: Boolean,
    val skippedPreferencesDueToRules: Boolean = false
)

data class ContentCleanupResult(
    val postsRemoved: Int,
    val activitiesRemoved: Int,
    val eventsDeleted: Int,
    val eventsCancelledAndAnonymized: Int,
    val eventMemoriesRemoved: Int
)

data class MeetupsCleanupResult(
    val hostInvitationsRemoved: Int,
    val pendingMeetingsDeleted: Int,
    val meetingsUpdated: Int
)

data class ProfileCleanupResult(
    val availabilityRemoved: Boolean,
    val profileImageRemoved: Boolean,
    val usernameReleased: Boolean,
    val publicProfileRemoved: Boolean,
    val privateAccountRemoved: Boolean
)

data class CrossCollectionCleanupResult(
    val inviteeInvitationsRemoved: Int = 0,
    val eventCommentsRemoved: Int = 0,
    val postLikesRemoved: Int = 0,
    val skippedBecauseNotDeployed: Boolean = false
)

/**
 * Minimal abstraction used by AccountDeletionCoordinator so the full deletion lifecycle,
 * idempotency, partial-failure recovery, and Auth gating can be unit-tested on JVM.
 */
interface AccountDeletionDataSource {
    fun currentUserId(): String?

    suspend fun removeAllFcmTokens(uid: String): Result<Int>
    suspend fun cleanupPrivateSubcollections(uid: String): Result<SubcollectionCleanupResult>
    suspend fun deleteUserNotifications(uid: String): Result<Int>
    suspend fun cleanupUserContentAndEvents(uid: String): Result<ContentCleanupResult>
    suspend fun cleanupMeetupsAndHostInvitations(uid: String): Result<MeetupsCleanupResult>
    suspend fun cleanupCrossCollectionReferences(uid: String): Result<CrossCollectionCleanupResult> =
        Result.success(CrossCollectionCleanupResult(skippedBecauseNotDeployed = true))
    suspend fun cleanupProfilesAndIdentity(uid: String): Result<ProfileCleanupResult>
    suspend fun clearLocalUserData(uid: String): Result<Unit>
    suspend fun deleteFirebaseAuthAccount(uid: String): Result<Unit>
    suspend fun signOutLocally(): Result<Unit>

    fun classifyFailure(throwable: Throwable, step: AccountDeletionStep): AccountDeletionErrorCode
    fun friendlyMessage(code: AccountDeletionErrorCode, step: AccountDeletionStep, throwable: Throwable): String
}
