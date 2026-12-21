package com.example.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Processed JPEG Base64 image ready for storage in dedicated Firestore media collections
 * (`profileImages/{uid}` or `eventBanners/{eventId}`).
 */
data class EncodedImage(
    val imageBase64: String,
    val mimeType: String,
    val byteSize: Int,
    val width: Int,
    val height: Int
)

/**
 * Build 03B strict free-quota Base64 image processing and caching helper.
 *
 * Allowed image types ONLY:
 * - Profile pictures: max 512x512 px, max 150 KB binary (<= 204,800 Base64 chars)
 * - Event banners: max 1200x600 px, max 300 KB binary (<= 409,600 Base64 chars)
 *
 * Re-encoding through BitmapFactory -> Bitmap.compress(JPEG) automatically strips EXIF metadata
 * and normalizes MIME type to `image/jpeg`.
 */
object Base64ImageHelper {
    const val MIME_JPEG = "image/jpeg"

    const val PROFILE_MAX_WIDTH = 512
    const val PROFILE_MAX_HEIGHT = 512
    const val PROFILE_MAX_BYTES = 150 * 1024 // 153,600 bytes
    const val PROFILE_MAX_BASE64_CHARS = 204_800 // 153,600 * 4 / 3

    const val BANNER_MAX_WIDTH = 1200
    const val BANNER_MAX_HEIGHT = 600
    const val BANNER_MAX_BYTES = 300 * 1024 // 307,200 bytes
    const val BANNER_MAX_BASE64_CHARS = 409_600 // 307,200 * 4 / 3

