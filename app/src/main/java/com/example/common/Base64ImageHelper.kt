package com.example.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.util.Base64
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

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
 * Pure JVM policy helpers for input MIME checks, Base64 validation (matching firestore.rules),
 * downsampling math, and size limits.
 */
object ImageProcessingPolicy {
    const val MAX_SOURCE_FILE_BYTES = 25L * 1024L * 1024L // 25 MB safety cap when copying from content:// URI
    private val BASE64_REGEX = Regex("^[A-Za-z0-9+/]+={0,2}$")

    private val ALLOWED_INPUT_MIME_TYPES = setOf(
        "image/jpeg",
        "image/jpg",
        "image/png",
        "image/webp",
        "image/heic",
        "image/heif",
        "image/heic-sequence",
        "image/heif-sequence",
        "image/avif",
        "image/bmp",
        "image/x-ms-bmp",
        "application/octet-stream"
    )

    private val REJECTED_MIME_TYPES = setOf(
        "image/svg+xml",
        "image/gif"
    )

    fun isRejectedMimeType(mime: String?): Boolean {
        val clean = mime?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return clean in REJECTED_MIME_TYPES
    }

    fun isAllowedInputMimeType(mime: String?): Boolean {
        val clean = mime?.substringBefore(';')?.trim()?.lowercase() ?: return true
        if (clean in REJECTED_MIME_TYPES) return false
        return clean in ALLOWED_INPUT_MIME_TYPES || clean.startsWith("image/")
    }

    /**
     * Power-of-two sample size that ensures neither dimension stays dramatically larger than the
     * target bounding box (prevents OOM on panoramic photos and tall screenshots).
     */
    fun calculateInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || reqW <= 0 || reqH <= 0) return 1
        var inSampleSize = 1
        val halfH = srcH / 2
        val halfW = srcW / 2
        while ((halfH / inSampleSize) >= reqH || (halfW / inSampleSize) >= reqW) {
            inSampleSize *= 2
            if (inSampleSize >= 64) break
        }
        return inSampleSize.coerceAtLeast(1)
    }

    /**
     * Computes target dimensions fitting inside [maxWidth] x [maxHeight] while preserving aspect ratio.
     */
    fun computeScaledDimensions(srcW: Int, srcH: Int, maxWidth: Int, maxHeight: Int): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return 1 to 1
        if (srcW <= maxWidth && srcH <= maxHeight) return srcW to srcH
        val scaleW = srcW.toFloat() / maxWidth.toFloat()
        val scaleH = srcH.toFloat() / maxHeight.toFloat()
        val scale = max(scaleW, scaleH)
        val targetW = (srcW / scale).roundToInt().coerceIn(1, maxWidth)
        val targetH = (srcH / scale).roundToInt().coerceIn(1, maxHeight)
        return targetW to targetH
    }

    /**
     * Mirrors `firestore.rules` (`isValidProfileImage` / `isValidBase64` / `isValidBase64Ratio`).
     */
    fun isValidEncodedBase64(
        base64: String,
        byteSize: Int,
        maxBytes: Int,
        maxBase64Chars: Int
    ): Boolean {
        if (byteSize <= 0 || byteSize > maxBytes) return false
        val len = base64.length
        if (len !in 16..maxBase64Chars) return false
        if (!BASE64_REGEX.matches(base64)) return false
        val lhsOk = byteSize.toLong() * 4L <= len.toLong() * 3L + 12L
        val rhsOk = len.toLong() * 3L <= byteSize.toLong() * 4L + 12L
        return lhsOk && rhsOk
    }

    fun isValidEncodedDimensions(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Boolean =
        width in 1..maxWidth && height in 1..maxHeight
}

