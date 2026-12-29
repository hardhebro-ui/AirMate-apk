package com.example.map

import com.example.models.SocialEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesSearchControllerTest {

    private class FakePlacesDataSource(
        var available: Boolean = true,
        var autocompleteHandler: suspend (String, MapViewportBounds?, String) -> Result<List<PlaceSuggestion>> =
            { _, _, _ -> Result.success(emptyList()) },
        var detailsHandler: suspend (String, String) -> Result<SelectedMapPlace> =
            { placeId, _ ->
                Result.success(
                    SelectedMapPlace(
                        placeId = placeId,
                        name = "Place $placeId",
                        formattedAddress = "123 Main St",
                        lat = 28.6139,
                        lng = 77.2090
                    )
                )
            }
    ) : PlacesSearchDataSource {
        val autocompleteCalls = mutableListOf<Triple<String, MapViewportBounds?, String>>()
        val detailsCalls = mutableListOf<Pair<String, String>>()
        val discardedTokens = mutableListOf<String>()

        override fun isAvailable(): Boolean = available

        override suspend fun autocomplete(
            query: String,
            viewportBounds: MapViewportBounds?,
            sessionToken: String
        ): Result<List<PlaceSuggestion>> {
            autocompleteCalls.add(Triple(query, viewportBounds, sessionToken))
            return autocompleteHandler(query, viewportBounds, sessionToken)
        }

        override suspend fun fetchPlaceDetails(
            placeId: String,
            sessionToken: String
        ): Result<SelectedMapPlace> {
            detailsCalls.add(placeId to sessionToken)
            return detailsHandler(placeId, sessionToken)
        }

        override fun discardSessionToken(sessionToken: String) {
            discardedTokens.add(sessionToken)
        }
    }

    private fun createController(
        dataSource: FakePlacesDataSource,
        scope: CoroutineScope,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        debounceMillis: Long = 320L
    ): PlacesSearchController {
        var counter = 0
        return PlacesSearchController(
            dataSource = dataSource,
            scope = scope,
            ioDispatcher = dispatcher,
            debounceMillis = debounceMillis,
            tokenGenerator = { "tok-${++counter}" }
        )
    }

    @Test
    fun shortOrBlankQuery_doesNotTriggerAutocompleteOrCreateToken() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource()
        val controller = createController(fake, backgroundScope, dispatcher)

        controller.onQueryChanged("")
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(PlacesSearchStatus.IDLE, controller.searchState.value.status)
        assertTrue(fake.autocompleteCalls.isEmpty())
        assertNull(controller.currentSessionTokenForTest())

        controller.onQueryChanged("  a ")
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(PlacesSearchStatus.IDLE, controller.searchState.value.status)
        assertTrue(fake.autocompleteCalls.isEmpty())
        assertNull(controller.currentSessionTokenForTest())
    }

    @Test
    fun rapidTyping_debouncesToSingleFinalAutocompleteCall() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource(
            autocompleteHandler = { q, _, _ ->
                Result.success(
                    listOf(PlaceSuggestion("p1", "Coffee House", "Downtown", "Coffee House, Downtown"))
                )
            }
        )
        val controller = createController(fake, backgroundScope, dispatcher)

        controller.onQueryChanged("co")
        advanceTimeBy(100L)
        controller.onQueryChanged("cof")
        advanceTimeBy(100L)
        controller.onQueryChanged("coff")
        advanceTimeBy(100L)
        controller.onQueryChanged("coffee")
        advanceTimeBy(319L)
        runCurrent()
        assertTrue(fake.autocompleteCalls.isEmpty())

        advanceTimeBy(2L)
        runCurrent()
        assertEquals(1, fake.autocompleteCalls.size)
        assertEquals("coffee", fake.autocompleteCalls.single().first)
        assertEquals(PlacesSearchStatus.RESULTS, controller.searchState.value.status)
        assertEquals(1, controller.searchState.value.suggestions.size)
    }

    @Test
    fun outdatedSlowResponse_doesNotOverwriteNewerResults() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstResponse = CompletableDeferred<Result<List<PlaceSuggestion>>>()
        val secondResponse = CompletableDeferred<Result<List<PlaceSuggestion>>>()
        val fake = FakePlacesDataSource(
            autocompleteHandler = { q, _, _ ->
                if (q == "old") firstResponse.await() else secondResponse.await()
            }
        )
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.onQueryChanged("old")
        runCurrent()
        controller.onQueryChanged("new")
        runCurrent()

        secondResponse.complete(
            Result.success(listOf(PlaceSuggestion("new-1", "New Cafe", "Midtown", "New Cafe, Midtown")))
        )
        runCurrent()

        firstResponse.complete(
            Result.success(listOf(PlaceSuggestion("old-1", "Old Diner", "Suburb", "Old Diner, Suburb")))
        )
        runCurrent()

        assertEquals(PlacesSearchStatus.RESULTS, controller.searchState.value.status)
        assertEquals(listOf("new-1"), controller.searchState.value.suggestions.map { it.placeId })
    }

    @Test
    fun sessionToken_reusedAcrossTyping_passedToDetails_andRotatedAfterSelectionOrClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource(
            autocompleteHandler = { _, _, _ ->
                Result.success(listOf(PlaceSuggestion("p1", "Blue Bottle", "Market St", "Blue Bottle, Market St")))
            }
        )
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.onQueryChanged("bl")
        runCurrent()
        controller.onQueryChanged("blue")
        runCurrent()

        assertEquals(2, fake.autocompleteCalls.size)
        val firstToken = fake.autocompleteCalls[0].third
        assertEquals(firstToken, fake.autocompleteCalls[1].third)

        controller.selectSuggestion(PlaceSuggestion("p1", "Blue Bottle", "Market St", "Blue Bottle, Market St"))
        runCurrent()

        assertEquals(1, fake.detailsCalls.size)
        assertEquals(firstToken, fake.detailsCalls.single().second)
        assertTrue(fake.discardedTokens.contains(firstToken))
        assertNull(controller.currentSessionTokenForTest())

        // New search session uses a fresh token and clears on clearSearch().
        controller.onQueryChanged("hotel")
        runCurrent()
        val secondToken = fake.autocompleteCalls.last().third
        assertNotEquals(firstToken, secondToken)

        controller.clearSearch()
        assertTrue(fake.discardedTokens.contains(secondToken))
        assertNull(controller.currentSessionTokenForTest())
        assertEquals(PlacesSearchStatus.IDLE, controller.searchState.value.status)
    }

    @Test
    fun duplicateAndBlankSuggestions_areNormalizedAndDeduplicated() {
        val raw = listOf(
            PlaceSuggestion("  ", "Ghost", "", ""),
            PlaceSuggestion("p1", "  ", "", ""),
            PlaceSuggestion("p1", "  Central Park  ", " New York, NY ", ""),
            PlaceSuggestion("p1", "Central Park Duplicate", "New York, NY", "dup"),
            PlaceSuggestion("p2", "Times Square", "Manhattan", "Times Square, Manhattan"),
            PlaceSuggestion("p3", "Bryant Park", "", ""),
            PlaceSuggestion("p4", "Union Square", "", ""),
            PlaceSuggestion("p5", "Battery Park", "", ""),
            PlaceSuggestion("p6", "Prospect Park", "", ""),
            PlaceSuggestion("p7", "Extra Over Limit", "", "")
        )

        val cleaned = PlacesSearchPolicy.deduplicateAndNormalize(raw)
        assertEquals(PlacesSearchPolicy.MAX_SUGGESTIONS, cleaned.size)
        assertEquals(listOf("p1", "p2", "p3", "p4", "p5", "p6"), cleaned.map { it.placeId })
        assertEquals("Central Park", cleaned[0].primaryText)
        assertEquals("New York, NY", cleaned[0].secondaryText)
        assertEquals("Central Park, New York, NY", cleaned[0].fullText)
    }

    @Test
    fun emptyResults_surfaceEmptyStateCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource(autocompleteHandler = { _, _, _ -> Result.success(emptyList()) })
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.onQueryChanged("zzzzznonexistent")
        runCurrent()

        assertEquals(PlacesSearchStatus.EMPTY, controller.searchState.value.status)
        assertTrue(controller.searchState.value.suggestions.isEmpty())
        assertNull(controller.searchState.value.error)
    }

    @Test
    fun unavailableApiKey_returnsGracefulErrorWithoutCallingSdk() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource(available = false)
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.onQueryChanged("cafe")
        runCurrent()

        assertEquals(PlacesSearchStatus.ERROR, controller.searchState.value.status)
        assertEquals(PlacesSearchError.ApiKeyMissing, controller.searchState.value.error)
        assertTrue(fake.autocompleteCalls.isEmpty())
    }

    @Test
    fun apiFailureClassification_mapsAllErrorCategoriesGracefully() {
        assertEquals(
            PlacesSearchError.NetworkOffline,
            PlacesSearchPolicy.classifyError(isNetworkException = true)
        )
        assertEquals(
            PlacesSearchError.Timeout,
            PlacesSearchPolicy.classifyError(isTimeoutException = true)
        )
        assertEquals(
            PlacesSearchError.ApiNotEnabled,
            PlacesSearchPolicy.classifyError(message = "PERMISSION_DENIED: Places API (New) has not been used")
        )
        assertEquals(
            PlacesSearchError.QuotaOrBilling,
            PlacesSearchPolicy.classifyError(message = "You have exceeded your quota / billing limit")
        )
        assertEquals(
            PlacesSearchError.ApiKeyMissing,
            PlacesSearchPolicy.classifyError(message = "The provided API key is invalid.")
        )
        assertTrue(
            PlacesSearchPolicy.classifyError(statusCode = 9999, message = "mystery") is PlacesSearchError.Unknown
        )
    }

    @Test
    fun apiErrorFromDataSource_keepsErrorNonBlocking() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource(
            autocompleteHandler = { _, _, _ ->
                Result.failure(PlacesSdkException(PlacesSearchError.ApiNotEnabled))
            }
        )
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.onQueryChanged("museum")
        runCurrent()

        assertEquals(PlacesSearchStatus.ERROR, controller.searchState.value.status)
        assertEquals(PlacesSearchError.ApiNotEnabled, controller.searchState.value.error)
        assertTrue(controller.searchState.value.error!!.userMessage.contains("AirMate search still works"))
    }

    @Test
    fun selectingPlace_movesCameraAtCloseZoom_andCachesDetailsToPreventDuplicateCalls() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val suggestion = PlaceSuggestion("place-42", "City Park", "Central Ave", "City Park, Central Ave")
        val fake = FakePlacesDataSource(
            detailsHandler = { id, _ ->
                Result.success(SelectedMapPlace(id, "City Park", "Central Ave 10", 28.55, 77.25))
            }
        )
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.selectSuggestion(suggestion)
        runCurrent()

        assertEquals(1, fake.detailsCalls.size)
        val selected = controller.selectedPlace.value
        assertNotNull(selected)
        assertEquals("City Park", selected!!.name)
        assertEquals(28.55, selected.lat, 1e-6)
        assertEquals(77.25, selected.lng, 1e-6)

        val cam1 = controller.placeCameraRequest.value
        assertNotNull(cam1)
        assertEquals(1, cam1!!.requestId)
        assertEquals(PlacesSearchPolicy.SELECTED_PLACE_ZOOM, cam1.zoom, 0.01f)
        assertTrue(cam1.zoom in 16f..18f)

        // Re-selecting same place reuses cache: zero extra fetchPlaceDetails call.
        controller.clearSelectedPlace()
        assertNull(controller.selectedPlace.value)
        assertNull(controller.placeCameraRequest.value)

        controller.selectSuggestion(suggestion)
        runCurrent()
        assertEquals(1, fake.detailsCalls.size)
        assertEquals(2, controller.placeCameraRequest.value?.requestId)
    }

    @Test
    fun invalidPlaceCoordinates_areRejectedWithoutMovingCamera() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource(
            detailsHandler = { id, _ ->
                Result.success(SelectedMapPlace(id, "Nowhere", "", 0.0, 0.0))
            }
        )
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        controller.selectSuggestion(PlaceSuggestion("bad-id", "Nowhere", "", "Nowhere"))
        runCurrent()

        assertNull(controller.selectedPlace.value)
        assertNull(controller.placeCameraRequest.value)
        assertEquals(PlacesSearchError.InvalidCoordinates, controller.searchState.value.detailsError)
    }

    @Test
    fun viewportBounds_passedAsOptionalBias_neverTriggersBackgroundSearch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fake = FakePlacesDataSource()
        val controller = createController(fake, backgroundScope, dispatcher, debounceMillis = 0L)

        val validBounds = MapViewportBounds(28.5, 77.1, 28.7, 77.3)
        controller.onViewportBoundsChanged(validBounds)
        advanceTimeBy(2_000L)
        runCurrent()
        assertTrue(fake.autocompleteCalls.isEmpty())

        controller.onQueryChanged("restaurant")
        runCurrent()
        assertEquals(validBounds, fake.autocompleteCalls.single().second)

        // Invalid bounds are ignored so malformed projections never break Places requests.
        controller.onViewportBoundsChanged(MapViewportBounds(30.0, 77.0, 20.0, 77.5))
        controller.onQueryChanged("mall")
        runCurrent()
        assertNull(fake.autocompleteCalls.last().second)
    }

    @Test
    fun existingAirMateSearchFilter_remainsCompletelyPreserved() {
        val now = 1_700_000_000_000L
        val coffeeEvent = SocialEvent(
            id = "e1",
            hostId = "host_1",
            hostName = "Host",
            title = "Morning Coffee Meetup",
            category = "COFFEE",
            areaLabel = "Indiranagar",
            coarseLat = 12.97,
            coarseLng = 77.64,
            visibility = "PUBLIC"
        )
        val musicEvent = SocialEvent(
            id = "e2",
            hostId = "host_2",
            hostName = "Host",
            title = "Acoustic Night",
            category = "MUSIC",
            areaLabel = "Koramangala",
            coarseLat = 12.93,
            coarseLng = 77.62,
            visibility = "PUBLIC"
        )

        val result = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(coffeeEvent, musicEvent),
            blockedUserIds = emptySet(),
            centerLat = 12.97,
            centerLng = 77.64,
            radiusKm = 15,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = "coffee",
            showPastAndCancelled = false,
            nowMillis = now
        )

        assertEquals(listOf("e1"), result.markers.map { it.event.id })
    }
}
