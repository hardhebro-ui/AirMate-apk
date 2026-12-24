package com.example.map

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.activities.CompanyActivityCard
import com.example.activities.EventListCard
import com.example.common.EmptyStateCard
import com.example.common.ErrorBanner
import com.example.common.SaathAvatar
import com.example.common.SaathBrandMark
import com.example.common.SampleDataBadge
import com.example.events.EditEventSheet
import com.example.location.LocationFetchResult
import com.example.location.LocationHelper
import com.example.models.MapMarkerItem
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral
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
    var locationHintMessage by remember { mutableStateOf<String?>(null) }
    var showEnablePermissionButton by remember { mutableStateOf(false) }
    var recenterTrigger by remember { mutableIntStateOf(0) }
    val mapsConfigured = remember { hasValidMapsApiKey() }

    suspend fun refreshLocation(recenterOnSuccess: Boolean) {
        val result = LocationHelper.fetchCoarseLocationResult(context)
        viewModel.onLocationResult(result)
        when (result) {
            is LocationFetchResult.Success -> {
                locationHintMessage = null
                showEnablePermissionButton = false
                if (recenterOnSuccess) recenterTrigger++
            }
            LocationFetchResult.PermissionDenied -> {
                locationHintMessage = "Using approximate preview area. Enable location to discover nearby."
                showEnablePermissionButton = true
            }
            LocationFetchResult.LocationDisabled -> {
                locationHintMessage = "Device location is turned off. Turn on Location services for nearby discovery."
                showEnablePermissionButton = false
            }
            LocationFetchResult.Unavailable -> {
                locationHintMessage = null
                showEnablePermissionButton = false
            }
        }
    }

    val locationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants.values.any { it }
        if (granted) {
            scope.launch { refreshLocation(recenterOnSuccess = true) }
        } else {
            locationHintMessage = "Using approximate preview area. Enable location to discover nearby."
            showEnablePermissionButton = true
            viewModel.onLocationResult(LocationFetchResult.PermissionDenied)
        }
    }

    LaunchedEffect(Unit) {
        if (LocationHelper.hasLocationPermission(context)) {
            refreshLocation(recenterOnSuccess = false)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (LocationHelper.hasLocationPermission(context)) {
                    scope.launch { refreshLocation(recenterOnSuccess = false) }
                } else {
                    viewModel.onLocationResult(LocationFetchResult.PermissionDenied)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                    onMarkerClick = { viewModel.selectMarker(it) },
                    onExpandRadius = { viewModel.expandRadiusToMax() },
                    onResetFilters = { viewModel.resetFilters() }
                )
            } else {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (mapsConfigured) {
                        GoogleMapSurface(
                            markers = state.markers,
                            centerLat = state.centerLat,
                            centerLng = state.centerLng,
                            distanceFilter = state.distanceFilter,
                            hasLocationPermission = state.locationPermissionGranted,
                            recenterTrigger = recenterTrigger,
                            onMarkerClick = { viewModel.selectMarker(it) }
                        )
                    } else {
                        InteractivePreviewMap(
                            markers = state.markers,
                            centerLat = state.centerLat,
                            centerLng = state.centerLng,
                            distanceFilter = state.distanceFilter,
                            recenterTrigger = recenterTrigger,
                            onMarkerClick = { viewModel.selectMarker(it) },
                            onSetupBannerClick = { showSetupSheet = true }
                        )
                    }

                    if (!state.isLoading && state.markers.isEmpty()) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(horizontal = 24.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            shadowElevation = 6.dp
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = "No nearby activities",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "Nothing found within ${state.distanceFilter.label}. Expand your radius or reset filters.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
                                text = state.searchQuery.ifBlank { "Find people, events and activities" },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.searchQuery.isBlank()) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.searchQuery.isNotBlank()) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Clear search",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { viewModel.updateSearchQuery("") }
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
            }

            // Legend / Error / Permission Banners
            AnimatedVisibility(visible = state.errorMessage != null) {
                state.errorMessage?.let { msg ->
                    ErrorBanner(
                        message = msg,
                        onDismiss = { viewModel.clearErrorMessage() },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                    )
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
                    Row(
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.LocationOff, null, tint = SaathCoral, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = locationHintMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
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
                        }
                        IconButton(onClick = { locationHintMessage = null }) {
                            Icon(Icons.Rounded.Close, "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (!state.isListMode) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (state.usingSampleData) {
                        SampleDataBadge("SAMPLE PREVIEW • ${state.markers.size}")
                    } else {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                        ) {
                            Text(
                                text = "Live • ${state.markers.size} within ${state.distanceFilter.label}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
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
                            LegendDot(SaathCoral, "Company")
                            LegendDot(extended.availableGreen, "Available")
                        }
                    }
                }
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
                        if (LocationHelper.hasLocationPermission(context)) {
                            scope.launch { refreshLocation(recenterOnSuccess = true) }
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
                    Icon(Icons.Rounded.MyLocation, contentDescription = "Center on current location")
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
                onEditComment = { commentId, text ->
                    viewModel.updateEventComment(marker.event.id, commentId, text)
                },
                onDeleteComment = { commentId ->
                    viewModel.deleteEventComment(marker.event.id, commentId)
                },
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
        is MapMarkerItem.ActivityMarker -> ActivityDetailSheet(
            activity = marker.activity,
            nowMillis = state.nowMillis,
            isOwnPost = !marker.activity.sampleData && marker.activity.creatorId == state.currentUserId,
            isActionInProgress = state.isActionInProgress,
            onDismiss = { viewModel.selectMarker(null) },
            onSendInterestClick = {
                viewModel.requestActivityMeetup(marker.activity, currentUserDisplayName)
            },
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
            allowSampleFallback = state.allowSampleFallback,
            onDistanceSelect = { viewModel.selectDistance(it) },
            onCategorySelect = { viewModel.selectCategory(it) },
            onSampleToggle = { viewModel.toggleSampleData(it) },
            onResetFilters = { viewModel.resetFilters() },
            onDismiss = { showFilterSheet = false }
        )
    }
    if (showSearchSheet) {
        SearchOverlaySheet(
            query = state.searchQuery,
            resultCount = state.markers.size,
            onQueryChange = { viewModel.updateSearchQuery(it) },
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
    onMarkerClick: (MapMarkerItem) -> Unit,
    onExpandRadius: () -> Unit,
    onResetFilters: () -> Unit
) {
    val extended = LocalSaathColors.current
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
                Text(
                    text = "${markers.size} nearby within $distanceLabel",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (usingSampleData) SampleDataBadge("SAMPLE PREVIEW")
            }
        }
        if (markers.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Rounded.Map,
                    title = "No activities within $distanceLabel",
                    description = "Try expanding your search radius to 25 km or resetting your active filters.",
                    actionLabel = "Expand to 25 km",
                    onActionClick = onExpandRadius
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onResetFilters,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reset Filters")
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
