package com.example.common

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.repositories.UserRepository

/**
 * Lightweight, cache-first Base64 profile avatar loader backed by `Base64ImageHelper`'s LruCache.
 * Returns the cached Bitmap immediately if available, or fetches `profileImages/{uid}` once.
 */
@Composable
fun rememberRemoteProfileBitmap(
    uid: String?,
    userRepository: UserRepository
): Bitmap? {
    val cleanUid = uid?.trim().orEmpty()
    var bitmap by remember(cleanUid) {
        mutableStateOf(
            if (cleanUid.isNotBlank()) Base64ImageHelper.getCachedProfileBitmap(cleanUid) else null
        )
    }
    LaunchedEffect(cleanUid) {
        if (cleanUid.isBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = Base64ImageHelper.getCachedProfileBitmap(cleanUid)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        userRepository.getProfileImageBitmap(cleanUid, forceRefresh = false)
            .onSuccess { loaded ->
                if (loaded != null) bitmap = loaded
            }
    }
    return bitmap
}
