package com.example.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.activities.categoryColor
import com.example.activities.categoryIcon
import com.example.common.SaathAvatar
import com.example.domain.EventLifecycle
import com.example.location.LocalDeviceLocation
import com.example.location.LocationAccuracyPolicy
import com.example.models.DistanceFilter
import com.example.models.MapMarkerItem
import com.example.ui.theme.SaathNavy
import com.example.ui.theme.SunsetIndigo
import com.example.ui.theme.SunsetMagenta
import com.example.ui.theme.SunsetRed
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.clustering.ClusterItem
import com.google.maps.android.compose.Circle
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.MapsComposeExperimentalApi
import com.google.maps.android.compose.MarkerComposable
import com.google.maps.android.compose.MarkerState
import com.google.maps.android.compose.clustering.Clustering
import com.google.maps.android.compose.rememberCameraPositionState

private data class SaathClusterItem(
    val marker: MapMarkerItem
) : ClusterItem {
    override fun getPosition(): LatLng = LatLng(marker.lat, marker.lng)
    override fun getTitle(): String = marker.title
    override fun getSnippet(): String = marker.categoryName
    override fun getZIndex(): Float = 1f
}

data class MyLocationCameraRequest(
    val requestId: Int,
    val targetLat: Double,
    val targetLng: Double,
    val zoom: Float
)

