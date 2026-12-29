package com.example.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Coordinates debounced autocomplete, cancellation, stale-response rejection,
 * session token lifecycle, and bounded in-memory place-detail caching.
 *
 * Pure coroutine logic with zero Android/GMS/Firestore dependencies.
 */
class PlacesSearchController(
    private val dataSource: PlacesSearchDataSource,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val debounceMillis: Long = PlacesSearchPolicy.DEBOUNCE_MILLIS,
    private val tokenGenerator: () -> String = { UUID.randomUUID().toString() }
) {
    private val _searchState = MutableStateFlow(PlacesSearchUiState())
    val searchState: StateFlow<PlacesSearchUiState> = _searchState.asStateFlow()

    private val _selectedPlace = MutableStateFlow<SelectedMapPlace?>(null)
    val selectedPlace: StateFlow<SelectedMapPlace?> = _selectedPlace.asStateFlow()

    private val _placeCameraRequest = MutableStateFlow<PlaceCameraRequest?>(null)
    val placeCameraRequest: StateFlow<PlaceCameraRequest?> = _placeCameraRequest.asStateFlow()

    private var viewportBounds: MapViewportBounds? = null
    private var autocompleteJob: Job? = null
    private var detailsJob: Job? = null
    private var requestGeneration: Long = 0L
    private var nextCameraRequestId: Int = 1

    private var activeSessionToken: String? = null
    private val detailsCache = LinkedHashMap<String, SelectedMapPlace>()

    /**
     * Passively stores the latest valid map viewport bounds for optional Places location bias.
     * Never triggers a network request.
     */
    fun onViewportBoundsChanged(bounds: MapViewportBounds?) {
        viewportBounds = bounds?.takeIf { it.isValid() }
    }

    /**
     * Handles query edits from the existing Home search bar.
     * Enforces minimum query length, debouncing, cancellation of superseded requests,
     * and stale-response protection.
     */
    fun onQueryChanged(rawQuery: String) {
        val trimmed = rawQuery.trim()
        autocompleteJob?.cancel()
        val myGeneration = ++requestGeneration

        if (trimmed.isEmpty()) {
            rotateAndClearSession()
            _searchState.value = PlacesSearchUiState(
                status = PlacesSearchStatus.IDLE,
                query = ""
            )
            return
        }

        if (!PlacesSearchPolicy.shouldQueryPlaces(trimmed)) {
            _searchState.value = PlacesSearchUiState(
                status = PlacesSearchStatus.IDLE,
                query = trimmed
            )
            return
        }

        if (!dataSource.isAvailable()) {
            _searchState.value = PlacesSearchUiState(
                status = PlacesSearchStatus.ERROR,
                query = trimmed,
                error = PlacesSearchError.ApiKeyMissing
            )
            return
        }

        _searchState.value = _searchState.value.copy(
            status = PlacesSearchStatus.LOADING,
            query = trimmed,
            error = null,
            detailsError = null
        )

        val sessionToken = ensureSessionToken()
        val biasBounds = viewportBounds

        autocompleteJob = scope.launch(ioDispatcher) {
            if (debounceMillis > 0L) {
                delay(debounceMillis)
            }
            if (myGeneration != requestGeneration) return@launch

            val result = try {
                dataSource.autocomplete(
                    query = trimmed,
                    viewportBounds = biasBounds,
                    sessionToken = sessionToken
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            if (myGeneration != requestGeneration) return@launch

            result.fold(
                onSuccess = { rawSuggestions ->
                    val cleaned = PlacesSearchPolicy.deduplicateAndNormalize(rawSuggestions)
                    _searchState.value = PlacesSearchUiState(
                        status = if (cleaned.isEmpty()) PlacesSearchStatus.EMPTY else PlacesSearchStatus.RESULTS,
                        query = trimmed,
                        suggestions = cleaned
                    )
                },
                onFailure = { err ->
                    val mapped = (err as? PlacesSdkException)?.error
                        ?: PlacesSearchPolicy.classifyError(message = err.message)
                    _searchState.value = PlacesSearchUiState(
                        status = PlacesSearchStatus.ERROR,
                        query = trimmed,
                        error = mapped
                    )
                }
            )
        }
    }

    /**
     * Resolves place details (or reuses cached details) and emits a close-zoom map camera request.
     * Completes and rotates the active AutocompleteSessionToken.
     */
    fun selectSuggestion(
        suggestion: PlaceSuggestion,
        onSelected: (SelectedMapPlace, PlaceCameraRequest) -> Unit = { _, _ -> }
    ) {
        val placeId = suggestion.placeId.trim()
        if (placeId.isEmpty()) return

        autocompleteJob?.cancel()
        detailsJob?.cancel()
        val myGeneration = ++requestGeneration

        val cached = detailsCache[placeId]
        if (cached != null) {
            // Re-selecting a cached place skips FetchPlace billing and completes current session cleanly.
            rotateAndClearSession()
            emitSelectedPlace(cached, onSelected)
            return
        }

        if (!dataSource.isAvailable()) {
            _searchState.value = _searchState.value.copy(
                isFetchingDetails = false,
                detailsError = PlacesSearchError.ApiKeyMissing
            )
            return
        }

        val sessionToken = ensureSessionToken()
        _searchState.value = _searchState.value.copy(
            isFetchingDetails = true,
            detailsError = null
        )

        detailsJob = scope.launch(ioDispatcher) {
            val result = try {
                dataSource.fetchPlaceDetails(placeId, sessionToken)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            if (myGeneration != requestGeneration) return@launch

            result.fold(
                onSuccess = { resolved ->
                    if (!PlacesSearchPolicy.isValidCoordinate(resolved.lat, resolved.lng)) {
                        _searchState.value = _searchState.value.copy(
                            isFetchingDetails = false,
                            detailsError = PlacesSearchError.InvalidCoordinates
                        )
                        return@fold
                    }
                    putInCache(placeId, resolved)
                    if (resolved.placeId != placeId) {
                        putInCache(resolved.placeId, resolved)
                    }
                    rotateAndClearSession()
                    emitSelectedPlace(resolved, onSelected)
                },
                onFailure = { err ->
                    val mapped = (err as? PlacesSdkException)?.error
                        ?: PlacesSearchPolicy.classifyError(message = err.message)
                    _searchState.value = _searchState.value.copy(
                        isFetchingDetails = false,
                        detailsError = mapped
                    )
                }
            )
        }
    }

    /**
     * Clears the active Places search input, pending requests, suggestions, and session token.
     */
    fun clearSearch() {
        autocompleteJob?.cancel()
        detailsJob?.cancel()
        ++requestGeneration
        rotateAndClearSession()
        _searchState.value = PlacesSearchUiState()
    }

    /**
     * Dismisses the selected place marker and info card so the map returns to AirMate discovery.
     */
    fun clearSelectedPlace() {
        _selectedPlace.value = null
        _placeCameraRequest.value = null
    }

    internal fun currentSessionTokenForTest(): String? = activeSessionToken

    private fun emitSelectedPlace(
        place: SelectedMapPlace,
        onSelected: (SelectedMapPlace, PlaceCameraRequest) -> Unit
    ) {
        val request = PlaceCameraRequest(
            requestId = nextCameraRequestId++,
            lat = place.lat,
            lng = place.lng,
            zoom = PlacesSearchPolicy.SELECTED_PLACE_ZOOM
        )
        _selectedPlace.value = place
        _placeCameraRequest.value = request
        _searchState.value = PlacesSearchUiState(
            status = PlacesSearchStatus.IDLE,
            query = place.name
        )
        onSelected(place, request)
    }

    private fun ensureSessionToken(): String {
        val existing = activeSessionToken
        if (existing != null) return existing
        val created = tokenGenerator()
        activeSessionToken = created
        return created
    }

    private fun rotateAndClearSession() {
        activeSessionToken?.let { dataSource.discardSessionToken(it) }
        activeSessionToken = null
    }

    private fun putInCache(key: String, place: SelectedMapPlace) {
        detailsCache.remove(key)
        detailsCache[key] = place
        while (detailsCache.size > PlacesSearchPolicy.MAX_CACHE_ENTRIES) {
            val eldest = detailsCache.entries.firstOrNull()?.key ?: break
            detailsCache.remove(eldest)
        }
    }
}
