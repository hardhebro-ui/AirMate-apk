package com.example.profile

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.Base64ImageHelper
import com.example.common.EncodedImage
import com.example.common.friendlyFirestoreErrorMessage
import com.example.domain.AvailabilityDuration
import com.example.domain.MeetingStatus
import com.example.domain.MeetupLifecycle
import com.example.feed.FeedLogic
import com.example.models.BlockedUser
import com.example.models.EventMemory
import com.example.models.PublicProfile
import com.example.models.SocialEvent
import com.example.models.SocialPost
import com.example.models.UserAccount
import com.example.models.UserAvailability
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.example.repositories.UserRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class ProfileTab(val label: String) {
    POSTS("Posts"),
    EVENTS("Events"),
    MEMORIES("Memories")
}

data class ProfileUiState(
    val account: UserAccount? = null,
    val publicProfile: PublicProfile? = null,
    val isAccountLoaded: Boolean = false,
    val isDiscoverable: Boolean = true,
    val availability: UserAvailability? = null,
    val selectedDuration: AvailabilityDuration = AvailabilityDuration.HOUR_1,
    val availabilityIsActive: Boolean = false,
    val availabilityRemainingMinutes: Long = 0L,
    val verifiedFriendsCount: Int = 0,
    val completedMeetupsCount: Int = 0,
    val blockedUsers: List<BlockedUser> = emptyList(),
    val profileBitmap: Bitmap? = null,
    val pendingPreviewImage: EncodedImage? = null,
    val pendingPreviewBitmap: Bitmap? = null,
    val hostedEvents: List<SocialEvent> = emptyList(),
    val myPosts: List<SocialPost> = emptyList(),
    val isPostsLoaded: Boolean = false,
    val postsError: String? = null,
    val deletingPostId: String? = null,
    val joinedEvents: List<SocialEvent> = emptyList(),
    val memoryEvents: List<SocialEvent> = emptyList(),
    val isLoadingMemories: Boolean = false,
    val memoriesLoaded: Boolean = false,
    val isUpdatingPhoto: Boolean = false,
    val isSavingProfile: Boolean = false,
    val isUpdatingPrivacy: Boolean = false,
    val photoStatusMessage: String? = null,
    val photoError: String? = null,
    val selectedTab: ProfileTab = ProfileTab.POSTS,
    val memories: List<EventMemory> = emptyList()
)

