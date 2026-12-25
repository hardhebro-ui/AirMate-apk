package com.example.map

import com.example.location.LocationHelper
import com.example.models.MapMarkerItem
import com.example.models.SocialEvent

/**
 * Pure Kotlin single source of truth for event discovery filtering and diagnostics.
 * Shared by both Map view and List view inside MapViewModel, and unit-tested directly on the JVM.
 */
data class EventDiscoveryStats(
    val totalReceived: Int = 0,
    val includedCount: Int = 0,
    val excludedNonPublic: Int = 0,
    val excludedBlocked: Int = 0,
    val excludedInvalidCoords: Int = 0,
    val excludedOutsideRadius: Int = 0,
    val excludedByLayer: Int = 0,
    val excludedByCategory: Int = 0,
    val excludedBySearch: Int = 0
)

data class EventDiscoveryResult(
    val eligibleEvents: List<SocialEvent>,
    val markers: List<MapMarkerItem.EventMarker>,
    val stats: EventDiscoveryStats
)

object EventDiscoveryFilter {

    fun filterEvents(
        rawEvents: List<SocialEvent>,
        blockedUserIds: Set<String>,
        centerLat: Double,
        centerLng: Double,
        radiusKm: Int,
        selectedFilter: MapFilterChip,
        selectedCategory: MapCategorySubFilter,
        searchQuery: String
    ): EventDiscoveryResult {
        var excludedNonPublic = 0
        var excludedBlocked = 0
        var excludedInvalidCoords = 0
        var excludedOutsideRadius = 0
        var excludedByLayer = 0
        var excludedByCategory = 0
        var excludedBySearch = 0

        val eligibleEvents = mutableListOf<SocialEvent>()
        val markers = mutableListOf<MapMarkerItem.EventMarker>()
        val centerValid = LocationHelper.isValidCoordinatePair(centerLat, centerLng)
        val trimmedQuery = searchQuery.trim()

        for (ev in rawEvents) {
            // Belt-and-suspenders guard: private events must never appear in public discovery.
            if (!ev.sampleData && !ev.visibility.equals("PUBLIC", ignoreCase = true)) {
                excludedNonPublic++
                continue
            }
            if (ev.hostId in blockedUserIds) {
                excludedBlocked++
                continue
            }

            eligibleEvents.add(ev)

            val distance = if (ev.sampleData) {
                if (ev.distanceKm.isFinite() && ev.distanceKm >= 0.0) ev.distanceKm else Double.NaN
            } else {
                if (!centerValid || !LocationHelper.isValidCoordinatePair(ev.coarseLat, ev.coarseLng)) {
                    excludedInvalidCoords++
                    continue
                }
                LocationHelper.haversineKm(centerLat, centerLng, ev.coarseLat, ev.coarseLng)
            }

            if (!distance.isFinite() || distance < 0.0) {
                excludedInvalidCoords++
                continue
            }
            if (distance > radiusKm.toDouble()) {
                excludedOutsideRadius++
                continue
            }
            if (selectedFilter != MapFilterChip.ALL && selectedFilter != MapFilterChip.EVENTS) {
                excludedByLayer++
                continue
            }
            if (selectedCategory != MapCategorySubFilter.ALL &&
                !ev.category.equals(selectedCategory.name, ignoreCase = true)
            ) {
                excludedByCategory++
                continue
            }
            if (trimmedQuery.isNotEmpty()) {
                val matches = ev.title.contains(trimmedQuery, ignoreCase = true) ||
                    ev.category.contains(trimmedQuery, ignoreCase = true) ||
                    ev.areaLabel.contains(trimmedQuery, ignoreCase = true) ||
                    ev.description.contains(trimmedQuery, ignoreCase = true) ||
                    ev.hostName.contains(trimmedQuery, ignoreCase = true)
                if (!matches) {
                    excludedBySearch++
                    continue
                }
            }

            markers.add(MapMarkerItem.EventMarker(ev.copy(distanceKm = distance)))
        }

        val sortedMarkers = markers.sortedBy { it.distanceKm }
        return EventDiscoveryResult(
            eligibleEvents = eligibleEvents,
            markers = sortedMarkers,
            stats = EventDiscoveryStats(
                totalReceived = rawEvents.size,
                includedCount = sortedMarkers.size,
                excludedNonPublic = excludedNonPublic,
                excludedBlocked = excludedBlocked,
                excludedInvalidCoords = excludedInvalidCoords,
                excludedOutsideRadius = excludedOutsideRadius,
                excludedByLayer = excludedByLayer,
                excludedByCategory = excludedByCategory,
                excludedBySearch = excludedBySearch
            )
        )
    }
}
