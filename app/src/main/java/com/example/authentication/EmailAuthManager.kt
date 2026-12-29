package com.example.authentication

import android.util.Log
import com.example.account.AccountDeletionErrorCode
import com.example.account.DeletionReauthOutcome
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthRecentLoginRequiredException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

sealed interface EmailAuthResult {
    data class Success(val verificationEmailSent: Boolean = false) : EmailAuthResult
    data class AccountCollision(val message: String) : EmailAuthResult
    data class Error(val message: String) : EmailAuthResult
}

data class ConnectedAuthProviders(
    val hasGoogle: Boolean,
    val hasPassword: Boolean
) {
    fun labels(): List<String> = buildList {
        if (hasGoogle) add("Google")
        if (hasPassword) add("Email & Password")
    }
}

object EmailAuthManager {

    fun connectedProviders(user: FirebaseUser?): ConnectedAuthProviders {
        val ids = user?.providerData?.map { it.providerId }?.toSet().orEmpty()
        return ConnectedAuthProviders(
            hasGoogle = GoogleAuthProvider.PROVIDER_ID in ids,
            hasPassword = EmailAuthProvider.PROVIDER_ID in ids
        )
    }

    suspend fun signInWithEmail(emailRaw: String, password: String): EmailAuthResult {
        val email = AuthValidation.normalizeEmail(emailRaw)
        return try {
            Log.i(AUTH_LOG_TAG, "stage=email_signin event=started")
            Firebase.auth.signInWithEmailAndPassword(email, password).await()
            Log.i(
                AUTH_LOG_TAG,
                "stage=email_signin event=success hasCurrentUser=${Firebase.auth.currentUser != null}"
            )
            EmailAuthResult.Success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                AUTH_LOG_TAG,
                "stage=email_signin event=failure class=${e.javaClass.simpleName} code=${(e as? FirebaseAuthException)?.errorCode ?: "none"}"
            )
            EmailAuthResult.Error(friendlyEmailAuthError(e, isSignUp = false))
        }
    }

    suspend fun registerWithEmail(
        displayNameRaw: String,
        emailRaw: String,
        password: String
    ): EmailAuthResult {
        val displayName = displayNameRaw.trim().take(AuthValidation.MAX_DISPLAY_NAME_LENGTH)
        val email = AuthValidation.normalizeEmail(emailRaw)
        return try {
            Log.i(AUTH_LOG_TAG, "stage=email_register event=started")
            val result = Firebase.auth.createUserWithEmailAndPassword(email, password).await()
            val user = result.user
            if (user != null) {
                try {
                    val profileReq = UserProfileChangeRequest.Builder()
                        .setDisplayName(displayName)
                        .build()
                    user.updateProfile(profileReq).await()
                } catch (_: Exception) {
                    // Display name is also written during onboarding profile setup.
                }
                val verificationSent = try {
                    user.sendEmailVerification().await()
                    true
                } catch (_: Exception) {
                    false
                }
                Log.i(AUTH_LOG_TAG, "stage=email_register event=success verificationSent=$verificationSent")
                EmailAuthResult.Success(verificationEmailSent = verificationSent)
            } else {
                EmailAuthResult.Success()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthUserCollisionException) {
            Log.w(AUTH_LOG_TAG, "stage=email_register event=collision")
            EmailAuthResult.AccountCollision(
                "An account already exists with this email. Sign in with Continue with Google or your existing password."
            )
        } catch (e: Exception) {
            Log.w(
                AUTH_LOG_TAG,
                "stage=email_register event=failure class=${e.javaClass.simpleName} code=${(e as? FirebaseAuthException)?.errorCode ?: "none"}"
            )
            EmailAuthResult.Error(friendlyEmailAuthError(e, isSignUp = true))
        }
    }

    suspend fun sendPasswordReset(emailRaw: String): Result<Unit> {
        val email = AuthValidation.normalizeEmail(emailRaw)
        return try {
            Log.i(AUTH_LOG_TAG, "stage=password_reset event=started")
            Firebase.auth.sendPasswordResetEmail(email).await()
            Log.i(AUTH_LOG_TAG, "stage=password_reset event=success")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthInvalidUserException) {
            // Avoid leaking whether an email exists in AirMate.
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(
                AUTH_LOG_TAG,
                "stage=password_reset event=failure class=${e.javaClass.simpleName} code=${(e as? FirebaseAuthException)?.errorCode ?: "none"}"
            )
            Result.failure(IllegalStateException(friendlyEmailAuthError(e, isSignUp = false)))
        }
    }

    suspend fun sendEmailVerification(): Result<Unit> {
        val user = Firebase.auth.currentUser
            ?: return Result.failure(IllegalStateException("You must be signed in first."))
        return try {
            user.sendEmailVerification().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(friendlyEmailAuthError(e, isSignUp = false)))
        }
    }

    suspend fun refreshCurrentUser(): Result<FirebaseUser?> {
        val user = Firebase.auth.currentUser ?: return Result.success(null)
        return try {
            user.reload().await()
            Result.success(Firebase.auth.currentUser)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(IllegalStateException(friendlyEmailAuthError(e, isSignUp = false)))
        }
    }

    /**
     * Changes the password for an Email/Password user after reauthenticating with their current password.
     */
    suspend fun changePassword(currentPassword: String, newPassword: String): Result<Unit> {
        val user = Firebase.auth.currentUser
            ?: return Result.failure(IllegalStateException("You must be signed in to change your password."))
        val email = user.email
            ?: return Result.failure(IllegalStateException("No email address is attached to this account."))
        if (!connectedProviders(user).hasPassword) {
            return Result.failure(
                IllegalStateException("This account uses Google Sign-In. Add an email & password first.")
            )
        }
        return try {
            val credential = EmailAuthProvider.getCredential(email, currentPassword)
            user.reauthenticate(credential).await()
            user.updatePassword(newPassword).await()
            Log.i(AUTH_LOG_TAG, "stage=change_password event=success")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(
                AUTH_LOG_TAG,
                "stage=change_password event=failure class=${e.javaClass.simpleName} code=${(e as? FirebaseAuthException)?.errorCode ?: "none"}"
            )
            Result.failure(IllegalStateException(friendlyEmailAuthError(e, isSignUp = false)))
        }
    }

    /**
     * Explicitly links an Email/Password credential to the currently authenticated user
     * (for example, a Google Sign-In user adding password login for the same UID).
     */
    suspend fun linkPasswordToCurrentAccount(newPassword: String): Result<Unit> {
        val user = Firebase.auth.currentUser
            ?: return Result.failure(IllegalStateException("You must be signed in first."))
        val email = user.email
            ?: return Result.failure(IllegalStateException("No email address is attached to this account."))
        if (connectedProviders(user).hasPassword) {
            return Result.failure(IllegalStateException("Email & Password is already enabled on this account."))
        }
        return try {
            val credential = EmailAuthProvider.getCredential(email, newPassword)
            user.linkWithCredential(credential).await()
            Log.i(AUTH_LOG_TAG, "stage=link_password event=success")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseAuthRecentLoginRequiredException) {
            Result.failure(
                IllegalStateException("For your security, sign out and sign back in with Google before adding a password.")
            )
        } catch (e: FirebaseAuthUserCollisionException) {
            Result.failure(
                IllegalStateException("That email is already linked to another login method.")
            )
        } catch (e: Exception) {
            Log.w(
                AUTH_LOG_TAG,
                "stage=link_password event=failure class=${e.javaClass.simpleName} code=${(e as? FirebaseAuthException)?.errorCode ?: "none"}"
            )
            Result.failure(IllegalStateException(friendlyEmailAuthError(e, isSignUp = true)))
        }
    }

    /**
     * Reauthenticates the currently signed-in Email/Password user prior to sensitive actions
     * such as permanent account deletion. Never logs passwords or credentials.
     */
    suspend fun reauthenticateWithPassword(password: String): DeletionReauthOutcome {
        val user = Firebase.auth.currentUser
            ?: return DeletionReauthOutcome.Failure(
                message = "You must be signed in to verify your identity.",
                code = AccountDeletionErrorCode.NOT_SIGNED_IN
            )
        val email = user.email
            ?: return DeletionReauthOutcome.Failure(
                message = "No email address is attached to this account.",
                code = AccountDeletionErrorCode.INVALID_CREDENTIALS
            )
        if (!connectedProviders(user).hasPassword) {
            return DeletionReauthOutcome.Failure(
                message = "This account uses Google Sign-In. Please verify with Google instead.",
                code = AccountDeletionErrorCode.INVALID_CREDENTIALS
            )
        }
        if (password.isBlank()) {
            return DeletionReauthOutcome.Failure(
                message = "Please enter your password to continue.",
                code = AccountDeletionErrorCode.INVALID_CREDENTIALS
            )
        }
        return try {
            val credential = EmailAuthProvider.getCredential(email, password)
            user.reauthenticate(credential).await()
            Log.i(AUTH_LOG_TAG, "stage=reauth_password event=success")
            DeletionReauthOutcome.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: FirebaseNetworkException) {
            Log.w(AUTH_LOG_TAG, "stage=reauth_password event=network_error")
            DeletionReauthOutcome.Failure(
                message = "Network error while verifying your password. Please reconnect and try again.",
                code = AccountDeletionErrorCode.NETWORK_ERROR
            )
        } catch (e: FirebaseAuthRecentLoginRequiredException) {
            DeletionReauthOutcome.Failure(
                message = "Your session expired. Please sign out, sign back in, and try again.",
                code = AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
            )
        } catch (e: FirebaseAuthInvalidCredentialsException) {
            Log.w(AUTH_LOG_TAG, "stage=reauth_password event=invalid_credentials")
            DeletionReauthOutcome.Failure(
                message = "Incorrect password. Please check your password and try again.",
                code = AccountDeletionErrorCode.INVALID_CREDENTIALS
            )
        } catch (e: FirebaseAuthException) {
            Log.w(AUTH_LOG_TAG, "stage=reauth_password event=failure code=${e.errorCode}")
            val code = when (e.errorCode) {
                "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL" -> AccountDeletionErrorCode.INVALID_CREDENTIALS
                "ERROR_USER_MISMATCH" -> AccountDeletionErrorCode.USER_MISMATCH
                "ERROR_NETWORK_REQUEST_FAILED" -> AccountDeletionErrorCode.NETWORK_ERROR
                "ERROR_REQUIRES_RECENT_LOGIN" -> AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
                else -> AccountDeletionErrorCode.UNKNOWN
            }
            DeletionReauthOutcome.Failure(
                message = friendlyEmailAuthError(e, isSignUp = false),
                code = code
            )
        } catch (e: Exception) {
            Log.w(AUTH_LOG_TAG, "stage=reauth_password event=failure class=${e.javaClass.simpleName}")
            DeletionReauthOutcome.Failure(
                message = friendlyEmailAuthError(e, isSignUp = false),
                code = AccountDeletionErrorCode.UNKNOWN
            )
        }
    }

    private fun friendlyEmailAuthError(e: Exception, isSignUp: Boolean): String {
        if (e is FirebaseNetworkException) {
            return "Network error. Please check your internet connection and try again."
        }
        if (e is FirebaseAuthWeakPasswordException) {
            return e.reason?.takeIf { it.isNotBlank() }
                ?: "Password is too weak. Use at least 6 characters with a mix of letters and numbers."
        }
        if (e is FirebaseAuthUserCollisionException) {
            return "An account with this email already exists. Try Continue with Google or sign in with your password."
        }
        if (e is FirebaseAuthRecentLoginRequiredException) {
            return "For security, please sign out and sign back in before updating your password."
        }
        if (e is FirebaseAuthInvalidUserException) {
            return if (e.errorCode == "ERROR_USER_DISABLED") {
                "This account has been disabled. Please contact support."
            } else {
                "Invalid email or password. Please check your details and try again."
            }
        }
        if (e is FirebaseAuthInvalidCredentialsException) {
            return if (isSignUp) {
                "Please enter a valid email address and password."
            } else {
                "Invalid email or password. Please check your details and try again."
            }
        }
        if (e is FirebaseAuthException) {
            return when (e.errorCode) {
                "ERROR_INVALID_EMAIL" -> "Please enter a valid email address."
                "ERROR_WRONG_PASSWORD", "ERROR_INVALID_CREDENTIAL", "ERROR_USER_NOT_FOUND" ->
                    "Invalid email or password. Please check your details and try again."
                "ERROR_USER_DISABLED" -> "This account has been disabled."
                "ERROR_TOO_MANY_REQUESTS" ->
                    "Too many attempts right now. Please wait a moment and try again."
                "ERROR_NETWORK_REQUEST_FAILED" ->
                    "Network error. Please check your internet connection and try again."
                "ERROR_OPERATION_NOT_ALLOWED" ->
                    "Email/Password sign-in is not enabled right now."
                "ERROR_EMAIL_ALREADY_IN_USE" ->
                    "An account with this email already exists. Try Continue with Google or sign in."
                "ERROR_WEAK_PASSWORD" ->
                    "Password is too weak. Choose at least 6 characters."
                "ERROR_REQUIRES_RECENT_LOGIN" ->
                    "For security, please sign out and sign back in before making this change."
                else -> "Authentication failed. Please try again."
            }
        }
        return "Could not complete authentication. Please try again."
    }
}
