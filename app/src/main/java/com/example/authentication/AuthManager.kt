package com.example.authentication

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.example.R
import com.example.account.AccountDeletionErrorCode
import com.example.account.DeletionReauthOutcome
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

const val AUTH_LOG_TAG = "AirMateAuth"

private val JWT_OR_LONG_TOKEN_REGEX = Regex("[A-Za-z0-9_\\-]{24,}\\.?[A-Za-z0-9_\\-]*")

private fun sanitizeAuthMessage(raw: String?): String {
    if (raw.isNullOrBlank()) return "none"
    return raw.replace(JWT_OR_LONG_TOKEN_REGEX, "[REDACTED]")
        .replace('\n', ' ')
        .trim()
        .take(200)
}

private fun getSigningCertDigest(context: Context, algorithm: String): String {
    return try {
        val pm = context.packageManager
        val pkgName = context.packageName
        val certBytes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            val sig = if (signingInfo?.hasMultipleSigners() == true) {
                signingInfo.apkContentsSigners.firstOrNull()
            } else {
                signingInfo?.signingCertificateHistory?.firstOrNull()
            }
            sig?.toByteArray()
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(pkgName, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures?.firstOrNull()?.toByteArray()
        } ?: return "unavailable"
        val digest = MessageDigest.getInstance(algorithm).digest(certBytes)
        digest.joinToString(":") { "%02X".format(it) }
    } catch (_: Exception) {
        "unavailable"
    }
}

private fun getSigningCertSha1(context: Context): String = getSigningCertDigest(context, "SHA-1")

private fun getSigningCertSha256(context: Context): String = getSigningCertDigest(context, "SHA-256")

private fun isLikelyAccountReauthFailure(e: GetCredentialCancellationException): Boolean {
    val msg = e.message?.lowercase().orEmpty()
    return msg.contains("reauth") || msg.contains("[16]") || msg.contains("16:")
}

private fun isLikelyConfigOrSystemCancel(e: GetCredentialCancellationException): Boolean {
    val msg = e.message?.lowercase().orEmpty()
    return isLikelyAccountReauthFailure(e) ||
        msg.contains("28444") ||
        msg.contains("developer") ||
        msg.contains("no credential") ||
        msg.contains("signature") ||
        msg.contains("sha") ||
        msg.contains("config") ||
        msg.contains("failed") ||
        msg.contains("blocked") ||
        msg.contains("oauth") ||
        msg.contains("not authorized") ||
        msg.contains("[10]") ||
        msg.contains("10:")
}

private fun friendlyReauthErrorMessage(
    primaryError: GetCredentialCancellationException,
    packageName: String,
    certSha1: String,
    fallbackDetail: String? = null
): String {
    val primaryMsg = sanitizeAuthMessage(primaryError.message)
    val suffix = if (fallbackDetail.isNullOrBlank()) {
        "$primaryMsg (${primaryError.type})"
    } else {
        "$primaryMsg / fallback: $fallbackDetail (${primaryError.type})"
    }
    return "Google Play Services aborted sign-in (not an intentional cancel).\n" +
        "Reason: $suffix\n" +
        "Package: $packageName\n" +
        "APK SHA-1: $certSha1\n" +
        "Verify this SHA-1 is added in Firebase (project-life-1066c) and that the OAuth consent screen is In production (or lists this account as a Test user)."
}

private fun friendlyCancellationDiagnosticMessage(
    error: GetCredentialCancellationException,
    packageName: String,
    certSha1: String
): String {
    val safeMsg = sanitizeAuthMessage(error.message)
    return "Google Sign-In did not finish before returning to the app.\n" +
        "Reason: $safeMsg (${error.type})\n" +
        "Package: $packageName\n" +
        "APK SHA-1: $certSha1\n" +
        "If you selected an account and were returned immediately, confirm this exact SHA-1 is registered in Firebase (project-life-1066c) and that the OAuth consent screen is In production or includes your email under Test users."
}

