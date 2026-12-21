package com.example.onboarding

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object AvatarStorageHelper {
    private const val MAX_DIMENSION_PX = 512
    private const val JPEG_QUALITY = 85

    suspend fun savePickedAvatar(context: Context, userId: String, sourceUri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val avatarsDir = File(context.filesDir, "avatars").apply { mkdirs() }
                val destFile = File(avatarsDir, "avatar_${userId}.jpg")

                val decoded = context.contentResolver.openInputStream(sourceUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                } ?: error("Could not read selected image.")

                val scaled = scaleDownIfNeeded(decoded, MAX_DIMENSION_PX)
                FileOutputStream(destFile).use { out ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                }
                if (scaled !== decoded) {
                    scaled.recycle()
                }
                decoded.recycle()

                Uri.fromFile(destFile).toString()
            }
        }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDim && height <= maxDim) return bitmap
        val ratio = width.toFloat() / height.toFloat()
        val (targetW, targetH) = if (width >= height) {
            maxDim to (maxDim / ratio).toInt().coerceAtLeast(1)
        } else {
            (maxDim * ratio).toInt().coerceAtLeast(1) to maxDim
        }
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}
