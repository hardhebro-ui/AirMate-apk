package com.example.navigation

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.PersonOutline
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DynamicFeed
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.authentication.signOutFromSaath
import com.example.common.Base64ImageHelper
import com.example.common.SaathAvatar
import com.example.common.sanitizePublicPhotoUrl
import com.example.events.CreateWorkflowSheet
import com.example.feed.FeedScreen
import com.example.feed.FeedViewModel
import com.example.map.MapHomeScreen
import com.example.map.MapViewModel
import com.example.messaging.InboxScreen
import com.example.messaging.InboxSection
import com.example.messaging.InboxViewModel
import com.example.models.DistanceFilter
import com.example.models.MapMarkerItem
import com.example.preferences.AppPreferences
import com.example.preferences.AppPreferencesRepository
import com.example.preferences.AppThemeMode
import com.example.profile.EditProfileSheet
import com.example.profile.ProfileScreen
import com.example.profile.ProfileViewModel
import com.example.profile.SettingsScreen
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.example.repositories.SaathFirestoreProvider
import com.example.repositories.UserRepository
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SaathTeal
import com.example.ui.theme.SaathTealDark
import com.example.updates.AppUpdateViewModel
import com.example.updates.AppUpdatesScreen
import com.example.updates.GitHubUpdateRepository
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch
import kotlin.math.abs

private val TOP_LEVEL_ROUTES = listOf(
    SaathRoutes.MAP,
    SaathRoutes.FEED,
    SaathRoutes.INBOX,
    SaathRoutes.PROFILE
)