private fun friendlyFirebaseAuthMessage(e: FirebaseAuthException): String {
    val code = e.errorCode
    val detail = when (code) {
        "ERROR_OPERATION_NOT_ALLOWED" ->
            "Google Sign-In is disabled in Firebase Authentication."
        "ERROR_INVALID_CREDENTIAL" ->
            "Google credential was rejected by Firebase. Check OAuth configuration."
        "ERROR_INVALID_API_KEY" ->
            "Firebase API key configuration is invalid."
        "ERROR_APP_NOT_AUTHORIZED" ->
            "This APK is not authorized for Firebase Auth. Verify app package name and SHA fingerprints."
        "ERROR_USER_DISABLED" ->
            "This account has been disabled."
        "ERROR_NETWORK_REQUEST_FAILED" ->
            "Network error during sign-in. Check your internet connection and try again."
        else -> sanitizeAuthMessage(e.localizedMessage).takeUnless { it == "none" }
            ?: "Firebase authentication failed."
    }
    return "$detail ($code)"
}

private fun friendlyCredentialExceptionMessage(e: GetCredentialException): String {
    val safeMsg = sanitizeAuthMessage(e.message)
    val detail = if (safeMsg != "none") safeMsg else "Google Play Services could not complete sign-in."
    return "$detail (${e.type})"
}

tailrec fun Context?.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private sealed interface FirebaseCredOutcome {
    data object Success : FirebaseCredOutcome
    data class Error(val message: String) : FirebaseCredOutcome
}

private suspend fun exchangeGoogleCredentialWithFirebase(
    stage: String,
    cred: Credential
): FirebaseCredOutcome {
    Log.i(
        AUTH_LOG_TAG,
        "stage=$stage event=credential_returned class=${cred.javaClass.simpleName} type=${cred.type}"
    )
    if (cred !is CustomCredential || cred.type != TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        Log.e(
            AUTH_LOG_TAG,
            "stage=$stage outcome=unexpected_credential_type class=${cred.javaClass.simpleName} type=${cred.type}"
        )
        return FirebaseCredOutcome.Error("Unexpected credential type received (${cred.type}).")
    }
    val googleCred = try {
        GoogleIdTokenCredential.createFrom(cred.data)
    } catch (e: GoogleIdTokenParsingException) {
        Log.e(
            AUTH_LOG_TAG,
            "stage=$stage event=id_token_parse_failed msg=${sanitizeAuthMessage(e.message)}"
        )
        return FirebaseCredOutcome.Error("Failed to read the Google Sign-In response. Please try again.")
    }
    val token = googleCred.idToken
    val extracted = token.isNotBlank()
    Log.i(AUTH_LOG_TAG, "stage=$stage event=id_token_extracted value=$extracted")
    if (!extracted) {
        return FirebaseCredOutcome.Error("Google returned an empty ID token. Please try again.")
    }
    return try {
        Log.i(AUTH_LOG_TAG, "stage=$stage event=firebase_auth_started")
        Firebase.auth.signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
        Log.i(
            AUTH_LOG_TAG,
            "stage=$stage event=firebase_auth_success hasCurrentUser=${Firebase.auth.currentUser != null}"
        )
        FirebaseCredOutcome.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: FirebaseAuthException) {
        Log.e(
            AUTH_LOG_TAG,
            "stage=$stage event=firebase_auth_failure code=${e.errorCode} msg=${sanitizeAuthMessage(e.message)}"
        )
        FirebaseCredOutcome.Error(friendlyFirebaseAuthMessage(e))
    } catch (e: Exception) {
        Log.e(
            AUTH_LOG_TAG,
            "stage=$stage event=firebase_auth_failure class=${e.javaClass.simpleName} msg=${sanitizeAuthMessage(e.message)}"
        )
        FirebaseCredOutcome.Error(
            "${sanitizeAuthMessage(e.localizedMessage).takeUnless { it == "none" } ?: "Sign in failed. Please try again."} (${e.javaClass.simpleName})"
        )
    }
}

