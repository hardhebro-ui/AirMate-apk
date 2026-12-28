package com.example.map

import com.example.location.LocationHelper
import com.example.models.SocialEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventDiscoveryFilterTest {

    private val centerLat = 28.6139
    private val centerLng = 77.2090

    private fun event(
        id: String,
        hostId: String = "host_a",
        title: String = "Coffee Meetup",
        category: String = "COFFEE",
        visibility: String = "PUBLIC",
        lat: Double = centerLat,
        lng: Double = centerLng,
        areaLabel: String = "Central",
        sampleData: Boolean = false
    ) = SocialEvent(
        id = id,
        hostId = hostId,
        hostName = "Host $hostId",
        title = title,
        description = "Test hangout",
        category = category,
        areaLabel = areaLabel,
        coarseLat = lat,
        coarseLng = lng,
        visibility = visibility,
        sampleData = sampleData
    )

    @Test
    fun validEventsWithinRadius_areIncludedAndSortedByDistance() {
        val near = event(id = "near", lat = 28.6180, lng = 77.2090)   // ~0.46 km
        val mid = event(id = "mid", lat = 28.6500, lng = 77.2090)     // ~4.0 km
        val tenKm = event(id = "ten", lat = 28.6950, lng = 77.2090)   // ~9.0 km
        val twentyKm = event(id = "twenty", lat = 28.7900, lng = 77.2090) // ~19.6 km

        val all = listOf(twentyKm, tenKm, mid, near)

        val r1 = EventDiscoveryFilter.filterEvents(all, emptySet(), centerLat, centerLng, 1, MapFilterChip.ALL, MapCategorySubFilter.ALL, "")
        assertEquals(listOf("near"), r1.markers.map { it.event.id })
        assertEquals(3, r1.stats.excludedOutsideRadius)

        val r5 = EventDiscoveryFilter.filterEvents(all, emptySet(), centerLat, centerLng, 5, MapFilterChip.ALL, MapCategorySubFilter.ALL, "")
        assertEquals(listOf("near", "mid"), r5.markers.map { it.event.id })
        assertEquals(2, r5.stats.excludedOutsideRadius)

        val r10 = EventDiscoveryFilter.filterEvents(all, emptySet(), centerLat, centerLng, 10, MapFilterChip.ALL, MapCategorySubFilter.ALL, "")
        assertEquals(listOf("near", "mid", "ten"), r10.markers.map { it.event.id })
        assertEquals(1, r10.stats.excludedOutsideRadius)

        val r25 = EventDiscoveryFilter.filterEvents(all, emptySet(), centerLat, centerLng, 25, MapFilterChip.ALL, MapCategorySubFilter.ALL, "")
        assertEquals(listOf("near", "mid", "ten", "twenty"), r25.markers.map { it.event.id })
        assertEquals(0, r25.stats.excludedOutsideRadius)
    }

    @Test
    fun sfFallbackVsRealGpsCity_isExplicitlyCountedAsOutsideRadius() {
        // Host created event with preview SF fallback coordinates while viewer uses real GPS in Delhi
        val sfFallbackEvent = event(id = "sf_fallback", lat = 37.7749, lng = -122.4194)

        val result = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(sfFallbackEvent),
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 25,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = ""
        )

        assertTrue(result.markers.isEmpty())
        assertEquals(1, result.eligibleEvents.size)
        assertEquals(1, result.stats.excludedOutsideRadius)
        assertEquals(0, result.stats.excludedInvalidCoords)
    }

    @Test
    fun invalidOrNonFiniteCoordinates_areSafelyExcludedAndCounted() {
        val valid = event(id = "valid", lat = centerLat, lng = centerLng)
        val nanLat = event(id = "nan", lat = Double.NaN, lng = centerLng)
        val infLng = event(id = "inf", lat = centerLat, lng = Double.POSITIVE_INFINITY)
        val outOfRange = event(id = "oor", lat = 123.0, lng = 200.0)

        val result = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(valid, nanLat, infLng, outOfRange),
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 10,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = ""
        )

        assertEquals(listOf("valid"), result.markers.map { it.event.id })
        assertEquals(3, result.stats.excludedInvalidCoords)
    }

    @Test
    fun blockedAndPrivateEvents_neverAppearInDiscovery() {
        val publicAllowed = event(id = "ok", hostId = "alice", visibility = "PUBLIC")
        val blockedHost = event(id = "blocked", hostId = "charlie", visibility = "PUBLIC")
        val privateEvent = event(id = "priv", hostId = "bob", visibility = "PRIVATE")

        val result = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(publicAllowed, blockedHost, privateEvent),
            blockedUserIds = setOf("charlie"),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 25,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = ""
        )

        assertEquals(listOf("ok"), result.markers.map { it.event.id })
        assertEquals(1, result.stats.excludedBlocked)
        assertEquals(1, result.stats.excludedNonPublic)
        assertEquals(listOf("ok"), result.eligibleEvents.map { it.id })
    }

    @Test
    fun newlyCreatedEvent_appearsImmediatelyWhenEmittedByListener() {
        val initial = listOf(event(id = "ev1"))
        val before = EventDiscoveryFilter.filterEvents(initial, emptySet(), centerLat, centerLng, 10, MapFilterChip.EVENTS, MapCategorySubFilter.ALL, "")
        assertEquals(1, before.markers.size)

        val updated = initial + event(id = "ev2", hostId = "account_a", title = "Evening Run", lat = 28.6200, lng = 77.2100)
        val after = EventDiscoveryFilter.filterEvents(updated, emptySet(), centerLat, centerLng, 10, MapFilterChip.EVENTS, MapCategorySubFilter.ALL, "")
        assertEquals(2, after.markers.size)
        assertTrue(after.markers.any { it.event.id == "ev2" })
    }

    @Test
    fun haversineKm_handlesAntipodalAndInvalidCoordinatesWithoutNaN() {
        val antipodal = LocationHelper.haversineKm(0.0, 0.0, 0.0, 180.0)
        assertTrue(antipodal.isFinite())
        assertTrue(antipodal > 20000.0 && antipodal < 20100.0)

        val invalid = LocationHelper.haversineKm(Double.NaN, 0.0, 0.0, 0.0)
        assertFalse(invalid.isFinite())

        assertFalse(LocationHelper.isValidCoordinatePair(95.0, 0.0))
        assertFalse(LocationHelper.isValidCoordinatePair(0.0, -181.0))
        assertTrue(LocationHelper.isValidCoordinatePair(centerLat, centerLng))
    }

    @Test
    fun layerCategoryAndSearchFilters_trackExactExclusionCounts() {
        val coffee = event(id = "coffee", category = "COFFEE", title = "Morning Espresso", areaLabel = "Connaught")
        val sports = event(id = "sports", category = "SPORTS", title = "Evening Football", areaLabel = "Park")

        val availableOnly = EventDiscoveryFilter.filterEvents(
            listOf(coffee, sports), emptySet(), centerLat, centerLng, 10,
            MapFilterChip.AVAILABLE, MapCategorySubFilter.ALL, ""
        )
        assertTrue(availableOnly.markers.isEmpty())
        assertEquals(2, availableOnly.stats.excludedByLayer)

        val coffeeOnly = EventDiscoveryFilter.filterEvents(
            listOf(coffee, sports), emptySet(), centerLat, centerLng, 10,
            MapFilterChip.ALL, MapCategorySubFilter.COFFEE, ""
        )
        assertEquals(listOf("coffee"), coffeeOnly.markers.map { it.event.id })
        assertEquals(1, coffeeOnly.stats.excludedByCategory)

        val searchResult = EventDiscoveryFilter.filterEvents(
            listOf(coffee, sports), emptySet(), centerLat, centerLng, 10,
            MapFilterChip.ALL, MapCategorySubFilter.ALL, "espresso"
        )
        assertEquals(listOf("coffee"), searchResult.markers.map { it.event.id })
        assertEquals(1, searchResult.stats.excludedBySearch)
    }

    @Test
    fun nearestOutsideEvent_reportsDistanceAreaAndFallbackFlag() {
        val sfFallbackEvent = event(
            id = "sf_fallback",
            lat = 37.7749,
            lng = -122.4194,
            areaLabel = "Downtown Area"
        )
        val nearbyCityFar = event(
            id = "gurgaon_far",
            lat = 28.4595,
            lng = 77.0266,
            areaLabel = "Cyber Hub"
        )

        val result = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(sfFallbackEvent, nearbyCityFar),
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 10,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = ""
        )

        assertTrue(result.markers.isEmpty())
        assertEquals(2, result.stats.excludedOutsideRadius)
        assertEquals("Cyber Hub", result.stats.nearestOutsideAreaLabel)
        assertFalse(result.stats.nearestOutsideIsFallback)
        assertTrue((result.stats.nearestOutsideDistanceKm ?: 0.0) > 10.0)

        val fallbackOnly = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(sfFallbackEvent),
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 25,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = ""
        )
        assertTrue(fallbackOnly.stats.nearestOutsideIsFallback)
        assertEquals("Downtown Area", fallbackOnly.stats.nearestOutsideAreaLabel)
    }

    @Test
    fun paddedLowercasePublicVisibility_isIncludedInDiscovery() {
        val ev = event(id = "ev_pub", visibility = " public ")
        val result = EventDiscoveryFilter.filterEvents(
            rawEvents = listOf(ev),
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 10,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = ""
        )
        assertEquals(listOf("ev_pub"), result.markers.map { it.event.id })
        assertEquals(0, result.stats.excludedNonPublic)
    }

    @Test
    fun terminalEvents_hiddenByDefault_keptEligibleForMemories_andShownWhenEnabled() {
        val now = 1_750_000_000_000L
        val upcoming = event(id = "upcoming").copy(
            status = "ACTIVE",
            startTimeMillis = now + 3_600_000L
        )
        val completed = event(id = "completed").copy(status = "COMPLETED")
        val cancelled = event(id = "cancelled").copy(status = "CANCELLED")
        val closed = event(id = "closed").copy(status = "CLOSED")
        val timeEnded = event(id = "time_ended").copy(
            status = "ACTIVE",
            startTimeMillis = now - 5 * 3_600_000L,
            endTimeMillis = now - 60_000L
        )
        val all = listOf(upcoming, completed, cancelled, closed, timeEnded)

        val hidden = EventDiscoveryFilter.filterEvents(
            rawEvents = all,
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 10,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = "",
            showPastAndCancelled = false,
            nowMillis = now
        )
        assertEquals(listOf("upcoming"), hidden.markers.map { it.event.id })
        assertEquals(4, hidden.stats.excludedEndedOrCancelled)
        assertEquals(5, hidden.eligibleEvents.size)

        val shown = EventDiscoveryFilter.filterEvents(
            rawEvents = all,
            blockedUserIds = emptySet(),
            centerLat = centerLat,
            centerLng = centerLng,
            radiusKm = 10,
            selectedFilter = MapFilterChip.ALL,
            selectedCategory = MapCategorySubFilter.ALL,
            searchQuery = "",
            showPastAndCancelled = true,
            nowMillis = now
        )
        assertEquals(5, shown.markers.size)
        assertEquals(0, shown.stats.excludedEndedOrCancelled)
    }
}
