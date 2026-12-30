package com.example.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * Coordinates AirMate's 7-day account deletion request flow from Settings.
 * Mutex-guarded and idempotent — never deletes Firestore data or Firebase Auth directly on-device.
 */
class AccountDeletionGraceCoordinator(
    private val gateway: AccountDeletionGateway
) {
    private val mutex = Mutex()
    private val _requestState = MutableStateFlow<GraceDeletionRequestState>(GraceDeletionRequestState.Idle)
    val requestState: StateFlow<GraceDeletionRequestState> = _requestState.asStateFlow()

    fun resetIfIdle() {
        val cur = _requestState.value
        if (cur is GraceDeletionRequestState.Idle || cur is GraceDeletionRequestState.Error) {
            _requestState.value = GraceDeletionRequestState.Idle
        }
    }

    fun markReauthenticating() {
        if (!mutex.isLocked) {
            _requestState.value = GraceDeletionRequestState.Reauthenticating
        }
    }

    fun recordReauthCancelled() {
        _requestState.value = GraceDeletionRequestState.Error(
            type = GraceErrorType.CANCELLED,
            message = "Verification was cancelled. No deletion request was submitted.",
            canRetry = true,
            requiresRecentLogin = false
        )
    }

    fun recordReauthFailure(outcome: DeletionReauthOutcome.Failure) {
        val mapped = when (outcome.code) {
            AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED -> GraceErrorType.RECENT_LOGIN_REQUIRED
            AccountDeletionErrorCode.USER_MISMATCH -> GraceErrorType.USER_MISMATCH
            AccountDeletionErrorCode.NETWORK_ERROR -> GraceErrorType.NETWORK_ERROR
            else -> GraceErrorType.VALIDATION
        }
        _requestState.value = GraceDeletionRequestState.Error(
            type = mapped,
            message = outcome.message,
            canRetry = outcome.code != AccountDeletionErrorCode.USER_MISMATCH,
            requiresRecentLogin = outcome.code == AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
        )
    }

    suspend fun submitDeletionRequest(expectedUid: String): GraceDeletionRequestState {
        if (!mutex.tryLock()) {
            return _requestState.value
        }
        try {
            val activeUid = gateway.currentUserId()
            if (activeUid.isNullOrBlank() || expectedUid.isBlank()) {
                val err = GraceDeletionRequestState.Error(
                    type = GraceErrorType.UNAUTHORIZED,
                    message = "You must be signed in to request account deletion.",
                    canRetry = false,
                    requiresRecentLogin = true
                )
                _requestState.value = err
                return err
            }
            if (activeUid != expectedUid) {
                val err = GraceDeletionRequestState.Error(
                    type = GraceErrorType.USER_MISMATCH,
                    message = "Signed-in account changed. Please verify your identity again.",
                    canRetry = false,
                    requiresRecentLogin = true
                )
                _requestState.value = err
                return err
            }

            _requestState.value = GraceDeletionRequestState.Submitting
            return when (val result = gateway.requestDeletion()) {
                is GraceApiResult.Success -> {
                    val done = GraceDeletionRequestState.Scheduled(result.value)
                    _requestState.value = done
                    done
                }
                is GraceApiResult.Failure -> {
                    val err = GraceDeletionRequestState.Error(
                        type = result.type,
                        message = result.message,
                        canRetry = result.retryable || result.type == GraceErrorType.RECENT_LOGIN_REQUIRED,
                        requiresRecentLogin = result.type == GraceErrorType.RECENT_LOGIN_REQUIRED
                    )
                    _requestState.value = err
                    err
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            mutex.unlock()
        }
    }
}
