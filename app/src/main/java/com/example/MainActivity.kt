package com.example

import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.account.DeletionGateState
import com.example.account.GraceApiResult
import com.example.account.GraceDeletionLogic
import com.example.account.GraceErrorType
import com.example.account.HttpAccountDeletionBackendClient
import com.example.account.PendingDeletionGateScreen
import com.example.account.RecoveryActionState
import com.example.authentication.AUTH_LOG_TAG
import com.example.authentication.AuthScreen
import com.example.authentication.signOutFromSaath
import com.example.common.SaathBrandMark
import com.example.common.friendlyFirestoreErrorMessage
import com.example.models.UserAccount
import com.example.navigation.SaathAppScaffold
import com.example.onboarding.OnboardingRoute
import com.example.onboarding.OnboardingValidator
import com.example.onboarding.ProfileSetupScreen
import com.example.onboarding.ProfileSetupViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.notifications.FcmTokenManager
import com.example.notifications.NotificationChannels
import com.example.notifications.NotificationLogic
import com.example.notifications.NotificationTapPayload
import com.example.preferences.AppPreferences
import com.example.preferences.AppPreferencesRepository
import com.example.preferences.AppThemeMode
import com.example.repositories.SaathFirestoreProvider
import com.example.repositories.UserRepository
import com.example.ui.theme.SaathTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth

private sealed interface OnboardingGateState {
    data object Loading : OnboardingGateState
    data class NeedsProfileSetup(val existingAccount: UserAccount?) : OnboardingGateState
    data class Completed(val account: UserAccount) : OnboardingGateState
    data class Error(val message: String) : OnboardingGateState
}