@Composable
fun SaathAppScaffold(
    user: FirebaseUser,
    isDarkTheme: Boolean,
    preferences: AppPreferences,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetDefaultRadiusKm: (Int) -> Unit,
    onSetMeetupAlerts: (Boolean) -> Unit,
    onSetEventAlerts: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { TOP_LEVEL_ROUTES.size })

    var showCreateSheet by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showAppUpdates by remember { mutableStateOf(false) }
    var showEditProfile by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current

    val db = remember(context) { SaathFirestoreProvider.getInstance(context) }
    val userRepo = remember(db) { UserRepository(db, Firebase.auth) }
    val discoveryRepo = remember(db) { DiscoveryRepository(db, Firebase.auth) }
    val inboxRepo = remember(db) { InboxRepository(db, Firebase.auth) }

    val mapViewModel: MapViewModel = viewModel(
        key = "map_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val fs = SaathFirestoreProvider.getInstance(app)
                MapViewModel(
                    DiscoveryRepository(fs, Firebase.auth),
                    InboxRepository(fs, Firebase.auth),
                    UserRepository(fs, Firebase.auth),
                    user.uid
                )
            }
        }
    )
    val feedViewModel: FeedViewModel = viewModel(
        key = "feed_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                FeedViewModel(DiscoveryRepository(SaathFirestoreProvider.getInstance(app), Firebase.auth))
            }
        }
    )
    val inboxViewModel: InboxViewModel = viewModel(
        key = "inbox_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val fs = SaathFirestoreProvider.getInstance(app)
                InboxViewModel(
                    InboxRepository(fs, Firebase.auth),
                    DiscoveryRepository(fs, Firebase.auth),
                    UserRepository(fs, Firebase.auth),
                    user.uid
                )
            }
        }
    )
    val profileViewModel: ProfileViewModel = viewModel(
        key = "profile_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val fs = SaathFirestoreProvider.getInstance(app)
                ProfileViewModel(
                    UserRepository(fs, Firebase.auth),
                    DiscoveryRepository(fs, Firebase.auth),
                    InboxRepository(fs, Firebase.auth),
                    user.uid
                )
            }
        }
    )

    val updateViewModel: AppUpdateViewModel = viewModel(
        key = "app_updates",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                AppUpdateViewModel(
                    updateRepository = GitHubUpdateRepository(app.applicationContext),
                    preferencesRepository = AppPreferencesRepository(app.applicationContext)
                )
            }
        }
    )

    val mapState by mapViewModel.uiState.collectAsStateWithLifecycle()
    val inboxState by inboxViewModel.uiState.collectAsStateWithLifecycle()
    val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()

    // Lightweight 24h-throttled automatic update check (never auto-downloads or auto-installs).
    LaunchedEffect(preferences.lastUpdateCheckMillis) {
        updateViewModel.autoCheckIfDue(preferences.lastUpdateCheckMillis)
    }

    // Re-check install permission & installed version after returning from Android settings/installer.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                updateViewModel.onHostResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Apply persisted default discovery radius to MapViewModel.
    LaunchedEffect(preferences.defaultRadiusKm) {
        val target = DistanceFilter.entries.firstOrNull { it.km == preferences.defaultRadiusKm }
            ?: DistanceFilter.KM_10
        mapViewModel.selectDistance(target)
    }

    val currentRoute = TOP_LEVEL_ROUTES.getOrElse(pagerState.currentPage) { SaathRoutes.MAP }
    val displayName = profileState.account?.displayName?.ifBlank { null }
        ?: user.displayName
        ?: "AirMate Member"
    val photoUrl = sanitizePublicPhotoUrl(profileState.account?.photoUrl)
        ?: sanitizePublicPhotoUrl(user.photoUrl?.toString())

    // Shared photo picker for Settings and EditProfileSheet (routes into ProfileScreen's preview-before-save dialog).
    val sharedPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            profileViewModel.setProcessingPhoto(true)
            scope.launch {
                val res = Base64ImageHelper.processProfileImage(context, uri)
                res.fold(
                    onSuccess = { encoded ->
                        profileViewModel.stageProfileImagePreview(encoded)
                        if (showSettings) showSettings = false
                    },
                    onFailure = { err ->
                        profileViewModel.setPhotoError(
                            err.localizedMessage ?: "Could not process selected photo."
                        )
                    }
                )
            }
        }
    }

    fun navigateTo(route: String) {
        val targetIndex = TOP_LEVEL_ROUTES.indexOf(route).takeIf { it >= 0 } ?: 0
        if (targetIndex == pagerState.currentPage) return
        scope.launch {
            if (abs(targetIndex - pagerState.currentPage) == 1) {
                pagerState.animateScrollToPage(
                    page = targetIndex,
                    animationSpec = tween(durationMillis = 150)
                )
            } else {
                pagerState.scrollToPage(targetIndex)
            }
        }
    }

    // Back from Feed/Inbox/Profile returns cleanly to Map (page 0).
    BackHandler(enabled = pagerState.currentPage != 0 && !showSettings && !showAppUpdates && !showEditProfile) {
        navigateTo(SaathRoutes.MAP)
    }

    // Disable horizontal pager swipe while interacting with the live Map canvas (drag/zoom safe!).
    val allowHorizontalSwipe = pagerState.currentPage != 0 || mapState.isListMode

    Box(modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 700.dp

            Row(modifier = Modifier.fillMaxSize()) {
                if (useRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface,
                        header = {
                            FloatingActionButton(
                                onClick = { showCreateSheet = true },
                                containerColor = SaathTealDark,
                                contentColor = Color.White,
                                modifier = Modifier
                                    .padding(vertical = 8.dp)
                                    .testTag("nav_create_button_rail")
                            ) {
                                Icon(Icons.Rounded.Add, "Create")
                            }
                        }
                    ) {
                        RailItem(SaathRoutes.MAP, currentRoute, Icons.Rounded.Map, Icons.Outlined.Map, "Map", 0) {
                            navigateTo(SaathRoutes.MAP)
                        }
                        RailItem(SaathRoutes.FEED, currentRoute, Icons.Rounded.DynamicFeed, Icons.Outlined.DynamicFeed, "Feed", 0) {
                            navigateTo(SaathRoutes.FEED)
                        }
                        RailItem(SaathRoutes.INBOX, currentRoute, Icons.Rounded.Inbox, Icons.Outlined.Inbox, "Inbox", inboxState.unreadCount) {
                            navigateTo(SaathRoutes.INBOX)
                        }
                        RailItem(SaathRoutes.PROFILE, currentRoute, Icons.Rounded.Person, Icons.Outlined.PersonOutline, "Profile", 0) {
                            navigateTo(SaathRoutes.PROFILE)
                        }
                    }
                }

                Scaffold(
                    modifier = Modifier.weight(1f),
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        if (!useRail) {
                            SaathBottomNavBar(
                                currentRoute = currentRoute,
                                unreadCount = inboxState.unreadCount,
                                profileInitials = displayName.take(2),
                                profilePhotoUrl = photoUrl,
                                profileBitmap = profileState.profileBitmap,
                                isAvailableNow = profileState.availabilityIsActive,
                                onSelectRoute = { navigateTo(it) },
                                onCreateClick = { showCreateSheet = true }
                            )
                        }
                    }
                ) { innerPadding ->
                    HorizontalPager(
                        state = pagerState,
                        beyondViewportPageCount = 1,
                        userScrollEnabled = allowHorizontalSwipe,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) { page ->
                        when (TOP_LEVEL_ROUTES[page]) {
                            SaathRoutes.MAP -> MapHomeScreen(
                                viewModel = mapViewModel,
                                currentUserDisplayName = displayName,
                                currentUserPhotoUrl = photoUrl,
                                unreadNotificationsCount = if (preferences.meetupAlertsEnabled || preferences.eventAlertsEnabled) {
                                    inboxState.unreadCount
                                } else {
                                    0
                                },
                                onNotificationsClick = {
                                    inboxViewModel.selectSection(InboxSection.NOTIFICATIONS)
                                    navigateTo(SaathRoutes.INBOX)
                                },
                                snackbarHostState = snackbarHostState
                            )

                            SaathRoutes.FEED -> FeedScreen(
                                viewModel = feedViewModel,
                                snackbarHostState = snackbarHostState,
                                onExploreMapClick = { navigateTo(SaathRoutes.MAP) }
                            )

                            SaathRoutes.INBOX -> InboxScreen(
                                viewModel = inboxViewModel,
                                snackbarHostState = snackbarHostState,
                                onExploreClick = { navigateTo(SaathRoutes.MAP) },
                                onOpenEventId = { eventId ->
                                    navigateTo(SaathRoutes.MAP)
                                    mapViewModel.openEventById(eventId)
                                }
                            )

                            SaathRoutes.PROFILE -> ProfileScreen(
                                viewModel = profileViewModel,
                                fallbackDisplayName = user.displayName ?: "AirMate Explorer",
                                fallbackPhotoUrl = user.photoUrl?.toString(),
                                onOpenSettings = { showSettings = true },
                                onOpenEditProfile = { showEditProfile = true },
                                onOpenEvent = { event ->
                                    navigateTo(SaathRoutes.MAP)
                                    mapViewModel.selectMarker(MapMarkerItem.EventMarker(event))
                                },
                                centerLat = mapState.centerLat,
                                centerLng = mapState.centerLng,
                                hasUpdateAvailable = updateState.hasUpdateBadge
                            )
                        }
                    }
                }
            }
        }

        // Fast full-screen Settings overlay (no bottom bar)
        AnimatedVisibility(
            visible = showSettings,
            enter = slideInHorizontally(tween(170)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutHorizontally(tween(140)) { it / 4 } + fadeOut(tween(120))
        ) {
            SettingsScreen(
                user = user,
                profileViewModel = profileViewModel,
                preferences = preferences,
                centerLat = mapState.centerLat,
                centerLng = mapState.centerLng,
                onSetThemeMode = onSetThemeMode,
                onSetDefaultRadiusKm = onSetDefaultRadiusKm,
                onSetMeetupAlerts = onSetMeetupAlerts,
                onSetEventAlerts = onSetEventAlerts,
                onEditProfileClick = {
                    showSettings = false
                    showEditProfile = true
                },
                onPickPhotoClick = {
                    sharedPhotoPicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onOpenAppUpdates = { showAppUpdates = true },
                hasUpdateAvailable = updateState.hasUpdateBadge,
                onSignOutClick = {
                    showSettings = false
                    showAppUpdates = false
                    signOutFromSaath(credentialManager, scope)
                },
                onBack = { showSettings = false }
            )
        }

        // Full-screen App Updates overlay launched from Settings
        AnimatedVisibility(
            visible = showAppUpdates,
            enter = slideInHorizontally(tween(170)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutHorizontally(tween(140)) { it / 4 } + fadeOut(tween(120))
        ) {
            AppUpdatesScreen(
                viewModel = updateViewModel,
                onBack = { showAppUpdates = false }
            )
        }
    }

    if (showEditProfile) {
        EditProfileSheet(
            account = profileState.account,
            fallbackDisplayName = displayName,
            photoUrl = photoUrl,
            profileBitmap = profileState.profileBitmap,
            isSaving = profileState.isSavingProfile,
            isUpdatingPhoto = profileState.isUpdatingPhoto,
            onPickPhoto = {
                sharedPhotoPicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onRemovePhoto = { profileViewModel.deleteProfileImage() },
            onSave = { name, bio, city, interests ->
                profileViewModel.updateProfileDetails(
                    displayName = name,
                    bio = bio,
                    city = city,
                    interests = interests,
                    onSuccess = { showEditProfile = false }
                )
            },
            onDismiss = { showEditProfile = false }
        )
    }

    if (showCreateSheet) {
        CreateWorkflowSheet(
            displayName = displayName,
            username = profileState.account?.username ?: "airmate_user",
            photoUrl = photoUrl,
            centerLat = mapState.centerLat,
            centerLng = mapState.centerLng,
            discoveryRepository = discoveryRepo,
            userRepository = userRepo,
            onDismiss = { showCreateSheet = false },
            onSuccessMessage = { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg) }
            }
        )
    }
}

