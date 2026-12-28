package com.example.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

@OptIn(MapsComposeExperimentalApi::class)
@Composable
fun GoogleMapSurface(
    markers: List<MapMarkerItem>,
    centerLat: Double,
    centerLng: Double,
    distanceFilter: DistanceFilter,
    hasLocationPermission: Boolean,
    isUsingFallbackLocation: Boolean = false,
    recenterTrigger: Int,
    onMarkerClick: (MapMarkerItem) -> Unit,
    modifier: Modifier = Modifier
) {
    val center = remember(centerLat, centerLng) { LatLng(centerLat, centerLng) }
    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(center, 12.6f)
    }

    var hasAutoCenteredRealLocation by remember { mutableStateOf(false) }

    LaunchedEffect(recenterTrigger, hasLocationPermission, isUsingFallbackLocation, center) {
        if (recenterTrigger > 0) {
            cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(center, 13.0f))
            if (!isUsingFallbackLocation) hasAutoCenteredRealLocation = true
        } else if (hasLocationPermission && !isUsingFallbackLocation && !hasAutoCenteredRealLocation) {
            cameraPositionState.animate(CameraUpdateFactory.newLatLngZoom(center, 12.8f))
            hasAutoCenteredRealLocation = true
        }
    }

    val clusterItems = remember(markers) { markers.map { SaathClusterItem(it) } }

    GoogleMap(
        modifier = modifier.fillMaxSize(),
        cameraPositionState = cameraPositionState,
        // Never expose pinpoint GPS dot; show coarsened approximate-area halo instead
        properties = MapProperties(isMyLocationEnabled = false),
        uiSettings = MapUiSettings(
            myLocationButtonEnabled = false,
            zoomControlsEnabled = false,
            mapToolbarEnabled = false
        )
    ) {
        Circle(
            center = center,
            radius = distanceFilter.km * 1000.0,
            fillColor = SunsetIndigo.copy(alpha = 0.07f),
            strokeColor = SunsetIndigo.copy(alpha = 0.55f),
            strokeWidth = 3f
        )

        if (hasLocationPermission) {
            Circle(
                center = center,
                radius = 350.0,
                fillColor = SunsetMagenta.copy(alpha = 0.22f),
                strokeColor = Color.White,
                strokeWidth = 4f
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
    }
}