/**
 * Strict free-quota Base64 image processing and caching helper.
 *
 * Allowed image types ONLY:
 * - Profile pictures: max 512x512 px, max 150 KB binary (<= 204,800 Base64 chars)
 * - Event banners: max 1200x600 px, max 300 KB binary (<= 409,600 Base64 chars)
 *
 * Key Android reliability safeguards:
 * - Reads each `content://` URI ONCE into a bounded temporary file inside `cacheDir` (always deleted
 *   in `finally`) so ephemeral Photo Picker and Google Photos cloud URIs never fail on a second open.
 * - Uses `ImageDecoder` (API 28+, software allocator) for HEIC/HEIF/AVIF/10-bit JPEG and automatic
 *   EXIF orientation, with `BitmapFactory` + seekable `ExifInterface(file)` fallback on API < 28 or
 *   when `ImageDecoder` fails.
 * - Flattens PNG/WebP transparency onto white before JPEG encoding and strips EXIF/GPS metadata.
 * - Emits [profileCacheVersion] updates whenever cached profile bitmaps change or are invalidated.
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

    private val QUALITY_STEPS = intArrayOf(88, 78, 68, 58, 48, 38, 28, 20)
    private const val STREAM_BUFFER_SIZE = 16 * 1024

    // Bounded in-memory caches prevent redundant Firestore Base64 reads across recompositions.
    private val profileBitmapCache = LruCache<String, Bitmap>(32)
    private val bannerBitmapCache = LruCache<String, Bitmap>(16)

    // Reactive invalidation signal observed by rememberRemoteProfileBitmap across screens.
    private val _profileCacheVersion = MutableStateFlow(0L)
    val profileCacheVersion: StateFlow<Long> = _profileCacheVersion.asStateFlow()

    fun getCachedProfileBitmap(uid: String): Bitmap? =
        if (uid.isBlank()) null else profileBitmapCache.get(uid)?.takeIf { !it.isRecycled }

    fun putCachedProfileBitmap(uid: String, bitmap: Bitmap) {
        if (uid.isNotBlank() && !bitmap.isRecycled) {
            profileBitmapCache.put(uid, bitmap)
            _profileCacheVersion.update { it + 1L }
        }
    }

    fun removeCachedProfileBitmap(uid: String) {
        if (uid.isNotBlank()) {
            profileBitmapCache.remove(uid)
            _profileCacheVersion.update { it + 1L }
        }
    }

    fun getCachedBannerBitmap(eventId: String): Bitmap? =
        if (eventId.isBlank()) null else bannerBitmapCache.get(eventId)?.takeIf { !it.isRecycled }

    fun putCachedBannerBitmap(eventId: String, bitmap: Bitmap) {
        if (eventId.isNotBlank() && !bitmap.isRecycled) {
            bannerBitmapCache.put(eventId, bitmap)
        }
    }

    fun removeCachedBannerBitmap(eventId: String) {
        if (eventId.isNotBlank()) bannerBitmapCache.remove(eventId)
    }

    fun clearAllCaches() {
        profileBitmapCache.evictAll()
        bannerBitmapCache.evictAll()
        _profileCacheVersion.update { it + 1L }
    }

    suspend fun processProfileImage(context: Context, uri: Uri): Result<EncodedImage> =
        processImage(
            context = context.applicationContext,
            uri = uri,
            maxWidth = PROFILE_MAX_WIDTH,
            maxHeight = PROFILE_MAX_HEIGHT,
            maxBytes = PROFILE_MAX_BYTES,
            maxBase64Chars = PROFILE_MAX_BASE64_CHARS,
            label = "profile picture"
        )

    suspend fun processEventBanner(context: Context, uri: Uri): Result<EncodedImage> =
        processImage(
            context = context.applicationContext,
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
        var tempFile: File? = null
        try {
            val resolver = context.contentResolver
            val detectedMime = try {
                resolver.getType(uri)?.substringBefore(';')?.lowercase()?.trim()
            } catch (_: SecurityException) {
                throw IllegalArgumentException(
                    "Permission denied while accessing the selected $label. Please choose a photo again."
                )
            }
            if (ImageProcessingPolicy.isRejectedMimeType(detectedMime)) {
                throw IllegalArgumentException(
                    "Animated GIF and SVG files aren't supported. Please pick a JPEG, PNG, or WebP photo."
                )
            }
            if (!ImageProcessingPolicy.isAllowedInputMimeType(detectedMime)) {
                throw IllegalArgumentException(
                    "Unsupported file type ($detectedMime). Please pick a JPEG, PNG, or WebP photo."
                )
            }

            // Copy the URI stream ONCE into a bounded cache file so ephemeral Photo Picker /
            // Google Photos cloud URIs are never re-opened multiple times and EXIF stays seekable.
            tempFile = copyUriToTempFile(context, uri, label)

            // Decode bitmap (ImageDecoder on API 28+ handles HEIC/HEIF/AVIF & EXIF automatically;
            // BitmapFactory + ExifInterface(file) fallback handles API 24-27 and tricky encodings).
            val decoded = decodeFromFileSafely(tempFile, maxWidth, maxHeight, label)
            val bounded = scaleToFitBounds(decoded, maxWidth, maxHeight)
            if (bounded !== decoded && !decoded.isRecycled) decoded.recycle()

            val encoded = encodeBitmapToBoundedJpeg(
                initialBitmap = bounded,
                maxBytes = maxBytes,
                maxBase64Chars = maxBase64Chars,
                label = label
            )
            Result.success(encoded)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            tempFile?.let { runCatching { it.delete() } }
        }
    }

    private fun copyUriToTempFile(context: Context, uri: Uri, label: String): File {
        val dir = context.cacheDir ?: throw IOException("Unable to access temporary storage on this device.")
        val tempFile = File.createTempFile("airmate_img_", ".tmp", dir)
        try {
            val input = try {
                context.contentResolver.openInputStream(uri)
            } catch (_: FileNotFoundException) {
                throw IllegalArgumentException("Selected $label could not be found. Please pick another photo.")
            } catch (_: SecurityException) {
                throw IllegalArgumentException("Unable to access the selected $label. Please pick it again.")
            } ?: throw IllegalArgumentException("Could not open the selected $label. Please pick another photo.")

            input.use { stream ->
                tempFile.outputStream().use { out ->
                    val buffer = ByteArray(STREAM_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > ImageProcessingPolicy.MAX_SOURCE_FILE_BYTES) {
                            throw IllegalArgumentException(
                                "This $label is too large (over 25 MB). Please pick a smaller photo."
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                    if (total == 0L) {
                        throw IllegalArgumentException("Selected $label is empty or could not be downloaded.")
                    }
                }
            }
            return tempFile
        } catch (e: Throwable) {
            runCatching { tempFile.delete() }
            if (e is CancellationException || e is IllegalArgumentException) throw e
            throw IllegalArgumentException(
                "Could not read the selected $label. If it's stored in Google Photos, check your connection and try again."
            )
        }
    }

    private fun decodeFromFileSafely(
        file: File,
        maxWidth: Int,
        maxHeight: Int,
        label: String
    ): Bitmap {
        // Primary path on Android 9+: ImageDecoder handles HEIC/HEIF/WebP/10-bit JPEG + EXIF orientation.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val imageDecoderBitmap = tryDecodeWithImageDecoder(file, maxWidth, maxHeight)
            if (imageDecoderBitmap != null) return imageDecoderBitmap
        }
        // Fallback path (API 24-27 or ImageDecoder failure): BitmapFactory + seekable ExifInterface.
        return decodeWithBitmapFactory(file, maxWidth, maxHeight, label)
    }

    private fun tryDecodeWithImageDecoder(
        file: File,
        maxWidth: Int,
        maxHeight: Int
    ): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            val source = ImageDecoder.createSource(file)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                val size = info.size
                if (size.width > 0 && size.height > 0) {
                    val (targetW, targetH) = ImageProcessingPolicy.computeScaledDimensions(
                        srcW = size.width,
                        srcH = size.height,
                        maxWidth = maxWidth * 2,
                        maxHeight = maxHeight * 2
                    )
                    decoder.setTargetSize(targetW, targetH)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun decodeWithBitmapFactory(
        file: File,
        maxWidth: Int,
        maxHeight: Int,
        label: String
    ): Bitmap {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) {
            throw IllegalArgumentException(
                "Selected file is not a valid or supported image. Please pick a JPEG, PNG, or WebP photo."
            )
        }

        val exifOrientation = readExifOrientationFromFile(file)
        val sampleSize = ImageProcessingPolicy.calculateInSampleSize(srcW, srcH, maxWidth * 2, maxHeight * 2)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }

        val decoded = try {
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: OutOfMemoryError) {
            val retryOpts = BitmapFactory.Options().apply {
                inSampleSize = (sampleSize * 2).coerceAtLeast(2)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            try {
                BitmapFactory.decodeFile(file.absolutePath, retryOpts)
            } catch (_: OutOfMemoryError) {
                throw IllegalArgumentException("This $label is too large to process on your device.")
            }
        } ?: throw IllegalArgumentException("Could not decode the selected $label. Please try another photo.")

        val oriented = applyExifOrientation(decoded, exifOrientation)
        if (oriented !== decoded && !decoded.isRecycled) decoded.recycle()
        return oriented
    }

    private fun encodeBitmapToBoundedJpeg(
        initialBitmap: Bitmap,
        maxBytes: Int,
        maxBase64Chars: Int,
        label: String
    ): EncodedImage {
        var working = flattenAlphaIfNeeded(initialBitmap)
        if (working !== initialBitmap && !initialBitmap.isRecycled) initialBitmap.recycle()

        try {
            var encodedResult: EncodedImage? = null
            var attemptScale = 0
            while (encodedResult == null && attemptScale < 6) {
                val out = ByteArrayOutputStream()
                for (quality in QUALITY_STEPS) {
                    out.reset()
                    val compressedOk = working.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    if (!compressedOk) {
                        throw IllegalStateException("Failed to compress $label as JPEG.")
                    }
                    val bytes = out.toByteArray()
                    if (bytes.isNotEmpty() && bytes.size <= maxBytes) {
                        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
                        if (ImageProcessingPolicy.isValidEncodedBase64(b64, bytes.size, maxBytes, maxBase64Chars)) {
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
                    if (shrunk !== working && !working.isRecycled) working.recycle()
                    working = shrunk
                    attemptScale++
                }
            }

            return encodedResult ?: throw IllegalArgumentException(
                "Could not compress this $label under ${maxBytes / 1024} KB. Please choose a simpler photo."
            )
        } finally {
            if (!working.isRecycled) working.recycle()
        }
    }

    private fun readExifOrientationFromFile(file: File): Int {
        return try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
    }

    internal fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (_: OutOfMemoryError) {
            bitmap
        }
    }

    internal fun flattenAlphaIfNeeded(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        return try {
            val flattened = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(flattened)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            flattened
        } catch (_: OutOfMemoryError) {
            bitmap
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

    private fun scaleToFitBounds(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val (targetW, targetH) = ImageProcessingPolicy.computeScaledDimensions(
            srcW = bitmap.width,
            srcH = bitmap.height,
            maxWidth = maxWidth,
            maxHeight = maxHeight
        )
        if (targetW == bitmap.width && targetH == bitmap.height) return bitmap
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }
}