fun attemptAutoSignIn(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onUnauthenticated: () -> Unit,
    scope: CoroutineScope
) {
    if (Firebase.auth.currentUser != null) {
        Log.i(AUTH_LOG_TAG, "stage=auto_signin outcome=already_signed_in")
        onAuthSuccess()
        return
    }
    val activity = context.findActivity() ?: run {
        Log.w(AUTH_LOG_TAG, "stage=auto_signin outcome=skipped reason=no_activity_context")
        onUnauthenticated()
        return
    }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (e: Exception) {
        Log.e(
            AUTH_LOG_TAG,
            "stage=auto_signin outcome=failed reason=missing_default_web_client_id error=${e.javaClass.simpleName}"
        )
        onUnauthenticated()
        return
    }
    if (clientId.isBlank()) {
        Log.e(AUTH_LOG_TAG, "stage=auto_signin outcome=failed reason=blank_default_web_client_id")
        onUnauthenticated()
        return
    }
    val googleIdOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(true)
        .setServerClientId(clientId)
        .setAutoSelectEnabled(true)
        .build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(googleIdOption)
        .build()
    scope.launch {
        try {
            Log.i(
                AUTH_LOG_TAG,
                "stage=auto_signin event=cm_request_started flow=authorized_only clientIdLen=${clientId.length}"
            )
            val cred = credentialManager.getCredential(activity, request).credential
            when (exchangeGoogleCredentialWithFirebase("auto_signin", cred)) {
                FirebaseCredOutcome.Success -> onAuthSuccess()
                is FirebaseCredOutcome.Error -> onUnauthenticated()
            }
        } catch (e: CancellationException) {
            Log.i(AUTH_LOG_TAG, "stage=auto_signin event=coroutine_cancelled")
            throw e
        } catch (e: GetCredentialException) {
            Log.i(
                AUTH_LOG_TAG,
                "stage=auto_signin outcome=no_session_or_cm_error class=${e.javaClass.simpleName} type=${e.type} msg=${sanitizeAuthMessage(e.message)}"
            )
            onUnauthenticated()
        } catch (e: Exception) {
            Log.w(
                AUTH_LOG_TAG,
                "stage=auto_signin outcome=failed class=${e.javaClass.simpleName} msg=${sanitizeAuthMessage(e.message)}"
            )
            onUnauthenticated()
        }
    }
}

