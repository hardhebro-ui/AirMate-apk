package com.example.notifications

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.common.ErrorBanner
import kotlinx.coroutines.launch

@Composable
fun NotificationSettingsScreen(
    viewModel: NotificationCenterViewModel,
    onRequestPermission: () -> Unit,
    onBack: () -> Unit,
    onSyncPushToken: (suspend () -> Unit)? = null,
    onCheckPushHealth: (suspend () -> WorkerHealthStatus)? = null,
    onSendTestPush: (suspend () -> SelfTestPushResult)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val fcmSyncStatus by FcmTokenManager.syncStatus.collectAsStateWithLifecycle()
    val prefs = state.preferences

    var systemEnabled by remember { mutableStateOf(checkSystemNotificationsEnabled(context)) }
    var workerHealth by remember { mutableStateOf(WorkerHealthStatus.CHECKING) }
    var isSyncingToken by remember { mutableStateOf(false) }
    var isSendingTest by remember { mutableStateOf(false) }
    var testFeedback by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    LaunchedEffect(onCheckPushHealth) {
        if (onCheckPushHealth != null) {
            workerHealth = WorkerHealthStatus.CHECKING
            workerHealth = onCheckPushHealth()
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                systemEnabled = checkSystemNotificationsEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .testTag("notification_settings_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 840.dp)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("notification_settings_back_button")
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back to settings")
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "Notifications",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            state.preferencesErrorMessage?.let { err ->
                item {
                    ErrorBanner(message = err, onDismiss = { viewModel.clearPreferencesError() })
                }
            }

            if (!systemEnabled) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NotificationsOff,
                                    contentDescription = "System notifications disabled",
                                    tint = MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = "Notifications are turned off in Android",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                            Text(
                                text = "AirMate respects your device settings. You will still see alerts inside Inbox.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                        }
                                        runCatching { context.startActivity(intent) }
                                    },
                                    modifier = Modifier.testTag("open_android_notif_settings_button")
                                ) {
                                    Text("Open Android Settings")
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    TextButton(onClick = onRequestPermission) {
                                        Text("Allow")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        NotifToggleRow(
                            icon = Icons.Rounded.NotificationsActive,
                            title = "Push notifications",
                            subtitle = "Master switch synced across all your devices",
                            checked = prefs.enabled,
                            enabled = !state.isSavingPreferences,
                            tag = "notif_pref_master",
                            onCheckedChange = { checked ->
                                viewModel.updatePreferences { it.copy(enabled = checked) }
                            }
                        )
                    }
                }
            }

            item {
                Text(
                    text = "ACTIVITY CATEGORIES",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val catEnabled = prefs.enabled && !state.isSavingPreferences
                        NotifToggleRow(
                            icon = Icons.Rounded.ChatBubbleOutline,
                            title = "Messages",
                            subtitle = "New direct chat messages (privacy-safe previews)",
                            checked = prefs.messages,
                            enabled = catEnabled,
                            tag = "notif_pref_messages",
                            onCheckedChange = { v -> viewModel.updatePreferences { it.copy(messages = v) } }
                        )
                        RowDivider()
                        NotifToggleRow(
                            icon = Icons.Rounded.Event,
                            title = "Event activity",
                            subtitle = "Joins, leaves, RSVP decisions, updates & cancellations",
                            checked = prefs.events,
                            enabled = catEnabled,
                            tag = "notif_pref_events",
                            onCheckedChange = { v -> viewModel.updatePreferences { it.copy(events = v) } }
                        )
                        RowDivider()
                        NotifToggleRow(
                            icon = Icons.Rounded.Group,
                            title = "Meetup requests & updates",
                            subtitle = "Requests, accept/decline decisions, cancellations & reminders",
                            checked = prefs.meetups,
                            enabled = catEnabled,
                            tag = "notif_pref_meetups",
                            onCheckedChange = { v -> viewModel.updatePreferences { it.copy(meetups = v) } }
                        )
                        RowDivider()
                        NotifToggleRow(
                            icon = Icons.Rounded.VerifiedUser,
                            title = "Friendship activity",
                            subtitle = "Verified friendships unlocked after mutual meetup completion",
                            checked = prefs.friendships,
                            enabled = catEnabled,
                            tag = "notif_pref_friendships",
                            onCheckedChange = { v -> viewModel.updatePreferences { it.copy(friendships = v) } }
                        )
                        RowDivider()
                        NotifToggleRow(
                            icon = Icons.Rounded.FavoriteBorder,
                            title = "Feed likes & comments",
                            subtitle = "Reactions and replies on your public text posts",
                            checked = prefs.feedActivity,
                            enabled = catEnabled,
                            tag = "notif_pref_feed",
                            onCheckedChange = { v -> viewModel.updatePreferences { it.copy(feedActivity = v) } }
                        )
                    }
                }
            }

            if (onSyncPushToken != null || onCheckPushHealth != null || onSendTestPush != null) {
                item {
                    Text(
                        text = "LIVE PUSH STATUS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("live_push_status_card")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            StatusSummaryRow(
                                label = "Android permission",
                                value = if (systemEnabled) "Allowed" else "Turned off",
                                isPositive = systemEnabled
                            )
                            val (tokenText, tokenPositive) = when (val status = fcmSyncStatus) {
                                FcmSyncStatus.Idle -> "Not synced yet" to false
                                FcmSyncStatus.Syncing -> "Syncing…" to false
                                is FcmSyncStatus.Registered -> "Registered" to true
                                is FcmSyncStatus.Unavailable -> status.reason to false
                            }
                            StatusSummaryRow(
                                label = "Device push token",
                                value = if (isSyncingToken) "Syncing…" else tokenText,
                                isPositive = !isSyncingToken && tokenPositive
                            )
                            val (backendText, backendPositive) = when (workerHealth) {
                                WorkerHealthStatus.CHECKING -> "Checking…" to false
                                WorkerHealthStatus.ONLINE -> "Online" to true
                                WorkerHealthStatus.OFFLINE -> "Offline" to false
                                WorkerHealthStatus.UNCONFIGURED -> "Not configured" to false
                            }
                            StatusSummaryRow(
                                label = "Push backend",
                                value = backendText,
                                isPositive = backendPositive
                            )

                            if (systemEnabled && !isSyncingToken && tokenPositive && backendPositive && prefs.enabled) {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("live_push_active_note")
                                ) {
                                    Text(
                                        text = "Live alerts are active for messages, events, meetups, friendships, and likes. The button below sends a quick self-check.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            testFeedback?.let { (isSuccess, message) ->
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = if (isSuccess) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    } else {
                                        MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f)
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("live_push_feedback")
                                ) {
                                    Text(
                                        text = message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isSuccess) {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        },
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (onSyncPushToken != null || onCheckPushHealth != null) {
                                    OutlinedButton(
                                        onClick = {
                                            testFeedback = null
                                            scope.launch {
                                                isSyncingToken = true
                                                try {
                                                    onSyncPushToken?.invoke()
                                                    if (onCheckPushHealth != null) {
                                                        workerHealth = WorkerHealthStatus.CHECKING
                                                        workerHealth = onCheckPushHealth()
                                                    }
                                                } finally {
                                                    isSyncingToken = false
                                                }
                                            }
                                        },
                                        enabled = !isSyncingToken && !isSendingTest,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("sync_push_token_button")
                                    ) {
                                        if (isSyncingToken) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.Refresh,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text("Sync token")
                                    }
                                }
                                if (onSendTestPush != null) {
                                    Button(
                                        onClick = {
                                            testFeedback = null
                                            scope.launch {
                                                isSendingTest = true
                                                try {
                                                    val result = onSendTestPush()
                                                    testFeedback = when (result) {
                                                        SelfTestPushResult.Sent ->
                                                            true to "Test push sent to your registered devices."
                                                        SelfTestPushResult.AlreadySentRecently ->
                                                            true to "A test push was already sent within the last minute. Please wait a moment."
                                                        SelfTestPushResult.NoTokens ->
                                                            false to "No device token is registered yet. Tap Sync token first."
                                                        SelfTestPushResult.BackendNeedsRedeploy ->
                                                            false to "Push backend is online, but needs a redeploy to enable test pushes."
                                                        SelfTestPushResult.Unconfigured ->
                                                            false to "Push backend URL is not configured in this build."
                                                        SelfTestPushResult.AuthRequired ->
                                                            false to "Please sign in again to send a test push."
                                                        is SelfTestPushResult.Failed ->
                                                            false to result.message
                                                    }
                                                } finally {
                                                    isSendingTest = false
                                                }
                                            }
                                        },
                                        enabled = !isSendingTest && !isSyncingToken,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("send_test_push_button")
                                    ) {
                                        if (isSendingTest) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(16.dp),
                                                strokeWidth = 2.dp,
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Rounded.Send,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Text("Test push")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = "Account and safety updates",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Important account & safety updates",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Always enabled for critical security, moderation, and safety notices. Never used for marketing.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusSummaryRow(
    label: String,
    value: String,
    isPositive: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (isPositive) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurface
            }
        )
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 50.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    )
}

@Composable
private fun NotifToggleRow(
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
            .padding(horizontal = 14.dp, vertical = 12.dp),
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

fun checkSystemNotificationsEnabled(context: android.content.Context): Boolean {
    val managerEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        managerEnabled && ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        managerEnabled
    }
}