@Composable
private fun SaathBottomNavBar(
    currentRoute: String,
    unreadCount: Int,
    profileInitials: String,
    profilePhotoUrl: String?,
    profileBitmap: Bitmap?,
    isAvailableNow: Boolean,
    onSelectRoute: (String) -> Unit,
    onCreateClick: () -> Unit
) {
    val extended = LocalSaathColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        shadowElevation = 8.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(
                thickness = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .height(64.dp)
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceAround
            ) {
                BottomNavItem(
                    label = "Map",
                    selected = currentRoute == SaathRoutes.MAP,
                    selectedIcon = Icons.Rounded.Map,
                    unselectedIcon = Icons.Outlined.Map,
                    tag = "nav_map",
                    onClick = { onSelectRoute(SaathRoutes.MAP) }
                )
                BottomNavItem(
                    label = "Feed",
                    selected = currentRoute == SaathRoutes.FEED,
                    selectedIcon = Icons.Rounded.DynamicFeed,
                    unselectedIcon = Icons.Outlined.DynamicFeed,
                    tag = "nav_feed",
                    onClick = { onSelectRoute(SaathRoutes.FEED) }
                )

                // Prominent Central Create Button
                Box(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .offset(y = (-4).dp)
                        .size(50.dp)
                        .shadow(6.dp, CircleShape)
                        .clip(CircleShape)
                        .background(Brush.linearGradient(listOf(SaathTealDark, SaathTeal)))
                        .clickable(onClick = onCreateClick)
                        .testTag("nav_create"),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "Create event, activity, availability, or post",
                        tint = Color.White,
                        modifier = Modifier.size(28.dp)
                    )
                }

                BottomNavItem(
                    label = "Inbox",
                    selected = currentRoute == SaathRoutes.INBOX,
                    selectedIcon = Icons.Rounded.Inbox,
                    unselectedIcon = Icons.Outlined.Inbox,
                    badgeCount = unreadCount,
                    tag = "nav_inbox",
                    onClick = { onSelectRoute(SaathRoutes.INBOX) }
                )

                // Profile tab with live Base64 avatar!
                val profileSelected = currentRoute == SaathRoutes.PROFILE
                val profileTint = if (profileSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                Column(
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { onSelectRoute(SaathRoutes.PROFILE) }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .testTag("nav_profile"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .border(
                                width = if (profileSelected) 2.dp else 1.dp,
                                color = when {
                                    profileSelected -> MaterialTheme.colorScheme.primary
                                    isAvailableNow -> extended.availableGreen
                                    else -> MaterialTheme.colorScheme.outlineVariant
                                },
                                shape = CircleShape
                            )
                            .padding(2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        SaathAvatar(
                            initials = profileInitials,
                            photoUrl = profilePhotoUrl,
                            bitmap = profileBitmap,
                            size = 24.dp,
                            accentColor = SaathTealDark,
                            showOnlineDot = isAvailableNow
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Profile",
                        style = MaterialTheme.typography.labelSmall,
                        color = profileTint,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    label: String,
    selected: Boolean,
    selectedIcon: ImageVector,
    unselectedIcon: ImageVector,
    tag: String,
    badgeCount: Int = 0,
    onClick: () -> Unit
) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box {
            Icon(
                imageVector = if (selected) selectedIcon else unselectedIcon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(24.dp)
            )
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 4.dp, y = (-2).dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(SaathCoral)
                )
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1
        )
    }
}

@Composable
private fun RailItem(
    route: String,
    currentRoute: String,
    selectedIcon: ImageVector,
    unselectedIcon: ImageVector,
    label: String,
    badgeCount: Int,
    onClick: () -> Unit
) {
    val selected = route == currentRoute
    NavigationRailItem(
        selected = selected,
        onClick = onClick,
        icon = {
            Box {
                Icon(if (selected) selectedIcon else unselectedIcon, label)
                if (badgeCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(SaathCoral)
                    )
                }
            }
        },
        label = { Text(label) }
    )
}
