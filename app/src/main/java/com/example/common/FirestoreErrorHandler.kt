package com.example.common

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun handleFirestoreError(
    exception: Throwable,
    operationType: OperationType,
    path: String?
): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val currentUser = try {
        FirebaseAuth.getInstance().currentUser
    } catch (_: Exception) {
        null
    }

    val providerInfoList = currentUser?.providerData?.map { provider ->
        JSONObject().apply {
            put("providerId", provider.providerId)
            put("email", provider.email)
        }
    } ?: emptyList()

    val authInfoJson = JSONObject().apply {
        put("userId", currentUser?.uid)
        put("email", currentUser?.email)
        put("emailVerified", currentUser?.isEmailVerified)
        put("tenantId", currentUser?.tenantId)
        put("providerInfo", JSONArray(providerInfoList))
    }

    val errorInfoJson = JSONObject().apply {
        put("error", rootError.message ?: rootError.toString())
        put("operationType", operationType.value)
        put("path", path)
        put("authInfo", authInfoJson)
    }

    val jsonString = errorInfoJson.toString()
    Log.e("FirestoreError", "Firestore Error: $jsonString")
    return jsonString
}

private val EMAIL_REDACTED_REGEX = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")

fun sanitizeDiagnosticMessage(raw: String?): String {
    if (raw.isNullOrBlank()) return "none"
    return raw
        .replace(EMAIL_REDACTED_REGEX, "[redacted]")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(240)
}

fun logSafeFirestoreDiagnostic(
    tag: String = "NotifCenterDiag",
    operation: String,
    path: String,
    authUid: String?,
    queryUid: String? = null,
    phase: String? = null,
    extra: String? = null,
    throwable: Throwable
) {
    val rootFs = generateSequence(throwable) { it.cause }
        .firstOrNull { it is FirebaseFirestoreException } as? FirebaseFirestoreException
    val code = rootFs?.code?.name ?: throwable.javaClass.simpleName
    val message = sanitizeDiagnosticMessage(rootFs?.message ?: throwable.message)
    val parts = buildList {
        add("op=$operation")
        if (!phase.isNullOrBlank()) add("phase=$phase")
        add("path=$path")
        add("authUid=${authUid ?: "null"}")
        if (queryUid != null) add("queryUid=$queryUid")
        add("code=$code")
        if (!extra.isNullOrBlank()) add(extra)
        add("msg=$message")
    }
    try {
        Log.e(tag, parts.joinToString(" "))
    } catch (_: RuntimeException) {
        // Ignore unmocked android.util.Log in pure JVM unit tests.
    }
}

fun friendlyFirestoreErrorMessage(
    throwable: Throwable,
    fallback: String,
    operationLabel: String? = null
): String {
    val rootError = generateSequence(throwable) { it.cause }
        .firstOrNull { it is FirebaseFirestoreException } as? FirebaseFirestoreException
    return when (rootError?.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED ->
            if (!operationLabel.isNullOrBlank()) {
                "Permission denied while attempting to $operationLabel. Please try again or sign in again."
            } else {
                "Permission denied while completing this request. Please try again or sign in again."
            }
        FirebaseFirestoreException.Code.FAILED_PRECONDITION ->
            if (!operationLabel.isNullOrBlank()) {
                "Unable to $operationLabel right now because a required query condition is unavailable. Please try again shortly."
            } else {
                "A required Firestore index or query condition is unavailable right now. Please try again shortly."
            }
        FirebaseFirestoreException.Code.UNAVAILABLE ->
            "Can't reach AirMate right now. Check your internet connection and try again."
        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
            "Request timed out. Check your internet connection and try again."
        else -> throwable.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
    }
}