class ProfileViewModel(
    private val userRepository: UserRepository,
    private val discoveryRepository: DiscoveryRepository,
    private val inboxRepository: InboxRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(ProfileTab.POSTS)
    private val _account = MutableStateFlow<UserAccount?>(null)
    private val _publicProfile = MutableStateFlow<PublicProfile?>(null)
    private val _isAccountLoaded = MutableStateFlow(false)
    private val _availability = MutableStateFlow<UserAvailability?>(null)
    private val _selectedDuration = MutableStateFlow(AvailabilityDuration.HOUR_1)
    private val _nowMillis = MutableStateFlow(System.currentTimeMillis())
    private val _verifiedFriendsCount = MutableStateFlow(0)
    private val _completedMeetupsCount = MutableStateFlow(0)
    private val _blockedUsers = MutableStateFlow<List<BlockedUser>>(emptyList())
    private val _profileBitmap = MutableStateFlow<Bitmap?>(Base64ImageHelper.getCachedProfileBitmap(currentUserId))
    private val _pendingPreviewImage = MutableStateFlow<EncodedImage?>(null)
    private val _pendingPreviewBitmap = MutableStateFlow<Bitmap?>(null)
    private val _hostedEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _myPosts = MutableStateFlow<List<SocialPost>>(emptyList())
    private val _isPostsLoaded = MutableStateFlow(false)
    private val _postsError = MutableStateFlow<String?>(null)
    private val _deletingPostId = MutableStateFlow<String?>(null)
    private val _joinedEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _isLoadingMemories = MutableStateFlow(false)
    private val _memoriesLoaded = MutableStateFlow(false)
    private val _isUpdatingPhoto = MutableStateFlow(false)
    private val _isSavingProfile = MutableStateFlow(false)
    private val _isUpdatingPrivacy = MutableStateFlow(false)
    private val _photoStatusMessage = MutableStateFlow<String?>(null)
    private val _photoError = MutableStateFlow<String?>(null)

    private var lastCheckedCandidateIds: Set<String> = emptySet()

    private val _photoState = combine(
        _profileBitmap,
        _isUpdatingPhoto,
        _photoStatusMessage,
        _photoError,
        combine(_pendingPreviewImage, _pendingPreviewBitmap) { enc, bmp -> enc to bmp }
    ) { bmp, updating, msg, err, pending ->
        PhotoState(bmp, updating, msg, err, pending.first, pending.second)
    }

    private val _socialState = combine(
        _verifiedFriendsCount,
        _completedMeetupsCount,
        _blockedUsers,
        _selectedDuration,
        _nowMillis
    ) { friendsCount, completedCount, blocked, duration, now ->
        SocialProfileBundle(friendsCount, completedCount, blocked, duration, now)
    }

    private val _metaState = combine(
        _publicProfile,
        _isAccountLoaded,
        _isSavingProfile,
        _isUpdatingPrivacy
    ) { pub, loaded, saving, updatingPrivacy ->
        MetaProfileBundle(pub, loaded, saving, updatingPrivacy)
    }

    private val _contentState = combine(
        _myPosts,
        _isPostsLoaded,
        _postsError,
        _deletingPostId,
        combine(_joinedEvents, _isLoadingMemories, _memoriesLoaded) { joined, loading, loaded ->
            Triple(joined, loading, loaded)
        }
    ) { posts, postsLoaded, postsErr, deletingId, memTriple ->
        ContentProfileBundle(
            myPosts = FeedLogic.mergeAndSortPosts(posts),
            isPostsLoaded = postsLoaded,
            postsError = postsErr,
            deletingPostId = deletingId,
            joinedEvents = memTriple.first,
            isLoadingMemories = memTriple.second,
            memoriesLoaded = memTriple.third
        )
    }

    val uiState: StateFlow<ProfileUiState> = combine(
        _account,
        _availability,
        _selectedTab,
        _hostedEvents,
        _photoState
    ) { account, avail, tab, hosted, photo ->
        BaseProfileBundle(account, avail, tab, hosted, photo)
    }.combine(_socialState) { base, social ->
        base to social
    }.combine(_metaState) { (base, social), meta ->
        Triple(base, social, meta)
    }.combine(_contentState) { (base, social, meta), content ->
        val expMillis = base.availability?.expiresAt?.toDate()?.time
        val isActive = MeetupLifecycle.isAvailabilityActive(
            optedIn = base.availability?.optedIn == true,
            expiresAtMillis = expMillis,
            nowMillis = social.nowMillis
        )
        val remaining = if (isActive) MeetupLifecycle.remainingMinutes(expMillis, social.nowMillis) else 0L
        val combinedMemories = (base.hostedEvents + content.joinedEvents)
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.startTimestamp?.toDate()?.time ?: it.startTimeMillis ?: it.createdAt?.toDate()?.time ?: 0L }

        ProfileUiState(
            account = base.account,
            publicProfile = meta.publicProfile,
            isAccountLoaded = meta.isAccountLoaded,
            isDiscoverable = meta.publicProfile?.discoverable ?: true,
            availability = base.availability,
            selectedDuration = social.selectedDuration,
            availabilityIsActive = isActive,
            availabilityRemainingMinutes = remaining,
            verifiedFriendsCount = social.verifiedFriendsCount,
            completedMeetupsCount = social.completedMeetupsCount,
            blockedUsers = social.blockedUsers,
            profileBitmap = base.photo.bitmap,
            pendingPreviewImage = base.photo.pendingEncoded,
            pendingPreviewBitmap = base.photo.pendingBitmap,
            hostedEvents = base.hostedEvents,
            myPosts = content.myPosts,
            isPostsLoaded = content.isPostsLoaded,
            postsError = content.postsError,
            deletingPostId = content.deletingPostId,
            joinedEvents = content.joinedEvents,
            memoryEvents = combinedMemories,
            isLoadingMemories = content.isLoadingMemories,
            memoriesLoaded = content.memoriesLoaded,
            isUpdatingPhoto = base.photo.isUpdating,
            isSavingProfile = meta.isSavingProfile,
            isUpdatingPrivacy = meta.isUpdatingPrivacy,
            photoStatusMessage = base.photo.statusMessage,
            photoError = base.photo.error,
            selectedTab = base.selectedTab
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = ProfileUiState()
    )

    init {
        viewModelScope.launch {
            userRepository.observeUserAccount(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing account", fs ?: error)
                    _isAccountLoaded.value = true
                }
                .collect {
                    _account.value = it
                    _isAccountLoaded.value = true
                }
        }
        viewModelScope.launch {
            userRepository.observePublicProfile(currentUserId)
                .catch { error ->
                    Log.w("ProfileVM", "Error observing public profile", error)
                }
                .collect { _publicProfile.value = it }
        }
        viewModelScope.launch {
            userRepository.observeMyAvailability(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing availability", fs ?: error)
                }
                .collect { avail ->
                    _availability.value = avail
                    avail?.durationMinutes?.let { mins ->
                        _selectedDuration.value = AvailabilityDuration.fromMinutes(mins)
                    }
                }
        }
        viewModelScope.launch {
            discoveryRepository.observeMyHostedEvents(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.e(
                        DiscoveryRepository.DISCOVERY_LOG_TAG,
                        "stage=hosted_events_error firestoreCode=${fs?.code?.name ?: "UNKNOWN"} errorClass=${(fs ?: error).javaClass.simpleName}"
                    )
                    Log.w("ProfileVM", "Error observing hosted events", fs ?: error)
                }
                .collect { _hostedEvents.value = it }
        }
        viewModelScope.launch {
            discoveryRepository.observePostsByAuthor(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing user posts", fs ?: error)
                    _postsError.value = "Could not load your posts right now."
                    _isPostsLoaded.value = true
                }
                .collect { posts ->
                    _myPosts.value = posts
                    _postsError.value = null
                    _isPostsLoaded.value = true
                }
        }
        viewModelScope.launch {
            inboxRepository.observeFriendships(currentUserId)
                .catch { error -> Log.w("ProfileVM", "Error observing friendships", error) }
                .collect { list ->
                    _verifiedFriendsCount.value = list.count { it.status == "VERIFIED" }
                }
        }
        viewModelScope.launch {
            inboxRepository.observeMeetingRequests(currentUserId)
                .catch { error -> Log.w("ProfileVM", "Error observing meetings", error) }
                .collect { list ->
                    _completedMeetupsCount.value = list.count {
                        MeetingStatus.fromRaw(it.status) == MeetingStatus.COMPLETED
                    }
                }
        }
        viewModelScope.launch {
            userRepository.observeBlockedUsers(currentUserId)
                .catch { error -> Log.w("ProfileVM", "Error observing blocked users", error) }
                .collect { _blockedUsers.value = it }
        }
        viewModelScope.launch {
            while (isActive) {
                delay(60_000L)
                _nowMillis.value = System.currentTimeMillis()
            }
        }
        loadProfileImage()
    }

    fun loadProfileImage(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val result = userRepository.getProfileImageBitmap(currentUserId, forceRefresh)
            result.onSuccess { bmp -> _profileBitmap.value = bmp }
        }
    }

    fun setProcessingPhoto(processing: Boolean) {
        _isUpdatingPhoto.value = processing
        if (processing) _photoError.value = null
    }

    fun stageProfileImagePreview(encoded: EncodedImage) {
        val preview = Base64ImageHelper.decodeBase64ToBitmap(
            encoded.imageBase64,
            Base64ImageHelper.PROFILE_MAX_BYTES
        )
        _isUpdatingPhoto.value = false
        if (preview == null) {
            _photoError.value = "Could not preview the selected image. Please try another photo."
            return
        }
        _pendingPreviewImage.value = encoded
        _pendingPreviewBitmap.value = preview
        _photoError.value = null
    }

    fun discardStagedImage() {
        _pendingPreviewImage.value = null
        _pendingPreviewBitmap.value = null
    }

    fun confirmSaveStagedImage() {
        val encoded = _pendingPreviewImage.value ?: return
        uploadProfileImage(encoded)
    }

    fun uploadProfileImage(encoded: EncodedImage) {
        if (_isUpdatingPhoto.value) return
        viewModelScope.launch {
            _isUpdatingPhoto.value = true
            _photoError.value = null
            val result = userRepository.saveProfileImage(currentUserId, encoded)
            _isUpdatingPhoto.value = false
            result.fold(
                onSuccess = { bmp ->
                    _profileBitmap.value = bmp
                    _pendingPreviewImage.value = null
                    _pendingPreviewBitmap.value = null
                    _photoStatusMessage.value = "Profile photo saved (${Base64ImageHelper.formatKb(encoded.byteSize)})."
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not upload profile photo. Your previous photo was kept."
                    )
                }
            )
        }
    }

    fun setPhotoError(message: String) {
        _isUpdatingPhoto.value = false
        _photoError.value = message
    }

    fun setStatusMessage(message: String) {
        _photoStatusMessage.value = message
    }

    fun deleteProfileImage() {
        if (_isUpdatingPhoto.value) return
        viewModelScope.launch {
            _isUpdatingPhoto.value = true
            _photoError.value = null
            val result = userRepository.deleteProfileImage(currentUserId)
            _isUpdatingPhoto.value = false
            result.fold(
                onSuccess = {
                    _profileBitmap.value = null
                    _pendingPreviewImage.value = null
                    _pendingPreviewBitmap.value = null
                    _photoStatusMessage.value = "Profile photo removed."
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not remove profile photo."
                    )
                }
            )
        }
    }

    fun updateProfileDetails(
        displayName: String,
        bio: String,
        city: String,
        interests: List<String>,
        onSuccess: () -> Unit = {}
    ) {
        if (_isSavingProfile.value) return
        viewModelScope.launch {
            _isSavingProfile.value = true
            _photoError.value = null
            val result = userRepository.updateProfileDetails(
                uid = currentUserId,
                displayName = displayName,
                bio = bio,
                city = city,
                interests = interests
            )
            _isSavingProfile.value = false
            result.fold(
                onSuccess = {
                    _photoStatusMessage.value = "Profile updated."
                    onSuccess()
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not update your profile."
                    )
                }
            )
        }
    }

    fun setDiscoverable(discoverable: Boolean) {
        if (_isUpdatingPrivacy.value) return
        viewModelScope.launch {
            _isUpdatingPrivacy.value = true
            _photoError.value = null
            val result = userRepository.updateDiscoverable(currentUserId, discoverable)
            _isUpdatingPrivacy.value = false
            result.fold(
                onSuccess = {
                    _photoStatusMessage.value = if (discoverable) {
                        "Your profile is now discoverable."
                    } else {
                        "Your profile is hidden from public discovery."
                    }
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not update discovery visibility."
                    )
                }
            )
        }
    }

    fun clearPhotoMessages() {
        _photoStatusMessage.value = null
        _photoError.value = null
    }

    fun clearPostsError() {
        _postsError.value = null
    }

    fun selectTab(tab: ProfileTab) {
        _selectedTab.value = tab
    }

    fun selectAvailabilityDuration(duration: AvailabilityDuration) {
        _selectedDuration.value = duration
    }

    fun deletePost(postId: String) {
        if (postId.isBlank() || _deletingPostId.value != null) return
        viewModelScope.launch {
            _deletingPostId.value = postId
            _photoError.value = null
            val res = discoveryRepository.deletePost(postId)
            _deletingPostId.value = null
            res.fold(
                onSuccess = {
                    _photoStatusMessage.value = "Post deleted."
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(err, "Could not delete post.")
                }
            )
        }
    }

    fun loadMemoriesEventsIfNeeded(
        candidateEvents: List<SocialEvent>,
        force: Boolean = false
    ) {
        if (_isLoadingMemories.value) return
        val candidateIds = candidateEvents
            .filter { !it.sampleData && it.id.isNotBlank() && it.hostId != currentUserId }
            .map { it.id }
            .toSet()
        if (!force && _memoriesLoaded.value && candidateIds == lastCheckedCandidateIds) return
        if (candidateIds.isEmpty()) {
            _joinedEvents.value = emptyList()
            _memoriesLoaded.value = true
            lastCheckedCandidateIds = emptySet()
            return
        }
        lastCheckedCandidateIds = candidateIds
        viewModelScope.launch {
            _isLoadingMemories.value = true
            discoveryRepository.fetchApprovedJoinedEvents(currentUserId, candidateEvents).fold(
                onSuccess = { joined ->
                    _joinedEvents.value = joined
                    _memoriesLoaded.value = true
                    _isLoadingMemories.value = false
                },
                onFailure = { err ->
                    _isLoadingMemories.value = false
                    _memoriesLoaded.value = true
                    Log.w("ProfileVM", "Could not check joined events for memories", err)
                }
            )
        }
    }

    fun toggleAvailability(
        displayName: String,
        photoUrl: String?,
        optedIn: Boolean,
        centerLat: Double,
        centerLng: Double,
        duration: AvailabilityDuration = _selectedDuration.value
    ) {
        val current = _availability.value
        saveAvailabilityDetails(
            displayName = displayName,
            photoUrl = photoUrl,
            mood = current?.mood?.ifBlank { "Coffee" } ?: "Coffee",
            note = current?.note?.ifBlank { "Open to connecting nearby." } ?: "Open to connecting nearby.",
            areaLabel = current?.areaLabel?.ifBlank { "Approx. neighborhood" } ?: "Approx. neighborhood",
            duration = duration,
            optedIn = optedIn,
            centerLat = centerLat,
            centerLng = centerLng,
            showSuccessMessage = false
        )
    }

    fun saveAvailabilityDetails(
        displayName: String,
        photoUrl: String?,
        mood: String,
        note: String,
        areaLabel: String,
        duration: AvailabilityDuration,
        optedIn: Boolean,
        centerLat: Double,
        centerLng: Double,
        showSuccessMessage: Boolean = true,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _selectedDuration.value = duration
            val cleanMood = mood.trim().ifBlank { "Coffee" }.take(40)
            val cleanNote = note.trim().ifBlank { "Open to connecting nearby." }.take(160)
            val cleanArea = areaLabel.trim().ifBlank { "Approx. neighborhood" }.take(100)
            val result = userRepository.updateAvailability(
                displayName = displayName,
                photoUrl = photoUrl,
                optedIn = optedIn,
                areaLabel = cleanArea,
                coarseLat = centerLat,
                coarseLng = centerLng,
                mood = cleanMood,
                note = cleanNote,
                duration = duration
            )
            _nowMillis.value = System.currentTimeMillis()
            result.fold(
                onSuccess = {
                    if (showSuccessMessage) {
                        _photoStatusMessage.value = if (optedIn) {
                            "Available Now updated for ${duration.label}."
                        } else {
                            "Availability saved and hidden."
                        }
                    }
                    onSuccess()
                },
                onFailure = { err ->
                    _photoError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not update availability."
                    )
                }
            )
        }
    }

    fun unblockUser(targetUid: String) {
        viewModelScope.launch {
            val result = userRepository.unblockUser(targetUid)
            _photoStatusMessage.value = if (result.isSuccess) "User unblocked."
            else result.exceptionOrNull()?.let {
                friendlyFirestoreErrorMessage(it, "Could not unblock user.")
            } ?: "Could not unblock user."
        }
    }
}

private data class PhotoState(
    val bitmap: Bitmap?,
    val isUpdating: Boolean,
    val statusMessage: String?,
    val error: String?,
    val pendingEncoded: EncodedImage?,
    val pendingBitmap: Bitmap?
)

private data class SocialProfileBundle(
    val verifiedFriendsCount: Int,
    val completedMeetupsCount: Int,
    val blockedUsers: List<BlockedUser>,
    val selectedDuration: AvailabilityDuration,
    val nowMillis: Long
)

private data class MetaProfileBundle(
    val publicProfile: PublicProfile?,
    val isAccountLoaded: Boolean,
    val isSavingProfile: Boolean,
    val isUpdatingPrivacy: Boolean
)

private data class BaseProfileBundle(
    val account: UserAccount?,
    val availability: UserAvailability?,
    val selectedTab: ProfileTab,
    val hostedEvents: List<SocialEvent>,
    val photo: PhotoState
)

private data class ContentProfileBundle(
    val myPosts: List<SocialPost>,
    val isPostsLoaded: Boolean,
    val postsError: String?,
    val deletingPostId: String?,
    val joinedEvents: List<SocialEvent>,
    val isLoadingMemories: Boolean,
    val memoriesLoaded: Boolean
)