class MainActivity : ComponentActivity() {
    private val pendingNotificationTap = MutableStateFlow<NotificationTapPayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationChannels.ensureCreated(applicationContext)
        parseNotificationIntent(intent)
        enableEdgeToEdge()
        setContent {
            val context = LocalContext.current
            val prefsRepo = remember(context) { AppPreferencesRepository(context.applicationContext) }
            val prefs by prefsRepo.preferences.collectAsStateWithLifecycle(initialValue = AppPreferences())
            val pendingTap by pendingNotificationTap.collectAsStateWithLifecycle()
            val scope = rememberCoroutineScope()
            val systemDark = isSystemInDarkTheme()
            val isDark = when (prefs.themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> systemDark
            }

            SaathTheme(darkTheme = isDark) {
                SaathRoot(
                    isDarkTheme = isDark,
                    preferences = prefs,
                    pendingNotificationTap = pendingTap,
                    onConsumeNotificationTap = { pendingNotificationTap.value = null },
                    onSetThemeMode = { mode -> scope.launch { prefsRepo.setThemeMode(mode) } },
                    onSetDefaultRadiusKm = { km -> scope.launch { prefsRepo.setDefaultRadiusKm(km) } },
                    onSetMeetupAlerts = { enabled -> scope.launch { prefsRepo.setMeetupAlertsEnabled(enabled) } },
                    onSetEventAlerts = { enabled -> scope.launch { prefsRepo.setEventAlertsEnabled(enabled) } },
                    onMarkNotificationPrompted = { scope.launch { prefsRepo.setNotificationPermissionPrompted(true) } }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseNotificationIntent(intent)
    }

    private fun parseNotificationIntent(intent: Intent?) {
        val extras = intent?.extras ?: return
        val data = mutableMapOf<String, String>()
        // Support both AirMate foreground extras and FCM background notification data keys.
        extras.getString(NotificationLogic.EXTRA_TARGET_TYPE)?.let { data["targetType"] = it }
        extras.getString(NotificationLogic.EXTRA_TARGET_ID)?.let { data["targetId"] = it }
        extras.getString(NotificationLogic.EXTRA_SECONDARY_ID)?.let { data["secondaryId"] = it }
        extras.getString(NotificationLogic.EXTRA_NOTIFICATION_ID)?.let { data["notificationId"] = it }
        extras.getString(NotificationLogic.EXTRA_TITLE_HINT)?.let { data["actorName"] = it }
        if (data.isEmpty()) {
            listOf("targetType", "targetId", "secondaryId", "notificationId", "actorName", "type").forEach { k ->
                extras.getString(k)?.let { data[k] = it }
            }
        }
        val payload = NotificationLogic.payloadFromDataMap(data)
        if (payload != null) {
            pendingNotificationTap.value = payload
            // Clear consumed extras so configuration changes do not re-trigger navigation.
            listOf(
                NotificationLogic.EXTRA_TARGET_TYPE,
                NotificationLogic.EXTRA_TARGET_ID,
                NotificationLogic.EXTRA_SECONDARY_ID,
                NotificationLogic.EXTRA_NOTIFICATION_ID,
                NotificationLogic.EXTRA_TITLE_HINT,
                "targetType", "targetId", "secondaryId", "notificationId", "actorName", "type"
            ).forEach { intent.removeExtra(it) }
        }
    }
}

@Composable
private fun SaathRoot(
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
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            val signedIn = auth.currentUser != null
            val providerCount = auth.currentUser?.providerData?.size ?: 0
            Log.i(
                AUTH_LOG_TAG,
                "stage=auth_state event=changed isSignedIn=$signedIn providerCount=$providerCount nextScreen=${if (signedIn) "ONBOARDING_GATE" else "AUTH_SCREEN"}"
            )
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(
            onAuthSuccess = {
                val signedIn = Firebase.auth.currentUser != null
                Log.i(AUTH_LOG_TAG, "stage=auth_screen event=on_auth_success isSignedIn=$signedIn")
                currentUser = Firebase.auth.currentUser
            }
        )
    } else {
        key(user.uid) {
            PendingDeletionGate(
                user = user,
                isDarkTheme = isDarkTheme,
                preferences = preferences,
                pendingNotificationTap = pendingNotificationTap,
                onConsumeNotificationTap = onConsumeNotificationTap,
                onSetThemeMode = onSetThemeMode,
                onSetDefaultRadiusKm = onSetDefaultRadiusKm,
                onSetMeetupAlerts = onSetMeetupAlerts,
                onSetEventAlerts = onSetEventAlerts,
                onMarkNotificationPrompted = onMarkNotificationPrompted
            )
        }
    }
}

@Composable
private fun PendingDeletionGate(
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
    val lifecycleOwner = LocalLifecycleOwner.current
    val credentialManager = remember(context) { CredentialManager.create(context) }
    val gateway = remember(user.uid) { HttpAccountDeletionBackendClient(Firebase.auth) }

    var gateState by remember { mutableStateOf<DeletionGateState>(DeletionGateState.Checking) }
    var checkToken by remember { mutableIntStateOf(0) }
    var hasCompletedInitialCheck by remember { mutableStateOf(false) }

    LaunchedEffect(user.uid, checkToken) {
        if (!hasCompletedInitialCheck) {
            gateState = DeletionGateState.Checking
        }
        when (val res = gateway.fetchStatus()) {
            is GraceApiResult.Success -> {
                hasCompletedInitialCheck = true
                gateState = GraceDeletionLogic.decideGateState(res.value)
            }
            is GraceApiResult.Failure -> {
                // Fail closed: never bypass the recovery gate on network or server errors.
                gateState = DeletionGateState.Error(res.message)
            }
        }
    }

    // Re-check deletion status whenever the app returns to foreground.
    DisposableEffect(lifecycleOwner, user.uid) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && hasCompletedInitialCheck) {
                checkToken += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val performSignOut: () -> Unit = {
        scope.launch {
            runCatching { FcmTokenManager.removeCurrentTokenBeforeSignOut(context) }
            signOutFromSaath(credentialManager, scope)
        }
    }

    when (val current = gateState) {
        DeletionGateState.AllowApp -> {
            AuthenticatedOnboardingGate(
                user = user,
                isDarkTheme = isDarkTheme,
                preferences = preferences,
                pendingNotificationTap = pendingNotificationTap,
                onConsumeNotificationTap = onConsumeNotificationTap,
                onSetThemeMode = onSetThemeMode,
                onSetDefaultRadiusKm = onSetDefaultRadiusKm,
                onSetMeetupAlerts = onSetMeetupAlerts,
                onSetEventAlerts = onSetEventAlerts,
                onMarkNotificationPrompted = onMarkNotificationPrompted
            )
        }

        else -> {
            PendingDeletionGateScreen(
                state = current,
                onRestoreConfirmed = {
                    val pending = gateState as? DeletionGateState.PendingRecovery ?: return@PendingDeletionGateScreen
                    scope.launch {
                        gateState = pending.copy(actionState = RecoveryActionState.Restoring)
                        when (val res = gateway.restoreAccount()) {
                            is GraceApiResult.Success -> {
                                gateState = GraceDeletionLogic.decideGateState(res.value)
                            }
                            is GraceApiResult.Failure -> {
                                gateState = when (res.type) {
                                    GraceErrorType.ALREADY_PROCESSING ->
                                        DeletionGateState.BlockedProcessing(pending.info)
                                    GraceErrorType.ALREADY_COMPLETED ->
                                        DeletionGateState.CompletedDeletion
                                    GraceErrorType.GRACE_EXPIRED ->
                                        pending.copy(
                                            info = pending.info.copy(canRestore = false),
                                            actionState = RecoveryActionState.Error(
                                                message = res.message,
                                                canRetry = false,
                                                terminal = true
                                            )
                                        )
                                    else ->
                                        pending.copy(
                                            actionState = RecoveryActionState.Error(
                                                message = res.message,
                                                canRetry = res.retryable,
                                                terminal = false
                                            )
                                        )
                                }
                            }
                        }
                    }
                },
                onRetryStatus = {
                    hasCompletedInitialCheck = false
                    checkToken += 1
                },
                onSignOut = performSignOut
            )
        }
    }
}

@Composable
private fun AuthenticatedOnboardingGate(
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
    val db = remember(context) { SaathFirestoreProvider.getInstance(context) }
    val userRepo = remember(db) { UserRepository(db, Firebase.auth) }

    var gateState by remember { mutableStateOf<OnboardingGateState>(OnboardingGateState.Loading) }
    var retryToken by remember { mutableIntStateOf(0) }

    LaunchedEffect(user.uid, retryToken) {
        gateState = OnboardingGateState.Loading
        Log.i(AUTH_LOG_TAG, "stage=onboarding_gate event=load_profile_started retryToken=$retryToken")
        val result = userRepo.getUserAccount(user.uid)
        gateState = result.fold(
            onSuccess = { account ->
                val destination = OnboardingValidator.determineDestination(account)
                Log.i(
                    AUTH_LOG_TAG,
                    "stage=onboarding_gate event=navigation_decision hasAccountDoc=${account != null} destination=${destination.name}"
                )
                when (destination) {
                    OnboardingRoute.HOME_MAP -> OnboardingGateState.Completed(account!!)
                    OnboardingRoute.PROFILE_SETUP -> OnboardingGateState.NeedsProfileSetup(account)
                }
            },
            onFailure = { err ->
                Log.e(
                    AUTH_LOG_TAG,
                    "stage=onboarding_gate event=load_profile_failed errorClass=${err.javaClass.simpleName} destination=ERROR"
                )
                OnboardingGateState.Error(
                    friendlyFirestoreErrorMessage(
                        err,
                        "Couldn't load your AirMate profile. Please check your connection and try again."
                    )
                )
            }
        )
    }

    when (val state = gateState) {
        OnboardingGateState.Loading -> OnboardingLoadingScreen()

        is OnboardingGateState.Error -> OnboardingErrorScreen(
            message = state.message,
            onRetry = { retryToken += 1 },
            onSignOut = {
                scope.launch {
                    FcmTokenManager.removeCurrentTokenBeforeSignOut(context)
                    signOutFromSaath(credentialManager, scope)
                }
            }
        )

        is OnboardingGateState.NeedsProfileSetup -> {
            val setupViewModel: ProfileSetupViewModel = viewModel(
                key = "onboarding_${user.uid}",
                factory = viewModelFactory {
                    initializer {
                        ProfileSetupViewModel(
                            userRepository = userRepo,
                            user = user,
                            existingAccount = state.existingAccount
                        )
                    }
                }
            )
            ProfileSetupScreen(
                viewModel = setupViewModel,
                userId = user.uid,
                onCompleted = { savedAccount ->
                    gateState = OnboardingGateState.Completed(savedAccount)
                },
                onExitToWelcome = {
                    scope.launch {
                        FcmTokenManager.removeCurrentTokenBeforeSignOut(context)
                        signOutFromSaath(credentialManager, scope)
                    }
                }
            )
        }

        is OnboardingGateState.Completed -> {
            SaathAppScaffold(
                user = user,
                isDarkTheme = isDarkTheme,
                preferences = preferences,
                pendingNotificationTap = pendingNotificationTap,
                onConsumeNotificationTap = onConsumeNotificationTap,
                onSetThemeMode = onSetThemeMode,
                onSetDefaultRadiusKm = onSetDefaultRadiusKm,
                onSetMeetupAlerts = onSetMeetupAlerts,
                onSetEventAlerts = onSetEventAlerts,
                onMarkNotificationPrompted = onMarkNotificationPrompted
            )
        }
    }
}

@Composable
private fun OnboardingLoadingScreen() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("onboarding_loading_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            SaathBrandMark(size = 68.dp)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "AirMate",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Discover. Meet. Connect.",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(22.dp))
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "Checking your profile...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun OnboardingErrorScreen(
    message: String,
    onRetry: () -> Unit,
    onSignOut: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp)
            .testTag("onboarding_error_screen"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            SaathBrandMark(size = 52.dp)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "Couldn't load your profile",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("onboarding_retry_button")
            ) {
                Text("Try Again")
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedButton(
                onClick = onSignOut,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("onboarding_error_sign_out_button")
            ) {
                Text("Sign Out")
            }
        }
    }
}