fun onGoogleSignInClicked(
    context: Context,
    credentialManager: CredentialManager,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    scope: CoroutineScope,
    onAuthCancelled: (String) -> Unit = {},
    useGoogleIdFlow: Boolean = false
) {
    val activity = context.findActivity() ?: run {
        Log.e(AUTH_LOG_TAG, "stage=manual_signin outcome=failed reason=no_activity_context")
        onAuthError("Unable to launch Google Sign-In without an Activity context.")
        return
    }
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (e: Exception) {
        Log.e(
            AUTH_LOG_TAG,
            "stage=manual_signin outcome=failed reason=missing_default_web_client_id error=${e.javaClass.simpleName}"
        )
        onAuthError("Google Sign-In configuration missing: default_web_client_id not found.")
        return
    }
    if (clientId.isBlank()) {
        Log.e(AUTH_LOG_TAG, "stage=manual_signin outcome=failed reason=blank_default_web_client_id")
        onAuthError("Google Sign-In configuration missing: default_web_client_id is empty.")
        return
    }

    val certSha1 = getSigningCertSha1(activity)
    val certSha256 = getSigningCertSha256(activity)
    val primaryFlowName = if (useGoogleIdFlow) "google_id_all_accounts" else "sign_in_with_google"
    val request = GetCredentialRequest.Builder().apply {
        if (useGoogleIdFlow) {
            addCredentialOption(
                GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(clientId)
                    .setAutoSelectEnabled(false)
                    .build()
            )
        } else {
            addCredentialOption(
                GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
            )
        }
    }.build()

    scope.launch {
        try {
            Log.i(
                AUTH_LOG_TAG,
                "stage=manual_signin event=cm_request_started flow=$primaryFlowName pkg=${activity.packageName} certSha1=$certSha1 certSha256=$certSha256 clientIdLen=${clientId.length}"
            )
            val cred = credentialManager.getCredential(activity, request).credential
            when (val outcome = exchangeGoogleCredentialWithFirebase("manual_signin", cred)) {
                FirebaseCredOutcome.Success -> onAuthSuccess()
                is FirebaseCredOutcome.Error -> onAuthError(outcome.message)
            }
        } catch (e: GetCredentialCancellationException) {
            val safeMsg = sanitizeAuthMessage(e.message)
            Log.w(
                AUTH_LOG_TAG,
                "stage=manual_signin event=cm_cancelled flow=$primaryFlowName pkg=${activity.packageName} certSha1=$certSha1 certSha256=$certSha256 type=${e.type} msg=$safeMsg"
            )
            if (!useGoogleIdFlow && isLikelyAccountReauthFailure(e)) {
                // On some Play Services builds, GetSignInWithGoogleOption aborts with [16] Account reauth failed
                // even for valid accounts; retry once using GetGoogleIdOption allowing new (unauthorized) accounts.
                try {
                    Log.i(
                        AUTH_LOG_TAG,
                        "stage=manual_signin event=reauth_fallback_started flow=google_id_all_accounts"
                    )
                    val fallbackOption = GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setServerClientId(clientId)
                        .setAutoSelectEnabled(false)
                        .build()
                    val fallbackRequest = GetCredentialRequest.Builder()
                        .addCredentialOption(fallbackOption)
                        .build()
                    val fallbackCred = credentialManager.getCredential(activity, fallbackRequest).credential
                    when (val outcome = exchangeGoogleCredentialWithFirebase("manual_signin_fallback", fallbackCred)) {
                        FirebaseCredOutcome.Success -> {
                            Log.i(AUTH_LOG_TAG, "stage=manual_signin event=reauth_fallback_success")
                            onAuthSuccess()
                        }
                        is FirebaseCredOutcome.Error -> onAuthError(outcome.message)
                    }
                } catch (fbCancel: GetCredentialCancellationException) {
                    val fbMsg = sanitizeAuthMessage(fbCancel.message)
                    Log.w(
                        AUTH_LOG_TAG,
                        "stage=manual_signin_fallback event=cm_cancelled type=${fbCancel.type} msg=$fbMsg"
                    )
                    onAuthError(
                        friendlyReauthErrorMessage(
                            primaryError = e,
                            packageName = activity.packageName,
                            certSha1 = certSha1,
                            fallbackDetail = "$fbMsg (${fbCancel.type})"
                        )
                    )
                } catch (fbCoroutineCancel: CancellationException) {
                    Log.w(AUTH_LOG_TAG, "stage=manual_signin_fallback event=coroutine_cancelled")
                    throw fbCoroutineCancel
                } catch (fbErr: GetCredentialException) {
                    val fbMsg = sanitizeAuthMessage(fbErr.message)
                    Log.e(
                        AUTH_LOG_TAG,
                        "stage=manual_signin_fallback event=cm_failed class=${fbErr.javaClass.simpleName} type=${fbErr.type} msg=$fbMsg"
                    )
                    onAuthError(
                        friendlyReauthErrorMessage(
                            primaryError = e,
                            packageName = activity.packageName,
                            certSha1 = certSha1,
                            fallbackDetail = "$fbMsg (${fbErr.type})"
                        )
                    )
                } catch (fbErr: Exception) {
                    val fbMsg = sanitizeAuthMessage(fbErr.message)
                    Log.e(
                        AUTH_LOG_TAG,
                        "stage=manual_signin_fallback outcome=failed class=${fbErr.javaClass.simpleName} msg=$fbMsg"
                    )
                    onAuthError(
                        friendlyReauthErrorMessage(
                            primaryError = e,
                            packageName = activity.packageName,
                            certSha1 = certSha1,
                            fallbackDetail = "${fbErr.javaClass.simpleName}: $fbMsg"
                        )
                    )
                }
            } else if (isLikelyConfigOrSystemCancel(e)) {
                onAuthError(
                    "Google Sign-In could not finish: $safeMsg (${e.type})\n" +
                        "Package: ${activity.packageName}\n" +
                        "APK SHA-1: $certSha1"
                )
            } else {
                onAuthCancelled(
                    friendlyCancellationDiagnosticMessage(
                        error = e,
                        packageName = activity.packageName,
                        certSha1 = certSha1
                    )
                )
            }
        } catch (e: GetCredentialException) {
            Log.e(
                AUTH_LOG_TAG,
                "stage=manual_signin event=cm_failed flow=$primaryFlowName pkg=${activity.packageName} certSha1=$certSha1 certSha256=$certSha256 class=${e.javaClass.simpleName} type=${e.type} msg=${sanitizeAuthMessage(e.message)}"
            )
            onAuthError(
                "${friendlyCredentialExceptionMessage(e)}\nPackage: ${activity.packageName}\nAPK SHA-1: $certSha1"
            )
        } catch (e: CancellationException) {
            Log.w(AUTH_LOG_TAG, "stage=manual_signin event=coroutine_cancelled flow=$primaryFlowName")
            throw e
        } catch (e: Exception) {
            Log.e(
                AUTH_LOG_TAG,
                "stage=manual_signin outcome=failed flow=$primaryFlowName class=${e.javaClass.simpleName} msg=${sanitizeAuthMessage(e.message)}"
            )
            onAuthError(
                "${sanitizeAuthMessage(e.localizedMessage).takeUnless { it == "none" } ?: "Sign in failed. Please try again."} (${e.javaClass.simpleName})"
            )
        }
    }
}

