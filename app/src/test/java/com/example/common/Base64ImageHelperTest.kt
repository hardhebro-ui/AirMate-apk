package com.example.common

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Base64ImageHelperTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Base64ImageHelper.clearAllCaches()
    }

    @Test
    fun policy_mimeValidation_allowsPhotosAndRejectsSvgAndGif() {
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("image/jpeg"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("image/png"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("image/webp"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("image/heic"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("image/heif"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("image/avif"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType("application/octet-stream"))
        assertTrue(ImageProcessingPolicy.isAllowedInputMimeType(null))

        assertTrue(ImageProcessingPolicy.isRejectedMimeType("image/gif"))
        assertTrue(ImageProcessingPolicy.isRejectedMimeType("image/svg+xml"))
        assertFalse(ImageProcessingPolicy.isAllowedInputMimeType("image/gif"))
        assertFalse(ImageProcessingPolicy.isAllowedInputMimeType("image/svg+xml"))
        assertFalse(ImageProcessingPolicy.isAllowedInputMimeType("video/mp4"))
        assertFalse(ImageProcessingPolicy.isAllowedInputMimeType("application/pdf"))
    }

    @Test
    fun policy_downsamplingAndScaling_preventsPanoramaOomAndPreservesAspectRatio() {
        val samplePanorama = ImageProcessingPolicy.calculateInSampleSize(600, 12000, 1024, 1024)
        assertTrue("Expected aggressive downsampling for tall image, got $samplePanorama", samplePanorama >= 8)

        val (w, h) = ImageProcessingPolicy.computeScaledDimensions(4000, 2000, 512, 512)
        assertEquals(512, w)
        assertEquals(256, h)

        val (smallW, smallH) = ImageProcessingPolicy.computeScaledDimensions(240, 180, 512, 512)
        assertEquals(240, smallW)
        assertEquals(180, smallH)
    }

    @Test
    fun policy_base64Validation_mirrorsFirestoreRulesLimitsAndRatio() {
        val raw = ByteArray(120) { (it % 200).toByte() }
        val validB64 = Base64.encodeToString(raw, Base64.NO_WRAP)
        assertTrue(
            ImageProcessingPolicy.isValidEncodedBase64(
                validB64,
                raw.size,
                Base64ImageHelper.PROFILE_MAX_BYTES,
                Base64ImageHelper.PROFILE_MAX_BASE64_CHARS
            )
        )

        // Spoofed byteSize rejected
        assertFalse(
            ImageProcessingPolicy.isValidEncodedBase64(
                validB64,
                raw.size + 50,
                Base64ImageHelper.PROFILE_MAX_BYTES,
                Base64ImageHelper.PROFILE_MAX_BASE64_CHARS
            )
        )

        // Newline inside Base64 rejected (must be NO_WRAP)
        val wrapped = Base64.encodeToString(raw, Base64.DEFAULT)
        assertFalse(
            ImageProcessingPolicy.isValidEncodedBase64(
                wrapped,
                raw.size,
                Base64ImageHelper.PROFILE_MAX_BYTES,
                Base64ImageHelper.PROFILE_MAX_BASE64_CHARS
            )
        )

        // Over max bytes rejected
        assertFalse(
            ImageProcessingPolicy.isValidEncodedBase64(
                validB64,
                Base64ImageHelper.PROFILE_MAX_BYTES + 1,
                Base64ImageHelper.PROFILE_MAX_BYTES,
                Base64ImageHelper.PROFILE_MAX_BASE64_CHARS
            )
        )

        assertTrue(ImageProcessingPolicy.isValidEncodedDimensions(512, 512, 512, 512))
        assertFalse(ImageProcessingPolicy.isValidEncodedDimensions(513, 512, 512, 512))
        assertFalse(ImageProcessingPolicy.isValidEncodedDimensions(0, 100, 512, 512))
    }

    @Test
    fun processProfileImage_jpegInput_returnsValidCompressedJpegWithinLimits() = runTest {
        val file = createTempImageFile("sample_jpeg.jpg", Bitmap.CompressFormat.JPEG, 1200, 900, Color.rgb(40, 120, 200))
        try {
            val result = Base64ImageHelper.processProfileImage(context, Uri.fromFile(file))
            assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
            val encoded = result.getOrThrow()
            assertEquals(Base64ImageHelper.MIME_JPEG, encoded.mimeType)
            assertTrue(encoded.width in 1..Base64ImageHelper.PROFILE_MAX_WIDTH)
            assertTrue(encoded.height in 1..Base64ImageHelper.PROFILE_MAX_HEIGHT)
            assertTrue(encoded.byteSize in 1..Base64ImageHelper.PROFILE_MAX_BYTES)
            assertTrue(encoded.imageBase64.length <= Base64ImageHelper.PROFILE_MAX_BASE64_CHARS)
            assertTrue(
                ImageProcessingPolicy.isValidEncodedBase64(
                    encoded.imageBase64,
                    encoded.byteSize,
                    Base64ImageHelper.PROFILE_MAX_BYTES,
                    Base64ImageHelper.PROFILE_MAX_BASE64_CHARS
                )
            )
            assertNotNull(Base64ImageHelper.decodeBase64ToBitmap(encoded.imageBase64, Base64ImageHelper.PROFILE_MAX_BYTES))
        } finally {
            file.delete()
        }
    }

    @Test
    fun processProfileImage_pngWithTransparency_flattensAndOutputsValidJpeg() = runTest {
        val file = createTempImageFile("sample_alpha.png", Bitmap.CompressFormat.PNG, 800, 800, Color.TRANSPARENT, drawCenterSquare = true)
        try {
            val result = Base64ImageHelper.processProfileImage(context, Uri.fromFile(file))
            assertTrue("Expected success, got ${result.exceptionOrNull()}", result.isSuccess)
            val encoded = result.getOrThrow()
            assertEquals(Base64ImageHelper.MIME_JPEG, encoded.mimeType)
            assertTrue(encoded.byteSize <= Base64ImageHelper.PROFILE_MAX_BYTES)
            assertTrue(encoded.width <= Base64ImageHelper.PROFILE_MAX_WIDTH)
            assertTrue(encoded.height <= Base64ImageHelper.PROFILE_MAX_HEIGHT)
        } finally {
            file.delete()
        }
    }

    @Test
    fun processProfileImage_missingOrEmptyUri_returnsClearFailure() = runTest {
        val missing = File(context.cacheDir, "does_not_exist_12345.jpg")
        val missingRes = Base64ImageHelper.processProfileImage(context, Uri.fromFile(missing))
        assertTrue(missingRes.isFailure)

        val empty = File.createTempFile("empty_img_", ".jpg", context.cacheDir)
        try {
            val emptyRes = Base64ImageHelper.processProfileImage(context, Uri.fromFile(empty))
            assertTrue(emptyRes.isFailure)
        } finally {
            empty.delete()
        }
    }

    @Test
    fun applyExifOrientation_rotates90Degrees_swapsDimensions() {
        val rect = Bitmap.createBitmap(120, 60, Bitmap.Config.ARGB_8888)
        val rotated = Base64ImageHelper.applyExifOrientation(rect, ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals(60, rotated.width)
        assertEquals(120, rotated.height)

        val rotated180 = Base64ImageHelper.applyExifOrientation(rect, ExifInterface.ORIENTATION_ROTATE_180)
        assertEquals(120, rotated180.width)
        assertEquals(60, rotated180.height)

        val unchanged = Base64ImageHelper.applyExifOrientation(rect, ExifInterface.ORIENTATION_NORMAL)
        assertEquals(120, unchanged.width)
        assertEquals(60, unchanged.height)
    }

    @Test
    fun profileCache_putRemoveAndClear_bumpReactiveCacheVersion() {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val v0 = Base64ImageHelper.profileCacheVersion.value

        Base64ImageHelper.putCachedProfileBitmap("user_1", bmp)
        val v1 = Base64ImageHelper.profileCacheVersion.value
        assertTrue(v1 > v0)
        assertNotNull(Base64ImageHelper.getCachedProfileBitmap("user_1"))

        Base64ImageHelper.removeCachedProfileBitmap("user_1")
        val v2 = Base64ImageHelper.profileCacheVersion.value
        assertTrue(v2 > v1)
        assertNull(Base64ImageHelper.getCachedProfileBitmap("user_1"))

        Base64ImageHelper.putCachedProfileBitmap("user_2", bmp)
        val v3 = Base64ImageHelper.profileCacheVersion.value
        Base64ImageHelper.clearAllCaches()
        assertTrue(Base64ImageHelper.profileCacheVersion.value > v3)
        assertNull(Base64ImageHelper.getCachedProfileBitmap("user_2"))
    }

    private fun createTempImageFile(
        name: String,
        format: Bitmap.CompressFormat,
        width: Int,
        height: Int,
        bgColor: Int,
        drawCenterSquare: Boolean = false
    ): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(bgColor)
        if (drawCenterSquare) {
            val paint = android.graphics.Paint().apply { color = Color.RED }
            canvas.drawRect(width * 0.25f, height * 0.25f, width * 0.75f, height * 0.75f, paint)
        }
        FileOutputStream(file).use { out ->
            bitmap.compress(format, 92, out)
        }
        bitmap.recycle()
        return file
    }
}
