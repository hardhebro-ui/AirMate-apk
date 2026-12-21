package com.example.map

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.SaathSampleData
import com.example.location.CoarseLocation
import com.example.location.LocationHelper
import com.example.models.CompanyActivity
import com.example.models.DistanceFilter
import com.example.models.MapMarkerItem
import com.example.models.SocialEvent
import com.example.models.UserAvailability
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MapUiState(
    val selectedFilter: MapFilterChip = MapFilterChip.ALL,
    val selectedCategory: MapCategorySubFilter = MapCategorySubFilter.ALL,
    val distanceFilter: DistanceFilter = DistanceFilter.KM_10,
    val searchQuery: String = "",
    val isListMode: Boolean = false,
    val allowSampleFallback: Boolean = true,
    val usingSampleData: Boolean = false,
    val centerLat: Double = SaathSampleData.DEFAULT_CENTER_LAT,
    val centerLng: Double = SaathSampleData.DEFAULT_CENTER_LNG,
    val locationPermissionGranted: Boolean = false,
    val locationLabel: String = "Preview city (approx. area)",
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val statusMessage: String? = null,
    val liveEventsCount: Int = 0,
    val liveActivitiesCount: Int = 0,
    val livePeopleCount: Int = 0,
    val markers: List<MapMarkerItem> = emptyList(),
    val selectedMarker: MapMarkerItem? = null
) {
    val hasActiveFilters: Boolean
        get() = selectedFilter != MapFilterChip.ALL ||
            selectedCategory != MapCategorySubFilter.ALL ||
            distanceFilter != DistanceFilter.KM_10 ||
            searchQuery.isNotBlank()
}

