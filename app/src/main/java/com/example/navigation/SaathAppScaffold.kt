package com.example.navigation

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.material3.TextButton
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
import com.example.account.AccountDeletionCoordinator
import com.example.account.AccountDeletionState
import com.example.account.DeletionReauthOutcome
import com.example.account.FirestoreAccountDeletionDataSource
import com.example.authentication.EmailAuthManager
import com.example.authentication.reauthenticateWithGoogle
import com.example.authentication.signOutFromSaath
import com.example.common.Base64ImageHelper
import com.example.common.SaathAvatar
import com.example.common.sanitizePublicPhotoUrl
import com.example.events.CreateWorkflowSheet
import com.example.feed.FeedScreen
import com.example.feed.FeedTab
import com.example.feed.FeedViewModel
import com.example.map.MapHomeScreen
import com.example.map.MapViewModel
import com.example.messaging.ChatScreen
import com.example.messaging.ChatViewModel
import com.example.messaging.InboxScreen
import com.example.messaging.InboxSection
import com.example.messaging.InboxViewModel
import com.example.models.Conversation
import com.example.models.DistanceFilter
import com.example.models.MapMarkerItem
import com.example.notifications.FcmTokenManager
import com.example.notifications.NotificationCenterViewModel
import com.example.notifications.NotificationDispatchRepository
import com.example.notifications.NotificationLogic
import com.example.notifications.NotificationSettingsScreen
import com.example.notifications.NotificationTapPayload
import com.example.notifications.NotificationTargetType
import com.example.preferences.AppPreferences
import com.example.preferences.AppPreferencesRepository
import com.example.preferences.AppThemeMode
import com.example.profile.EditProfileSheet
import com.example.profile.ProfilePhotoPreviewDialog
import com.example.profile.ProfileScreen
import com.example.profile.ProfileViewModel
import com.example.profile.SettingsScreen
import com.example.repositories.DiscoveryRepository
import com.example.repositories.InboxRepository
import com.example.repositories.NotificationRepository
import com.example.repositories.SaathFirestoreProvider
import com.example.repositories.UserRepository
import kotlinx.coroutines.tasks.await
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathGradients
import com.example.ui.theme.SunsetPink
import com.example.ui.theme.SunsetRed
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
    pendingNotificationTap: NotificationTapPayload?,
    onConsumeNotificationTap: () -> Unit,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetDefaultRadiusKm: (Int) -> Unit,
    onSetMeetupAlerts: (Boolean) -> Unit,
    onSetEventAlerts: (Boolean) -> Unit,
    onMarkNotificationPrompted: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val snackbarHostState = remember { SnackbarHostState() }
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { TOP_LEVEL_ROUTES.size })

    var showCreateSheet by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showNotificationSettings by remember { mutableStateOf(false) }
    var showNotificationRationale by remember { mutableStateOf(false) }
    var showAppUpdates by remember { mutableStateOf(false) }
    var showEditProfile by remember { mutableStateOf(false) }
    var activeChat by remember { mutableStateOf<Pair<Conversation, String>?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    val db = remember(context) { SaathFirestoreProvider.getInstance(context) }
    val notificationDispatcher = remember(context) {
        NotificationDispatchRepository(context.applicationContext, Firebase.auth)
    }
    val userRepo = remember(db) { UserRepository(db, Firebase.auth) }
    val discoveryRepo = remember(db, notificationDispatcher) {
        DiscoveryRepository(db, Firebase.auth, notificationDispatcher)
    }
    val inboxRepo = remember(db, notificationDispatcher) {
        InboxRepository(db, Firebase.auth, notificationDispatcher)
    }
    val preferencesRepo = remember(context) {
        AppPreferencesRepository(context.applicationContext)
    }
    val accountDeletionCoordinator = remember(user.uid, db, preferencesRepo, credentialManager) {
        AccountDeletionCoordinator(
            FirestoreAccountDeletionDataSource(
                context = context.applicationContext,
                db = db,
                auth = Firebase.auth,
                preferencesRepository = preferencesRepo,
                credentialManager = credentialManager
            )
        )
    }
    val accountDeletionState by accountDeletionCoordinator.state.collectAsStateWithLifecycle()

    LaunchedEffect(accountDeletionState) {
        if (accountDeletionState is AccountDeletionState.Success) {
            showSettings = false
            showNotificationSettings = false
            showAppUpdates = false
            showEditProfile = false
            activeChat = null
        }
    }

    val mapViewModel: MapViewModel = viewModel(
        key = "map_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val fs = SaathFirestoreProvider.getInstance(app)
                MapViewModel(
                    DiscoveryRepository(fs, Firebase.auth, notificationDispatcher),
                    InboxRepository(fs, Firebase.auth, notificationDispatcher),
                    UserRepository(fs, Firebase.auth),
                    user.uid,
                    com.example.map.GooglePlacesDataSource(app)
                )
            }
        }
    )
    val feedViewModel: FeedViewModel = viewModel(
        key = "feed_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val fs = SaathFirestoreProvider.getInstance(app)
                FeedViewModel(
                    DiscoveryRepository(fs, Firebase.auth, notificationDispatcher),
                    user.uid,
                    InboxRepository(fs, Firebase.auth, notificationDispatcher),
                    UserRepository(fs, Firebase.auth)
                )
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
                    InboxRepository(fs, Firebase.auth, notificationDispatcher),
                    DiscoveryRepository(fs, Firebase.auth, notificationDispatcher),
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
                    DiscoveryRepository(fs, Firebase.auth, notificationDispatcher),
                    InboxRepository(fs, Firebase.auth, notificationDispatcher),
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

    val notificationViewModel: NotificationCenterViewModel = viewModel(
        key = "notif_center_${user.uid}",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                NotificationCenterViewModel(
                    notificationRepository = NotificationRepository(
                        SaathFirestoreProvider.getInstance(app),
                        Firebase.auth
                    ),
                    currentUserId = user.uid
                )
            }
        }
    )

    DisposableEffect(notificationViewModel, user.uid) {
        notificationViewModel.ensureListening()
        onDispose {
            notificationViewModel.cancelListeners()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        onMarkNotificationPrompted()
        if (granted) {
            scope.launch { FcmTokenManager.syncCurrentTokenForUser(context, user.uid, force = true) }
        }
    }

    val mapState by mapViewModel.uiState.collectAsStateWithLifecycle()
    val inboxState by inboxViewModel.uiState.collectAsStateWithLifecycle()
    val notifState by notificationViewModel.uiState.collectAsStateWithLifecycle()
    val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
    val updateState by updateViewModel.uiState.collectAsStateWithLifecycle()

    // Register FCM token after sign-in and prompt for POST_NOTIFICATIONS at most once on Android 13+.
    LaunchedEffect(user.uid) {
        FcmTokenManager.syncCurrentTokenForUser(context, user.uid)
    }
    LaunchedEffect(user.uid, preferences.notificationPermissionPrompted) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !preferences.notificationPermissionPrompted) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                showNotificationRationale = true
            }
        }
    }

    // Lightweight 24h-throttled automatic update check (never auto-downloads or auto-installs).
    LaunchedEffect(preferences.lastUpdateCheckMillis) {
        updateViewModel.autoCheckIfDue(preferences.lastUpdateCheckMillis)
    }

    // Re-check install permission & installed version after returning from Android settings/installer.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                updateViewModel.onHostResumed()
                scope.launch { FcmTokenManager.syncCurrentTokenForUser(context, user.uid) }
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

    // Shared photo picker for Settings and EditProfileSheet (routes into ProfilePhotoPreviewDialog above current screen).
    val sharedFallbackDocPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            profileViewModel.processAndStageProfilePhoto(context.applicationContext, uri)
        }
    }

    val sharedPhotoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            profileViewModel.processAndStageProfilePhoto(context.applicationContext, uri)
        }
    }

    fun launchSharedPhotoPicker() {
        if (profileState.isUpdatingPhoto) return
        try {
            sharedPhotoPicker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (_: ActivityNotFoundException) {
            try {
                sharedFallbackDocPicker.launch(arrayOf("image/*"))
            } catch (_: ActivityNotFoundException) {
                profileViewModel.setPhotoError("No photo picker app is available on this device.")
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

    fun handleNotificationTap(payload: NotificationTapPayload) {
        payload.notificationId?.let { notificationViewModel.markRead(it) }
        showSettings = false
        showNotificationSettings = false
        showAppUpdates = false

        when (payload.targetType) {
            NotificationTargetType.CONVERSATION -> {
                if (payload.targetId.isBlank()) {
                    inboxViewModel.selectSection(InboxSection.CHATS)
                    navigateTo(SaathRoutes.INBOX)
                    return
                }
                scope.launch {
                    runCatching {
                        val snap = db.collection("conversations").document(payload.targetId).get().await()
                        if (!snap.exists()) null
                        else {
                            val conv = snap.toObject(Conversation::class.java)?.copy(id = snap.id)
                            if (conv != null && user.uid in conv.participantUids) conv else null
                        }
                    }.onSuccess { conv ->
                        if (conv != null) {
                            activeChat = conv to (payload.titleHint?.takeIf { it.isNotBlank() } ?: conv.title.ifBlank { "AirMate Chat" })
                        } else {
                            inboxViewModel.selectSection(InboxSection.CHATS)
                            navigateTo(SaathRoutes.INBOX)
                            snackbarHostState.showSnackbar("This conversation is no longer available.")
                        }
                    }.onFailure {
                        inboxViewModel.selectSection(InboxSection.CHATS)
                        navigateTo(SaathRoutes.INBOX)
                        snackbarHostState.showSnackbar("Unable to open this conversation right now.")
                    }
                }
            }
            NotificationTargetType.EVENT -> {
                if (payload.targetId.isNotBlank()) {
                    navigateTo(SaathRoutes.MAP)
                    mapViewModel.openEventById(payload.targetId)
                } else {
                    navigateTo(SaathRoutes.MAP)
                }
            }
            NotificationTargetType.MEETING -> {
                inboxViewModel.selectSection(InboxSection.MEETUPS)
                navigateTo(SaathRoutes.INBOX)
            }
            NotificationTargetType.FRIENDSHIP -> {
                inboxViewModel.selectSection(InboxSection.FRIENDS)
                navigateTo(SaathRoutes.INBOX)
            }
            NotificationTargetType.POST -> {
                feedViewModel.selectTab(FeedTab.EXPLORE)
                navigateTo(SaathRoutes.FEED)
            }
            NotificationTargetType.PROFILE -> {
                navigateTo(SaathRoutes.PROFILE)
            }
            NotificationTargetType.SETTINGS -> {
                showSettings = true
                showNotificationSettings = true
            }
            NotificationTargetType.INBOX_ALERTS -> {
                inboxViewModel.selectSection(InboxSection.NOTIFICATIONS)
                navigateTo(SaathRoutes.INBOX)
            }
        }
    }

    LaunchedEffect(pendingNotificationTap) {
        pendingNotificationTap?.let { payload ->
            onConsumeNotificationTap()
            handleNotificationTap(payload)
        }
    }

    // Back from Feed/Inbox/Profile returns cleanly to Map (page 0).
    BackHandler(enabled = pagerState.currentPage != 0 && !showSettings && !showNotificationSettings && !showAppUpdates && !showEditProfile && activeChat == null) {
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
                                containerColor = SunsetPink,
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
                        RailItem(SaathRoutes.INBOX, currentRoute, Icons.Rounded.Inbox, Icons.Outlined.Inbox, "Inbox", notifState.unreadCount) {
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
                                unreadCount = notifState.unreadCount,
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
                                unreadNotificationsCount = if (notifState.preferences.enabled) {
                                    notifState.unreadCount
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
                                notificationViewModel = notificationViewModel,
                                snackbarHostState = snackbarHostState,
                                onExploreClick = { navigateTo(SaathRoutes.MAP) },
                                onOpenEventId = { eventId ->
                                    navigateTo(SaathRoutes.MAP)
                                    mapViewModel.openEventById(eventId)
                                },
                                onOpenConversation = { conversation, title ->
                                    activeChat = conversation to title
                                },
                                onNotificationClick = { notification ->
                                    handleNotificationTap(NotificationLogic.payloadFromNotification(notification))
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
                                onLoadMemories = {
                                    profileViewModel.loadMemoriesEventsIfNeeded(mapState.eligibleEvents)
                                },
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
                onPickPhotoClick = { launchSharedPhotoPicker() },
                onOpenNotificationSettings = { showNotificationSettings = true },
                onOpenAppUpdates = { showAppUpdates = true },
                hasUpdateAvailable = updateState.hasUpdateBadge,
                accountDeletionState = accountDeletionState,
                onDeleteAccountWithPassword = { password ->
                    scope.launch {
                        accountDeletionCoordinator.markReauthenticating()
                        when (val reauth = EmailAuthManager.reauthenticateWithPassword(password)) {
                            DeletionReauthOutcome.Success -> {
                                accountDeletionCoordinator.executeDeletion(
                                    expectedUid = user.uid,
                                    onBeforeDataCleanup = { notificationViewModel.cancelListeners() }
                                )
                            }
                            DeletionReauthOutcome.Cancelled -> accountDeletionCoordinator.recordReauthCancelled()
                            is DeletionReauthOutcome.Failure -> accountDeletionCoordinator.recordReauthFailure(reauth)
                        }
                    }
                },
                onDeleteAccountWithGoogle = {
                    scope.launch {
                        accountDeletionCoordinator.markReauthenticating()
                        when (val reauth = reauthenticateWithGoogle(context, credentialManager)) {
                            DeletionReauthOutcome.Success -> {
                                accountDeletionCoordinator.executeDeletion(
                                    expectedUid = user.uid,
                                    onBeforeDataCleanup = { notificationViewModel.cancelListeners() }
                                )
                            }
                            DeletionReauthOutcome.Cancelled -> accountDeletionCoordinator.recordReauthCancelled()
                            is DeletionReauthOutcome.Failure -> accountDeletionCoordinator.recordReauthFailure(reauth)
                        }
                    }
                },
                onRetryDeleteAccount = {
                    scope.launch {
                        accountDeletionCoordinator.executeDeletion(
                            expectedUid = user.uid,
                            onBeforeDataCleanup = { notificationViewModel.cancelListeners() }
                        )
                    }
                },
                onResetDeleteAccountState = {
                    // Preserves completedSteps if partial cleanup already ran so retry stays safe.
                    accountDeletionCoordinator.resetErrorIfIdle()
                },
                onResetDeleteAccountToReauth = {
                    accountDeletionCoordinator.resetErrorIfIdle()
                },
                onSignOutClick = {
                    showSettings = false
                    showNotificationSettings = false
                    showAppUpdates = false
                    notificationViewModel.cancelListeners()
                    scope.launch {
                        FcmTokenManager.removeCurrentTokenBeforeSignOut(context)
                        signOutFromSaath(credentialManager, scope)
                    }
                },
                onBack = { showSettings = false }
            )
        }

        // Full-screen Notification Preferences overlay launched from Settings
        AnimatedVisibility(
            visible = showNotificationSettings,
            enter = slideInHorizontally(tween(170)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutHorizontally(tween(140)) { it / 4 } + fadeOut(tween(120))
        ) {
            NotificationSettingsScreen(
                viewModel = notificationViewModel,
                onRequestPermission = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                },
                onSyncPushToken = {
                    FcmTokenManager.syncCurrentTokenForUser(context, user.uid, force = true)
                },
                onCheckPushHealth = {
                    notificationDispatcher.checkWorkerHealth()
                },
                onSendTestPush = {
                    notificationDispatcher.sendSelfTestPush()
                },
                onBack = { showNotificationSettings = false }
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

        // Full-screen Real-Time One-to-One Chat overlay (ChatScreen DisposableEffect detaches listeners on close)
        AnimatedVisibility(
            visible = activeChat != null,
            enter = slideInHorizontally(tween(170)) { it / 4 } + fadeIn(tween(150)),
            exit = slideOutHorizontally(tween(140)) { it / 4 } + fadeOut(tween(120))
        ) {
            val chatTarget = activeChat
            if (chatTarget != null) {
                val (conversation, title) = chatTarget
                val chatViewModel: ChatViewModel = viewModel(
                    key = "chat_${user.uid}_${conversation.id}",
                    factory = viewModelFactory {
                        initializer {
                            val app = checkNotNull(this[APPLICATION_KEY])
                            val fs = SaathFirestoreProvider.getInstance(app)
                            ChatViewModel(
                                inboxRepository = InboxRepository(fs, Firebase.auth, notificationDispatcher),
                                userRepository = UserRepository(fs, Firebase.auth),
                                currentUserId = user.uid,
                                initialConversation = conversation,
                                displayTitle = title
                            )
                        }
                    }
                )
                ChatScreen(
                    viewModel = chatViewModel,
                    onBack = { activeChat = null }
                )
            }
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
            photoError = profileState.photoError,
            onDismissPhotoError = { profileViewModel.clearPhotoMessages() },
            onRetryPhoto = {
                if (!profileViewModel.retryStagedPhotoUpload()) {
                    launchSharedPhotoPicker()
                }
            },
            onPickPhoto = { launchSharedPhotoPicker() },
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

    // Shared preview-before-save dialog sits cleanly above Profile, EditProfileSheet, and SettingsScreen
    // so unsaved Edit Profile fields are preserved and upload errors + Retry stay visible inside the dialog.
    val pendingPreviewBmp = profileState.pendingPreviewBitmap
    val pendingPreviewEnc = profileState.pendingPreviewImage
    if (pendingPreviewBmp != null && pendingPreviewEnc != null) {
        ProfilePhotoPreviewDialog(
            displayName = displayName,
            previewBitmap = pendingPreviewBmp,
            encodedImage = pendingPreviewEnc,
            isUploading = profileState.isUpdatingPhoto,
            errorMessage = profileState.photoError,
            onConfirmSave = { profileViewModel.confirmSaveStagedImage() },
            onRetry = { profileViewModel.retryStagedPhotoUpload() },
            onDismissError = { profileViewModel.clearPhotoMessages() },
            onDiscard = { profileViewModel.discardStagedImage() }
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
            isUsingFallbackLocation = mapState.isUsingFallbackLocation,
            onLocationResult = { result -> mapViewModel.onLocationResult(result) },
            onEventPublished = { mapViewModel.retryDiscoveryIfErrored() },
            onDismiss = { showCreateSheet = false },
            onSuccessMessage = { msg ->
                scope.launch { snackbarHostState.showSnackbar(msg) }
            }
        )
    }

    if (showNotificationRationale) {
        AlertDialog(
            onDismissRequest = {
                showNotificationRationale = false
                onMarkNotificationPrompted()
            },
            title = { Text("Stay updated with AirMate") },
            text = {
                Text("Allow notifications to get real-time alerts for new chat messages, event RSVPs, meetup requests, verified friendships, and important safety updates.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showNotificationRationale = false
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            onMarkNotificationPrompted()
                        }
                    },
                    modifier = Modifier.testTag("notification_rationale_allow_button")
                ) {
                    Text("Allow Notifications")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showNotificationRationale = false
                        onMarkNotificationPrompted()
                    },
                    modifier = Modifier.testTag("notification_rationale_not_now_button")
                ) {
                    Text("Not now")
                }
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
                        .background(SaathGradients.cta)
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
                            accentColor = SunsetPink,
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
                        .background(SunsetRed)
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
                            .background(SunsetRed)
                    )
                }
            }
        },
        label = { Text(label) }
    )
}
