package com.example.feed

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.models.PostBookmark
import com.example.models.SocialPost
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.example.repositories.UserRepository
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class FeedTab(val label: String) {
    FRIENDS("Friends"),
    EXPLORE("Explore"),
    SAVED("Saved")
}

data class SavedPostEntry(
    val postId: String,
    val post: SocialPost? // null when the saved post was deleted or is no longer accessible
)

data class FeedUiState(
    val selectedTab: FeedTab = FeedTab.EXPLORE,
    val explorePosts: List<SocialPost> = emptyList(),
    val friendsPosts: List<SocialPost> = emptyList(),
    val verifiedFriendIds: List<String> = emptyList(),
    val isLoadingFriends: Boolean = false,
    val friendsError: String? = null,
    val savedEntries: List<SavedPostEntry> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val hasMorePosts: Boolean = false,
    val usingSamplePosts: Boolean = false,
    val likedPostIds: Set<String> = emptySet(),
    val savedPostIds: Set<String> = emptySet(),
    val busyLikeIds: Set<String> = emptySet(),
    val busyBookmarkIds: Set<String> = emptySet(),
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class FeedViewModel(
    private val discoveryRepository: DiscoveryRepository,
    private val currentUserId: String,
    private val inboxRepository: InboxRepository? = null,
    private val userRepository: UserRepository? = null
) : ViewModel() {

    private val _selectedTab = MutableStateFlow(FeedTab.EXPLORE)
    private val _latestPagePosts = MutableStateFlow<List<SocialPost>>(emptyList())
    private val _olderPosts = MutableStateFlow<List<SocialPost>>(emptyList())
    private val _friendsPosts = MutableStateFlow<List<SocialPost>>(emptyList())
    private val _verifiedFriendIds = MutableStateFlow<List<String>>(emptyList())
    private val _isLoadingFriends = MutableStateFlow(false)
    private val _friendsError = MutableStateFlow<String?>(null)
    private val _blockedUserIds = MutableStateFlow<Set<String>>(emptySet())
    private val _livePostsLoaded = MutableStateFlow(false)
    private val _livePostsFailed = MutableStateFlow(false)
    private val _isLoadingMore = MutableStateFlow(false)
    private val _hasMorePosts = MutableStateFlow(false)

    private val _likedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _bookmarks = MutableStateFlow<List<PostBookmark>>(emptyList())
    private val _savedPostCache = MutableStateFlow<Map<String, SocialPost?>>(emptyMap())
    private val _busyLikeIds = MutableStateFlow<Set<String>>(emptySet())
    private val _busyBookmarkIds = MutableStateFlow<Set<String>>(emptySet())
    private val _statusMessage = MutableStateFlow<String?>(null)
    private val _error = MutableStateFlow<String?>(null)

    private var lastPageCursor: DocumentSnapshot? = null
    private val likeCheckedIds = mutableSetOf<String>()
    private var lastLoadedFriendIds: List<String>? = null

    private data class FeedStreamBundle(
        val posts: List<SocialPost>,
        val loaded: Boolean,
        val failed: Boolean,
        val loadingMore: Boolean,
        val hasMore: Boolean
    )

    private data class FriendsStreamBundle(
        val posts: List<SocialPost>,
        val friendIds: List<String>,
        val isLoading: Boolean,
        val error: String?
    )

    private data class FeedActionBundle(
        val liked: Set<String>,
        val savedIds: Set<String>,
        val savedEntries: List<SavedPostEntry>,
        val busyLikes: Set<String>,
        val busyBookmarks: Set<String>
    )

    private val _streamState = combine(
        _latestPagePosts,
        _olderPosts,
        _livePostsLoaded,
        _livePostsFailed,
        combine(_isLoadingMore, _hasMorePosts) { lm, hm -> lm to hm }
    ) { latest, older, loaded, failed, pageFlags ->
        FeedStreamBundle(
            posts = FeedLogic.mergeAndSortPosts(latest + older),
            loaded = loaded,
            failed = failed,
            loadingMore = pageFlags.first,
            hasMore = pageFlags.second
        )
    }

    private val _friendsState = combine(
        _friendsPosts,
        _verifiedFriendIds,
        _isLoadingFriends,
        _friendsError,
        _blockedUserIds
    ) { posts, friendIds, loading, err, blocked ->
        FriendsStreamBundle(
            posts = FeedLogic.mergeAndSortPosts(posts, blocked),
            friendIds = friendIds,
            isLoading = loading,
            error = err
        )
    }

    private val _actionsState = combine(
        _likedIds,
        _bookmarks,
        _savedPostCache,
        _busyLikeIds,
        _busyBookmarkIds
    ) { liked, bookmarks, savedCache, busyLikes, busyBookmarks ->
        val savedIds = bookmarks.map { it.postId.ifBlank { it.id } }.filter { it.isNotBlank() }.toSet()
        val entries = bookmarks.map { bm ->
            val id = bm.postId.ifBlank { bm.id }
            SavedPostEntry(postId = id, post = savedCache[id])
        }
        FeedActionBundle(
            liked = liked,
            savedIds = savedIds,
            savedEntries = entries,
            busyLikes = busyLikes,
            busyBookmarks = busyBookmarks
        )
    }

    val uiState: StateFlow<FeedUiState> = combine(
        _selectedTab,
        _streamState,
        _friendsState,
        _actionsState,
        combine(_statusMessage, _error, _blockedUserIds) { s, e, b -> Triple(s, e, b) }
    ) { tab, stream, friends, actions, meta ->
        val visibleExplore = stream.posts.filter { it.authorId !in meta.third }
        FeedUiState(
            selectedTab = tab,
            explorePosts = visibleExplore,
            friendsPosts = friends.posts,
            verifiedFriendIds = friends.friendIds,
            isLoadingFriends = friends.isLoading,
            friendsError = friends.error,
            savedEntries = actions.savedEntries,
            isLoading = !stream.loaded && !stream.failed,
            isLoadingMore = stream.loadingMore,
            hasMorePosts = stream.hasMore,
            usingSamplePosts = false,
            likedPostIds = actions.liked,
            savedPostIds = actions.savedIds,
            busyLikeIds = actions.busyLikes,
            busyBookmarkIds = actions.busyBookmarks,
            statusMessage = meta.first,
            errorMessage = meta.second
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = FeedUiState()
    )

    init {
        observeFeed()
        if (currentUserId.isNotBlank()) {
            observeUserBookmarks()
            observeVerifiedFriends()
            observeBlockedUsers()
        }
    }

    private fun observeFeed() {
        viewModelScope.launch {
            discoveryRepository.observePublicPosts(PAGE_SIZE)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    Log.w("FeedVM", "Failed observing public posts", firestoreError ?: error)
                    _livePostsFailed.value = true
                    _error.value = "Could not load public posts right now. Check your connection."
                }
                .collect { page ->
                    _latestPagePosts.value = page.posts
                    if (_olderPosts.value.isEmpty()) {
                        lastPageCursor = page.lastSnapshot
                        _hasMorePosts.value = page.hasMore
                    }
                    _livePostsLoaded.value = true
                    _livePostsFailed.value = false
                    hydrateLikesFor(page.posts.map { it.id })
                    // Keep cached saved posts up to date with live counts
                    val updatedCache = _savedPostCache.value.toMutableMap()
                    page.posts.forEach { p ->
                        if (p.id in updatedCache) updatedCache[p.id] = p
                    }
                    _savedPostCache.value = updatedCache
                }
        }
    }

    private fun observeUserBookmarks() {
        viewModelScope.launch {
            discoveryRepository.observeBookmarks(currentUserId, MAX_BOOKMARKS)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("FeedVM", "Failed observing bookmarks", fs ?: error)
                }
                .collect { list ->
                    _bookmarks.value = list
                    val ids = list.map { it.postId.ifBlank { it.id } }.filter { it.isNotBlank() }
                    val knownLive = (_latestPagePosts.value + _olderPosts.value).associateBy { it.id }
                    val toFetch = ids.filter { it !in _savedPostCache.value && it !in knownLive }
                    val prefilled = _savedPostCache.value.toMutableMap()
                    ids.forEach { id ->
                        knownLive[id]?.let { prefilled[id] = it }
                    }
                    _savedPostCache.value = prefilled
                    if (toFetch.isNotEmpty()) {
                        discoveryRepository.fetchPostsByIds(toFetch).onSuccess { fetched ->
                            val merged = _savedPostCache.value.toMutableMap()
                            merged.putAll(fetched)
                            _savedPostCache.value = merged
                            hydrateLikesFor(fetched.values.filterNotNull().map { it.id })
                        }
                    }
                }
        }
    }

    private fun observeVerifiedFriends() {
        val repo = inboxRepository ?: return
        viewModelScope.launch {
            repo.observeFriendships(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("FeedVM", "Failed observing friendships", fs ?: error)
                    _friendsError.value = "Could not load your verified friends list."
                    _isLoadingFriends.value = false
                }
                .collect { friendships ->
                    val friendIds = FeedLogic.extractVerifiedFriendUids(friendships, currentUserId)
                    _verifiedFriendIds.value = friendIds
                    if (friendIds.isEmpty()) {
                        lastLoadedFriendIds = emptyList()
                        _friendsPosts.value = emptyList()
                        _friendsError.value = null
                        _isLoadingFriends.value = false
                    } else if (friendIds != lastLoadedFriendIds) {
                        lastLoadedFriendIds = friendIds
                        loadFriendsPosts(friendIds)
                    }
                }
        }
    }

    private fun observeBlockedUsers() {
        val repo = userRepository ?: return
        viewModelScope.launch {
            repo.observeBlockedUsers(currentUserId)
                .catch { error ->
                    val fs = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fs == null && error is CancellationException) throw error
                    Log.w("FeedVM", "Failed observing blocked users", fs ?: error)
                }
                .collect { blocked ->
                    _blockedUserIds.value = blocked
                        .map { it.blockedUserId.ifBlank { it.id } }
                        .filter { it.isNotBlank() }
                        .toSet()
                }
        }
    }

    fun refreshFriendsFeed() {
        val ids = _verifiedFriendIds.value
        if (ids.isEmpty()) {
            _friendsPosts.value = emptyList()
            _friendsError.value = null
            _isLoadingFriends.value = false
            return
        }
        loadFriendsPosts(ids)
    }

    private fun loadFriendsPosts(friendIds: List<String>) {
        if (friendIds.isEmpty()) {
            _friendsPosts.value = emptyList()
            _isLoadingFriends.value = false
            return
        }
        viewModelScope.launch {
            _isLoadingFriends.value = true
            _friendsError.value = null
            discoveryRepository.fetchPublicPostsByAuthors(friendIds).fold(
                onSuccess = { posts ->
                    _friendsPosts.value = posts
                    _isLoadingFriends.value = false
                    hydrateLikesFor(posts.map { it.id })
                },
                onFailure = { err ->
                    _isLoadingFriends.value = false
                    _friendsError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not load posts from your verified friends."
                    )
                }
            )
        }
    }

    private fun hydrateLikesFor(postIds: List<String>) {
        val unchecked = postIds.filter { it.isNotBlank() && it !in likeCheckedIds }.distinct()
        if (unchecked.isEmpty()) return
        likeCheckedIds.addAll(unchecked)
        viewModelScope.launch {
            discoveryRepository.fetchLikedPostIds(unchecked).fold(
                onSuccess = { liked ->
                    if (liked.isNotEmpty()) {
                        _likedIds.value = _likedIds.value + liked
                    }
                },
                onFailure = {
                    likeCheckedIds.removeAll(unchecked.toSet())
                }
            )
        }
    }

    fun loadMorePosts() {
        val cursor = lastPageCursor ?: return
        if (_isLoadingMore.value || !_hasMorePosts.value) return
        viewModelScope.launch {
            _isLoadingMore.value = true
            discoveryRepository.loadMorePublicPosts(cursor, PAGE_SIZE).fold(
                onSuccess = { page ->
                    val existingIds = (_latestPagePosts.value + _olderPosts.value).map { it.id }.toSet()
                    val newOnes = page.posts.filter { it.id !in existingIds }
                    _olderPosts.value = _olderPosts.value + newOnes
                    if (page.lastSnapshot != null) lastPageCursor = page.lastSnapshot
                    _hasMorePosts.value = page.hasMore && newOnes.isNotEmpty()
                    _isLoadingMore.value = false
                    hydrateLikesFor(newOnes.map { it.id })
                },
                onFailure = { err ->
                    _isLoadingMore.value = false
                    _error.value = friendlyFirestoreErrorMessage(err, "Could not load more posts.")
                }
            )
        }
    }

    fun selectTab(tab: FeedTab) {
        _selectedTab.value = tab
    }

    fun toggleLike(postId: String) {
        if (postId.isBlank() || postId in _busyLikeIds.value) return
        val wasLiked = postId in _likedIds.value
        _busyLikeIds.value = _busyLikeIds.value + postId
        // Optimistic UI toggle; rolled back on failure
        _likedIds.value = if (wasLiked) _likedIds.value - postId else _likedIds.value + postId
        applyLocalLikeDelta(postId, if (wasLiked) -1L else 1L)

        viewModelScope.launch {
            val res = discoveryRepository.togglePostLike(postId)
            _busyLikeIds.value = _busyLikeIds.value - postId
            res.fold(
                onSuccess = { nowLiked ->
                    _likedIds.value = if (nowLiked) _likedIds.value + postId else _likedIds.value - postId
                    // Ensure server truth matches if optimistic assumption differed
                    if (nowLiked == wasLiked) {
                        applyLocalLikeDelta(postId, if (nowLiked) 1L else -1L)
                    }
                    likeCheckedIds.add(postId)
                },
                onFailure = { err ->
                    // Roll back optimistic state
                    _likedIds.value = if (wasLiked) _likedIds.value + postId else _likedIds.value - postId
                    applyLocalLikeDelta(postId, if (wasLiked) 1L else -1L)
                    _statusMessage.value = friendlyFirestoreErrorMessage(err, "Could not update like right now.")
                }
            )
        }
    }

    private fun applyLocalLikeDelta(postId: String, delta: Long) {
        _latestPagePosts.value = _latestPagePosts.value.map {
            if (it.id == postId) it.copy(likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
        }
        _olderPosts.value = _olderPosts.value.map {
            if (it.id == postId) it.copy(likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
        }
        _friendsPosts.value = _friendsPosts.value.map {
            if (it.id == postId) it.copy(likesCount = (it.likesCount + delta).coerceAtLeast(0L)) else it
        }
        val cached = _savedPostCache.value[postId]
        if (cached != null) {
            _savedPostCache.value = _savedPostCache.value + (
                postId to cached.copy(likesCount = (cached.likesCount + delta).coerceAtLeast(0L))
            )
        }
    }

    fun toggleSave(postId: String) {
        if (postId.isBlank() || postId in _busyBookmarkIds.value) return
        val currentlySaved = _bookmarks.value.any { it.postId == postId || it.id == postId }
        val targetSaved = !currentlySaved
        _busyBookmarkIds.value = _busyBookmarkIds.value + postId

        viewModelScope.launch {
            val res = discoveryRepository.setPostBookmarked(postId, targetSaved)
            _busyBookmarkIds.value = _busyBookmarkIds.value - postId
            res.fold(
                onSuccess = {
                    _statusMessage.value = if (targetSaved) "Saved to bookmarks" else "Removed from bookmarks"
                },
                onFailure = { err ->
                    _statusMessage.value = friendlyFirestoreErrorMessage(err, "Could not update bookmark.")
                }
            )
        }
    }

    fun removeDeletedBookmark(postId: String) {
        if (postId.isBlank() || postId in _busyBookmarkIds.value) return
        _busyBookmarkIds.value = _busyBookmarkIds.value + postId
        viewModelScope.launch {
            val res = discoveryRepository.setPostBookmarked(postId, bookmarked = false)
            _busyBookmarkIds.value = _busyBookmarkIds.value - postId
            _statusMessage.value = if (res.isSuccess) "Removed unavailable bookmark." else "Could not remove bookmark."
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun dismissError() {
        _error.value = null
    }

    private companion object {
        const val PAGE_SIZE = 20L
        const val MAX_BOOKMARKS = 50L
    }
}
