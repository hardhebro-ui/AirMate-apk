package com.example.profile

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.friendlyFirestoreErrorMessage
import com.example.repositories.ProfileImageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ProfilePhotoUiState(
    val profileBitmap: Bitmap? = null,
    val isUpdatingPhoto: Boolean = false,
    val photoStatusMessage: String? = null,
    val photoError: String? = null,
    val pendingPreviewImage: EncodedImage? = null,
    val pendingPreviewBitmap: Bitmap? = null
)

/**
 * Owns profile picture loading, decoding/staging, upload, retry, deletion, and cache updates.
 * Lives on ViewModel scope so processing and uploads survive tab switches / sheet dismissals
 * without leaving `isUpdatingPhoto` stuck or losing staged images on transient network failure.
 */
class ProfilePhotoUploadController(
    private val imageStore: ProfileImageStore,
    private val currentUserId: String,
    private val scope: CoroutineScope,
    private val imageProcessor: suspend (Context, Uri) -> Result<EncodedImage> = Base64ImageHelper::processProfileImage,
    private val bitmapDecoder: (String?, Int) -> Bitmap? = Base64ImageHelper::decodeBase64ToBitmap,
    private val initialBitmapProvider: (String) -> Bitmap? = Base64ImageHelper::getCachedProfileBitmap,
    private val errorMessageFormatter: (Throwable, String) -> String = { err, fallback ->
        friendlyFirestoreErrorMessage(err, fallback)
    }
) {
    private val _state = MutableStateFlow(
        ProfilePhotoUiState(profileBitmap = initialBitmapProvider(currentUserId))
    )
    val state: StateFlow<ProfilePhotoUiState> = _state.asStateFlow()

    private var activePhotoJob: Job? = null

    fun loadProfileImage(forceRefresh: Boolean = false) {
        if (currentUserId.isBlank()) return
        scope.launch {
            val result = imageStore.getProfileImageBitmap(currentUserId, forceRefresh)
            result.onSuccess { bmp ->
                _state.update { it.copy(profileBitmap = bmp) }
            }
        }
    }

    fun processAndStagePhoto(appContext: Context, uri: Uri) {
        if (activePhotoJob?.isActive == true || _state.value.isUpdatingPhoto) return
        val safeContext = appContext.applicationContext ?: appContext
        activePhotoJob = scope.launch {
            _state.update { it.copy(isUpdatingPhoto = true, photoError = null, photoStatusMessage = null) }
            try {
                val res = imageProcessor(safeContext, uri)
                res.fold(
                    onSuccess = { encoded -> stageEncodedPreview(encoded) },
                    onFailure = { err ->
                        _state.update {
                            it.copy(
                                isUpdatingPhoto = false,
                                photoError = err.localizedMessage?.takeIf { msg -> msg.isNotBlank() }
                                    ?: "Could not process selected photo. Please try another JPEG, PNG, or WebP image."
                            )
                        }
                    }
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(isUpdatingPhoto = false) }
                throw e
            } finally {
                activePhotoJob = null
                _state.update { it.copy(isUpdatingPhoto = false) }
            }
        }
    }

    fun setProcessingPhoto(processing: Boolean) {
        _state.update {
            it.copy(
                isUpdatingPhoto = processing,
                photoError = if (processing) null else it.photoError
            )
        }
    }

    fun stageEncodedPreview(encoded: EncodedImage) {
        val preview = bitmapDecoder(encoded.imageBase64, Base64ImageHelper.PROFILE_MAX_BYTES)
        if (preview == null) {
            _state.update {
                it.copy(
                    isUpdatingPhoto = false,
                    photoError = "Could not preview the selected image. Please try another photo."
                )
            }
            return
        }
        _state.update {
            it.copy(
                isUpdatingPhoto = false,
                pendingPreviewImage = encoded,
                pendingPreviewBitmap = preview,
                photoError = null,
                photoStatusMessage = null
            )
        }
    }

    fun discardStagedImage() {
        if (_state.value.isUpdatingPhoto) return
        _state.update {
            it.copy(
                pendingPreviewImage = null,
                pendingPreviewBitmap = null,
                photoError = null
            )
        }
    }

    fun confirmSaveStagedImage() {
        val encoded = _state.value.pendingPreviewImage ?: return
        uploadProfileImage(encoded)
    }

    fun retryStagedUpload(): Boolean {
        val encoded = _state.value.pendingPreviewImage ?: return false
        uploadProfileImage(encoded)
        return true
    }

    fun uploadProfileImage(encoded: EncodedImage) {
        if (activePhotoJob?.isActive == true || _state.value.isUpdatingPhoto) return
        activePhotoJob = scope.launch {
            _state.update { it.copy(isUpdatingPhoto = true, photoError = null, photoStatusMessage = null) }
            try {
                val result = imageStore.saveProfileImage(currentUserId, encoded)
                result.fold(
                    onSuccess = { bmp ->
                        _state.update {
                            it.copy(
                                isUpdatingPhoto = false,
                                profileBitmap = bmp,
                                pendingPreviewImage = null,
                                pendingPreviewBitmap = null,
                                photoError = null,
                                photoStatusMessage = "Profile photo saved (${Base64ImageHelper.formatKb(encoded.byteSize)})."
                            )
                        }
                    },
                    onFailure = { err ->
                        // Preserve previous profileBitmap AND keep pendingPreviewImage staged for instant retry.
                        _state.update {
                            it.copy(
                                isUpdatingPhoto = false,
                                photoError = errorMessageFormatter(
                                    err,
                                    "Could not upload profile photo. Your previous photo was kept."
                                )
                            )
                        }
                    }
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(isUpdatingPhoto = false) }
                throw e
            } finally {
                activePhotoJob = null
                _state.update { it.copy(isUpdatingPhoto = false) }
            }
        }
    }

    fun deleteProfileImage() {
        if (activePhotoJob?.isActive == true || _state.value.isUpdatingPhoto) return
        activePhotoJob = scope.launch {
            _state.update { it.copy(isUpdatingPhoto = true, photoError = null, photoStatusMessage = null) }
            try {
                val result = imageStore.deleteProfileImage(currentUserId)
                result.fold(
                    onSuccess = {
                        _state.update {
                            it.copy(
                                isUpdatingPhoto = false,
                                profileBitmap = null,
                                pendingPreviewImage = null,
                                pendingPreviewBitmap = null,
                                photoStatusMessage = "Profile photo removed."
                            )
                        }
                    },
                    onFailure = { err ->
                        _state.update {
                            it.copy(
                                isUpdatingPhoto = false,
                                photoError = errorMessageFormatter(
                                    err,
                                    "Could not remove profile photo. Your previous photo was kept."
                                )
                            )
                        }
                    }
                )
            } catch (e: CancellationException) {
                _state.update { it.copy(isUpdatingPhoto = false) }
                throw e
            } finally {
                activePhotoJob = null
                _state.update { it.copy(isUpdatingPhoto = false) }
            }
        }
    }

    fun setPhotoError(message: String) {
        _state.update { it.copy(isUpdatingPhoto = false, photoError = message) }
    }

    fun setStatusMessage(message: String) {
        _state.update { it.copy(photoStatusMessage = message) }
    }

    fun clearMessages() {
        _state.update { it.copy(photoStatusMessage = null, photoError = null) }
    }
}
