package com.example.events

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.location.LocationFetchResult
import com.example.location.LocationHelper
import com.example.map.hasValidMapsApiKey
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SunsetIndigo
import com.example.ui.theme.SunsetMagenta
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.Circle
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.rememberCameraPositionState
import java.util.Locale
import kotlin.math.cos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventLocationPickerDialog(
    initialLat: Double,
    initialLng: Double,
    dialogTitle: String = "Drop Event Pin",
    confirmLabel: String = "Confirm Pin Location",
    onConfirm: (lat: Double, lng: Double, areaLabel: String?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mapsConfigured = remember { hasValidMapsApiKey() }

    val startLat = remember(initialLat) { initialLat.takeIf { it.isFinite() && it in -90.0..90.0 } ?: 37.7749 }
    val startLng = remember(initialLng) { initialLng.takeIf { it.isFinite() && it in -180.0..180.0 } ?: -122.4194 }

    var selectedLat by remember { mutableDoubleStateOf(startLat) }
    var selectedLng by remember { mutableDoubleStateOf(startLng) }
    var resolvedArea by remember { mutableStateOf<String?>(null) }
    var isGeocoding by remember { mutableStateOf(false) }
    var isLocating by remember { mutableStateOf(false) }
    var locationMessage by remember { mutableStateOf<String?>(null) }

    val cameraPositionState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(LatLng(startLat, startLng), 15.2f)
    }

    // Track settled Google Map camera target as the dropped pin coordinate.
    LaunchedEffect(cameraPositionState.isMoving, mapsConfigured) {
        if (mapsConfigured && !cameraPositionState.isMoving) {
            val target = cameraPositionState.position.target
            val (rLat, rLng) = LocationHelper.coarsenEventPin(target.latitude, target.longitude)
            selectedLat = rLat
            selectedLng = rLng
        }
    }

    // Reverse-geocode settled pin coordinate into a readable neighborhood/locality label.
    LaunchedEffect(selectedLat, selectedLng) {
        isGeocoding = true
        delay(350L)
        resolvedArea = LocationHelper.reverseGeocodeAreaLabel(context, selectedLat, selectedLng)
        isGeocoding = false
    }

    suspend fun jumpToCurrentLocation() {
        isLocating = true
        locationMessage = null
        val res = LocationHelper.fetchEventPinLocationResult(context)
        isLocating = false
        when (res) {
            is LocationFetchResult.Success -> {
                val (rLat, rLng) = LocationHelper.coarsenEventPin(res.location.lat, res.location.lng)
                selectedLat = rLat
                selectedLng = rLng
                if (mapsConfigured) {
                    cameraPositionState.animate(
                        CameraUpdateFactory.newLatLngZoom(LatLng(rLat, rLng), 15.6f)
                    )
                }
            }
            LocationFetchResult.PermissionDenied -> {
                locationMessage = "Location permission is required to jump to your current area."
            }
            LocationFetchResult.LocationDisabled -> {
                locationMessage = "Turn on device Location services to jump to your current area."
            }
            LocationFetchResult.Unavailable -> {
                locationMessage = "Couldn't get a location fix yet. Pan or tap the map to drop your pin."
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants.values.any { it }) {
            scope.launch { jumpToCurrentLocation() }
        } else {
            locationMessage = "Location permission denied. Pan or tap the map to place the pin manually."
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = dialogTitle,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    },
                    navigationIcon = {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("pin_picker_close_button")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close map picker")
                        }
                    }
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (mapsConfigured) {
                    GoogleMap(
                        modifier = Modifier.fillMaxSize(),
                        cameraPositionState = cameraPositionState,
                        properties = MapProperties(isMyLocationEnabled = false),
                        uiSettings = MapUiSettings(
                            myLocationButtonEnabled = false,
                            zoomControlsEnabled = true,
                            mapToolbarEnabled = false
                        ),
                        onMapClick = { tapped ->
                            val (rLat, rLng) = LocationHelper.coarsenEventPin(tapped.latitude, tapped.longitude)
                            selectedLat = rLat
                            selectedLng = rLng
                            scope.launch {
                                cameraPositionState.animate(
                                    CameraUpdateFactory.newLatLng(LatLng(rLat, rLng))
                                )
                            }
                        }
                    ) {
                        Circle(
                            center = LatLng(selectedLat, selectedLng),
                            radius = 110.0,
                            fillColor = SunsetMagenta.copy(alpha = 0.14f),
                            strokeColor = SunsetIndigo.copy(alpha = 0.7f),
                            strokeWidth = 2.5f
                        )
                    }
                } else {
                    InteractiveFallbackPinCanvas(
                        centerLat = selectedLat,
                        centerLng = selectedLng,
                        onSelectCoordinate = { newLat, newLng ->
                            val (rLat, rLng) = LocationHelper.coarsenEventPin(newLat, newLng)
                            selectedLat = rLat
                            selectedLng = rLng
                        }
                    )
                }

                // Centered drop pin crosshair — stays fixed while dragging the map underneath.
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(y = (-22).dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOn,
                        contentDescription = "Selected event location pin",
                        tint = SunsetMagenta,
                        modifier = Modifier.size(44.dp)
                    )
                    Box(
                        modifier = Modifier
                            .size(width = 12.dp, height = 4.dp)
                            .background(Color.Black.copy(alpha = 0.28f), CircleShape)
                    )
                }

                // Subtle top instructional pill
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 12.dp, start = 16.dp, end = 16.dp),
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 4.dp
                ) {
                    Text(
                        text = if (mapsConfigured) {
                            "Pan or tap anywhere on the map to drop pin"
                        } else {
                            "Preview mode • Tap canvas or use My Location"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }

                // Real-time current-location button
                SmallFloatingActionButton(
                    onClick = {
                        if (LocationHelper.hasLocationPermission(context)) {
                            scope.launch { jumpToCurrentLocation() }
                        } else {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 196.dp)
                        .testTag("pin_picker_my_location_button")
                ) {
                    if (isLocating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.MyLocation,
                            contentDescription = "Jump to current location"
                        )
                    }
                }

                // Bottom confirmation sheet card
                Surface(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.navigationBars),
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 10.dp
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp)
                    ) {
                        locationMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .background(SunsetMagenta.copy(alpha = 0.14f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.LocationOn,
                                    contentDescription = null,
                                    tint = SunsetMagenta,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = when {
                                        isGeocoding -> "Looking up neighborhood..."
                                        !resolvedArea.isNullOrBlank() -> resolvedArea.orEmpty()
                                        else -> "Dropped meetup pin"
                                    },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%.3f, %.3f • Rounded to ~100 m for privacy",
                                        selectedLat,
                                        selectedLng
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        Button(
                            onClick = {
                                val (finalLat, finalLng) = LocationHelper.coarsenEventPin(selectedLat, selectedLng)
                                onConfirm(finalLat, finalLng, resolvedArea)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("confirm_event_pin_button")
                        ) {
                            Text(confirmLabel)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InteractiveFallbackPinCanvas(
    centerLat: Double,
    centerLng: Double,
    onSelectCoordinate: (Double, Double) -> Unit
) {
    val extended = LocalSaathColors.current
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(extended.mapBase)
            .pointerInput(centerLat, centerLng) {
                detectTapGestures { tapOffset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val dxNorm = (tapOffset.x - w / 2f) / (w / 2f)
                    val dyNorm = -(tapOffset.y - h / 2f) / (h / 2f)
                    val cosLat = cos(Math.toRadians(centerLat.coerceIn(-85.0, 85.0))).coerceAtLeast(0.15)
                    val newLat = (centerLat + dyNorm * 0.015).coerceIn(-90.0, 90.0)
                    val newLng = (centerLng + dxNorm * 0.015 / cosLat).coerceIn(-180.0, 180.0)
                    onSelectCoordinate(newLat, newLng)
                }
            }
    ) {
        val radiusPx = with(density) { 52.dp.toPx() }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val step = 64.dp.toPx()
            var x = 0f
            while (x < size.width) {
                drawLine(extended.mapRoadMinor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2f)
                x += step
            }
            var y = 0f
            while (y < size.height) {
                drawLine(extended.mapRoadMinor, Offset(0f, y), Offset(size.width, y), strokeWidth = 2f)
                y += step
            }
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(SunsetMagenta.copy(alpha = 0.14f), radius = radiusPx, center = center)
            drawCircle(
                color = SunsetIndigo.copy(alpha = 0.65f),
                radius = radiusPx,
                center = center,
                style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f))
            )
        }
    }
}