@OptIn(MapsComposeExperimentalApi::class)
@Composable
fun GoogleMapSurface(
    markers: List<MapMarkerItem>,
    centerLat: Double,
    centerLng: Double,
    localDeviceLocation: LocalDeviceLocation? = null,
    distanceFilter: DistanceFilter,
    hasLocationPermission: Boolean,
    isUsingFallbackLocation: Boolean = false,
    recenterTrigger: Int,
    recenterRequest: MyLocationCameraRequest? = null,
    selectedPlace: SelectedMapPlace? = null,
    placeCameraRequest: PlaceCameraRequest? = null,
    onViewportBoundsChanged: (MapViewportBounds?) -> Unit = {},
    onMarkerClick: (MapMarkerItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val discoveryCenter = remember(centerLat, centerLng) { LatLng(centerLat, centerLng) }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(
            localDeviceLocation?.let { LatLng(it.lat, it.lng) } ?: discoveryCenter,
            LocationAccuracyPolicy.DEFAULT_DISCOVERY_ZOOM
        )
    }

    var hasAutoCenteredRealLocation by remember { mutableStateOf(false) }

    // Initial discovery overview framing (runs at most once; never overrides user panning or My Location zoom).
    LaunchedEffect(hasLocationPermission, isUsingFallbackLocation) {
        if (hasLocationPermission && !isUsingFallbackLocation && !hasAutoCenteredRealLocation && recenterTrigger == 0) {
            val target = localDeviceLocation?.let { LatLng(it.lat, it.lng) } ?: discoveryCenter
            cameraPositionState.animate(
                update = CameraUpdateFactory.newLatLngZoom(
                    target,
                    LocationAccuracyPolicy.DEFAULT_DISCOVERY_ZOOM
                ),
                durationMs = 550
            )
            hasAutoCenteredRealLocation = true
        }
    }

    // Explicit My Location tap: zoom closely to the exact fresh device-local fix carried in recenterRequest.
    // Eliminates any async StateFlow race and never uses a stale camera zoom or the ~1.1 km coarsened public coord.
    LaunchedEffect(recenterRequest?.requestId, recenterTrigger) {
        val request = recenterRequest
        if (request != null && request.requestId > 0) {
            hasAutoCenteredRealLocation = true
            cameraPositionState.animate(
                update = CameraUpdateFactory.newLatLngZoom(
                    LatLng(request.targetLat, request.targetLng),
                    request.zoom
                ),
                durationMs = 650
            )
        } else if (recenterTrigger > 0) {
            val localFix = localDeviceLocation
            val target = if (localFix != null) {
                LatLng(localFix.lat, localFix.lng)
            } else {
                discoveryCenter
            }
            val targetZoom = localFix?.recommendedZoom ?: LocationAccuracyPolicy.DEFAULT_DISCOVERY_ZOOM
            if (!isUsingFallbackLocation) {
                hasAutoCenteredRealLocation = true
            }
            cameraPositionState.animate(
                update = CameraUpdateFactory.newLatLngZoom(target, targetZoom),
                durationMs = 650
            )
        }
    }

    // Explicit Google Maps place selection: fly camera cleanly to selected place at close zoom.
    // Independent from My Location recenter requests so neither overrides the other.
    LaunchedEffect(placeCameraRequest?.requestId) {
        val request = placeCameraRequest
        if (request != null && request.requestId > 0) {
            hasAutoCenteredRealLocation = true
            cameraPositionState.animate(
                update = CameraUpdateFactory.newLatLngZoom(
                    LatLng(request.lat, request.lng),
                    request.zoom
                ),
                durationMs = 650
            )
        }
    }

    // Passively emit visible viewport bounds once camera stops moving (used only for Places bias).
    LaunchedEffect(cameraPositionState.isMoving) {
        if (!cameraPositionState.isMoving) {
            val bounds = cameraPositionState.projection?.visibleRegion?.latLngBounds
            if (bounds != null) {
                onViewportBoundsChanged(
                    MapViewportBounds(
                        southWestLat = bounds.southwest.latitude,
                        southWestLng = bounds.southwest.longitude,
                        northEastLat = bounds.northeast.latitude,
                        northEastLng = bounds.northeast.longitude
                    )
                )
            }
        }
    }

    val clusterItems = remember(markers) { markers.map { SaathClusterItem(it) } }

    GoogleMap(
        modifier = modifier.fillMaxSize(),
        cameraPositionState = cameraPositionState,
        // Native blue dot renders strictly on the user's own device; Firestore always stores coarsened coords only.
        properties = MapProperties(isMyLocationEnabled = hasLocationPermission),
        uiSettings = MapUiSettings(
            myLocationButtonEnabled = false,
            zoomControlsEnabled = false,
            mapToolbarEnabled = false
        )
    ) {
        Circle(
            center = discoveryCenter,
            radius = distanceFilter.km * 1000.0,
            fillColor = SunsetIndigo.copy(alpha = 0.07f),
            strokeColor = SunsetIndigo.copy(alpha = 0.55f),
            strokeWidth = 3f
        )

        // Show subtle area ring only when native blue dot has no local fix yet.
        if (hasLocationPermission && localDeviceLocation == null) {
            Circle(
                center = discoveryCenter,
                radius = 350.0,
                fillColor = SunsetMagenta.copy(alpha = 0.16f),
                strokeColor = Color.White,
                strokeWidth = 3f
            )
        }

        Clustering(
            items = clusterItems,
            onClusterItemClick = { item ->
                onMarkerClick(item.marker)
                true
            },
            clusterContent = { cluster ->
                Surface(
                    modifier = Modifier.size(44.dp),
                    shape = CircleShape,
                    color = SaathNavy,
                    border = androidx.compose.foundation.BorderStroke(2.dp, SunsetMagenta),
                    shadowElevation = 4.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = cluster.size.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            },
            clusterItemContent = { item ->
                when (val marker = item.marker) {
                    is MapMarkerItem.EventMarker -> {
                        val accent = categoryColor(marker.event.category)
                        val lifecycle = if (marker.event.sampleData) null else EventLifecycle.evaluate(marker.event)
                        val pinColor = if (lifecycle?.isTerminal == true) accent.copy(alpha = 0.52f) else accent
                        Box(modifier = Modifier.size(42.dp)) {
                            Surface(
                                modifier = Modifier
                                    .size(38.dp)
                                    .align(Alignment.Center),
                                shape = RoundedCornerShape(12.dp),
                                color = pinColor,
                                border = androidx.compose.foundation.BorderStroke(2.dp, Color.White),
                                shadowElevation = 4.dp
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = categoryIcon(marker.event.category),
                                        contentDescription = marker.title,
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (lifecycle?.isLiveOrOngoing == true) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(12.dp)
                                        .clip(CircleShape)
                                        .background(SunsetRed)
                                        .border(1.5.dp, Color.White, CircleShape)
                                )
                            }
                        }
                    }
                    is MapMarkerItem.ActivityMarker -> {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = CircleShape,
                            color = Color.White,
                            border = androidx.compose.foundation.BorderStroke(2.5.dp, SunsetMagenta),
                            shadowElevation = 4.dp
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = categoryIcon(marker.activity.category),
                                    contentDescription = marker.title,
                                    tint = SunsetMagenta,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    is MapMarkerItem.PersonMarker -> {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .border(2.dp, Color.White, CircleShape)
                                .background(Color.White)
                                .padding(1.dp)
                        ) {
                            SaathAvatar(
                                initials = marker.availability.sampleAvatarInitials.ifBlank {
                                    marker.availability.displayName.take(2).ifBlank { "AM" }
                                },
                                photoUrl = null,
                                bitmap = null,
                                size = 36.dp,
                                accentColor = Color(marker.availability.sampleAvatarColorHex),
                                showOnlineDot = true
                            )
                        }
                    }
                }
            }
        )

        // Selected Google Maps place pin: rendered strictly OUTSIDE AirMate Clustering
        // so users never confuse a searched place with an AirMate event, activity, or person.
        if (selectedPlace != null && PlacesSearchPolicy.isValidCoordinate(selectedPlace.lat, selectedPlace.lng)) {
            val placeState = remember(selectedPlace.placeId, selectedPlace.lat, selectedPlace.lng) {
                MarkerState(position = LatLng(selectedPlace.lat, selectedPlace.lng))
            }
            MarkerComposable(
                keys = arrayOf<Any>(selectedPlace.placeId, selectedPlace.lat, selectedPlace.lng),
                state = placeState,
                title = selectedPlace.name,
                snippet = selectedPlace.formattedAddress.ifBlank { "Selected place" },
                zIndex = 5f
            ) {
                Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiary,
                        border = androidx.compose.foundation.BorderStroke(2.5.dp, Color.White),
                        shadowElevation = 6.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Place,
                                contentDescription = selectedPlace.name,
                                tint = MaterialTheme.colorScheme.onTertiary,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
