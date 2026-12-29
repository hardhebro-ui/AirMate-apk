package com.example.common

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.repositories.UserRepository

/**
 * Lightweight, cache-first Base64 profile avatar loader backed by `Base64ImageHelper`'s LruCache.
 * Returns the cached Bitmap immediately if available, or fetches `profileImages/{uid}` once.
 * Automatically updates when `Base64ImageHelper.profileCacheVersion` changes (upload/delete).
 */
@Composable
fun rememberRemoteProfileBitmap(
    uid: String?,
    userRepository: UserRepository
): Bitmap? {
    val cleanUid = uid?.trim().orEmpty()
    val cacheVersion by Base64ImageHelper.profileCacheVersion.collectAsState()
    var bitmap by remember(cleanUid) {
        mutableStateOf(
            if (cleanUid.isNotBlank()) Base64ImageHelper.getCachedProfileBitmap(cleanUid) else null
        )
    }
    LaunchedEffect(cleanUid, cacheVersion) {
        if (cleanUid.isBlank()) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = Base64ImageHelper.getCachedProfileBitmap(cleanUid)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        // Clear any stale reference if the entry was evicted/removed, then re-fetch once.
        bitmap = null
        userRepository.getProfileImageBitmap(cleanUid, forceRefresh = false)
            .onSuccess { loaded ->
                bitmap = loaded
            }
    }
    return bitmap
}
