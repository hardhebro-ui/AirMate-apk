package com.example.map

import android.graphics.Bitmap
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.common.friendlyFirestoreErrorMessage
import com.example.data.SaathSampleData
import com.example.domain.EventCommentKind
import com.example.domain.EventInteractionPolicy
import com.example.domain.MeetupLifecycle
import com.example.events.EventFormState
import com.example.location.CoarseLocation
import com.example.location.LocalDeviceLocation
import com.example.location.LocationFetchResult
import com.example.location.LocationHelper
import com.example.models.CompanyActivity
import com.example.models.DistanceFilter
import com.example.models.EventAttendee
import com.example.models.EventComment
import com.example.models.EventInvitation
import com.example.models.MapMarkerItem
import com.example.models.SocialEvent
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

data class MapUiState(
    val currentUserId: String = "",
    val selectedFilter: MapFilterChip = MapFilterChip.ALL,
    val selectedCategory: MapCategorySubFilter = MapCategorySubFilter.ALL,
    val distanceFilter: DistanceFilter = DistanceFilter.KM_10,
    val showPastAndCancelled: Boolean = false,
    val searchQuery: String = "",
    val isListMode: Boolean = false,
    val allowSampleFallback: Boolean = false,
    val usingSampleData: Boolean = false,
    val centerLat: Double = SaathSampleData.DEFAULT_CENTER_LAT,
    val centerLng: Double = SaathSampleData.DEFAULT_CENTER_LNG,
    /** Device-local accurate fix used solely for local My Location camera & indicator. Never written to Firestore. */
    val localDeviceLocation: LocalDeviceLocation? = null,
    val isUsingFallbackLocation: Boolean = true,
    val locationPermissionGranted: Boolean = false,
    val locationLabel: String = "Preview city (approx. area)",
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val liveEventsCount: Int = 0,
    val eligibleEvents: List<SocialEvent> = emptyList(),
    val eventsReturnedCount: Int = 0,
    val eventsRawDocCount: Int = 0,
    val eventsSkippedMalformedCount: Int = 0,
    val eventsFromCache: Boolean = false,
    val eventsOutsideRadiusCount: Int = 0,
    val nearestOutsideDistanceKm: Double? = null,
    val nearestOutsideAreaLabel: String? = null,
    val nearestOutsideIsFallback: Boolean = false,
    val eventsExcludedEndedOrCancelled: Int = 0,
    val eventsExcludedInvalidCoords: Int = 0,
    val eventsExcludedBlocked: Int = 0,
    val eventsErrorCode: String? = null,
    val eventsErrorMessage: String? = null,
    val liveActivitiesCount: Int = 0,
    val livePeopleCount: Int = 0,
    val markers: List<MapMarkerItem> = emptyList(),
    val selectedMarker: MapMarkerItem? = null,
    val myAttendance: EventAttendee? = null,
    val eventAttendees: List<EventAttendee> = emptyList(),
    val eventInvitations: List<EventInvitation> = emptyList(),
    val eventComments: List<EventComment> = emptyList(),
    val commentsLoading: Boolean = false,
    val commentsHasMore: Boolean = false,
    val commentsError: String? = null,
    val selectedEventBanner: Bitmap? = null,
    val selectedPersonAvatar: Bitmap? = null,
    val editEventError: String? = null,
    val editActivityError: String? = null,
    val isActionInProgress: Boolean = false,
    val nowMillis: Long = System.currentTimeMillis(),
    val blockedUserIds: Set<String> = emptySet(),
    val placesSearchState: PlacesSearchUiState = PlacesSearchUiState(),
    val selectedPlace: SelectedMapPlace? = null,
    val placeCameraRequest: PlaceCameraRequest? = null
) {
    val hasActiveFilters: Boolean
        get() = selectedFilter != MapFilterChip.ALL ||
            selectedCategory != MapCategorySubFilter.ALL ||
            distanceFilter != DistanceFilter.KM_10 ||
            showPastAndCancelled ||
            searchQuery.isNotBlank()

    val hasEventsQueryError: Boolean
        get() = eventsErrorCode != null
}

private data class MapControlsState(
    val selectedFilter: MapFilterChip = MapFilterChip.ALL,
    val selectedCategory: MapCategorySubFilter = MapCategorySubFilter.ALL,
    val distanceFilter: DistanceFilter = DistanceFilter.KM_10,
    val showPastAndCancelled: Boolean = false,
    val searchQuery: String = "",
    val isListMode: Boolean = false,
    val allowSampleFallback: Boolean = false,
    val centerLat: Double = SaathSampleData.DEFAULT_CENTER_LAT,
    val centerLng: Double = SaathSampleData.DEFAULT_CENTER_LNG,
    val localDeviceLocation: LocalDeviceLocation? = null,
    val isUsingFallbackLocation: Boolean = true,
    val locationPermissionGranted: Boolean = false,
    val locationLabel: String = "Preview city (approx. area)",
    val selectedMarker: MapMarkerItem? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val eventsErrorCode: String? = null,
    val eventsErrorMessage: String? = null,
    val eventsRawDocCount: Int = 0,
    val eventsSkippedMalformedCount: Int = 0,
    val eventsFromCache: Boolean = false,
    val isRefreshing: Boolean = false,
    val editEventError: String? = null,
    val editActivityError: String? = null,
    val isActionInProgress: Boolean = false
)

private data class DiscoveryLoadFlags(
    val eventsLoaded: Boolean = false,
    val activitiesLoaded: Boolean = false,
    val peopleLoaded: Boolean = false,
    val eventsError: Boolean = false,
    val activitiesError: Boolean = false,
    val peopleError: Boolean = false
) {
    val isLoading: Boolean
        get() = !((eventsLoaded || eventsError) && (activitiesLoaded || activitiesError) && (peopleLoaded || peopleError))
}

private data class EventDetailState(
    val myAttendance: EventAttendee? = null,
    val attendees: List<EventAttendee> = emptyList(),
    val invitations: List<EventInvitation> = emptyList(),
    val comments: List<EventComment> = emptyList(),
    val commentsLoading: Boolean = false,
    val commentsHasMore: Boolean = false,
    val commentsError: String? = null,
    val bannerBitmap: Bitmap? = null,
    val personAvatarBitmap: Bitmap? = null
)

private data class PlacesUiBundle(
    val searchState: PlacesSearchUiState = PlacesSearchUiState(),
    val selectedPlace: SelectedMapPlace? = null,
    val cameraRequest: PlaceCameraRequest? = null
)

