package com.example.profile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PrivacyTip
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.account.DeleteAccountFlowDialog
import com.example.account.GraceDeletionRequestState
import com.example.authentication.AuthValidation
import com.example.authentication.EmailAuthManager
import com.example.common.ErrorBanner
import com.example.domain.AvailabilityDuration
import com.example.models.DistanceFilter
import com.example.preferences.AppPreferences
import com.example.preferences.AppThemeMode
import com.example.ui.theme.LocalSaathColors
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    user: FirebaseUser,
    profileViewModel: ProfileViewModel,
    preferences: AppPreferences,
    centerLat: Double,
    centerLng: Double,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetDefaultRadiusKm: (Int) -> Unit,
    onSetMeetupAlerts: (Boolean) -> Unit,
    onSetEventAlerts: (Boolean) -> Unit,
    onEditProfileClick: () -> Unit,
    onPickPhotoClick: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenAppUpdates: () -> Unit,
    hasUpdateAvailable: Boolean = false,
    accountDeletionState: GraceDeletionRequestState = GraceDeletionRequestState.Idle,
    onDeleteAccountWithPassword: (String) -> Unit = {},
    onDeleteAccountWithGoogle: () -> Unit = {},
    onRetryDeleteAccount: () -> Unit = {},
    onResetDeleteAccountState: () -> Unit = {},
    onResetDeleteAccountToReauth: () -> Unit = onResetDeleteAccountState,
    onSignOutAfterDeletionScheduled: () -> Unit = {},
    onSignOutClick: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by profileViewModel.uiState.collectAsStateWithLifecycle()
    val extended = LocalSaathColors.current

    var currentUser by remember(user) { mutableStateOf(user) }
    val providers = remember(currentUser, currentUser.providerData.size) {
        EmailAuthManager.connectedProviders(currentUser)
    }
    val appVersion = remember(context) {
        try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf<String?>(null) }
    var authBusy by remember { mutableStateOf(false) }

    var showChangePasswordDialog by remember { mutableStateOf(false) }
    var showLinkPasswordDialog by remember { mutableStateOf(false) }
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showTermsDialog by remember { mutableStateOf(false) }
    var showAboutDialog by remember { mutableStateOf(false) }
    var showBlockedUsers by remember { mutableStateOf(false) }
    var showDeleteAccountDialog by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    val displayName = state.account?.displayName?.ifBlank { null }
        ?: currentUser.displayName
        ?: "AirMate Member"

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .testTag("settings_screen")
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("settings_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to profile"
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            feedbackMessage?.let { msg ->
                item(key = "settings_msg") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.availableGreen.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, extended.availableGreen.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = extended.availableGreen, modifier = Modifier.weight(1f))
                            TextButton(onClick = { feedbackMessage = null }) { Text("OK") }
                        }
                    }
                }
            }
            feedbackError?.let { msg ->
                item(key = "settings_err") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.weight(1f))
                            TextButton(onClick = { feedbackError = null }) { Text("OK") }
                        }
                    }
                }
            }
            state.photoError?.let { msg ->
                item(key = "settings_photo_err") {
                    ErrorBanner(
                        message = msg,
                        onDismiss = { profileViewModel.clearPhotoMessages() },
                        onRetry = {
                            if (!profileViewModel.retryStagedPhotoUpload()) {
                                onPickPhotoClick()
                            }
                        },
                        retryLabel = "Retry"
                    )
                }
            }
            state.photoStatusMessage?.let { msg ->
                item(key = "settings_photo_msg") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = extended.availableGreen.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, extended.availableGreen.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = extended.availableGreen, modifier = Modifier.weight(1f))
                            TextButton(onClick = { profileViewModel.clearPhotoMessages() }) { Text("OK") }
                        }
                    }
                }
            }

            // A. Account Settings
            item(key = "section_account") {
                SettingsSection("Account") {
                    SettingsInfoRow(
                        icon = Icons.Rounded.Email,
                        title = currentUser.email ?: "No email linked",
                        subtitle = buildString {
                            val labels = providers.labels()
                            append(if (labels.isNotEmpty()) labels.joinToString(" • ") else "Firebase Account")
                            if (currentUser.email != null) {
                                append(if (currentUser.isEmailVerified) " • Verified" else " • Unverified")
                            }
                        }
                    )
                    if (currentUser.email != null && !currentUser.isEmailVerified) {
                        SettingsDivider()
                        SettingsActionRow(
                            icon = Icons.Rounded.MarkEmailRead,
                            title = "Verify email address",
                            subtitle = "Send a verification email or refresh status",
                            trailing = {
                                if (authBusy) {
                                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                } else {
                                    TextButton(onClick = {
                                        authBusy = true
                                        feedbackError = null
                                        scope.launch {
                                            val sendRes = EmailAuthManager.sendEmailVerification()
                                            authBusy = false
                                            sendRes.fold(
                                                onSuccess = { feedbackMessage = "Verification email sent to ${currentUser.email}." },
                                                onFailure = { feedbackError = it.message }
                                            )
                                        }
                                    }) { Text("Send") }
                                }
                            },
                            onClick = {
                                scope.launch {
                                    EmailAuthManager.refreshCurrentUser().onSuccess { refreshed ->
                                        if (refreshed != null) {
                                            currentUser = refreshed
                                            feedbackMessage = if (refreshed.isEmailVerified) {
                                                "Your email is verified."
                                            } else {
                                                "Email not verified yet. Check your inbox."
                                            }
                                        }
                                    }
                                }
                            }
                        )
                    }
                    if (providers.hasPassword) {
                        SettingsDivider()
                        SettingsActionRow(
                            icon = Icons.Rounded.Lock,
                            title = "Change password",
                            subtitle = "Requires your current password",
                            onClick = { showChangePasswordDialog = true },
                            tag = "settings_change_password"
                        )
                        SettingsDivider()
                        SettingsActionRow(
                            icon = Icons.Rounded.Email,
                            title = "Send password reset email",
                            subtitle = currentUser.email ?: "",
                            onClick = {
                                val targetEmail = currentUser.email ?: return@SettingsActionRow
                                authBusy = true
                                feedbackError = null
                                scope.launch {
                                    val res = EmailAuthManager.sendPasswordReset(targetEmail)
                                    authBusy = false
                                    res.fold(
                                        onSuccess = { feedbackMessage = "Password reset link sent to $targetEmail." },
                                        onFailure = { feedbackError = it.message }
                                    )
                                }
                            },
                            tag = "settings_send_reset_email"
                        )
                    } else if (providers.hasGoogle && !currentUser.email.isNullOrBlank()) {
                        SettingsDivider()
                        SettingsActionRow(
                            icon = Icons.Rounded.Lock,
                            title = "Add email & password login",
                            subtitle = "Sign in with Google or password using the same account",
                            onClick = { showLinkPasswordDialog = true },
                            tag = "settings_link_password"
                        )
                    }
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.AutoMirrored.Rounded.Logout,
                        title = "Sign out",
                        subtitle = "Log out of AirMate on this device",
                        isDestructive = true,
                        onClick = { showSignOutDialog = true },
                        tag = "settings_sign_out"
                    )
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.Rounded.DeleteForever,
                        title = "Delete account",
                        subtitle = "Schedule deletion with a 7-day recovery period",
                        isDestructive = true,
                        onClick = {
                            onResetDeleteAccountState()
                            showDeleteAccountDialog = true
                        },
                        tag = "settings_delete_account"
                    )
                }
            }

            // B. Profile Settings
            item(key = "section_profile") {
                SettingsSection("Profile") {
                    SettingsActionRow(
                        icon = Icons.Rounded.Edit,
                        title = "Edit profile details",
                        subtitle = "Display name, bio, city & interests",
                        onClick = onEditProfileClick,
                        tag = "settings_edit_profile"
                    )
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.Rounded.PhotoCamera,
                        title = "Change profile picture",
                        subtitle = if (state.isUpdatingPhoto) {
                            "Processing or uploading photo…"
                        } else {
                            "Compressed JPEG • max 150 KB, stored privately"
                        },
                        trailing = if (state.isUpdatingPhoto) {
                            { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) }
                        } else {
                            null
                        },
                        onClick = { if (!state.isUpdatingPhoto) onPickPhotoClick() },
                        tag = "settings_change_photo"
                    )
                }
            }

            // C. Privacy & Discovery Settings
            item(key = "section_privacy") {
                SettingsSection("Privacy & Discovery") {
                    SettingsSwitchRow(
                        icon = Icons.Rounded.Shield,
                        title = "Profile discovery visibility",
                        subtitle = if (state.isDiscoverable) {
                            "Visible to signed-in AirMate members nearby"
                        } else {
                            "Hidden from public profile lookups"
                        },
                        checked = state.isDiscoverable,
                        enabled = !state.isUpdatingPrivacy,
                        onCheckedChange = { profileViewModel.setDiscoverable(it) },
                        tag = "settings_discoverable_switch"
                    )
                    SettingsDivider()
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (state.availabilityIsActive) {
                                        "Available Now • ${state.availabilityRemainingMinutes}m left"
                                    } else {
                                        "Available Now • Off"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (state.availabilityIsActive) extended.availableGreen else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Opt-in only. Auto-expires and uses coarse area.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = state.availabilityIsActive,
                                onCheckedChange = { enabled ->
                                    profileViewModel.toggleAvailability(
                                        displayName = displayName,
                                        photoUrl = state.account?.photoUrl,
                                        optedIn = enabled,
                                        centerLat = centerLat,
                                        centerLng = centerLng,
                                        duration = state.selectedDuration
                                    )
                                },
                                modifier = Modifier.testTag("settings_availability_switch")
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AvailabilityDuration.entries.forEach { d ->
                                FilterChip(
                                    selected = state.selectedDuration == d,
                                    onClick = {
                                        profileViewModel.selectAvailabilityDuration(d)
                                        if (state.availabilityIsActive) {
                                            profileViewModel.toggleAvailability(
                                                displayName = displayName,
                                                photoUrl = state.account?.photoUrl,
                                                optedIn = true,
                                                centerLat = centerLat,
                                                centerLng = centerLng,
                                                duration = d
                                            )
                                        }
                                    },
                                    label = { Text(d.label, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }
                    }
                    SettingsDivider()
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.Radar, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("Default discovery radius", style = MaterialTheme.typography.titleSmall)
                                Text("Applied automatically when opening Map.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DistanceFilter.entries.forEach { filter ->
                                FilterChip(
                                    selected = preferences.defaultRadiusKm == filter.km,
                                    onClick = { onSetDefaultRadiusKm(filter.km) },
                                    label = { Text(filter.label) },
                                    modifier = Modifier.testTag("settings_radius_${filter.km}")
                                )
                            }
                        }
                    }
                    SettingsDivider()
                    SettingsInfoRow(
                        icon = Icons.Rounded.PrivacyTip,
                        title = "Location privacy",
                        subtitle = "Coarse area only. Exact GPS coordinates are never shared or stored publicly."
                    )
                    SettingsDivider()
                    Column(modifier = Modifier.fillMaxWidth()) {
                        SettingsActionRow(
                            icon = Icons.Rounded.Block,
                            title = "Blocked users (${state.blockedUsers.size})",
                            subtitle = if (showBlockedUsers) "Tap to hide list" else "Manage blocked members",
                            onClick = { showBlockedUsers = !showBlockedUsers },
                            tag = "settings_blocked_users"
                        )
                        if (showBlockedUsers) {
                            Column(
                                modifier = Modifier.padding(start = 48.dp, end = 14.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (state.blockedUsers.isEmpty()) {
                                    Text(
                                        text = "You haven't blocked anyone.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    state.blockedUsers.forEach { blocked ->
                                        val uid = blocked.blockedUserId.ifBlank { blocked.id }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = blocked.blockedDisplayName?.takeIf { it.isNotBlank() } ?: "Blocked member",
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(onClick = { profileViewModel.unblockUser(uid) }) {
                                                Text("Unblock")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // D. App Settings
            item(key = "section_app") {
                SettingsSection("App Preferences") {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Column {
                                Text("Appearance", style = MaterialTheme.typography.titleSmall)
                                Text("Saved locally on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppThemeMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = preferences.themeMode == mode,
                                    onClick = { onSetThemeMode(mode) },
                                    label = { Text(mode.label) },
                                    modifier = Modifier.testTag("settings_theme_${mode.name.lowercase()}")
                                )
                            }
                        }
                    }
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.Rounded.Notifications,
                        title = "Notifications",
                        subtitle = "Push alerts, categories & device permissions",
                        onClick = onOpenNotificationSettings,
                        tag = "settings_notifications"
                    )
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.Rounded.SystemUpdate,
                        title = "App Updates",
                        subtitle = if (hasUpdateAvailable) {
                            "Installed v$appVersion • Update available"
                        } else {
                            "Installed v$appVersion • GitHub Releases"
                        },
                        trailing = if (hasUpdateAvailable) {
                            {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                ) {
                                    Text(
                                        text = "NEW",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        } else null,
                        onClick = onOpenAppUpdates,
                        tag = "settings_app_updates"
                    )
                }
            }

            // E. Support & About
            item(key = "section_about") {
                SettingsSection("Support & About") {
                    SettingsActionRow(
                        icon = Icons.Rounded.Info,
                        title = "About AirMate",
                        subtitle = "Version $appVersion • Discover. Meet. Connect.",
                        onClick = { showAboutDialog = true }
                    )
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.Rounded.PrivacyTip,
                        title = "Privacy summary",
                        subtitle = "How your location, email & photos are protected",
                        onClick = { showPrivacyDialog = true }
                    )
                    SettingsDivider()
                    SettingsActionRow(
                        icon = Icons.Rounded.Shield,
                        title = "Terms & community safety",
                        subtitle = "Guidelines for real-world meetups",
                        onClick = { showTermsDialog = true }
                    )
                }
            }
        }
    }

    if (showChangePasswordDialog) {
        ChangePasswordDialog(
            onDismiss = { showChangePasswordDialog = false },
            onSubmit = { currentPass, newPass, onDone ->
                scope.launch {
                    val res = EmailAuthManager.changePassword(currentPass, newPass)
                    res.fold(
                        onSuccess = {
                            showChangePasswordDialog = false
                            feedbackMessage = "Your password has been updated."
                            onDone(null)
                        },
                        onFailure = { onDone(it.message ?: "Could not update password.") }
                    )
                }
            }
        )
    }

    if (showLinkPasswordDialog) {
        LinkPasswordDialog(
            email = currentUser.email.orEmpty(),
            onDismiss = { showLinkPasswordDialog = false },
            onSubmit = { newPass, onDone ->
                scope.launch {
                    val res = EmailAuthManager.linkPasswordToCurrentAccount(newPass)
                    res.fold(
                        onSuccess = {
                            EmailAuthManager.refreshCurrentUser().onSuccess { refreshed ->
                                if (refreshed != null) currentUser = refreshed
                            }
                            showLinkPasswordDialog = false
                            feedbackMessage = "Email & Password login is now linked to your account."
                            onDone(null)
                        },
                        onFailure = { onDone(it.message ?: "Could not link password.") }
                    )
                }
            }
        )
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            title = { Text("Sign out of AirMate?") },
            text = { Text("You can sign back in anytime using Google or your email and password.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSignOutDialog = false
                        onSignOutClick()
                    },
                    modifier = Modifier.testTag("confirm_sign_out_button")
                ) {
                    Text("Sign Out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = { Text("About AirMate") },
            text = {
                Text("AirMate – Discover. Meet. Connect.\nVersion $appVersion\n\nA privacy-first social discovery app for local events, Find Company activities, and verified real-world friendships.")
            },
            confirmButton = {
                TextButton(onClick = { showAboutDialog = false }) { Text("Close") }
            }
        )
    }

    if (showPrivacyDialog) {
        AlertDialog(
            onDismissRequest = { showPrivacyDialog = false },
            title = { Text("Privacy Summary") },
            text = {
                Text("• Exact GPS coordinates are never shared with other users.\n• Email, date of birth, and gender remain private inside your owner-only account.\n• Profile pictures and event banners are compressed JPEG images (Base64) with strict size caps—no third-party media hosts.\n• Feed posts and event memories are text-only.")
            },
            confirmButton = {
                TextButton(onClick = { showPrivacyDialog = false }) { Text("Got it") }
            }
        )
    }

    if (showTermsDialog) {
        AlertDialog(
            onDismissRequest = { showTermsDialog = false },
            title = { Text("Terms & Safety") },
            text = {
                Text("• Meet in well-lit public venues and let someone you trust know your plans.\n• Respect boundaries and use Block or Report anytime you feel unsafe.\n• Verified friendships are unlocked only when both participants mutually confirm a completed meetup.")
            },
            confirmButton = {
                TextButton(onClick = { showTermsDialog = false }) { Text("Close") }
            }
        )
    }

    if (showDeleteAccountDialog) {
        DeleteAccountFlowDialog(
            email = currentUser.email,
            providers = providers,
            requestState = accountDeletionState,
            onDismiss = {
                if (accountDeletionState !is GraceDeletionRequestState.Submitting &&
                    accountDeletionState !is GraceDeletionRequestState.Reauthenticating &&
                    accountDeletionState !is GraceDeletionRequestState.Scheduled
                ) {
                    showDeleteAccountDialog = false
                    onResetDeleteAccountState()
                }
            },
            onResetToReauth = onResetDeleteAccountToReauth,
            onConfirmPasswordRequest = onDeleteAccountWithPassword,
            onConfirmGoogleRequest = onDeleteAccountWithGoogle,
            onRetryRequestAfterReauth = onRetryDeleteAccount,
            onSignOutAfterScheduled = {
                showDeleteAccountDialog = false
                onSignOutAfterDeletionScheduled()
            }
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp)
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 48.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    )
}

@Composable
private fun SettingsInfoRow(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isDestructive: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    tag: String? = null,
    onClick: () -> Unit
) {
    val tint = if (isDestructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    val mod = if (tag != null) Modifier.testTag(tag) else Modifier
    Row(
        modifier = mod
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = if (isDestructive) tint else MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = tint)
            if (subtitle.isNotBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (trailing != null) {
            trailing()
        } else {
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    tag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}

@Composable
private fun ChangePasswordDialog(
    onDismiss: () -> Unit,
    onSubmit: (currentPassword: String, newPassword: String, onDone: (String?) -> Unit) -> Unit
) {
    var currentPass by remember { mutableStateOf("") }
    var newPass by remember { mutableStateOf("") }
    var confirmPass by remember { mutableStateOf("") }
    var showCurrent by remember { mutableStateOf(false) }
    var showNew by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Change Password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(
                    value = currentPass,
                    onValueChange = { currentPass = it; error = null },
                    label = { Text("Current password") },
                    singleLine = true,
                    visualTransformation = if (showCurrent) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showCurrent = !showCurrent }) {
                            Icon(if (showCurrent) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newPass,
                    onValueChange = { newPass = it; error = null },
                    label = { Text("New password") },
                    singleLine = true,
                    visualTransformation = if (showNew) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showNew = !showNew }) {
                            Icon(if (showNew) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPass,
                    onValueChange = { confirmPass = it; error = null },
                    label = { Text("Confirm new password") },
                    singleLine = true,
                    visualTransformation = if (showNew) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    val curCheck = AuthValidation.validateLoginPassword(currentPass)
                    val newCheck = AuthValidation.validateNewPassword(newPass)
                    val confirmCheck = AuthValidation.validateConfirmPassword(newPass, confirmPass)
                    val err = curCheck.error ?: newCheck.error ?: confirmCheck.error
                    if (err != null) {
                        error = err
                        return@Button
                    }
                    busy = true
                    onSubmit(currentPass, newPass) { msg ->
                        busy = false
                        error = msg
                    }
                }
            ) {
                Text(if (busy) "Updating..." else "Update")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun LinkPasswordDialog(
    email: String,
    onDismiss: () -> Unit,
    onSubmit: (newPassword: String, onDone: (String?) -> Unit) -> Unit
) {
    var newPass by remember { mutableStateOf("") }
    var confirmPass by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Add Email & Password") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Set a password for $email so you can sign in with either Google or Email & Password using the same AirMate account.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                OutlinedTextField(
                    value = newPass,
                    onValueChange = { newPass = it; error = null },
                    label = { Text("New password") },
                    singleLine = true,
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showPass = !showPass }) {
                            Icon(if (showPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, null)
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirmPass,
                    onValueChange = { confirmPass = it; error = null },
                    label = { Text("Confirm password") },
                    singleLine = true,
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy,
                onClick = {
                    val newCheck = AuthValidation.validateNewPassword(newPass)
                    val confirmCheck = AuthValidation.validateConfirmPassword(newPass, confirmPass)
                    val err = newCheck.error ?: confirmCheck.error
                    if (err != null) {
                        error = err
                        return@Button
                    }
                    busy = true
                    onSubmit(newPass) { msg ->
                        busy = false
                        error = msg
                    }
                }
            ) {
                Text(if (busy) "Linking..." else "Link Password")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") }
        }
    )
}