private data class MapControlsState(
    val selectedFilter: MapFilterChip = MapFilterChip.ALL,
    val selectedCategory: MapCategorySubFilter = MapCategorySubFilter.ALL,
    val distanceFilter: DistanceFilter = DistanceFilter.KM_10,
    val searchQuery: String = "",
    val isListMode: Boolean = false,
    val allowSampleFallback: Boolean = true,
    val centerLat: Double = SaathSampleData.DEFAULT_CENTER_LAT,
    val centerLng: Double = SaathSampleData.DEFAULT_CENTER_LNG,
    val locationPermissionGranted: Boolean = false,
    val locationLabel: String = "Preview city (approx. area)",
    val selectedMarker: MapMarkerItem? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

class MapViewModel(
    private val discoveryRepository: DiscoveryRepository,
    private val inboxRepository: InboxRepository
) : ViewModel() {

    private val _controls = MutableStateFlow(MapControlsState())
    private val _liveEvents = MutableStateFlow<List<SocialEvent>>(emptyList())
    private val _liveActivities = MutableStateFlow<List<CompanyActivity>>(emptyList())
    private val _livePeople = MutableStateFlow<List<UserAvailability>>(emptyList())
    private val _isLoading = MutableStateFlow(true)

    val uiState: StateFlow<MapUiState> = combine(
        _controls,
        _liveEvents,
        _liveActivities,
        _livePeople,
        _isLoading
    ) { ctrl, events, activities, people, loading ->
        val optedInLivePeople = people.filter { it.optedIn }

        // Only fall back to clearly labeled sample records when backend data is empty/unavailable
        val showSampleEvents = ctrl.allowSampleFallback && events.isEmpty()
        val showSampleActivities = ctrl.allowSampleFallback && activities.isEmpty()
        val showSamplePeople = ctrl.allowSampleFallback && optedInLivePeople.isEmpty()

        val allEvents = if (showSampleEvents) SaathSampleData.sampleEvents else events
        val allActivities = if (showSampleActivities) SaathSampleData.sampleActivities else activities
        val allPeople = if (showSamplePeople) SaathSampleData.sampleAvailablePeople else optedInLivePeople

        val eventMarkers = allEvents.map { ev ->
            val d = if (ev.sampleData) ev.distanceKm else LocationHelper.haversineKm(ctrl.centerLat, ctrl.centerLng, ev.coarseLat, ev.coarseLng)
            MapMarkerItem.EventMarker(ev.copy(distanceKm = d))
        }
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

        val combined = (eventMarkers + activityMarkers + peopleMarkers).filter { item ->
            val matchesDistance = item.distanceKm <= ctrl.distanceFilter.km
            val matchesLayer = when (ctrl.selectedFilter) {
                MapFilterChip.ALL -> true
                MapFilterChip.EVENTS -> item is MapMarkerItem.EventMarker
                MapFilterChip.COMPANY -> item is MapMarkerItem.ActivityMarker
                MapFilterChip.AVAILABLE -> item is MapMarkerItem.PersonMarker
            }
            val matchesCategory = if (ctrl.selectedCategory == MapCategorySubFilter.ALL) {
                true
            } else {
                val catName = ctrl.selectedCategory.name
                when (item) {
                    is MapMarkerItem.EventMarker -> item.event.category.equals(catName, ignoreCase = true)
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
                    is MapMarkerItem.EventMarker -> item.event.areaLabel.contains(q, ignoreCase = true) ||
                        item.event.description.contains(q, ignoreCase = true) ||
                        item.event.hostName.contains(q, ignoreCase = true)
                    is MapMarkerItem.ActivityMarker -> item.activity.areaLabel.contains(q, ignoreCase = true) ||
                        item.activity.description.contains(q, ignoreCase = true) ||
                        item.activity.creatorName.contains(q, ignoreCase = true)
                    is MapMarkerItem.PersonMarker -> item.availability.areaLabel.contains(q, ignoreCase = true) ||
                        item.availability.mood.contains(q, ignoreCase = true) ||
                        item.availability.note.contains(q, ignoreCase = true)
                }
            matchesDistance && matchesLayer && matchesCategory && matchesQuery
        }.sortedBy { it.distanceKm }

        val anySampleShown = combined.any {
            when (it) {
                is MapMarkerItem.EventMarker -> it.event.sampleData
                is MapMarkerItem.ActivityMarker -> it.activity.sampleData
                is MapMarkerItem.PersonMarker -> it.availability.sampleData
            }
        } || (ctrl.allowSampleFallback && (showSampleEvents || showSampleActivities || showSamplePeople))

        MapUiState(
            selectedFilter = ctrl.selectedFilter,
            selectedCategory = ctrl.selectedCategory,
            distanceFilter = ctrl.distanceFilter,
            searchQuery = ctrl.searchQuery,
            isListMode = ctrl.isListMode,
            allowSampleFallback = ctrl.allowSampleFallback,
            usingSampleData = anySampleShown,
            centerLat = ctrl.centerLat,
            centerLng = ctrl.centerLng,
            locationPermissionGranted = ctrl.locationPermissionGranted,
            locationLabel = ctrl.locationLabel,
            isLoading = loading,
            errorMessage = ctrl.errorMessage,
            statusMessage = ctrl.statusMessage,
            liveEventsCount = events.size,
            liveActivitiesCount = activities.size,
            livePeopleCount = optedInLivePeople.size,
            markers = combined,
            selectedMarker = ctrl.selectedMarker
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000L),
        initialValue = MapUiState()
    )

    init {
        observeLiveCollections()
    }

    private fun observeLiveCollections() {
        viewModelScope.launch {
            discoveryRepository.observePublicEvents()
                .catch { error -> handleStreamError("events", error) }
                .collect {
                    _liveEvents.value = it
                    _isLoading.value = false
                }
        }
        viewModelScope.launch {
            discoveryRepository.observeOpenActivities()
                .catch { error -> handleStreamError("activities", error) }
                .collect {
                    _liveActivities.value = it
                    _isLoading.value = false
                }
        }
        viewModelScope.launch {
            discoveryRepository.observeOptedInPeople()
                .catch { error -> handleStreamError("userAvailability", error) }
                .collect {
                    _livePeople.value = it
                    _isLoading.value = false
                }
        }
    }

    private suspend fun handleStreamError(collection: String, error: Throwable) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val root = firestoreError ?: error
        Log.w(TAG, "Stream error on $collection", root)
        _isLoading.value = false
        _controls.value = _controls.value.copy(
            errorMessage = "Live data unavailable — showing labeled sample preview."
        )
    }

    fun selectFilter(filter: MapFilterChip) {
        _controls.value = _controls.value.copy(selectedFilter = filter)
    }

    fun selectCategory(category: MapCategorySubFilter) {
        _controls.value = _controls.value.copy(selectedCategory = category)
    }

    fun selectDistance(distance: DistanceFilter) {
        _controls.value = _controls.value.copy(distanceFilter = distance)
    }

    fun updateSearchQuery(query: String) {
        _controls.value = _controls.value.copy(searchQuery = query)
    }

    fun resetFilters() {
        _controls.value = _controls.value.copy(
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            distanceFilter = DistanceFilter.KM_10,
            searchQuery = ""
        )
    }

    fun expandRadiusToMax() {
        _controls.value = _controls.value.copy(distanceFilter = DistanceFilter.KM_25)
    }

    fun toggleListMode() {
        _controls.value = _controls.value.copy(isListMode = !_controls.value.isListMode)
    }

    fun setListMode(listMode: Boolean) {
        _controls.value = _controls.value.copy(isListMode = listMode)
    }

    fun toggleSampleData(enabled: Boolean) {
        _controls.value = _controls.value.copy(allowSampleFallback = enabled)
    }

    fun selectMarker(marker: MapMarkerItem?) {
        _controls.value = _controls.value.copy(selectedMarker = marker)
    }

    fun onLocationUpdated(granted: Boolean, coarse: CoarseLocation?) {
        _controls.value = _controls.value.copy(
            locationPermissionGranted = granted,
            centerLat = coarse?.lat ?: _controls.value.centerLat,
            centerLng = coarse?.lng ?: _controls.value.centerLng,
            locationLabel = coarse?.label ?: if (granted) "Approx. area active" else "Location off • Preview city"
        )
    }

    fun sendInterestNotification(title: String, body: String) {
        viewModelScope.launch {
            val result = inboxRepository.createSelfNotification(title = title, body = body, type = "MEETUP")
            _controls.value = _controls.value.copy(
                statusMessage = if (result.isSuccess) "Saved to your Inbox notifications." else "Could not save request right now."
            )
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

    fun clearStatusMessage() {
        _controls.value = _controls.value.copy(statusMessage = null)
    }

    fun clearErrorMessage() {
        _controls.value = _controls.value.copy(errorMessage = null)
    }

    private companion object {
        const val TAG = "MapVM"
    }
}