/**
 * Reauthenticates the currently signed-in Google user using Credential Manager.
 * Always calls [com.google.firebase.auth.FirebaseUser.reauthenticate] (never signInWithCredential)
 * so picking a different Google account fails safely with USER_MISMATCH rather than switching accounts.
 */
suspend fun reauthenticateWithGoogle(
    context: Context,
    credentialManager: CredentialManager
): DeletionReauthOutcome {
    val currentUser = Firebase.auth.currentUser
        ?: return DeletionReauthOutcome.Failure(
            message = "You must be signed in to verify your identity.",
            code = AccountDeletionErrorCode.NOT_SIGNED_IN
        )
    val activity = context.findActivity()
        ?: return DeletionReauthOutcome.Failure(
            message = "Unable to launch Google verification without an Activity context.",
            code = AccountDeletionErrorCode.UNKNOWN
        )
    val clientId = try {
        context.getString(R.string.default_web_client_id)
    } catch (_: Exception) {
        return DeletionReauthOutcome.Failure(
            message = "Google Sign-In configuration is missing on this build.",
            code = AccountDeletionErrorCode.UNKNOWN
        )
    }
    if (clientId.isBlank()) {
        return DeletionReauthOutcome.Failure(
            message = "Google Sign-In configuration is empty on this build.",
            code = AccountDeletionErrorCode.UNKNOWN
        )
    }

    val primaryRequest = GetCredentialRequest.Builder()
        .addCredentialOption(GetSignInWithGoogleOption.Builder(serverClientId = clientId).build())
        .build()

    val cred = try {
        credentialManager.getCredential(activity, primaryRequest).credential
    } catch (e: GetCredentialCancellationException) {
        if (!isLikelyAccountReauthFailure(e)) {
            Log.w(AUTH_LOG_TAG, "stage=reauth_google event=cancelled type=${e.type}")
            return DeletionReauthOutcome.Cancelled
        }
        try {
            val fallbackRequest = GetCredentialRequest.Builder()
                .addCredentialOption(
                    GetGoogleIdOption.Builder()
                        .setFilterByAuthorizedAccounts(false)
                        .setServerClientId(clientId)
                        .setAutoSelectEnabled(false)
                        .build()
                )
                .build()
            credentialManager.getCredential(activity, fallbackRequest).credential
        } catch (_: GetCredentialCancellationException) {
            return DeletionReauthOutcome.Cancelled
        } catch (fbCoroutineCancel: CancellationException) {
            throw fbCoroutineCancel
        } catch (fbErr: Exception) {
            Log.w(AUTH_LOG_TAG, "stage=reauth_google event=fallback_failed class=${fbErr.javaClass.simpleName}")
            return DeletionReauthOutcome.Failure(
                message = "Could not verify your Google account. Please check your connection and try again.",
                code = AccountDeletionErrorCode.INVALID_CREDENTIALS
            )
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: GetCredentialException) {
        Log.w(AUTH_LOG_TAG, "stage=reauth_google event=cm_failed type=${e.type}")
        return DeletionReauthOutcome.Failure(
            message = friendlyCredentialExceptionMessage(e),
            code = AccountDeletionErrorCode.INVALID_CREDENTIALS
        )
    } catch (e: Exception) {
        Log.w(AUTH_LOG_TAG, "stage=reauth_google event=failed class=${e.javaClass.simpleName}")
        return DeletionReauthOutcome.Failure(
            message = "Could not verify your Google account. Please try again.",
            code = AccountDeletionErrorCode.UNKNOWN
        )
    }

    if (cred !is CustomCredential || cred.type != TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        return DeletionReauthOutcome.Failure(
            message = "Unexpected credential returned by Google Sign-In.",
            code = AccountDeletionErrorCode.INVALID_CREDENTIALS
        )
    }
    val googleCred = try {
        GoogleIdTokenCredential.createFrom(cred.data)
    } catch (_: GoogleIdTokenParsingException) {
        return DeletionReauthOutcome.Failure(
            message = "Could not read Google verification response. Please try again.",
            code = AccountDeletionErrorCode.INVALID_CREDENTIALS
        )
    }
    if (googleCred.idToken.isBlank()) {
        return DeletionReauthOutcome.Failure(
            message = "Google returned an empty verification token. Please try again.",
            code = AccountDeletionErrorCode.INVALID_CREDENTIALS
        )
    }

    val expectedEmail = currentUser.email?.trim()?.lowercase()
    val pickedEmail = googleCred.id.trim().lowercase()
    if (!expectedEmail.isNullOrBlank() && pickedEmail.isNotBlank() && expectedEmail != pickedEmail) {
        Log.w(AUTH_LOG_TAG, "stage=reauth_google event=email_mismatch")
        return DeletionReauthOutcome.Failure(
            message = "Please choose the same Google account that is currently signed in to AirMate.",
            code = AccountDeletionErrorCode.USER_MISMATCH
        )
    }

    return try {
        currentUser.reauthenticate(GoogleAuthProvider.getCredential(googleCred.idToken, null)).await()
        Log.i(AUTH_LOG_TAG, "stage=reauth_google event=success")
        DeletionReauthOutcome.Success
    } catch (e: CancellationException) {
        throw e
    } catch (e: FirebaseNetworkException) {
        DeletionReauthOutcome.Failure(
            message = "Network error while verifying with Google. Please reconnect and try again.",
            code = AccountDeletionErrorCode.NETWORK_ERROR
        )
    } catch (e: FirebaseAuthException) {
        Log.w(AUTH_LOG_TAG, "stage=reauth_google event=firebase_failure code=${e.errorCode}")
        val code = when (e.errorCode) {
            "ERROR_USER_MISMATCH" -> AccountDeletionErrorCode.USER_MISMATCH
            "ERROR_INVALID_CREDENTIAL" -> AccountDeletionErrorCode.INVALID_CREDENTIALS
            "ERROR_NETWORK_REQUEST_FAILED" -> AccountDeletionErrorCode.NETWORK_ERROR
            "ERROR_REQUIRES_RECENT_LOGIN" -> AccountDeletionErrorCode.RECENT_LOGIN_REQUIRED
            else -> AccountDeletionErrorCode.UNKNOWN
        }
        val msg = if (code == AccountDeletionErrorCode.USER_MISMATCH) {
            "Please select the same Google account currently signed in to AirMate."
        } else {
            friendlyFirebaseAuthMessage(e)
        }
        DeletionReauthOutcome.Failure(message = msg, code = code)
    } catch (e: Exception) {
        Log.w(AUTH_LOG_TAG, "stage=reauth_google event=firebase_failure class=${e.javaClass.simpleName}")
        DeletionReauthOutcome.Failure(
            message = "Could not verify your Google account. Please try again.",
            code = AccountDeletionErrorCode.UNKNOWN
        )
    }
}

fun signOutFromSaath(
    credentialManager: CredentialManager,
    scope: CoroutineScope,
    onSignOutComplete: () -> Unit = {}
) {
    scope.launch {
        withContext(NonCancellable) {
            try {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            } catch (e: Exception) {
                Log.w(
                    AUTH_LOG_TAG,
                    "stage=sign_out event=clear_credential_failed class=${e.javaClass.simpleName} msg=${sanitizeAuthMessage(e.message)}"
                )
            } finally {
                Firebase.auth.signOut()
                Log.i(AUTH_LOG_TAG, "stage=sign_out outcome=complete")
                onSignOutComplete()
            }
        }
    }
}
