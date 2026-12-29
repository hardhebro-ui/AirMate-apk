package com.example.profile

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.repositories.ProfileImageStore
import com.example.repositories.ProfileUploadTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProfilePhotoUploadControllerTest {

    private class FakeProfileImageStore : ProfileImageStore {
        var saveResult: Result<Bitmap?> = Result.success(null)
        var getResult: Result<Bitmap?> = Result.success(null)
        var deleteResult: Result<Unit> = Result.success(Unit)
        var saveCalls = 0
        var deleteCalls = 0
        var saveGate: CompletableDeferred<Unit>? = null

        override suspend fun saveProfileImage(uid: String, encoded: EncodedImage): Result<Bitmap?> {
            saveCalls++
            saveGate?.await()
            return saveResult
        }

        override suspend fun getProfileImageBitmap(uid: String, forceRefresh: Boolean): Result<Bitmap?> =
            getResult

        override suspend fun deleteProfileImage(uid: String): Result<Unit> {
            deleteCalls++
            return deleteResult
        }
    }

    private fun sampleEncoded(tag: String = "AAAA"): EncodedImage = EncodedImage(
        imageBase64 = "AAAAAAAAAAAAAAAA$tag",
        mimeType = Base64ImageHelper.MIME_JPEG,
        byteSize = 16,
        width = 256,
        height = 256
    )

    private fun makeController(
        store: FakeProfileImageStore,
        scope: TestScope,
        initialBmp: Bitmap? = null,
        processor: suspend (Context, Uri) -> Result<EncodedImage> = { _, _ -> Result.success(sampleEncoded()) },
        decoder: (String?, Int) -> Bitmap? = { _, _ -> Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888) }
    ): ProfilePhotoUploadController = ProfilePhotoUploadController(
        imageStore = store,
        currentUserId = "uid_123",
        scope = scope,
        imageProcessor = processor,
        bitmapDecoder = decoder,
        initialBitmapProvider = { initialBmp },
        errorMessageFormatter = { err, fallback -> err.message ?: fallback }
    )

    @Test
    fun processAndStagePhoto_success_stagesPreviewWithoutOverwritingCurrentBitmap() = runTest(StandardTestDispatcher()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val existing = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val store = FakeProfileImageStore()
        val controller = makeController(store, this, initialBmp = existing)

        controller.processAndStagePhoto(context, Uri.parse("content://media/picker/1"))
        advanceUntilIdle()

        val s = controller.state.value
        assertFalse(s.isUpdatingPhoto)
        assertSame(existing, s.profileBitmap)
        assertNotNull(s.pendingPreviewImage)
        assertNotNull(s.pendingPreviewBitmap)
        assertNull(s.photoError)
        assertEquals(0, store.saveCalls)
    }

    @Test
    fun processAndStagePhoto_failure_preservesPreviousPhotoAndClearsLoading() = runTest(StandardTestDispatcher()) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val existing = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val store = FakeProfileImageStore()
        val controller = makeController(
            store = store,
            scope = this,
            initialBmp = existing,
            processor = { _, _ -> Result.failure(IllegalArgumentException("Unsupported file type")) }
        )

        controller.processAndStagePhoto(context, Uri.parse("content://media/picker/bad"))
        advanceUntilIdle()

        val s = controller.state.value
        assertFalse(s.isUpdatingPhoto)
        assertSame(existing, s.profileBitmap)
        assertNull(s.pendingPreviewImage)
        assertEquals("Unsupported file type", s.photoError)
    }

    @Test
    fun uploadProfileImage_preventsDuplicateConcurrentUploads() = runTest(StandardTestDispatcher()) {
        val store = FakeProfileImageStore()
        val gate = CompletableDeferred<Unit>()
        store.saveGate = gate
        val newBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        store.saveResult = Result.success(newBmp)
        val controller = makeController(store, this)

        val enc = sampleEncoded()
        controller.stageEncodedPreview(enc)
        controller.confirmSaveStagedImage()
        controller.confirmSaveStagedImage()
        controller.uploadProfileImage(enc)
        testScheduler.runCurrent()

        assertTrue(controller.state.value.isUpdatingPhoto)
        assertEquals(1, store.saveCalls)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(controller.state.value.isUpdatingPhoto)
        assertSame(newBmp, controller.state.value.profileBitmap)
        assertNull(controller.state.value.pendingPreviewImage)
        assertEquals(1, store.saveCalls)
    }

    @Test
    fun uploadFailureAndTimeout_preservesPreviousBitmap_andRetrySucceeds() = runTest(StandardTestDispatcher()) {
        val existing = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val updated = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val store = FakeProfileImageStore()
        store.saveResult = Result.failure(
            ProfileUploadTimeoutException("Upload timed out. Your previous photo was kept.")
        )
        val controller = makeController(store, this, initialBmp = existing)

        val enc = sampleEncoded()
        controller.stageEncodedPreview(enc)
        controller.confirmSaveStagedImage()
        advanceUntilIdle()

        // Failure keeps previous photo AND keeps staged preview ready for retry
        val failed = controller.state.value
        assertFalse(failed.isUpdatingPhoto)
        assertSame(existing, failed.profileBitmap)
        assertNotNull(failed.pendingPreviewImage)
        assertEquals("Upload timed out. Your previous photo was kept.", failed.photoError)

        // Retry succeeds once connection returns
        store.saveResult = Result.success(updated)
        assertTrue(controller.retryStagedUpload())
        advanceUntilIdle()

        val succeeded = controller.state.value
        assertFalse(succeeded.isUpdatingPhoto)
        assertSame(updated, succeeded.profileBitmap)
        assertNull(succeeded.pendingPreviewImage)
        assertNull(succeeded.photoError)
        assertEquals(2, store.saveCalls)
        assertTrue(succeeded.photoStatusMessage?.contains("Profile photo saved") == true)
    }

    @Test
    fun deleteProfileImage_failurePreservesBitmap_successClearsBitmap() = runTest(StandardTestDispatcher()) {
        val existing = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val store = FakeProfileImageStore()
        store.deleteResult = Result.failure(IllegalStateException("Network error"))
        val controller = makeController(store, this, initialBmp = existing)

        controller.deleteProfileImage()
        advanceUntilIdle()
        assertSame(existing, controller.state.value.profileBitmap)
        assertEquals("Network error", controller.state.value.photoError)

        store.deleteResult = Result.success(Unit)
        controller.deleteProfileImage()
        advanceUntilIdle()
        assertNull(controller.state.value.profileBitmap)
        assertEquals("Profile photo removed.", controller.state.value.photoStatusMessage)
        assertEquals(2, store.deleteCalls)
    }

    @Test
    fun discardStagedImage_cancelsPreviewWithoutTouchingExistingPhoto() = runTest(StandardTestDispatcher()) {
        val existing = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val store = FakeProfileImageStore()
        val controller = makeController(store, this, initialBmp = existing)

        controller.stageEncodedPreview(sampleEncoded())
        assertNotNull(controller.state.value.pendingPreviewImage)
        controller.discardStagedImage()

        assertNull(controller.state.value.pendingPreviewImage)
        assertNull(controller.state.value.pendingPreviewBitmap)
        assertSame(existing, controller.state.value.profileBitmap)
        assertEquals(0, store.saveCalls)
    }

    @Test
    fun retryStagedUpload_withoutStagedImage_returnsFalse() = runTest(StandardTestDispatcher()) {
        val store = FakeProfileImageStore()
        val controller = makeController(store, this)
        assertFalse(controller.retryStagedUpload())
        assertEquals(0, store.saveCalls)
    }
}