private object UnavailablePlacesDataSource : PlacesSearchDataSource {
    override fun isAvailable(): Boolean = false
    override suspend fun autocomplete(
        query: String,
        viewportBounds: MapViewportBounds?,
        sessionToken: String
    ): Result<List<PlaceSuggestion>> = Result.failure(PlacesSdkException(PlacesSearchError.ApiKeyMissing))

    override suspend fun fetchPlaceDetails(
        placeId: String,
        sessionToken: String
    ): Result<SelectedMapPlace> = Result.failure(PlacesSdkException(PlacesSearchError.ApiKeyMissing))
}

class MapViewModel(
    private val discoveryRepository: DiscoveryRepository,
    private val inboxRepository: InboxRepository,
    private val userRepository: UserRepository,
    private val currentUserId: String,
    placesSearchDataSource: PlacesSearchDataSource? = null
) : ViewModel() {

    private val placesController = PlacesSearchController(
        dataSource = placesSearchDataSource ?: UnavailablePlacesDataSource,
        scope = viewModelScope
    )

    private val _controls = MutableStateFlow(MapControlsState())
    private val _liveEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _liveActivities = MutableStateFlow<List<CompanyActivity>>(emptyList())
    private val _livePeople = MutableStateFlow<List<UserAvailability>>(emptyList())
    private val _blockedUserIds = MutableStateFlow<Set<String>>(emptySet())
    private val _nowMillis = MutableStateFlow(System.currentTimeMillis())
    private val _loadFlags = MutableStateFlow(DiscoveryLoadFlags())

    private val _myAttendance = MutableStateFlow<EventAttendee?>(null)
    private val _eventAttendees = MutableStateFlow<List<EventAttendee>>(emptyList())
    private val _eventInvitations = MutableStateFlow<List<EventInvitation>>(emptyList())
    private val _eventComments = MutableStateFlow<List<EventComment>>(emptyList())
    private val _commentsLoading = MutableStateFlow(false)
    private val _commentsHasMore = MutableStateFlow(false)
    private val _commentsError = MutableStateFlow<String?>(null)
    private val _selectedEventBanner = MutableStateFlow<Bitmap?>(null)
    private val _selectedPersonAvatar = MutableStateFlow<Bitmap?>(null)
    private var commentsLimit: Long = DEFAULT_COMMENTS_PAGE_SIZE
    private var observedCommentsEventId: String? = null

    private var eventsStreamJob: Job? = null
    private var activitiesStreamJob: Job? = null
    private var peopleStreamJob: Job? = null
    private var blockedStreamJob: Job? = null
    private var lastFilterLogSignature: String = ""

    private var myAttendanceJob: Job? = null
    private var attendeesListJob: Job? = null
    private var invitationsJob: Job? = null
    private var commentsJob: Job? = null
    private var mediaFetchJob: Job? = null

    private val _detailTop = combine(
        _myAttendance,
        _eventAttendees,
        _eventInvitations,
        _eventComments
    ) { mine, att, inv, com ->
        EventDetailState(myAttendance = mine, attendees = att, invitations = inv, comments = com)
    }

    private val _commentsMeta = combine(_commentsLoading, _commentsHasMore, _commentsError) { loading, hasMore, err ->
        Triple(loading, hasMore, err)
    }

    private val _detailState = combine(
        _detailTop,
        _commentsMeta,
        _selectedEventBanner,
        _selectedPersonAvatar
    ) { top, meta, banner, avatar ->
        top.copy(
            commentsLoading = meta.first,
            commentsHasMore = meta.second,
            commentsError = meta.third,
            bannerBitmap = banner,
            personAvatarBitmap = avatar
        )
    }

    private val _streamsData = combine(
        _liveEvents,
        _liveActivities,
        _livePeople,
        _blockedUserIds,
        _nowMillis
    ) { ev, act, ppl, blocked, now ->
        DiscoveryStreamsBundle(ev, act, ppl, blocked, now)
    }

    private val _placesBundle = combine(
        placesController.searchState,
        placesController.selectedPlace,
        placesController.placeCameraRequest
    ) { searchState, selectedPlace, cameraRequest ->
        PlacesUiBundle(searchState, selectedPlace, cameraRequest)
    }

    val uiState: StateFlow<MapUiState> = combine(
        _controls,
        _streamsData,
        _loadFlags,
        _detailState,
        _placesBundle
    ) { ctrl, streams, flags, detail, places ->
        val eventFilterResult = EventDiscoveryFilter.filterEvents(
            rawEvents = streams.events,
            blockedUserIds = streams.blockedUserIds,
            centerLat = ctrl.centerLat,
            centerLng = ctrl.centerLng,
            radiusKm = ctrl.distanceFilter.km,
            selectedFilter = ctrl.selectedFilter,
            selectedCategory = ctrl.selectedCategory,
            searchQuery = ctrl.searchQuery,
            showPastAndCancelled = ctrl.showPastAndCancelled,
            nowMillis = streams.nowMillis
        )
        val events = eventFilterResult.eligibleEvents
        val activities = streams.activities.filter { act ->
            if (act.creatorId in streams.blockedUserIds) return@filter false
            val expMillis = act.expiresAt?.toDate()?.time
            expMillis == null || expMillis > streams.nowMillis
        }
        val optedInLivePeople = streams.people.filter { p ->
            p.userId !in streams.blockedUserIds &&
                MeetupLifecycle.isAvailabilityActive(
                    optedIn = p.optedIn,
                    expiresAtMillis = p.expiresAt?.toDate()?.time,
                    nowMillis = streams.nowMillis
                )
        }

        val showSampleEvents = ctrl.allowSampleFallback && events.isEmpty() && (flags.eventsLoaded || flags.eventsError)
        val showSampleActivities = ctrl.allowSampleFallback && activities.isEmpty() && (flags.activitiesLoaded || flags.activitiesError)
        val showSamplePeople = ctrl.allowSampleFallback && optedInLivePeople.isEmpty() && (flags.peopleLoaded || flags.peopleError)

        val effectiveEventMarkers = if (showSampleEvents) {
            EventDiscoveryFilter.filterEvents(
                rawEvents = SaathSampleData.sampleEvents,
                blockedUserIds = emptySet(),
                centerLat = ctrl.centerLat,
                centerLng = ctrl.centerLng,
                radiusKm = ctrl.distanceFilter.km,
                selectedFilter = ctrl.selectedFilter,
                selectedCategory = ctrl.selectedCategory,
                searchQuery = ctrl.searchQuery,
                showPastAndCancelled = ctrl.showPastAndCancelled,
                nowMillis = streams.nowMillis
            ).markers
        } else {
            eventFilterResult.markers
        }

        val stats = eventFilterResult.stats
        if (flags.eventsLoaded) {
            val sig = "${stats.totalReceived}|${stats.includedCount}|${stats.excludedNonPublic}|${stats.excludedBlocked}|${stats.excludedEndedOrCancelled}|${stats.excludedInvalidCoords}|${stats.excludedOutsideRadius}|${stats.excludedByLayer}|${stats.excludedByCategory}|${stats.excludedBySearch}|${stats.nearestOutsideDistanceKm}|${ctrl.distanceFilter.km}|${ctrl.showPastAndCancelled}|${ctrl.isUsingFallbackLocation}"
            if (sig != lastFilterLogSignature) {
                lastFilterLogSignature = sig
                Log.i(
                    DiscoveryRepository.DISCOVERY_LOG_TAG,
                    "stage=discovery_filter returned=${stats.totalReceived} included=${stats.includedCount} excludedNonPublic=${stats.excludedNonPublic} excludedBlocked=${stats.excludedBlocked} excludedEndedOrCancelled=${stats.excludedEndedOrCancelled} excludedInvalidCoords=${stats.excludedInvalidCoords} excludedOutsideRadius=${stats.excludedOutsideRadius} nearestOutsideKm=${stats.nearestOutsideDistanceKm} nearestFallback=${stats.nearestOutsideIsFallback} excludedLayer=${stats.excludedByLayer} excludedCategory=${stats.excludedByCategory} excludedSearch=${stats.excludedBySearch} radiusKm=${ctrl.distanceFilter.km} showPast=${ctrl.showPastAndCancelled} fallbackCenter=${ctrl.isUsingFallbackLocation}"
                )
            }
        }

        val allActivities = if (showSampleActivities) SaathSampleData.sampleActivities else activities
        val allPeople = if (showSamplePeople) SaathSampleData.sampleAvailablePeople else optedInLivePeople

        val activityMarkers = allActivities.map { act ->
            val d = if (act.sampleData) act.distanceKm else LocationHelper.haversineKm(ctrl.centerLat, ctrl.centerLng, act.coarseLat, act.coarseLng)
            MapMarkerItem.ActivityMarker(act.copy(distanceKm = d))
        }
        val peopleMarkers = allPeople
            .filter { it.optedIn }
            .map { p ->
                val d = if (p.sampleData) p.distanceKm else LocationHelper.haversineKm(ctrl.centerLat, ctrl.centerLng, p.coarseLat, p.coarseLng)
                MapMarkerItem.PersonMarker(p.copy(distanceKm = d))
            }

        val otherCombined = (activityMarkers + peopleMarkers).filter { item ->
            val matchesDistance = item.distanceKm.isFinite() && item.distanceKm <= ctrl.distanceFilter.km
            val matchesLayer = when (ctrl.selectedFilter) {
                MapFilterChip.ALL -> true
                MapFilterChip.EVENTS -> false
                MapFilterChip.COMPANY -> item is MapMarkerItem.ActivityMarker
                MapFilterChip.AVAILABLE -> item is MapMarkerItem.PersonMarker
            }
            val matchesCategory = if (ctrl.selectedCategory == MapCategorySubFilter.ALL) {
                true
            } else {
                val catName = ctrl.selectedCategory.name
                when (item) {
                    is MapMarkerItem.EventMarker -> false
                    is MapMarkerItem.ActivityMarker -> item.activity.category.equals(catName, ignoreCase = true)
                    is MapMarkerItem.PersonMarker -> item.availability.mood.equals(catName, ignoreCase = true) ||
                        item.availability.mood.equals(ctrl.selectedCategory.label, ignoreCase = true)
                }
            }
            val q = ctrl.searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                item.title.contains(q, ignoreCase = true) ||
                item.categoryName.contains(q, ignoreCase = true) ||
                when (item) {
                    is MapMarkerItem.EventMarker -> false
                    is MapMarkerItem.ActivityMarker -> item.activity.areaLabel.contains(q, ignoreCase = true) ||
                        item.activity.description.contains(q, ignoreCase = true) ||
                        item.activity.creatorName.contains(q, ignoreCase = true)
                    is MapMarkerItem.PersonMarker -> item.availability.areaLabel.contains(q, ignoreCase = true) ||
                        item.availability.mood.contains(q, ignoreCase = true) ||
                        item.availability.note.contains(q, ignoreCase = true)
                }
            matchesDistance && matchesLayer && matchesCategory && matchesQuery
        }

        // Single source of truth: Map view and List view both render this exact filtered list.
        val combined = (effectiveEventMarkers + otherCombined).sortedBy { it.distanceKm }

        val anySampleShown = combined.any {
            when (it) {
                is MapMarkerItem.EventMarker -> it.event.sampleData
                is MapMarkerItem.ActivityMarker -> it.activity.sampleData
                is MapMarkerItem.PersonMarker -> it.availability.sampleData
            }
        } || (ctrl.allowSampleFallback && (showSampleEvents || showSampleActivities || showSamplePeople))

        // Keep open bottom sheet synced with live attendee counts, statuses, and spots
        val refreshedSelected = when (val sel = ctrl.selectedMarker) {
            is MapMarkerItem.EventMarker -> {
                val live = streams.events.firstOrNull { it.id == sel.event.id && sel.event.id.isNotBlank() }
                if (live != null) MapMarkerItem.EventMarker(live.copy(distanceKm = sel.event.distanceKm)) else sel
            }
            is MapMarkerItem.ActivityMarker -> {
                val live = streams.activities.firstOrNull { it.id == sel.activity.id && sel.activity.id.isNotBlank() }
                if (live != null) MapMarkerItem.ActivityMarker(live.copy(distanceKm = sel.activity.distanceKm)) else sel
            }
            is MapMarkerItem.PersonMarker -> {
                val live = streams.people.firstOrNull { it.userId == sel.availability.userId && sel.availability.userId.isNotBlank() }
                if (live != null) MapMarkerItem.PersonMarker(live.copy(distanceKm = sel.availability.distanceKm)) else sel
            }
            null -> null
        }

        MapUiState(
            currentUserId = currentUserId,
            selectedFilter = ctrl.selectedFilter,
            selectedCategory = ctrl.selectedCategory,
            distanceFilter = ctrl.distanceFilter,
            showPastAndCancelled = ctrl.showPastAndCancelled,
            searchQuery = ctrl.searchQuery,
            isListMode = ctrl.isListMode,
            allowSampleFallback = ctrl.allowSampleFallback,
            usingSampleData = anySampleShown,
            centerLat = ctrl.centerLat,
            centerLng = ctrl.centerLng,
            localDeviceLocation = ctrl.localDeviceLocation,
            isUsingFallbackLocation = ctrl.isUsingFallbackLocation,
            locationPermissionGranted = ctrl.locationPermissionGranted,
            locationLabel = ctrl.locationLabel,
            isLoading = flags.isLoading,
            isRefreshing = ctrl.isRefreshing,
            errorMessage = ctrl.errorMessage,
            statusMessage = ctrl.statusMessage,
            liveEventsCount = events.size,
            eligibleEvents = events,
            eventsReturnedCount = stats.totalReceived,
            eventsRawDocCount = ctrl.eventsRawDocCount,
            eventsSkippedMalformedCount = ctrl.eventsSkippedMalformedCount,
            eventsFromCache = ctrl.eventsFromCache,
            eventsOutsideRadiusCount = stats.excludedOutsideRadius,
            nearestOutsideDistanceKm = stats.nearestOutsideDistanceKm,
            nearestOutsideAreaLabel = stats.nearestOutsideAreaLabel,
            nearestOutsideIsFallback = stats.nearestOutsideIsFallback,
            eventsExcludedEndedOrCancelled = stats.excludedEndedOrCancelled,
            eventsExcludedInvalidCoords = stats.excludedInvalidCoords,
            eventsExcludedBlocked = stats.excludedBlocked,
            eventsErrorCode = ctrl.eventsErrorCode,
            eventsErrorMessage = ctrl.eventsErrorMessage,
            liveActivitiesCount = activities.size,
            livePeopleCount = optedInLivePeople.size,
            markers = combined,
            selectedMarker = refreshedSelected,
            myAttendance = detail.myAttendance,
            eventAttendees = detail.attendees.filter { it.userId !in streams.blockedUserIds },
            eventInvitations = detail.invitations,
            eventComments = detail.comments.filter { it.authorId !in streams.blockedUserIds },
            commentsLoading = detail.commentsLoading,
            commentsHasMore = detail.commentsHasMore,
            commentsError = detail.commentsError,
            selectedEventBanner = detail.bannerBitmap,
            selectedPersonAvatar = detail.personAvatarBitmap,
            editEventError = ctrl.editEventError,
            editActivityError = ctrl.editActivityError,
            isActionInProgress = ctrl.isActionInProgress,
            nowMillis = streams.nowMillis,
            blockedUserIds = streams.blockedUserIds,
            placesSearchState = places.searchState,
            selectedPlace = places.selectedPlace,
            placeCameraRequest = places.cameraRequest
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = MapUiState(currentUserId = currentUserId)
    )

    init {
        observeLiveCollections()
        startExpiryTicker()
    }

    private fun startExpiryTicker() {
        viewModelScope.launch {
            while (isActive) {
                delay(60_000L)
                _nowMillis.value = System.currentTimeMillis()
            }
        }
    }

    private fun observeLiveCollections() {
        eventsStreamJob?.cancel()
        activitiesStreamJob?.cancel()
        peopleStreamJob?.cancel()
        blockedStreamJob?.cancel()

        eventsStreamJob = viewModelScope.launch {
            discoveryRepository.observePublicEventsWithMeta()
                .catch { error -> handleStreamError("events", error) }
                .collect { snapshotResult ->
                    _liveEvents.value = snapshotResult.events
                    _loadFlags.value = _loadFlags.value.copy(eventsLoaded = true, eventsError = false)
                    _controls.value = _controls.value.copy(
                        eventsErrorCode = null,
                        eventsErrorMessage = null,
                        eventsRawDocCount = snapshotResult.rawDocCount,
                        eventsSkippedMalformedCount = snapshotResult.skippedMalformedCount,
                        eventsFromCache = snapshotResult.fromCache,
                        isRefreshing = false
                    )
                }
        }
        activitiesStreamJob = viewModelScope.launch {
            discoveryRepository.observeOpenActivities()
                .catch { error -> handleStreamError("activities", error) }
                .collect {
                    _liveActivities.value = it
                    _loadFlags.value = _loadFlags.value.copy(activitiesLoaded = true, activitiesError = false)
                }
        }
        peopleStreamJob = viewModelScope.launch {
            discoveryRepository.observeOptedInPeople()
                .catch { error -> handleStreamError("userAvailability", error) }
                .collect {
                    _livePeople.value = it
                    _loadFlags.value = _loadFlags.value.copy(peopleLoaded = true, peopleError = false)
                }
        }
        if (currentUserId.isNotBlank()) {
            blockedStreamJob = viewModelScope.launch {
                userRepository.observeBlockedUsers(currentUserId)
                    .catch { error -> Log.w(TAG, "Error observing blocked users", error) }
                    .collect { list ->
                        _blockedUserIds.value = list.map { it.blockedUserId.ifBlank { it.id } }.filter { it.isNotBlank() }.toSet()
                    }
            }
        }
    }

    /**
     * Cancels and re-subscribes all live Firestore discovery listeners.
     * Clears prior error state so transient network/permission failures can recover cleanly.
     */
    fun refreshDiscovery() {
        Log.i(DiscoveryRepository.DISCOVERY_LOG_TAG, "stage=discovery_manual_refresh")
        lastFilterLogSignature = ""
        _controls.value = _controls.value.copy(
            isRefreshing = true,
            errorMessage = null,
            eventsErrorCode = null,
            eventsErrorMessage = null,
            eventsRawDocCount = 0,
            eventsSkippedMalformedCount = 0,
            eventsFromCache = false
        )
        _loadFlags.value = DiscoveryLoadFlags()
        observeLiveCollections()
    }

    /**
     * Automatically re-subscribes discovery listeners when returning to the screen after a transient error.
     */
    fun retryDiscoveryIfErrored() {
        val flags = _loadFlags.value
        if (flags.eventsError || flags.activitiesError || flags.peopleError || _controls.value.eventsErrorCode != null) {
            Log.i(DiscoveryRepository.DISCOVERY_LOG_TAG, "stage=discovery_auto_retry_on_resume")
            refreshDiscovery()
        }
    }

    private fun handleStreamError(collection: String, error: Throwable) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val root = firestoreError ?: error
        val errorCode = firestoreError?.code?.name ?: "UNKNOWN"
        Log.e(
            DiscoveryRepository.DISCOVERY_LOG_TAG,
            "stage=discovery_stream_error collection=$collection firestoreCode=$errorCode errorClass=${root.javaClass.simpleName}"
        )
        _loadFlags.value = when (collection) {
            "events" -> _loadFlags.value.copy(eventsError = true)
            "activities" -> _loadFlags.value.copy(activitiesError = true)
            "userAvailability" -> _loadFlags.value.copy(peopleError = true)
            else -> _loadFlags.value
        }
        val friendly = friendlyFirestoreErrorMessage(
            root,
            "Some live discovery data could not be loaded right now ($errorCode)."
        )
        if (collection == "events") {
            _liveEvents.value = emptyList()
        }
        _controls.value = _controls.value.copy(
            isRefreshing = false,
            errorMessage = friendly,
            eventsErrorCode = if (collection == "events") errorCode else _controls.value.eventsErrorCode,
            eventsErrorMessage = if (collection == "events") friendly else _controls.value.eventsErrorMessage
        )
    }

    fun selectFilter(filter: MapFilterChip) { _controls.value = _controls.value.copy(selectedFilter = filter) }
    fun selectCategory(category: MapCategorySubFilter) { _controls.value = _controls.value.copy(selectedCategory = category) }
    fun selectDistance(distance: DistanceFilter) { _controls.value = _controls.value.copy(distanceFilter = distance) }
    fun setShowPastAndCancelled(show: Boolean) { _controls.value = _controls.value.copy(showPastAndCancelled = show) }
    fun toggleShowPastAndCancelled() { _controls.value = _controls.value.copy(showPastAndCancelled = !_controls.value.showPastAndCancelled) }
    fun updateSearchQuery(query: String) {
        _controls.value = _controls.value.copy(searchQuery = query)
        placesController.onQueryChanged(query)
    }

    fun onMapViewportBoundsChanged(bounds: MapViewportBounds?) {
        placesController.onViewportBoundsChanged(bounds)
    }

    fun selectPlaceSuggestion(
        suggestion: PlaceSuggestion,
        onPlaceSelected: () -> Unit = {}
    ) {
        placesController.selectSuggestion(suggestion) { place, _ ->
            _controls.value = _controls.value.copy(
                searchQuery = place.name,
                isListMode = false
            )
            onPlaceSelected()
        }
    }

    fun clearSearch() {
        _controls.value = _controls.value.copy(searchQuery = "")
        placesController.clearSearch()
    }

    fun clearSelectedPlace() {
        placesController.clearSelectedPlace()
    }

    fun resetFilters() {
        _controls.value = _controls.value.copy(
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            distanceFilter = DistanceFilter.KM_10,
            showPastAndCancelled = false,
            searchQuery = ""
        )
        placesController.clearSearch()
    }
    fun expandRadiusToMax() { _controls.value = _controls.value.copy(distanceFilter = DistanceFilter.KM_25) }
    fun toggleListMode() { _controls.value = _controls.value.copy(isListMode = !_controls.value.isListMode) }
    fun toggleSampleData(enabled: Boolean) { _controls.value = _controls.value.copy(allowSampleFallback = enabled) }

    fun openEventById(eventId: String) {
        viewModelScope.launch {
            val res = discoveryRepository.getEventById(eventId)
            res.fold(
                onSuccess = { ev ->
                    if (ev != null) {
                        selectMarker(MapMarkerItem.EventMarker(ev))
                    } else {
                        _controls.value = _controls.value.copy(statusMessage = "Event not found or unavailable.")
                    }
                },
                onFailure = { err ->
                    _controls.value = _controls.value.copy(
                        statusMessage = friendlyFirestoreErrorMessage(err, "You don't have access to this event.")
                    )
                }
            )
        }
    }

    fun selectMarker(marker: MapMarkerItem?) {
        _controls.value = _controls.value.copy(selectedMarker = marker, editEventError = null, editActivityError = null)
        myAttendanceJob?.cancel()
        attendeesListJob?.cancel()
        invitationsJob?.cancel()
        commentsJob?.cancel()
        mediaFetchJob?.cancel()

        _myAttendance.value = null
        _eventAttendees.value = emptyList()
        _eventInvitations.value = emptyList()
        _eventComments.value = emptyList()
        _commentsLoading.value = false
        _commentsHasMore.value = false
        _commentsError.value = null
        commentsLimit = DEFAULT_COMMENTS_PAGE_SIZE
        observedCommentsEventId = null
        _selectedEventBanner.value = null
        _selectedPersonAvatar.value = null

        when (marker) {
            is MapMarkerItem.EventMarker -> {
                val event = marker.event
                if (!event.sampleData && event.id.isNotBlank()) {
                    val isHost = event.hostId == currentUserId
                    if (!isHost && currentUserId.isNotBlank()) {
                        myAttendanceJob = viewModelScope.launch {
                            discoveryRepository.observeMyEventAttendance(event.id, currentUserId)
                                .catch { err -> Log.w(TAG, "Failed observing my RSVP", err) }
                                .collect { _myAttendance.value = it }
                        }
                    }
                    attendeesListJob = viewModelScope.launch {
                        discoveryRepository.observeEventAttendees(event.id, hostView = isHost)
                            .catch { err -> Log.w(TAG, "Failed observing event attendees", err) }
                            .collect { _eventAttendees.value = it }
                    }
                    if (isHost && currentUserId.isNotBlank()) {
                        invitationsJob = viewModelScope.launch {
                            discoveryRepository.observeEventInvitations(event.id, currentUserId)
                                .catch { err -> Log.w(TAG, "Failed observing event invitations", err) }
                                .collect { _eventInvitations.value = it }
                        }
                    }
                    observedCommentsEventId = event.id
                    subscribeToEventComments(event.id, commentsLimit)
                    // Lazy-load Base64 event banner only when opening EventDetailSheet
                    if (event.hasBanner || event.bannerUrl == null) {
                        mediaFetchJob = viewModelScope.launch {
                            discoveryRepository.getEventBannerBitmap(event.id)
                                .onSuccess { bmp -> _selectedEventBanner.value = bmp }
                        }
                    }
                }
            }
            is MapMarkerItem.PersonMarker -> {
                val person = marker.availability
                // Lazy-load Base64 profile avatar only when opening PersonPreviewSheet (never on map markers)
                if (!person.sampleData && person.userId.isNotBlank()) {
                    mediaFetchJob = viewModelScope.launch {
                        userRepository.getProfileImageBitmap(person.userId)
                            .onSuccess { bmp -> _selectedPersonAvatar.value = bmp }
                    }
                }
            }
            else -> Unit
        }
    }

    fun onLocationResult(result: LocationFetchResult) {
        when (result) {
            is LocationFetchResult.Success -> onLocationUpdated(
                granted = true,
                coarse = result.location,
                localDevice = result.localDevice
            )
            LocationFetchResult.PermissionDenied -> onLocationUpdated(
                granted = false,
                coarse = null,
                localDevice = null
            )
            LocationFetchResult.LocationDisabled -> {
                _controls.value = _controls.value.copy(
                    locationPermissionGranted = true,
                    localDeviceLocation = null,
                    locationLabel = "Device location off • Preview area"
                )
            }
            LocationFetchResult.Unavailable -> {
                _controls.value = _controls.value.copy(
                    locationPermissionGranted = true,
                    locationLabel = "Approx. area pending GPS/network"
                )
            }
        }
    }

    fun onLocationUpdated(
        granted: Boolean,
        coarse: CoarseLocation?,
        localDevice: LocalDeviceLocation? = null
    ) {
        // Public discovery center ALWAYS stores the coarsened (~1.1 km) coordinate only.
        _controls.value = _controls.value.copy(
            locationPermissionGranted = granted,
            centerLat = coarse?.lat ?: _controls.value.centerLat,
            centerLng = coarse?.lng ?: _controls.value.centerLng,
            localDeviceLocation = if (granted) (localDevice ?: _controls.value.localDeviceLocation) else null,
            isUsingFallbackLocation = if (coarse != null) false else _controls.value.isUsingFallbackLocation,
            locationLabel = coarse?.label ?: if (granted) "Approx. area active" else "Location off • Preview city"
        )
    }

    fun joinOrRequestEvent(event: SocialEvent, displayName: String, photoUrl: String?) {
        if (event.sampleData || event.id.isBlank()) {
            _controls.value = _controls.value.copy(statusMessage = "Sample preview only — create or select a live event to RSVP.")
            return
        }
        if (event.hostId == currentUserId) {
            _controls.value = _controls.value.copy(statusMessage = "You are hosting this event.")
            return
        }
        if (event.status != "ACTIVE") {
            _controls.value = _controls.value.copy(statusMessage = "This event is no longer accepting RSVPs.")
            return
        }
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = discoveryRepository.joinOrRequestEvent(event, displayName, photoUrl)
            val msg = if (result.isSuccess) {
                if (result.getOrNull() == "REQUESTED") "Join request sent! Waiting for host approval."
                else "You joined ${event.title}."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not update event RSVP.")
                } ?: "Could not update event RSVP."
            }
            _controls.value = _controls.value.copy(isActionInProgress = false, statusMessage = msg)
        }
    }

    fun leaveEvent(event: SocialEvent) {
        if (event.sampleData || event.id.isBlank() || _controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = discoveryRepository.leaveEvent(event.id)
            val msg = if (result.isSuccess) "You left ${event.title}."
            else result.exceptionOrNull()?.let {
                friendlyFirestoreErrorMessage(it, "Could not leave this event.")
            } ?: "Could not leave this event."
            _controls.value = _controls.value.copy(isActionInProgress = false, statusMessage = msg)
        }
    }

    fun respondToEventAttendee(eventId: String, attendeeUid: String, approve: Boolean) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = discoveryRepository.respondToEventAttendee(eventId, attendeeUid, approve)
            val msg = if (result.isSuccess) {
                if (approve) "Attendee approved." else "Attendee declined."
            } else {
                result.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not update attendee status.")
                } ?: "Could not update attendee status."
            }
            _controls.value = _controls.value.copy(isActionInProgress = false, statusMessage = msg)
        }
    }

    fun saveEditedEvent(event: SocialEvent, form: EventFormState, onSuccess: () -> Unit) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true, editEventError = null)
            val result = discoveryRepository.updateEvent(
                eventId = event.id,
                title = form.title,
                description = form.description,
                category = form.category,
                areaLabel = form.areaLabel,
                maxAttendees = form.parsedMaxAttendees(),
                scheduledLabel = form.computedScheduledLabel(),
                requiresApproval = form.requiresApproval,
                visibility = form.visibility,
                startTimeMillis = form.startTimeMillis,
                endTimeMillis = form.endTimeMillis,
                venueLabel = form.venueLabel,
                contributionDetails = form.contributionDetails,
                rules = form.rules,
                newBanner = form.newEncodedBanner,
                removeBanner = form.bannerRemoved,
                currentHasBanner = event.hasBanner,
                coarseLat = if (form.hasExplicitPin) form.pickedLat else null,
                coarseLng = if (form.hasExplicitPin) form.pickedLng else null
            )
            if (result.isSuccess) {
                val updatedCoords = if (form.hasExplicitPin && form.pickedLat != null && form.pickedLng != null) {
                    LocationHelper.coarsenEventPin(form.pickedLat, form.pickedLng)
                } else {
                    event.coarseLat to event.coarseLng
                }
                val updatedEvent = event.copy(
                    title = form.title.trim(),
                    description = form.description.trim(),
                    category = form.category.name,
                    areaLabel = form.areaLabel.trim(),
                    coarseLat = updatedCoords.first,
                    coarseLng = updatedCoords.second,
                    maxAttendees = form.parsedMaxAttendees(),
                    scheduledLabel = form.computedScheduledLabel(),
                    requiresApproval = form.requiresApproval,
                    visibility = form.visibility,
                    startTimeMillis = form.startTimeMillis,
                    endTimeMillis = form.endTimeMillis,
                    venueLabel = form.venueLabel.trim().takeIf { it.isNotEmpty() },
                    contributionDetails = form.contributionDetails.trim().takeIf { it.isNotEmpty() },
                    rules = form.rules.trim().takeIf { it.isNotEmpty() },
                    hasBanner = if (form.bannerRemoved) false else form.newEncodedBanner != null || event.hasBanner
                )
                if (form.bannerRemoved) {
                    _selectedEventBanner.value = null
                } else if (form.newEncodedBanner != null) {
                    _selectedEventBanner.value = form.bannerPreviewBitmap
                }
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    editEventError = null,
                    selectedMarker = MapMarkerItem.EventMarker(updatedEvent),
                    statusMessage = "Event updated."
                )
                onSuccess()
            } else {
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    editEventError = result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not update event.")
                    } ?: "Could not update event."
                )
            }
        }
    }

    fun cancelEvent(event: SocialEvent) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = discoveryRepository.cancelEvent(event.id)
            if (result.isSuccess) {
                val cancelled = event.copy(status = "CANCELLED")
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    selectedMarker = MapMarkerItem.EventMarker(cancelled),
                    statusMessage = "Event cancelled. History and RSVPs have been preserved."
                )
            } else {
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    statusMessage = result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not cancel event.")
                    } ?: "Could not cancel event."
                )
            }
        }
    }

    fun completeEvent(event: SocialEvent) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = discoveryRepository.completeEvent(event.id)
            if (result.isSuccess) {
                val completed = event.copy(status = "COMPLETED")
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    selectedMarker = MapMarkerItem.EventMarker(completed),
                    statusMessage = "Event marked as completed."
                )
            } else {
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    statusMessage = result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not complete event.")
                    } ?: "Could not complete event."
                )
            }
        }
    }

    fun saveEditedActivity(
        activity: CompanyActivity,
        title: String,
        description: String,
        activityType: String,
        category: String,
        areaLabel: String,
        neededCount: Long,
        timeLabel: String,
        coarseLat: Double? = null,
        coarseLng: Double? = null,
        useVenuePinPrecision: Boolean = false,
        expiresAtMillis: Long? = null,
        onSuccess: () -> Unit
    ) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true, editActivityError = null)
            val result = discoveryRepository.updateActivity(
                activityId = activity.id,
                title = title,
                description = description,
                activityType = activityType,
                category = category,
                areaLabel = areaLabel,
                neededCount = neededCount,
                timeLabel = timeLabel,
                coarseLat = coarseLat,
                coarseLng = coarseLng,
                useVenuePinPrecision = useVenuePinPrecision,
                expiresAtMillis = expiresAtMillis
            )
            if (result.isSuccess) {
                val updatedCoords = if (coarseLat != null && coarseLng != null) {
                    if (useVenuePinPrecision) LocationHelper.coarsenEventPin(coarseLat, coarseLng)
                    else LocationHelper.coarsen(coarseLat, coarseLng)
                } else {
                    activity.coarseLat to activity.coarseLng
                }
                val updatedActivity = activity.copy(
                    title = title.trim(),
                    description = description.trim(),
                    activityType = activityType.trim(),
                    category = category.trim().uppercase(),
                    areaLabel = areaLabel.trim(),
                    coarseLat = updatedCoords.first,
                    coarseLng = updatedCoords.second,
                    neededCount = neededCount.coerceIn(activity.acceptedCount.coerceAtLeast(1L), 50L),
                    timeLabel = timeLabel.trim(),
                    expiresAt = expiresAtMillis?.let { com.google.firebase.Timestamp(java.util.Date(it)) } ?: activity.expiresAt
                )
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    editActivityError = null,
                    selectedMarker = MapMarkerItem.ActivityMarker(updatedActivity),
                    statusMessage = "Activity updated."
                )
                onSuccess()
            } else {
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    editActivityError = result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not update activity.")
                    } ?: "Could not update activity."
                )
            }
        }
    }

    fun cancelActivity(activity: CompanyActivity) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = discoveryRepository.cancelActivity(activity.id)
            _controls.value = if (result.isSuccess) {
                _controls.value.copy(
                    isActionInProgress = false,
                    selectedMarker = null,
                    statusMessage = "Activity closed."
                )
            } else {
                _controls.value.copy(
                    isActionInProgress = false,
                    statusMessage = result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not close activity.")
                    } ?: "Could not close activity."
                )
            }
        }
    }

    fun inviteUserByUsername(event: SocialEvent, hostName: String, rawUsername: String) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val clean = rawUsername.trim().removePrefix("@").lowercase()
            val lookup = userRepository.lookupUserIdByUsername(clean)
            val inviteeUid = lookup.getOrNull()
            if (lookup.isFailure || inviteeUid.isNullOrBlank()) {
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    statusMessage = if (lookup.isFailure) {
                        lookup.exceptionOrNull()?.let {
                            friendlyFirestoreErrorMessage(it, "Could not look up @$clean.")
                        } ?: "Could not look up @$clean."
                    } else {
                        "No AirMate user found with username @$clean."
                    }
                )
                return@launch
            }
            if (inviteeUid == currentUserId) {
                _controls.value = _controls.value.copy(
                    isActionInProgress = false,
                    statusMessage = "You cannot invite yourself."
                )
                return@launch
            }
            val invRes = discoveryRepository.inviteUserToEvent(
                event = event,
                inviteeUid = inviteeUid,
                hostName = hostName,
                inviteeName = "@$clean"
            )
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                statusMessage = if (invRes.isSuccess) {
                    "Invitation sent to @$clean."
                } else {
                    invRes.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not send invitation.")
                    } ?: "Could not send invitation."
                }
            )
        }
    }

    fun revokeEventInvitation(eventId: String, inviteeUid: String) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val res = discoveryRepository.revokeEventInvitation(eventId, inviteeUid)
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                statusMessage = if (res.isSuccess) "Invitation revoked."
                else res.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not revoke invitation.")
                } ?: "Could not revoke invitation."
            )
        }
    }

    private fun subscribeToEventComments(eventId: String, limit: Long) {
        commentsJob?.cancel()
        if (_eventComments.value.isEmpty()) {
            _commentsLoading.value = true
        }
        commentsJob = viewModelScope.launch {
            discoveryRepository.observeEventCommentsPage(eventId, limit)
                .catch { err ->
                    _commentsLoading.value = false
                    _commentsError.value = friendlyFirestoreErrorMessage(
                        err,
                        "Could not load event conversation."
                    )
                }
                .collect { page ->
                    _commentsLoading.value = false
                    _commentsError.value = null
                    _eventComments.value = page.comments
                    _commentsHasMore.value = page.hasMore
                }
        }
    }

    fun loadMoreEventComments() {
        val eventId = observedCommentsEventId ?: return
        if (!_commentsHasMore.value || _commentsLoading.value) return
        commentsLimit = (commentsLimit + DEFAULT_COMMENTS_PAGE_SIZE).coerceAtMost(500L)
        subscribeToEventComments(eventId, commentsLimit)
    }

    fun startEvent(event: SocialEvent) {
        if (event.sampleData || event.id.isBlank() || _controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val res = discoveryRepository.startEvent(event.id)
            val nowTs = com.google.firebase.Timestamp.now()
            val updatedMarker = if (res.isSuccess) {
                val cur = _controls.value.selectedMarker
                if (cur is MapMarkerItem.EventMarker && cur.event.id == event.id && cur.event.startedAt == null) {
                    MapMarkerItem.EventMarker(cur.event.copy(startedAt = nowTs))
                } else {
                    cur
                }
            } else {
                _controls.value.selectedMarker
            }
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                selectedMarker = updatedMarker,
                statusMessage = if (res.isSuccess) "Event started. Memories are now unlocked."
                else res.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not start event.")
                } ?: "Could not start event."
            )
        }
    }

    fun addEventComment(eventId: String, authorName: String, text: String) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val res = discoveryRepository.addEventComment(
                eventId = eventId,
                authorName = authorName,
                text = text,
                kind = EventCommentKind.CONVERSATION
            )
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                statusMessage = if (res.isSuccess) "Comment posted."
                else res.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, "Could not post comment.")
                } ?: "Could not post comment."
            )
        }
    }

    fun publishEventMemory(event: SocialEvent, authorName: String, text: String) {
        if (_controls.value.isActionInProgress) return
        val isHost = event.hostId == currentUserId
        val isApproved = _myAttendance.value?.status == "APPROVED"
        val access = EventInteractionPolicy.evaluateAccess(
            event = event,
            isHost = isHost,
            isApprovedAttendee = isApproved,
            nowMillis = _nowMillis.value
        )
        if (!access.canPublishMemory) {
            _controls.value = _controls.value.copy(
                statusMessage = access.memoryUnavailableReason ?: EventInteractionPolicy.MEMORIES_LOCKED_MESSAGE
            )
            return
        }
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val res = discoveryRepository.publishEventMemory(event, authorName, text)
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                statusMessage = if (res.isSuccess) "Memory published."
                else res.exceptionOrNull()?.let {
                    friendlyFirestoreErrorMessage(it, EventInteractionPolicy.MEMORIES_LOCKED_MESSAGE)
                } ?: EventInteractionPolicy.MEMORIES_LOCKED_MESSAGE
            )
        }
    }

    fun updateEventComment(eventId: String, commentId: String, text: String, isMemory: Boolean = false) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val res = discoveryRepository.updateEventComment(
                eventId = eventId,
                commentId = commentId,
                text = text,
                syncEventMemory = isMemory
            )
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                statusMessage = if (res.isSuccess) {
                    if (isMemory) "Memory updated." else "Comment updated."
                } else {
                    res.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not update comment.")
                    } ?: "Could not update comment."
                }
            )
        }
    }

    fun deleteEventComment(eventId: String, commentId: String, isMemory: Boolean = false) {
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val res = discoveryRepository.deleteEventComment(
                eventId = eventId,
                commentId = commentId,
                syncEventMemory = isMemory
            )
            _controls.value = _controls.value.copy(
                isActionInProgress = false,
                statusMessage = if (res.isSuccess) {
                    if (isMemory) "Memory removed." else "Comment removed."
                } else {
                    res.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not delete comment.")
                    } ?: "Could not delete comment."
                }
            )
        }
    }

    fun requestActivityMeetup(activity: CompanyActivity, requesterName: String) {
        if (activity.sampleData || activity.id.isBlank()) {
            _controls.value = _controls.value.copy(statusMessage = "Sample preview only — create or select a live item to send real requests.")
            return
        }
        if (activity.creatorId == currentUserId) {
            _controls.value = _controls.value.copy(statusMessage = "You posted this activity.")
            return
        }
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = inboxRepository.createMeetingRequest(
                hostId = activity.creatorId,
                targetType = "ACTIVITY",
                targetId = activity.id,
                title = activity.title,
                message = "Hi ${activity.creatorName}, I'd love to join for ${activity.activityType} (${activity.timeLabel}).",
                requesterName = requesterName,
                hostName = activity.creatorName,
                areaLabel = activity.areaLabel,
                expiresAtMillis = activity.expiresAt?.toDate()?.time
            )
            val msg = if (result.isSuccess) "Meetup request sent to ${activity.creatorName}."
            else result.exceptionOrNull()?.let {
                friendlyFirestoreErrorMessage(it, "Could not send meetup request.")
            } ?: "Could not send meetup request."
            _controls.value = _controls.value.copy(isActionInProgress = false, statusMessage = msg, selectedMarker = null)
        }
    }

    fun requestPersonMeetup(person: UserAvailability, requesterName: String) {
        if (person.sampleData || person.userId.isBlank()) {
            _controls.value = _controls.value.copy(statusMessage = "Sample preview only — create or select a live item to send real requests.")
            return
        }
        if (person.userId == currentUserId) {
            _controls.value = _controls.value.copy(statusMessage = "This is your own availability card.")
            return
        }
        if (_controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = inboxRepository.createMeetingRequest(
                hostId = person.userId,
                targetType = "PERSON",
                targetId = person.userId,
                title = "Meet up for ${person.mood}",
                message = "Hi ${person.displayName}, saw you're available for ${person.mood}. Want to meet up?",
                requesterName = requesterName,
                hostName = person.displayName,
                areaLabel = person.areaLabel,
                expiresAtMillis = person.expiresAt?.toDate()?.time
            )
            val msg = if (result.isSuccess) "Meetup request sent to ${person.displayName}."
            else result.exceptionOrNull()?.let {
                friendlyFirestoreErrorMessage(it, "Could not send meetup request.")
            } ?: "Could not send meetup request."
            _controls.value = _controls.value.copy(isActionInProgress = false, statusMessage = msg, selectedMarker = null)
        }
    }

    fun blockUser(targetUid: String, displayName: String?, reason: String? = null) {
        if (targetUid.isBlank() || targetUid == currentUserId || _controls.value.isActionInProgress) return
        viewModelScope.launch {
            _controls.value = _controls.value.copy(isActionInProgress = true)
            val result = userRepository.blockUser(targetUid, displayName, reason)
            _controls.value = if (result.isSuccess) {
                _controls.value.copy(
                    isActionInProgress = false,
                    selectedMarker = null,
                    statusMessage = "Blocked ${displayName?.ifBlank { "user" } ?: "user"}. You can manage blocked users in Profile."
                )
            } else {
                _controls.value.copy(
                    isActionInProgress = false,
                    statusMessage = result.exceptionOrNull()?.let {
                        friendlyFirestoreErrorMessage(it, "Could not block user.")
                    } ?: "Could not block user."
                )
            }
        }
    }

    fun submitReport(targetType: String, targetId: String, reason: String) {
        viewModelScope.launch {
            val result = inboxRepository.submitReport(targetType, targetId, reason)
            _controls.value = _controls.value.copy(
                statusMessage = if (result.isSuccess) "Report submitted securely." else "Could not submit report."
            )
        }
    }

    fun clearStatusMessage() { _controls.value = _controls.value.copy(statusMessage = null) }
    fun clearErrorMessage() { _controls.value = _controls.value.copy(errorMessage = null) }

    private companion object {
        const val TAG = "MapVM"
        const val DEFAULT_COMMENTS_PAGE_SIZE = 50L
    }
}

private data class DiscoveryStreamsBundle(
    val events: List<SocialEvent>,
    val activities: List<CompanyActivity>,
    val people: List<UserAvailability>,
    val blockedUserIds: Set<String>,
    val nowMillis: Long
)
