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

fun friendlyFirestoreErrorMessage(
    throwable: Throwable,
    fallback: String
): String {
    val rootError = generateSequence(throwable) { it.cause }
        .firstOrNull { it is FirebaseFirestoreException } as? FirebaseFirestoreException
    return when (rootError?.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED ->
            "Firestore permissions aren't published yet. Publish the updated firestore.rules in Firebase Console (project-life-1066c) and try again."
        FirebaseFirestoreException.Code.FAILED_PRECONDITION ->
            "A required Firestore index or query condition is missing in Firebase Console (project-life-1066c). Please try again shortly."
        FirebaseFirestoreException.Code.UNAVAILABLE ->
            "Can't reach AirMate right now. Check your internet connection and try again."
        else -> throwable.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback
    }
}
