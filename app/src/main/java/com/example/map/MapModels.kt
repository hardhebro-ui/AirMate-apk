package com.example.map

import com.example.BuildConfig
import com.example.models.MapMarkerItem
import kotlin.math.abs

enum class MapFilterChip(val label: String) {
    ALL("All"),
    EVENTS("Events"),
    COMPANY("Find Company"),
    AVAILABLE("Available Now")
}

enum class MapCategorySubFilter(val label: String) {
    ALL("Any category"),
    PARTY("Parties"),
    FOOD("Food"),
    DINNER("Dinner"),
    MOVIES("Movies"),
    GAMING("Gaming"),
    SPORTS("Sports"),
    MUSIC("Music"),
    TRAVEL("Travel"),
    COFFEE("Coffee"),
    WALKING("Walking")
}

data class MapCluster(
    val id: String,
    val centerLat: Double,
    val centerLng: Double,
    val items: List<MapMarkerItem>
) {
    val isCluster: Boolean get() = items.size > 1
}

fun hasValidMapsApiKey(): Boolean {
    val key = BuildConfig.MAPS_API_KEY
    return key.isNotBlank() &&
        !key.startsWith("YOUR_", ignoreCase = true) &&
        !key.startsWith("MY_", ignoreCase = true) &&
        key != "null"
}

/**
 * Simple deterministic grid clustering for preview map markers based on active zoom scale.
 */
fun clusterMarkers(
    items: List<MapMarkerItem>,
    zoomScale: Float
): List<MapCluster> {
    if (zoomScale >= 2.2f || items.size <= 1) {
        return items.map { MapCluster(it.key, it.lat, it.lng, listOf(it)) }
    }
    val threshold = when {
        zoomScale < 1.0f -> 0.018
        zoomScale < 1.5f -> 0.011
        else -> 0.006
    }
    val assigned = mutableSetOf<String>()
    val result = mutableListOf<MapCluster>()
    for (item in items) {
        if (item.key in assigned) continue
        val group = mutableListOf(item)
        assigned.add(item.key)
        for (other in items) {
            if (other.key in assigned) continue
            if (abs(other.lat - item.lat) <= threshold && abs(other.lng - item.lng) <= threshold) {
                group.add(other)
                assigned.add(other.key)
            }
        }
        val avgLat = group.map { it.lat }.average()
        val avgLng = group.map { it.lng }.average()
        result.add(
            MapCluster(
                id = if (group.size == 1) item.key else "cluster_${group.first().key}_${group.size}",
                centerLat = avgLat,
                centerLng = avgLng,
                items = group
            )
        )
    }
    return result
}
