package com.example.navigation

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.authentication.signOutFromSaath
import com.example.common.sanitizePublicPhotoUrl
import com.example.events.CreateWorkflowSheet
import com.example.feed.FeedScreen
import com.example.feed.FeedViewModel
import com.example.map.MapHomeScreen
import com.example.map.MapViewModel
import com.example.messaging.InboxScreen
import com.example.messaging.InboxSection
import com.example.messaging.InboxViewModel
import com.example.profile.ProfileScreen
import com.example.profile.ProfileViewModel
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.example.repositories.SaathFirestoreProvider
import com.example.repositories.UserRepository
import com.example.ui.theme.SaathCoral
import com.example.ui.theme.SaathTeal
import com.example.ui.theme.SaathTealDark
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

@Composable
fun SaathAppScaffold(
    user: FirebaseUser,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    var showCreateSheet by remember { mutableStateOf(false) }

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
                    user.uid
                )
            }
        }
    )

    val mapState by mapViewModel.uiState.collectAsStateWithLifecycle()
    val inboxState by inboxViewModel.uiState.collectAsStateWithLifecycle()
    val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()

    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: SaathRoutes.MAP

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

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
                            modifier = Modifier.padding(vertical = 8.dp).testTag("nav_create_button_rail")
                        ) {
                            Icon(Icons.Rounded.Add, "Create")
                        }
                    }
                ) {
                    RailItem(SaathRoutes.MAP, currentRoute, Icons.Rounded.Map, Icons.Outlined.Map, "Map", 0) { navigateTo(SaathRoutes.MAP) }
                    RailItem(SaathRoutes.FEED, currentRoute, Icons.Rounded.DynamicFeed, Icons.Outlined.DynamicFeed, "Feed", 0) { navigateTo(SaathRoutes.FEED) }
                    RailItem(SaathRoutes.INBOX, currentRoute, Icons.Rounded.Inbox, Icons.Outlined.Inbox, "Inbox", inboxState.unreadCount) { navigateTo(SaathRoutes.INBOX) }
                    RailItem(SaathRoutes.PROFILE, currentRoute, Icons.Rounded.Person, Icons.Outlined.PersonOutline, "Profile", 0) { navigateTo(SaathRoutes.PROFILE) }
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
                            onSelectRoute = { navigateTo(it) },
                            onCreateClick = { showCreateSheet = true }
                        )
                    }
                }
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = SaathRoutes.MAP,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    composable(SaathRoutes.MAP) {
                        MapHomeScreen(
                            viewModel = mapViewModel,
                            currentUserDisplayName = profileState.account?.displayName?.ifBlank { null }
                                ?: user.displayName
                                ?: "AirMate Member",
                            currentUserPhotoUrl = sanitizePublicPhotoUrl(profileState.account?.photoUrl)
                                ?: sanitizePublicPhotoUrl(user.photoUrl?.toString()),
                            unreadNotificationsCount = inboxState.unreadCount,
                            onNotificationsClick = {
                                inboxViewModel.selectSection(InboxSection.NOTIFICATIONS)
                                navigateTo(SaathRoutes.INBOX)
                            },
                            snackbarHostState = snackbarHostState
                        )
                    }
                    composable(SaathRoutes.FEED) {
                        FeedScreen(
                            viewModel = feedViewModel,
                            snackbarHostState = snackbarHostState,
                            onExploreMapClick = { navigateTo(SaathRoutes.MAP) }
                        )
                    }
                    composable(SaathRoutes.INBOX) {
                        InboxScreen(
                            viewModel = inboxViewModel,
                            snackbarHostState = snackbarHostState,
                            onExploreClick = { navigateTo(SaathRoutes.MAP) },
                            onOpenEventId = { eventId ->
                                navigateTo(SaathRoutes.MAP)
                                mapViewModel.openEventById(eventId)
                            }
                        )
                    }
                    composable(SaathRoutes.PROFILE) {
                        ProfileScreen(
                            viewModel = profileViewModel,
                            fallbackDisplayName = user.displayName ?: "AirMate Explorer",
                            fallbackPhotoUrl = user.photoUrl?.toString(),
                            isDarkTheme = isDarkTheme,
                            onToggleTheme = onToggleTheme,
                            onSignOutClick = {
                                signOutFromSaath(credentialManager, scope)
                            },
                            onOpenEvent = { event ->
                                navigateTo(SaathRoutes.MAP)
                                mapViewModel.selectMarker(com.example.models.MapMarkerItem.EventMarker(event))
                            },
                            centerLat = mapState.centerLat,
                            centerLng = mapState.centerLng
                        )
                    }
                }
            }
        }
    }

    if (showCreateSheet) {
        CreateWorkflowSheet(
            displayName = profileState.account?.displayName ?: user.displayName ?: "AirMate Explorer",
            username = profileState.account?.username ?: "airmate_user",
            photoUrl = sanitizePublicPhotoUrl(profileState.account?.photoUrl)
                ?: sanitizePublicPhotoUrl(user.photoUrl?.toString()),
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
    onSelectRoute: (String) -> Unit,
    onCreateClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.98f),
        tonalElevation = 8.dp,
        shadowElevation = 10.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .height(68.dp)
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
                    .offset(y = (-6).dp)
                    .size(54.dp)
                    .shadow(8.dp, CircleShape)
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
                    modifier = Modifier.size(30.dp)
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
            BottomNavItem(
                label = "Profile",
                selected = currentRoute == SaathRoutes.PROFILE,
                selectedIcon = Icons.Rounded.Person,
                unselectedIcon = Icons.Outlined.PersonOutline,
                tag = "nav_profile",
                onClick = { onSelectRoute(SaathRoutes.PROFILE) }
            )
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
            .padding(horizontal = 10.dp, vertical = 6.dp)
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
