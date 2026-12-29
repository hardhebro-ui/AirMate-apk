package com.example.map

import android.Manifest
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.activities.CompanyActivityCard
import com.example.activities.EditActivitySheet
import com.example.activities.EventListCard
import com.example.common.EmptyStateCard
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.common.SaathBrandMark
import com.example.common.SampleDataBadge
import com.example.events.EditEventSheet
import com.example.location.LocationAccuracyPolicy
import com.example.location.LocationFetchResult
import com.example.location.LocationHelper
import com.example.location.LocationPermissionLevel
import com.example.models.MapMarkerItem
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SunsetMagenta
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun MapHomeScreen(
    viewModel: MapViewModel,
    currentUserDisplayName: String,
    currentUserPhotoUrl: String?,
    unreadNotificationsCount: Int,
    onNotificationsClick: () -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = LocalSaathColors.current

    var showFilterSheet by remember { mutableStateOf(false) }
    var showSearchSheet by remember { mutableStateOf(false) }
    var showSetupSheet by remember { mutableStateOf(false) }
    var showEditEventSheet by remember { mutableStateOf(false) }
    var showEditActivitySheet by remember { mutableStateOf(false) }
    var locationHintMessage by remember { mutableStateOf<String?>(null) }
    var showEnablePermissionButton by remember { mutableStateOf(false) }
    var showSearchAreaButton by remember { mutableStateOf(false) }
    var recenterTrigger by remember { mutableIntStateOf(0) }
    var recenterRequest by remember { mutableStateOf<MyLocationCameraRequest?>(null) }
    var isLocating by remember { mutableStateOf(false) }
    var activeLocationJob by remember { mutableStateOf<Job?>(null) }
    var activeLocationIsFresh by remember { mutableStateOf(false) }
    var locationRequestSeq by remember { mutableIntStateOf(0) }
    var emptyOverlayDismissed by remember { mutableStateOf(false) }
    var pendingRetryAfterResolution by remember { mutableStateOf(false) }
    val mapsConfigured = remember { hasValidMapsApiKey() }

    LaunchedEffect(
        state.selectedFilter,
        state.selectedCategory,
        state.distanceFilter,
        state.showPastAndCancelled,
        state.searchQuery,
        state.markers.isEmpty(),
        state.hasEventsQueryError
    ) {
        emptyOverlayDismissed = false
    }

    lateinit var triggerLocationRefresh: (recenterOnSuccess: Boolean, requireFreshFix: Boolean) -> Unit

    val locationSettingsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { activityResult ->
        if (activityResult.resultCode == Activity.RESULT_OK) {
            pendingRetryAfterResolution = true
        } else {
            locationHintMessage = "Turn on Location services and Google Location Accuracy for a reliable fix."
            showEnablePermissionButton = false
        }
    }

    triggerLocationRefresh = refresh@{ recenterOnSuccess: Boolean, requireFreshFix: Boolean ->
        // Prevent rapid repeated explicit taps from spawning competing requests,
        // but ALWAYS allow an explicit fresh Locate tap (or post-permission recenter)
        // to supersede a passive background startup/ON_RESUME fetch.
        val jobActive = activeLocationJob?.isActive == true
        if (jobActive) {
            if (!requireFreshFix || activeLocationIsFresh) return@refresh
            activeLocationJob?.cancel()
        }
        val requestId = locationRequestSeq + 1
        locationRequestSeq = requestId
        activeLocationIsFresh = requireFreshFix
        activeLocationJob = scope.launch {
            isLocating = requireFreshFix
            if (requireFreshFix) {
                locationHintMessage = "Finding your location (GPS & Wi-Fi)…"
                showEnablePermissionButton = false
                showSearchAreaButton = false
            }
            try {
                val result = LocationHelper.fetchCoarseLocationResult(
                    context = context,
                    requireFreshFix = requireFreshFix
                )
                if (locationRequestSeq != requestId) return@launch
                viewModel.onLocationResult(result)
                when (result) {
                    is LocationFetchResult.Success -> {
                        val localFix = result.localDevice
                        when {
                            localFix?.permissionLevel == LocationPermissionLevel.APPROXIMATE -> {
                                locationHintMessage = "Approximate location is enabled. Street-level zoom requires Precise location in Android settings."
                                showEnablePermissionButton = false
                                showSearchAreaButton = false
                            }
                            localFix?.isFromCache == true &&
                                localFix.ageMillis > LocationAccuracyPolicy.MAX_CACHED_AGE_MS -> {
                                val ageLabel = LocationAccuracyPolicy.formatFixAgeLabel(localFix.ageMillis)
                                locationHintMessage = "Showing your recent area ($ageLabel ago). Tap Locate for a live fix."
                                showEnablePermissionButton = false
                                showSearchAreaButton = false
                            }
                            localFix?.isLowAccuracy == true -> {
                                val accLabel = localFix.accuracyMeters?.let { "±${it.toInt()} m" } ?: "low accuracy"
                                locationHintMessage = "Location fix is approximate right now ($accLabel). Move near a window or outdoors and tap Locate again."
                                showEnablePermissionButton = false
                                showSearchAreaButton = false
                            }
                            else -> {
                                locationHintMessage = null
                                showEnablePermissionButton = false
                                showSearchAreaButton = false
                            }
                        }
                        if (recenterOnSuccess) {
                            val nextId = recenterTrigger + 1
                            recenterRequest = MyLocationCameraRequest(
                                requestId = nextId,
                                targetLat = localFix?.lat ?: result.location.lat,
                                targetLng = localFix?.lng ?: result.location.lng,
                                zoom = localFix?.recommendedZoom
                                    ?: LocationAccuracyPolicy.DEFAULT_DISCOVERY_ZOOM
                            )
                            recenterTrigger = nextId
                        }
                    }
                    LocationFetchResult.PermissionDenied -> {
                        locationHintMessage = "Using approximate preview area. Enable location to discover nearby."
                        showEnablePermissionButton = true
                        showSearchAreaButton = false
                    }
                    LocationFetchResult.LocationDisabled -> {
                        locationHintMessage = "Device location is turned off. Turn on Location services for nearby discovery."
                        showEnablePermissionButton = false
                        showSearchAreaButton = true
                        if (requireFreshFix) {
                            val resolvable = LocationHelper.checkLocationSettingsResolution(context)
                            if (resolvable != null && locationRequestSeq == requestId) {
                                runCatching {
                                    locationSettingsLauncher.launch(
                                        IntentSenderRequest.Builder(resolvable.resolution).build()
                                    )
                                }
                            }
                        }
                    }
                    LocationFetchResult.Unavailable -> {
                        val diagSuffix = LocationHelper.lastUnavailableDiagnostic
                            ?.takeIf { it.isNotBlank() }
                            ?.let { "\n($it)" }
                            .orEmpty()
                        locationHintMessage = if (requireFreshFix) {
                            "Couldn't get a location fix indoors yet. Move near a window or search your city below.$diagSuffix"
                        } else {
                            "Couldn't get a location fix yet. Using preview area — tap Locate to retry.$diagSuffix"
                        }
                        showEnablePermissionButton = false
                        showSearchAreaButton = true
                        if (requireFreshFix) {
                            val resolvable = LocationHelper.checkLocationSettingsResolution(context)
                            if (resolvable != null && locationRequestSeq == requestId) {
                                runCatching {
                                    locationSettingsLauncher.launch(
                                        IntentSenderRequest.Builder(resolvable.resolution).build()
                                    )
                                }
                            }
                        }
                    }
                }
            } finally {
                if (locationRequestSeq == requestId) {
                    isLocating = false
                    activeLocationIsFresh = false
                    activeLocationJob = null
                }
            }
        }
    }

    LaunchedEffect(pendingRetryAfterResolution) {
        if (pendingRetryAfterResolution) {
            pendingRetryAfterResolution = false
            triggerLocationRefresh(true, true)
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants.values.any { it }
        if (granted) {
            triggerLocationRefresh(true, true)
        } else {
            locationHintMessage = "Using approximate preview area. Enable location to discover nearby."
            showEnablePermissionButton = true
            viewModel.onLocationResult(LocationFetchResult.PermissionDenied)
        }
    }

    LaunchedEffect(Unit) {
        if (LocationHelper.hasLocationPermission(context)) {
            triggerLocationRefresh(false, false)
        } else {
            locationHintMessage = "Using approximate preview area. Enable location so you and nearby users see each other's events."
            showEnablePermissionButton = true
            viewModel.onLocationResult(LocationFetchResult.PermissionDenied)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.retryDiscoveryIfErrored()
                if (LocationHelper.hasLocationPermission(context)) {
                    triggerLocationRefresh(false, false)
                } else {
                    locationHintMessage = "Using approximate preview area. Enable location so you and nearby users see each other's events."
                    showEnablePermissionButton = true
                    viewModel.onLocationResult(LocationFetchResult.PermissionDenied)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            activeLocationJob?.cancel()
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearStatusMessage()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Primary Content: Interactive Map OR List View
        AnimatedContent(
            targetState = state.isListMode,
            label = "mapOrList",
            modifier = Modifier.fillMaxSize()
        ) { isList ->
            if (isList) {
                MapListContent(
                    markers = state.markers,
                    usingSampleData = state.usingSampleData,
                    distanceLabel = state.distanceFilter.label,
                    isUsingFallbackLocation = state.isUsingFallbackLocation,
                    eventsOutsideRadiusCount = state.eventsOutsideRadiusCount,
                    nearestOutsideDistanceKm = state.nearestOutsideDistanceKm,
                    nearestOutsideAreaLabel = state.nearestOutsideAreaLabel,
                    nearestOutsideIsFallback = state.nearestOutsideIsFallback,
                    eventsRawDocCount = state.eventsRawDocCount,
                    eventsSkippedMalformedCount = state.eventsSkippedMalformedCount,
                    eventsExcludedEndedOrCancelled = state.eventsExcludedEndedOrCancelled,
                    eventsExcludedBlocked = state.eventsExcludedBlocked,
                    eventsExcludedInvalidCoords = state.eventsExcludedInvalidCoords,
                    eventsFromCache = state.eventsFromCache,
                    eventsErrorCode = state.eventsErrorCode,
                    eventsErrorMessage = state.eventsErrorMessage,
                    isRefreshing = state.isRefreshing,
                    onMarkerClick = { viewModel.selectMarker(it) },
                    onExpandRadius = { viewModel.expandRadiusToMax() },
                    onShowPastEvents = { viewModel.setShowPastAndCancelled(true) },
                    onResetFilters = { viewModel.resetFilters() },
                    onRefresh = { viewModel.refreshDiscovery() }
                )
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (mapsConfigured) {
                        GoogleMapSurface(
                            markers = state.markers,
                            centerLat = state.centerLat,
                            centerLng = state.centerLng,
                            localDeviceLocation = state.localDeviceLocation,
                            distanceFilter = state.distanceFilter,
                            hasLocationPermission = state.locationPermissionGranted,
                            isUsingFallbackLocation = state.isUsingFallbackLocation,
                            recenterTrigger = recenterTrigger,
                            recenterRequest = recenterRequest,
                            selectedPlace = state.selectedPlace,
                            placeCameraRequest = state.placeCameraRequest,
                            onViewportBoundsChanged = { viewModel.onMapViewportBoundsChanged(it) },
                            onMarkerClick = { viewModel.selectMarker(it) }
                        )
                    } else {
                        InteractivePreviewMap(
                            markers = state.markers,
                            centerLat = state.centerLat,
                            centerLng = state.centerLng,
                            distanceFilter = state.distanceFilter,
                            recenterTrigger = recenterTrigger,
                            nowMillis = state.nowMillis,
                            onMarkerClick = { viewModel.selectMarker(it) },
                            onSetupBannerClick = { showSetupSheet = true }
                        )
                    }

                    if (!state.isLoading && state.markers.isEmpty() && !emptyOverlayDismissed && state.selectedPlace == null) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            shadowElevation = 6.dp
                        ) {
                            Box {
                                IconButton(
                                    onClick = { emptyOverlayDismissed = true },
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .testTag("map_empty_close_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Close",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Column(
                                    modifier = Modifier.padding(
                                        start = 20.dp,
                                        top = 24.dp,
                                        end = 20.dp,
                                        bottom = 20.dp
                                    ),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    val emptyTitle = if (state.hasEventsQueryError) {
                                        "Couldn't load public events (${state.eventsErrorCode})"
                                    } else {
                                        "No nearby activities"
                                    }
                                    val emptyBody = if (state.hasEventsQueryError) {
                                        state.eventsErrorMessage
                                            ?: "The public events query failed (${state.eventsErrorCode}). Tap Retry to try again."
                                    } else if (state.eventsOutsideRadiusCount > 0) {
                                        buildOutsideRadiusHint(
                                            count = state.eventsOutsideRadiusCount,
                                            distanceLabel = state.distanceFilter.label,
                                            nearestKm = state.nearestOutsideDistanceKm,
                                            nearestArea = state.nearestOutsideAreaLabel,
                                            nearestIsFallback = state.nearestOutsideIsFallback,
                                            viewerIsFallback = state.isUsingFallbackLocation
                                        )
                                    } else if (state.eventsExcludedEndedOrCancelled > 0) {
                                        val n = state.eventsExcludedEndedOrCancelled
                                        "No active items within ${state.distanceFilter.label}. $n ended or cancelled event${if (n == 1) " is" else "s are"} hidden — tap Past & Cancelled to view."
                                    } else {
                                        "Nothing found within ${state.distanceFilter.label}. Expand your radius, refresh, or reset filters."
                                    }
                                    Text(
                                        text = emptyTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (state.hasEventsQueryError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.padding(horizontal = 28.dp)
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = emptyBody,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (!state.hasEventsQueryError && !state.usingSampleData) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = buildDiscoveryDiagnosticLine(
                                                rawDocCount = state.eventsRawDocCount,
                                                skippedMalformedCount = state.eventsSkippedMalformedCount,
                                                excludedEndedOrCancelled = state.eventsExcludedEndedOrCancelled,
                                                excludedOutsideRadius = state.eventsOutsideRadiusCount,
                                                excludedInvalidCoords = state.eventsExcludedInvalidCoords,
                                                excludedBlocked = state.eventsExcludedBlocked,
                                                fromCache = state.eventsFromCache,
                                                radiusLabel = state.distanceFilter.label
                                            ),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.testTag("map_empty_diagnostics")
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(14.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = { viewModel.refreshDiscovery() },
                                            modifier = Modifier.testTag("map_empty_refresh_button")
                                        ) {
                                            Text(if (state.isRefreshing) "Refreshing" else if (state.hasEventsQueryError) "Retry" else "Refresh")
                                        }
                                        if (!state.hasEventsQueryError) {
                                            OutlinedButton(onClick = { viewModel.resetFilters() }) {
                                                Text("Reset")
                                            }
                                            Button(onClick = { viewModel.expandRadiusToMax() }) {
                                                Text("25 km")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Floating Header + Horizontal Filter Chips
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = 8.dp)
        ) {
            // Top AirMate Action Bar with inline Search Pill
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                shape = RoundedCornerShape(22.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SaathBrandMark(size = 34.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { showSearchSheet = true }
                            .testTag("map_search_button"),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "Search",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = state.searchQuery.ifBlank { "Search events, people & places" },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.searchQuery.isBlank()) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.searchQuery.isNotBlank()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear search",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .size(18.dp)
                                        .clickable { viewModel.clearSearch() }
                                        .testTag("map_search_bar_clear_button")
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = onNotificationsClick,
                        modifier = Modifier.testTag("map_notifications_button")
                    ) {
                        Box {
                            Icon(
                                imageVector = Icons.Outlined.Notifications,
                                contentDescription = "Notifications",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                            if (unreadNotificationsCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(SaathCoral)
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { showFilterSheet = true },
                        modifier = Modifier.testTag("map_filter_button")
                    ) {
                        Box {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "Radius and category filters",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            if (state.hasActiveFilters) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Horizontally Scrollable Category Chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MapFilterChip.entries.forEach { chip ->
                    val selected = chip == state.selectedFilter
                    FilterChip(
                        selected = selected,
                        onClick = { viewModel.selectFilter(chip) },
                        label = { Text(chip.label, style = MaterialTheme.typography.labelMedium) },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                            selectedContainerColor = MaterialTheme.colorScheme.secondary,
                            selectedLabelColor = MaterialTheme.colorScheme.onSecondary
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                        ),
                        elevation = FilterChipDefaults.filterChipElevation(elevation = 3.dp),
                        modifier = Modifier.testTag("chip_${chip.name.lowercase()}")
                    )
                }
                val showPastLabel = if (state.eventsExcludedEndedOrCancelled > 0 && !state.showPastAndCancelled) {
                    "Past & Cancelled (${state.eventsExcludedEndedOrCancelled})"
                } else {
                    "Past & Cancelled"
                }
                FilterChip(
                    selected = state.showPastAndCancelled,
                    onClick = { viewModel.toggleShowPastAndCancelled() },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text(showPastLabel, style = MaterialTheme.typography.labelMedium) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = state.showPastAndCancelled,
                        borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
                    ),
                    elevation = FilterChipDefaults.filterChipElevation(elevation = 3.dp),
                    modifier = Modifier.testTag("chip_show_past_events")
                )
            }

            // Legend / Error / Permission Banners
            AnimatedVisibility(visible = state.errorMessage != null) {
                state.errorMessage?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ErrorBanner(
                            message = msg,
                            onDismiss = { viewModel.clearErrorMessage() },
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            IconButton(
                                onClick = { viewModel.refreshDiscovery() },
                                modifier = Modifier.testTag("map_error_retry_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Retry loading discovery",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(visible = locationHintMessage != null) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shadowElevation = 3.dp
                ) {
                    Column(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.LocationOff, null, tint = SaathCoral, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = locationHintMessage.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { locationHintMessage = null }) {
                                Icon(Icons.Rounded.Close, "Dismiss", modifier = Modifier.size(16.dp))
                            }
                        }
                        if (showEnablePermissionButton || showSearchAreaButton) {
                            Row(
                                modifier = Modifier.padding(start = 22.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (showEnablePermissionButton) {
                                    TextButton(
                                        onClick = {
                                            locationLauncher.launch(
                                                arrayOf(
                                                    Manifest.permission.ACCESS_COARSE_LOCATION,
                                                    Manifest.permission.ACCESS_FINE_LOCATION
                                                )
                                            )
                                        }
                                    ) {
                                        Text("Enable")
                                    }
                                } else if (showSearchAreaButton) {
                                    TextButton(
                                        onClick = { showSearchSheet = true },
                                        modifier = Modifier.testTag("location_search_area_button")
                                    ) {
                                        Text("Search area")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!state.isListMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.usingSampleData) {
                        SampleDataBadge(
                            label = "SAMPLE PREVIEW • ${state.markers.size}",
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    } else {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (state.hasEventsQueryError) {
                                MaterialTheme.colorScheme.errorContainer
                            } else {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                            },
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Row(
                                modifier = Modifier.padding(start = 10.dp, end = 2.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val statusText = when {
                                    state.hasEventsQueryError -> "Events error • ${state.eventsErrorCode}"
                                    state.eventsOutsideRadiusCount > 0 ->
                                        "Live • ${state.markers.size} in ${state.distanceFilter.label} (${state.eventsOutsideRadiusCount} farther)"
                                    else -> "Live • ${state.markers.size} within ${state.distanceFilter.label}"
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.hasEventsQueryError) {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                IconButton(
                                    onClick = { viewModel.refreshDiscovery() },
                                    modifier = Modifier.testTag("map_refresh_button")
                                ) {
                                    if (state.isRefreshing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = "Refresh nearby events",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Compact Color Legend Pill
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        shadowElevation = 2.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            LegendDot(MaterialTheme.colorScheme.primary, "Event")
                            LegendDot(SunsetMagenta, "Company")
                            LegendDot(extended.availableGreen, "Available")
                        }
                    }
                }
            }
        }

        // Selected Google Maps Place Info Card (distinct from AirMate events; never written to Firestore)
        AnimatedVisibility(
            visible = !state.isListMode && state.selectedPlace != null,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 14.dp, end = 88.dp, bottom = 20.dp)
        ) {
            state.selectedPlace?.let { place ->
                SelectedPlaceCard(
                    place = place,
                    onDismiss = { viewModel.clearSelectedPlace() }
                )
            }
        }

        // Right-side Floating Map Controls: Map/List Toggle & Current Location
        Column(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!state.isListMode) {
                SmallFloatingActionButton(
                    onClick = {
                        if (isLocating) return@SmallFloatingActionButton
                        if (LocationHelper.hasLocationPermission(context)) {
                            triggerLocationRefresh(true, true)
                        } else {
                            locationLauncher.launch(
                                arrayOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("map_locate_button")
                ) {
                    if (isLocating) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    } else {
                        Icon(Icons.Rounded.MyLocation, contentDescription = "Center on current location")
                    }
                }
            }
            FloatingActionButton(
                onClick = { viewModel.toggleListMode() },
                containerColor = MaterialTheme.colorScheme.secondary,
                contentColor = MaterialTheme.colorScheme.onSecondary,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.testTag("map_list_toggle")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (state.isListMode) Icons.Rounded.Map else Icons.AutoMirrored.Rounded.FormatListBulleted,
                        contentDescription = if (state.isListMode) "Switch to map view" else "Switch to list view",
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (state.isListMode) "Map" else "List",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }

    // Active Marker Detail Bottom Sheets
    when (val marker = state.selectedMarker) {
        is MapMarkerItem.EventMarker -> {
            val isHost = !marker.event.sampleData && marker.event.hostId == state.currentUserId
            EventDetailSheet(
                event = marker.event,
                currentUserId = state.currentUserId,
                isHost = isHost,
                nowMillis = state.nowMillis,
                bannerBitmap = state.selectedEventBanner,
                myAttendance = state.myAttendance,
                attendees = state.eventAttendees,
                invitations = state.eventInvitations,
                comments = state.eventComments,
                commentsLoading = state.commentsLoading,
                commentsHasMore = state.commentsHasMore,
                commentsError = state.commentsError,
                isActionInProgress = state.isActionInProgress,
                onDismiss = {
                    showEditEventSheet = false
                    viewModel.selectMarker(null)
                },
                onJoinOrRequestClick = {
                    viewModel.joinOrRequestEvent(
                        event = marker.event,
                        displayName = currentUserDisplayName,
                        photoUrl = currentUserPhotoUrl
                    )
                },
                onLeaveClick = { viewModel.leaveEvent(marker.event) },
                onApproveAttendee = { attendeeUid ->
                    viewModel.respondToEventAttendee(marker.event.id, attendeeUid, approve = true)
                },
                onDeclineAttendee = { attendeeUid ->
                    viewModel.respondToEventAttendee(marker.event.id, attendeeUid, approve = false)
                },
                onEditEventClick = { showEditEventSheet = true },
                onStartEventConfirm = { viewModel.startEvent(marker.event) },
                onCancelEventConfirm = { viewModel.cancelEvent(marker.event) },
                onCompleteEventConfirm = { viewModel.completeEvent(marker.event) },
                onInviteByUsername = { username ->
                    viewModel.inviteUserByUsername(marker.event, currentUserDisplayName, username)
                },
                onRevokeInvitation = { inviteeUid ->
                    viewModel.revokeEventInvitation(marker.event.id, inviteeUid)
                },
                onAddComment = { text ->
                    viewModel.addEventComment(marker.event.id, currentUserDisplayName, text)
                },
                onPublishMemory = { text ->
                    viewModel.publishEventMemory(marker.event, currentUserDisplayName, text)
                },
                onEditComment = { commentId, text, isMemory ->
                    viewModel.updateEventComment(marker.event.id, commentId, text, isMemory)
                },
                onDeleteComment = { commentId, isMemory ->
                    viewModel.deleteEventComment(marker.event.id, commentId, isMemory)
                },
                onLoadMoreComments = { viewModel.loadMoreEventComments() },
                onReportWithReason = { reason ->
                    viewModel.submitReport("EVENT", marker.event.id, reason)
                    viewModel.selectMarker(null)
                },
                onBlockHost = { reason ->
                    viewModel.blockUser(marker.event.hostId, marker.event.hostName, reason)
                }
            )
            if (showEditEventSheet && isHost) {
                EditEventSheet(
                    event = marker.event,
                    existingBannerBitmap = state.selectedEventBanner,
                    isSaving = state.isActionInProgress,
                    errorMessage = state.editEventError,
                    onDismiss = { showEditEventSheet = false },
                    onSave = { form ->
                        viewModel.saveEditedEvent(marker.event, form) {
                            showEditEventSheet = false
                        }
                    }
                )
            }
        }
        is MapMarkerItem.ActivityMarker -> {
            val isOwnPost = !marker.activity.sampleData && marker.activity.creatorId == state.currentUserId
            ActivityDetailSheet(
                activity = marker.activity,
                nowMillis = state.nowMillis,
                isOwnPost = isOwnPost,
                isActionInProgress = state.isActionInProgress,
                onDismiss = {
                    showEditActivitySheet = false
                    viewModel.selectMarker(null)
                },
                onSendInterestClick = {
                    viewModel.requestActivityMeetup(marker.activity, currentUserDisplayName)
                },
                onEditActivityClick = { showEditActivitySheet = true },
                onCloseActivityConfirm = {
                    viewModel.cancelActivity(marker.activity)
                },
                onReportWithReason = { reason ->
                    viewModel.submitReport("ACTIVITY", marker.activity.id, reason)
                    viewModel.selectMarker(null)
                },
                onBlockCreator = { reason ->
                    viewModel.blockUser(marker.activity.creatorId, marker.activity.creatorName, reason)
                }
            )
            if (showEditActivitySheet && isOwnPost) {
                EditActivitySheet(
                    activity = marker.activity,
                    isSaving = state.isActionInProgress,
                    errorMessage = state.editActivityError,
                    onDismiss = { showEditActivitySheet = false },
                    onSave = { title, desc, type, cat, area, needed, time, lat, lng, usePin, expiryMillis ->
                        viewModel.saveEditedActivity(
                            activity = marker.activity,
                            title = title,
                            description = desc,
                            activityType = type,
                            category = cat,
                            areaLabel = area,
                            neededCount = needed,
                            timeLabel = time,
                            coarseLat = lat,
                            coarseLng = lng,
                            useVenuePinPrecision = usePin,
                            expiresAtMillis = expiryMillis,
                            onSuccess = { showEditActivitySheet = false }
                        )
                    }
                )
            }
        }
        is MapMarkerItem.PersonMarker -> PersonPreviewSheet(
            availability = marker.availability,
            nowMillis = state.nowMillis,
            avatarBitmap = state.selectedPersonAvatar,
            isSelf = !marker.availability.sampleData && marker.availability.userId == state.currentUserId,
            isActionInProgress = state.isActionInProgress,
            onDismiss = { viewModel.selectMarker(null) },
            onWaveClick = {
                viewModel.requestPersonMeetup(marker.availability, currentUserDisplayName)
            },
            onReportWithReason = { reason ->
                viewModel.submitReport("USER", marker.availability.userId, reason)
                viewModel.selectMarker(null)
            },
            onBlockPerson = { reason ->
                viewModel.blockUser(marker.availability.userId, marker.availability.displayName, reason)
            }
        )
        null -> Unit
    }

    if (showFilterSheet) {
        DistanceFilterSheet(
            selectedDistance = state.distanceFilter,
            selectedCategory = state.selectedCategory,
            showPastAndCancelled = state.showPastAndCancelled,
            allowSampleFallback = state.allowSampleFallback,
            onDistanceSelect = { viewModel.selectDistance(it) },
            onCategorySelect = { viewModel.selectCategory(it) },
            onShowPastAndCancelledToggle = { viewModel.setShowPastAndCancelled(it) },
            onSampleToggle = { viewModel.toggleSampleData(it) },
            onResetFilters = { viewModel.resetFilters() },
            onDismiss = { showFilterSheet = false }
        )
    }
    if (showSearchSheet) {
        SearchOverlaySheet(
            query = state.searchQuery,
            airMateMarkers = state.markers,
            placesState = state.placesSearchState,
            onQueryChange = { viewModel.updateSearchQuery(it) },
            onClearQuery = { viewModel.clearSearch() },
            onSelectAirMateMarker = { marker ->
                showSearchSheet = false
                viewModel.selectMarker(marker)
            },
            onSelectPlaceSuggestion = { suggestion ->
                viewModel.selectPlaceSuggestion(suggestion) {
                    showSearchSheet = false
                }
            },
            onDismiss = { showSearchSheet = false }
        )
    }
    if (showSetupSheet) {
        MapSetupInfoSheet(onDismiss = { showSetupSheet = false })
    }
}

@Composable
private fun MapListContent(
    markers: List<MapMarkerItem>,
    usingSampleData: Boolean,
    distanceLabel: String,
    isUsingFallbackLocation: Boolean,
    eventsOutsideRadiusCount: Int,
    nearestOutsideDistanceKm: Double?,
    nearestOutsideAreaLabel: String?,
    nearestOutsideIsFallback: Boolean,
    eventsRawDocCount: Int,
    eventsSkippedMalformedCount: Int,
    eventsExcludedEndedOrCancelled: Int,
    eventsExcludedBlocked: Int,
    eventsExcludedInvalidCoords: Int,
    eventsFromCache: Boolean,
    eventsErrorCode: String?,
    eventsErrorMessage: String?,
    isRefreshing: Boolean,
    onMarkerClick: (MapMarkerItem) -> Unit,
    onExpandRadius: () -> Unit,
    onShowPastEvents: () -> Unit,
    onResetFilters: () -> Unit,
    onRefresh: () -> Unit
) {
    val extended = LocalSaathColors.current
    val hasEventsError = eventsErrorCode != null
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(top = 152.dp, bottom = 110.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (hasEventsError) {
                            "Events error ($eventsErrorCode)"
                        } else {
                            "${markers.size} nearby within $distanceLabel"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = if (hasEventsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground
                    )
                    if (!hasEventsError && !usingSampleData && eventsOutsideRadiusCount > 0) {
                        val noun = if (eventsOutsideRadiusCount == 1) "event" else "events"
                        Text(
                            text = "$eventsOutsideRadiusCount live $noun outside $distanceLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (usingSampleData) SampleDataBadge("SAMPLE PREVIEW")
                    IconButton(
                        onClick = onRefresh,
                        modifier = Modifier.testTag("list_refresh_button")
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh nearby events",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
        if (markers.isEmpty()) {
            item {
                val emptyTitle = if (hasEventsError) {
                    "Couldn't load public events ($eventsErrorCode)"
                } else {
                    "No activities within $distanceLabel"
                }
                val emptyDescription = if (hasEventsError) {
                    eventsErrorMessage
                        ?: "The public events query failed ($eventsErrorCode). Tap Retry to try again."
                } else if (eventsOutsideRadiusCount > 0) {
                    buildOutsideRadiusHint(
                        count = eventsOutsideRadiusCount,
                        distanceLabel = distanceLabel,
                        nearestKm = nearestOutsideDistanceKm,
                        nearestArea = nearestOutsideAreaLabel,
                        nearestIsFallback = nearestOutsideIsFallback,
                        viewerIsFallback = isUsingFallbackLocation
                    )
                } else if (eventsExcludedEndedOrCancelled > 0) {
                    "No active items within $distanceLabel. $eventsExcludedEndedOrCancelled ended or cancelled event${if (eventsExcludedEndedOrCancelled == 1) " is" else "s are"} currently hidden."
                } else {
                    "Try expanding your search radius to 25 km, refreshing, or resetting your active filters."
                }
                EmptyStateCard(
                    icon = Icons.Rounded.Map,
                    title = emptyTitle,
                    description = emptyDescription,
                    actionLabel = when {
                        hasEventsError -> "Retry"
                        eventsOutsideRadiusCount > 0 -> "Expand to 25 km"
                        eventsExcludedEndedOrCancelled > 0 -> "Show Past & Cancelled"
                        else -> "Expand to 25 km"
                    },
                    onActionClick = when {
                        hasEventsError -> onRefresh
                        eventsOutsideRadiusCount > 0 -> onExpandRadius
                        eventsExcludedEndedOrCancelled > 0 -> onShowPastEvents
                        else -> onExpandRadius
                    }
                )
                if (!hasEventsError && !usingSampleData) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = buildDiscoveryDiagnosticLine(
                            rawDocCount = eventsRawDocCount,
                            skippedMalformedCount = eventsSkippedMalformedCount,
                            excludedEndedOrCancelled = eventsExcludedEndedOrCancelled,
                            excludedOutsideRadius = eventsOutsideRadiusCount,
                            excludedInvalidCoords = eventsExcludedInvalidCoords,
                            excludedBlocked = eventsExcludedBlocked,
                            fromCache = eventsFromCache,
                            radiusLabel = distanceLabel
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .testTag("list_empty_diagnostics")
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onRefresh,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("list_empty_refresh_button")
                    ) {
                        Text(if (isRefreshing) "Refreshing..." else "Refresh")
                    }
                    if (!hasEventsError) {
                        OutlinedButton(
                            onClick = onResetFilters,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Reset Filters")
                        }
                    }
                }
            }
        } else {
            items(markers, key = { it.key }) { item ->
                when (item) {
                    is MapMarkerItem.EventMarker -> EventListCard(
                        event = item.event,
                        onClick = { onMarkerClick(item) }
                    )
                    is MapMarkerItem.ActivityMarker -> CompanyActivityCard(
                        activity = item.activity,
                        onClick = { onMarkerClick(item) }
                    )
                    is MapMarkerItem.PersonMarker -> {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onMarkerClick(item) },
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 1.dp
                        ) {
                            Row(
                                modifier = Modifier.padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                SaathAvatar(
                                    initials = item.availability.sampleAvatarInitials,
                                    photoUrl = item.availability.photoUrl,
                                    size = 48.dp,
                                    accentColor = Color(item.availability.sampleAvatarColorHex),
                                    showOnlineDot = true
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(item.availability.displayName, style = MaterialTheme.typography.titleMedium)
                                        if (item.availability.sampleData) SampleDataBadge("DEMO")
                                    }
                                    Text(
                                        text = "Available for ${item.availability.mood} • ${item.availability.distanceKm} km",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = extended.availableGreen
                                    )
                                    Text(
                                        text = item.availability.note,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun buildDiscoveryDiagnosticLine(
    rawDocCount: Int,
    skippedMalformedCount: Int,
    excludedEndedOrCancelled: Int,
    excludedOutsideRadius: Int,
    excludedInvalidCoords: Int,
    excludedBlocked: Int,
    fromCache: Boolean,
    radiusLabel: String
): String {
    val parts = mutableListOf<String>()
    parts.add("Public query returned $rawDocCount doc${if (rawDocCount == 1) "" else "s"}")
    if (skippedMalformedCount > 0) parts.add("$skippedMalformedCount unreadable")
    if (excludedEndedOrCancelled > 0) parts.add("$excludedEndedOrCancelled ended/cancelled hidden")
    if (excludedOutsideRadius > 0) parts.add("$excludedOutsideRadius outside $radiusLabel")
    if (excludedInvalidCoords > 0) parts.add("$excludedInvalidCoords invalid coords")
    if (excludedBlocked > 0) parts.add("$excludedBlocked blocked")
    val source = if (fromCache) " (from local cache)" else " (server)"
    return parts.joinToString(" • ") + source
}

private fun buildOutsideRadiusHint(
    count: Int,
    distanceLabel: String,
    nearestKm: Double?,
    nearestArea: String?,
    nearestIsFallback: Boolean,
    viewerIsFallback: Boolean
): String {
    val noun = if (count == 1) "event" else "events"
    val nearestPart = if (nearestKm != null && nearestKm.isFinite()) {
        val areaSuffix = nearestArea?.let { " ($it)" }.orEmpty()
        " Closest is ${nearestKm} km away$areaSuffix."
    } else {
        ""
    }
    val locationNote = when {
        viewerIsFallback -> " Enable device location so you search around your real city instead of the preview area."
        nearestIsFallback -> " The event looks pinned to the preview area (San Francisco) — ask the host to enable location before publishing."
        else -> " Expand your radius to 25 km or check that location is enabled on both devices."
    }
    return "$count live $noun outside $distanceLabel.$nearestPart$locationNote"
}
