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
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential.Companion.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.Firebase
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

private fun getSigningCertSha1(context: Context): String {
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
        val digest = MessageDigest.getInstance("SHA-1").digest(certBytes)
        digest.joinToString(":") { "%02X".format(it) }
    } catch (_: Exception) {
        "unavailable"
    }
}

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
    fallbackDetail: String? = null
): String {
    val primaryMsg = sanitizeAuthMessage(primaryError.message)
    val suffix = if (fallbackDetail.isNullOrBlank()) {
        "$primaryMsg (${primaryError.type})"
    } else {
        "$primaryMsg / fallback: $fallbackDetail (${primaryError.type})"
    }
    return "Google Play Services aborted sign-in (not an intentional cancel). " +
        "For a new Google account, check that the OAuth consent screen is Published " +
        "(or add this account as a Test user), verify this APK's SHA-1/SHA-256 is registered " +
        "in Firebase, and ensure the Google account is verified on this device. [$suffix]"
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
    onAuthCancelled: () -> Unit = {}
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
    val signInOption = GetSignInWithGoogleOption.Builder(serverClientId = clientId).build()
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(signInOption)
        .build()

    scope.launch {
        try {
            Log.i(
                AUTH_LOG_TAG,
                "stage=manual_signin event=cm_request_started flow=sign_in_with_google pkg=${activity.packageName} certSha1=$certSha1 clientIdLen=${clientId.length}"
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
                "stage=manual_signin event=cm_cancelled flow=sign_in_with_google pkg=${activity.packageName} certSha1=$certSha1 type=${e.type} msg=$safeMsg"
            )
            if (isLikelyAccountReauthFailure(e)) {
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
                    onAuthError(friendlyReauthErrorMessage(e, "$fbMsg (${fbCancel.type})"))
                } catch (fbCoroutineCancel: CancellationException) {
                    Log.w(AUTH_LOG_TAG, "stage=manual_signin_fallback event=coroutine_cancelled")
                    throw fbCoroutineCancel
                } catch (fbErr: GetCredentialException) {
                    val fbMsg = sanitizeAuthMessage(fbErr.message)
                    Log.e(
                        AUTH_LOG_TAG,
                        "stage=manual_signin_fallback event=cm_failed class=${fbErr.javaClass.simpleName} type=${fbErr.type} msg=$fbMsg"
                    )
                    onAuthError(friendlyReauthErrorMessage(e, "$fbMsg (${fbErr.type})"))
                } catch (fbErr: Exception) {
                    val fbMsg = sanitizeAuthMessage(fbErr.message)
                    Log.e(
                        AUTH_LOG_TAG,
                        "stage=manual_signin_fallback outcome=failed class=${fbErr.javaClass.simpleName} msg=$fbMsg"
                    )
                    onAuthError(friendlyReauthErrorMessage(e, "${fbErr.javaClass.simpleName}: $fbMsg"))
                }
            } else if (isLikelyConfigOrSystemCancel(e)) {
                onAuthError("Google Sign-In could not finish: $safeMsg (${e.type})")
            } else {
                onAuthCancelled()
            }
        } catch (e: GetCredentialException) {
            Log.e(
                AUTH_LOG_TAG,
                "stage=manual_signin event=cm_failed pkg=${activity.packageName} certSha1=$certSha1 class=${e.javaClass.simpleName} type=${e.type} msg=${sanitizeAuthMessage(e.message)}"
            )
            onAuthError(friendlyCredentialExceptionMessage(e))
        } catch (e: CancellationException) {
            Log.w(AUTH_LOG_TAG, "stage=manual_signin event=coroutine_cancelled")
            throw e
        } catch (e: Exception) {
            Log.e(
                AUTH_LOG_TAG,
                "stage=manual_signin outcome=failed class=${e.javaClass.simpleName} msg=${sanitizeAuthMessage(e.message)}"
            )
            onAuthError(
                "${sanitizeAuthMessage(e.localizedMessage).takeUnless { it == "none" } ?: "Sign in failed. Please try again."} (${e.javaClass.simpleName})"
            )
        }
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
