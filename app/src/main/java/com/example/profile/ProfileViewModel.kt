package com.example.profile

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.EncodedImage
import com.example.common.friendlyFirestoreErrorMessage
import com.example.domain.AvailabilityDuration
import com.example.domain.EventInteractionPolicy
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
import kotlinx.coroutines.Job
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
    val memoriesHasMore: Boolean = false,
    val memoriesError: String? = null,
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
    private val photoController = ProfilePhotoUploadController(
        imageStore = userRepository,
        currentUserId = currentUserId,
        scope = viewModelScope
    )
    private val _hostedEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _myPosts = MutableStateFlow<List<SocialPost>>(emptyList())
    private val _isPostsLoaded = MutableStateFlow(false)
    private val _postsError = MutableStateFlow<String?>(null)
    private val _deletingPostId = MutableStateFlow<String?>(null)
    private val _joinedEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _publishedMemories = MutableStateFlow<List<EventMemory>>(emptyList())
    private val _memoriesHasMore = MutableStateFlow(false)
    private val _memoriesError = MutableStateFlow<String?>(null)
    private val _isLoadingMemories = MutableStateFlow(false)
    private val _memoriesLoaded = MutableStateFlow(false)
    private val _isSavingProfile = MutableStateFlow(false)
    private val _isUpdatingPrivacy = MutableStateFlow(false)

    private var memoriesStreamJob: Job? = null
    private var memoriesLimit: Long = DEFAULT_MEMORIES_PAGE_SIZE
    private var lastCheckedCandidateIds: Set<String> = emptySet()

    private val _photoState = photoController.state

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

    private val _publishedMemoriesBundle = combine(
        _publishedMemories,
        _memoriesHasMore,
        _memoriesError
    ) { list, hasMore, err ->
        Triple(list, hasMore, err)
    }

    private val _contentState = combine(
        _myPosts,
        _isPostsLoaded,
        _postsError,
        _deletingPostId,
        combine(_joinedEvents, _isLoadingMemories, _memoriesLoaded, _publishedMemoriesBundle) { joined, loading, loaded, pub ->
            MemoriesProfileBundle(joined, loading, loaded, pub.first, pub.second, pub.third)
        }
    ) { posts, postsLoaded, postsErr, deletingId, mem ->
        ContentProfileBundle(
            myPosts = FeedLogic.mergeAndSortPosts(posts),
            isPostsLoaded = postsLoaded,
            postsError = postsErr,
            deletingPostId = deletingId,
            joinedEvents = mem.joinedEvents,
            isLoadingMemories = mem.isLoadingMemories,
            memoriesLoaded = mem.memoriesLoaded,
            publishedMemories = mem.publishedMemories,
            memoriesHasMore = mem.memoriesHasMore,
            memoriesError = mem.memoriesError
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
        val startedMemoryEvents = EventInteractionPolicy.filterStartedEventsForMemories(
            events = base.hostedEvents + content.joinedEvents,
            nowMillis = social.nowMillis
        )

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
            profileBitmap = base.photo.profileBitmap,
            pendingPreviewImage = base.photo.pendingPreviewImage,
            pendingPreviewBitmap = base.photo.pendingPreviewBitmap,
            hostedEvents = base.hostedEvents,
            myPosts = content.myPosts,
            isPostsLoaded = content.isPostsLoaded,
            postsError = content.postsError,
            deletingPostId = content.deletingPostId,
            joinedEvents = content.joinedEvents,
            memoryEvents = startedMemoryEvents,
            isLoadingMemories = content.isLoadingMemories,
            memoriesLoaded = content.memoriesLoaded,
            memoriesHasMore = content.memoriesHasMore,
            memoriesError = content.memoriesError,
            isUpdatingPhoto = base.photo.isUpdatingPhoto,
            isSavingProfile = meta.isSavingProfile,
            isUpdatingPrivacy = meta.isUpdatingPrivacy,
            photoStatusMessage = base.photo.photoStatusMessage,
            photoError = base.photo.photoError,
            selectedTab = base.selectedTab,
            memories = content.publishedMemories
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
        subscribeToPublishedMemories(memoriesLimit)
        loadProfileImage(forceRefresh = true)
    }

    private fun subscribeToPublishedMemories(limit: Long) {
        if (currentUserId.isBlank()) return
        memoriesStreamJob?.cancel()
        memoriesStreamJob = viewModelScope.launch {
            discoveryRepository.observeMyEventMemories(currentUserId, limit)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("ProfileVM", "Error observing published memories", fs ?: error)
                    _memoriesError.value = "Could not load your published memories right now."
                }
                .collect { page ->
                    _publishedMemories.value = page.memories
                    _memoriesHasMore.value = page.hasMore
                    _memoriesError.value = null
                }
        }
    }

    fun loadMoreMemories() {
        if (!_memoriesHasMore.value) return
        memoriesLimit = (memoriesLimit + DEFAULT_MEMORIES_PAGE_SIZE).coerceAtMost(300L)
        subscribeToPublishedMemories(memoriesLimit)
    }

    fun clearMemoriesError() {
        _memoriesError.value = null
    }

    fun loadProfileImage(forceRefresh: Boolean = false) {
        photoController.loadProfileImage(forceRefresh)
    }

    fun processAndStageProfilePhoto(appContext: Context, uri: Uri) {
        photoController.processAndStagePhoto(appContext, uri)
    }

    fun setProcessingPhoto(processing: Boolean) {
        photoController.setProcessingPhoto(processing)
    }

    fun stageProfileImagePreview(encoded: EncodedImage) {
        photoController.stageEncodedPreview(encoded)
    }

    fun discardStagedImage() {
        photoController.discardStagedImage()
    }

    fun confirmSaveStagedImage() {
        photoController.confirmSaveStagedImage()
    }

    fun retryStagedPhotoUpload(): Boolean = photoController.retryStagedUpload()

    fun uploadProfileImage(encoded: EncodedImage) {
        photoController.uploadProfileImage(encoded)
    }

    fun setPhotoError(message: String) {
        photoController.setPhotoError(message)
    }

    fun setStatusMessage(message: String) {
        photoController.setStatusMessage(message)
    }

    fun deleteProfileImage() {
        photoController.deleteProfileImage()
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
            photoController.clearMessages()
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
                    photoController.setStatusMessage("Profile updated.")
                    onSuccess()
                },
                onFailure = { err ->
                    photoController.setPhotoError(
                        friendlyFirestoreErrorMessage(err, "Could not update your profile.")
                    )
                }
            )
        }
    }

    fun setDiscoverable(discoverable: Boolean) {
        if (_isUpdatingPrivacy.value) return
        viewModelScope.launch {
            _isUpdatingPrivacy.value = true
            photoController.clearMessages()
            val result = userRepository.updateDiscoverable(currentUserId, discoverable)
            _isUpdatingPrivacy.value = false
            result.fold(
                onSuccess = {
                    photoController.setStatusMessage(
                        if (discoverable) {
                            "Your profile is now discoverable."
                        } else {
                            "Your profile is hidden from public discovery."
                        }
                    )
                },
                onFailure = { err ->
                    photoController.setPhotoError(
                        friendlyFirestoreErrorMessage(err, "Could not update discovery visibility.")
                    )
                }
            )
        }
    }

    fun clearPhotoMessages() {
        photoController.clearMessages()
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
            photoController.clearMessages()
            val res = discoveryRepository.deletePost(postId)
            _deletingPostId.value = null
            res.fold(
                onSuccess = {
                    photoController.setStatusMessage("Post deleted.")
                },
                onFailure = { err ->
                    photoController.setPhotoError(friendlyFirestoreErrorMessage(err, "Could not delete post."))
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
                        photoController.setStatusMessage(
                            if (optedIn) {
                                "Available Now updated for ${duration.label}."
                            } else {
                                "Availability saved and hidden."
                            }
                        )
                    }
                    onSuccess()
                },
                onFailure = { err ->
                    photoController.setPhotoError(
                        friendlyFirestoreErrorMessage(err, "Could not update availability.")
                    )
                }
            )
        }
    }

    fun unblockUser(targetUid: String) {
        viewModelScope.launch {
            val result = userRepository.unblockUser(targetUid)
            if (result.isSuccess) {
                photoController.setStatusMessage("User unblocked.")
            } else {
                photoController.setPhotoError(
                    result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not unblock user.")
                    } ?: "Could not unblock user."
                )
            }
        }
    }
}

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
    val photo: ProfilePhotoUiState
)

private data class MemoriesProfileBundle(
    val joinedEvents: List<SocialEvent>,
    val isLoadingMemories: Boolean,
    val memoriesLoaded: Boolean,
    val publishedMemories: List<EventMemory>,
    val memoriesHasMore: Boolean,
    val memoriesError: String?
)

private data class ContentProfileBundle(
    val myPosts: List<SocialPost>,
    val isPostsLoaded: Boolean,
    val postsError: String?,
    val deletingPostId: String?,
    val joinedEvents: List<SocialEvent>,
    val isLoadingMemories: Boolean,
    val memoriesLoaded: Boolean,
    val publishedMemories: List<EventMemory>,
    val memoriesHasMore: Boolean,
    val memoriesError: String?
)

private const val DEFAULT_MEMORIES_PAGE_SIZE = 30L