    private val ALLOWED_INPUT_MIME_TYPES = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp"
    )

    private val QUALITY_STEPS = intArrayOf(86, 76, 66, 56, 46, 36, 28)

    // Bounded in-memory caches prevent redundant Firestore Base64 reads across recompositions.
    private val profileBitmapCache = LruCache<String, Bitmap>(24)
    private val bannerBitmapCache = LruCache<String, Bitmap>(16)

    fun getCachedProfileBitmap(uid: String): Bitmap? =
        if (uid.isBlank()) null else profileBitmapCache.get(uid)

    fun putCachedProfileBitmap(uid: String, bitmap: Bitmap) {
        if (uid.isNotBlank() && !bitmap.isRecycled) {
            profileBitmapCache.put(uid, bitmap)
        }
    }

    fun removeCachedProfileBitmap(uid: String) {
        if (uid.isNotBlank()) profileBitmapCache.remove(uid)
    }

    fun getCachedBannerBitmap(eventId: String): Bitmap? =
        if (eventId.isBlank()) null else bannerBitmapCache.get(eventId)

    fun putCachedBannerBitmap(eventId: String, bitmap: Bitmap) {
        if (eventId.isNotBlank() && !bitmap.isRecycled) {
            bannerBitmapCache.put(eventId, bitmap)
        }
    }

    fun removeCachedBannerBitmap(eventId: String) {
        if (eventId.isNotBlank()) bannerBitmapCache.remove(eventId)
    }

    suspend fun processProfileImage(context: Context, uri: Uri): Result<EncodedImage> =
        processImage(
            context = context,
            uri = uri,
            maxWidth = PROFILE_MAX_WIDTH,
            maxHeight = PROFILE_MAX_HEIGHT,
            maxBytes = PROFILE_MAX_BYTES,
            maxBase64Chars = PROFILE_MAX_BASE64_CHARS,
            label = "profile picture"
        )

    suspend fun processEventBanner(context: Context, uri: Uri): Result<EncodedImage> =
        processImage(
            context = context,
            uri = uri,
            maxWidth = BANNER_MAX_WIDTH,
            maxHeight = BANNER_MAX_HEIGHT,
            maxBytes = BANNER_MAX_BYTES,
            maxBase64Chars = BANNER_MAX_BASE64_CHARS,
            label = "event banner"
        )

    private suspend fun processImage(
        context: Context,
        uri: Uri,
        maxWidth: Int,
        maxHeight: Int,
        maxBytes: Int,
        maxBase64Chars: Int,
        label: String
    ): Result<EncodedImage> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val detectedMime = resolver.getType(uri)?.lowercase()?.trim()
            if (detectedMime != null && detectedMime !in ALLOWED_INPUT_MIME_TYPES) {
                throw IllegalArgumentException(
                    "Unsupported image format ($detectedMime). Please pick a JPEG, PNG, or WebP photo."
                )
            }

            // Pass 1: Read bounds only to prevent OOM on large camera images.
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            } ?: throw IllegalArgumentException("Could not open the selected $label.")

            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0) {
                throw IllegalArgumentException("Selected file is not a valid image.")
            }

            val sampleSize = calculateInSampleSize(srcW, srcH, maxWidth * 2, maxHeight * 2)

            // Pass 2: Decode downsampled bitmap.
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: throw IllegalArgumentException("Could not decode the selected $label.")

            var working = scaleToFitBounds(decoded, maxWidth, maxHeight)
            if (working !== decoded) decoded.recycle()

            try {
                var encodedResult: EncodedImage? = null
                var attemptScale = 0
                while (encodedResult == null && attemptScale < 4) {
                    val out = ByteArrayOutputStream()
                    for (quality in QUALITY_STEPS) {
                        out.reset()
                        val compressedOk = working.compress(Bitmap.CompressFormat.JPEG, quality, out)
                        if (!compressedOk) {
                            throw IllegalStateException("Failed to compress $label as JPEG.")
                        }
                        val bytes = out.toByteArray()
                        if (bytes.size <= maxBytes) {
                            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                            if (b64.length <= maxBase64Chars) {
                                encodedResult = EncodedImage(
                                    imageBase64 = b64,
                                    mimeType = MIME_JPEG,
                                    byteSize = bytes.size,
                                    width = working.width,
                                    height = working.height
                                )
                                break
                            }
                        }
                    }
                    if (encodedResult == null) {
                        val nextW = (working.width * 0.8f).roundToInt().coerceAtLeast(1)
                        val nextH = (working.height * 0.8f).roundToInt().coerceAtLeast(1)
                        if (nextW < 64 || nextH < 64) break
                        val shrunk = Bitmap.createScaledBitmap(working, nextW, nextH, true)
                        if (shrunk !== working) working.recycle()
                        working = shrunk
                        attemptScale++
                    }
                }

                encodedResult ?: throw IllegalArgumentException(
                    "Could not compress this $label under ${maxBytes / 1024} KB. Please choose a simpler photo."
                )
            } finally {
                if (!working.isRecycled) working.recycle()
            }
        }
    }

    /**
     * Safely decodes a stored Base64 image string into a Bitmap while enforcing size limits.
     */
    fun decodeBase64ToBitmap(base64: String?, maxBytes: Int): Bitmap? {
        if (base64.isNullOrBlank()) return null
        val maxChars = (maxBytes * 4 / 3) + 16
        if (base64.length > maxChars) return null
        return try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            if (bytes.isEmpty() || bytes.size > maxBytes) return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    fun formatKb(byteSize: Int): String {
        val kb = (byteSize / 1024f).roundToInt().coerceAtLeast(1)
        return "$kb KB"
    }

    private fun calculateInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (srcH > reqH || srcW > reqW) {
            val halfH = srcH / 2
            val halfW = srcW / 2
            while ((halfH / inSampleSize) >= reqH && (halfW / inSampleSize) >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun scaleToFitBounds(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= maxWidth && h <= maxHeight) return bitmap
        val scaleW = w.toFloat() / maxWidth.toFloat()
        val scaleH = h.toFloat() / maxHeight.toFloat()
        val scale = max(scaleW, scaleH)
        val targetW = (w / scale).roundToInt().coerceIn(1, maxWidth)
        val targetH = (h / scale).roundToInt().coerceIn(1, maxHeight)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}
