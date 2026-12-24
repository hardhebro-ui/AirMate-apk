package com.example.updates

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.LocalSaathColors
import com.example.ui.theme.SaathCoral

@Composable
fun AppUpdatesScreen(
    viewModel: AppUpdateViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val extended = LocalSaathColors.current

    BackHandler(onBack = onBack)

    // Trigger one lightweight check when opening the screen if currently idle.
    LaunchedEffect(Unit) {
        if (state.phase is UpdateUiPhase.Idle) {
            viewModel.checkForUpdates(isManual = true)
        }
    }

    fun openExternalUrl(url: String) {
        if (!UpdateLogic.isSafeHttpsDownloadUrl(url)) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.statusBars)
            .testTag("app_updates_screen")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("app_updates_back_button")
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to settings"
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(
                text = "App Updates",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Installed vs Latest Status Card
            item(key = "status_card") {
                UpdateStatusCard(
                    state = state,
                    onCheckClick = { viewModel.checkForUpdates(isManual = true) },
                    onInstallClick = { update -> viewModel.downloadAndPrepareUpdate(update) },
                    onLaunchReadyInstall = { update, path, sha ->
                        viewModel.launchVerifiedInstall(update, path, sha)
                    },
                    onCancelDownload = { viewModel.cancelDownload() },
                    onGrantPermissionClick = {
                        viewModel.createUnknownSourcesSettingsIntent()?.let { intent ->
                            runCatching { context.startActivity(intent) }
                        }
                    },
                    onOpenReleasePage = { url -> openExternalUrl(url) }
                )
            }

            // Version summary card
            item(key = "version_details") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "VERSION DETAILS",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        DetailLine("Installed version", "v${state.installed.versionName} (build ${state.installed.versionCode})")
                        val latestLabel = when (val phase = state.phase) {
                            is UpdateUiPhase.Available -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.Downloading -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.Verifying -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.ReadyToInstall -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.WaitingForPermission -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.WaitingForInstaller -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.InstallCancelled -> "${phase.update.tagName} (build ${phase.update.versionCode})"
                            is UpdateUiPhase.UpToDate -> "${phase.latestTagName} (build ${phase.latestVersionCode})"
                            else -> "—"
                        }
                        DetailLine("Latest stable release", latestLabel)
                        DetailLine("Last checked", UpdateLogic.formatTimestamp(state.lastCheckedMillis))
                        DetailLine("Package ID", state.installed.packageName)
                        DetailLine("Release channel", "Stable • GitHub Releases")
                    }
                }
            }

            // Release notes when available
            val activeUpdate = state.phase.activeUpdateOrNull()
            if (activeUpdate != null) {
                item(key = "release_notes") {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "RELEASE NOTES • ${activeUpdate.tagName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (activeUpdate.apkSizeBytes > 0L) {
                                    Text(
                                        text = UpdateLogic.formatBytes(activeUpdate.apkSizeBytes),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Text(
                                text = activeUpdate.releaseNotes.ifBlank {
                                    "Bug fixes, stability improvements, and the latest AirMate features."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            activeUpdate.expectedSha256?.let { sha ->
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "SHA-256: ${sha.take(16)}…${sha.takeLast(12)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = extended.availableGreen
                                )
                            }
                            TextButton(
                                onClick = { openExternalUrl(activeUpdate.releasePageUrl) },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("View on GitHub Releases")
                            }
                        }
                    }
                }
            }

            // Security & Android confirmation note
            item(key = "security_note") {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Security,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "Safe in-place updates",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Text(
                                text = "AirMate checks only published stable GitHub Releases, verifies the APK’s official SHA-256 checksum and package name, and opens Android’s official installer. Your account, session, and preferences stay intact.",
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
private fun UpdateStatusCard(
    state: UpdateUiState,
    onCheckClick: () -> Unit,
    onInstallClick: (AvailableUpdate) -> Unit,
    onLaunchReadyInstall: (AvailableUpdate, String, String) -> Unit,
    onCancelDownload: () -> Unit,
    onGrantPermissionClick: () -> Unit,
    onOpenReleasePage: (String) -> Unit
) {
    val extended = LocalSaathColors.current
    val phase = state.phase

    val (iconTint, badgeColor, statusTitle, statusSubtitle) = when (phase) {
        UpdateUiPhase.Idle -> Quad(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primaryContainer,
            "Ready to check",
            "Check GitHub Releases for the latest stable AirMate APK."
        )
        UpdateUiPhase.Checking -> Quad(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primaryContainer,
            "Checking for updates…",
            "Contacting GitHub Releases securely."
        )
        is UpdateUiPhase.UpToDate -> Quad(
            extended.availableGreen,
            extended.availableGreen.copy(alpha = 0.14f),
            "You're using the latest version",
            "AirMate ${phase.latestTagName} (build ${state.installed.versionCode}) is up to date."
        )
        is UpdateUiPhase.Available -> Quad(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            "Update available: ${phase.update.tagName}",
            "Build ${phase.update.versionCode} is ready to download (${UpdateLogic.formatBytes(phase.update.apkSizeBytes)})."
        )
        is UpdateUiPhase.Downloading -> Quad(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            "Downloading update…",
            if (phase.totalBytes > 0L) {
                "${UpdateLogic.formatBytes(phase.downloadedBytes)} / ${UpdateLogic.formatBytes(phase.totalBytes)}"
            } else {
                "${UpdateLogic.formatBytes(phase.downloadedBytes)} downloaded"
            }
        )
        is UpdateUiPhase.Verifying -> Quad(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            "Verifying downloaded APK…",
            "Checking SHA-256 integrity and package identity before installing."
        )
        is UpdateUiPhase.ReadyToInstall -> Quad(
            extended.availableGreen,
            extended.availableGreen.copy(alpha = 0.14f),
            "Ready to install",
            "${phase.update.tagName} passed SHA-256 verification. Tap Install Update to open Android’s installer."
        )
        is UpdateUiPhase.WaitingForPermission -> Quad(
            SaathCoral,
            SaathCoral.copy(alpha = 0.15f),
            "Permission needed to install",
            "Allow AirMate to install updates from this source in Android settings, then return here to continue."
        )
        is UpdateUiPhase.WaitingForInstaller -> Quad(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            "Waiting for installation confirmation",
            "Confirm the update inside Android’s official installer dialog. Your data and sign-in stay preserved."
        )
        is UpdateUiPhase.InstallCancelled -> Quad(
            SaathCoral,
            SaathCoral.copy(alpha = 0.15f),
            "Installation cancelled",
            "The verified APK (${phase.update.tagName}) is still saved. Tap Install Update anytime to try again."
        )
        is UpdateUiPhase.Failed -> Quad(
            MaterialTheme.colorScheme.error,
            MaterialTheme.colorScheme.errorContainer,
            "Update check failed",
            phase.message
        )
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("update_status_card")
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(badgeColor),
                    contentAlignment = Alignment.Center
                ) {
                    when (phase) {
                        UpdateUiPhase.Checking, is UpdateUiPhase.Verifying -> CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                            color = iconTint
                        )
                        is UpdateUiPhase.UpToDate -> Icon(Icons.Rounded.CheckCircle, null, tint = iconTint, modifier = Modifier.size(26.dp))
                        is UpdateUiPhase.ReadyToInstall -> Icon(Icons.Rounded.VerifiedUser, null, tint = iconTint, modifier = Modifier.size(26.dp))
                        is UpdateUiPhase.Failed -> Icon(Icons.Rounded.ErrorOutline, null, tint = iconTint, modifier = Modifier.size(26.dp))
                        is UpdateUiPhase.WaitingForInstaller, is UpdateUiPhase.InstallCancelled -> Icon(Icons.Rounded.InstallMobile, null, tint = iconTint, modifier = Modifier.size(26.dp))
                        else -> Icon(Icons.Rounded.SystemUpdate, null, tint = iconTint, modifier = Modifier.size(26.dp))
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = statusTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = statusSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (phase is UpdateUiPhase.Downloading) {
                if (phase.progressFraction >= 0f) {
                    LinearProgressIndicator(
                        progress = { phase.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                    )
                }
            }

            // Primary action buttons for each state
            when (phase) {
                UpdateUiPhase.Idle, is UpdateUiPhase.UpToDate -> {
                    Button(
                        onClick = onCheckClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("check_updates_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Check for updates")
                    }
                }

                UpdateUiPhase.Checking, is UpdateUiPhase.Verifying -> {
                    OutlinedButton(
                        enabled = false,
                        onClick = {},
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text(if (phase is UpdateUiPhase.Checking) "Checking…" else "Verifying APK…")
                    }
                }

                is UpdateUiPhase.Available -> {
                    Button(
                        onClick = { onInstallClick(phase.update) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("install_update_button")
                    ) {
                        Icon(Icons.Rounded.Download, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install Update")
                    }
                    OutlinedButton(
                        onClick = onCheckClick,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Check again")
                    }
                }

                is UpdateUiPhase.Downloading -> {
                    OutlinedButton(
                        onClick = onCancelDownload,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("cancel_download_button")
                    ) {
                        Text("Cancel download")
                    }
                }

                is UpdateUiPhase.ReadyToInstall -> {
                    Button(
                        onClick = { onLaunchReadyInstall(phase.update, phase.apkFilePath, phase.verifiedSha256) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("install_verified_update_button")
                    ) {
                        Icon(Icons.Rounded.InstallMobile, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install Update")
                    }
                }

                is UpdateUiPhase.WaitingForPermission -> {
                    Button(
                        onClick = onGrantPermissionClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("allow_unknown_sources_button")
                    ) {
                        Text("Allow AirMate to install updates")
                    }
                    OutlinedButton(
                        onClick = { onLaunchReadyInstall(phase.update, phase.apkFilePath, phase.verifiedSha256) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("I've enabled it — continue")
                    }
                }

                is UpdateUiPhase.WaitingForInstaller -> {
                    OutlinedButton(
                        onClick = { onLaunchReadyInstall(phase.update, phase.apkFilePath, phase.verifiedSha256) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Reopen installer")
                    }
                }

                is UpdateUiPhase.InstallCancelled -> {
                    Button(
                        onClick = { onLaunchReadyInstall(phase.update, phase.apkFilePath, phase.verifiedSha256) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("retry_install_button")
                    ) {
                        Icon(Icons.Rounded.InstallMobile, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install Update")
                    }
                    OutlinedButton(
                        onClick = onCheckClick,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Check for updates")
                    }
                }

                is UpdateUiPhase.Failed -> {
                    Button(
                        onClick = {
                            val retryUpdate = phase.recoverableUpdate
                            if (retryUpdate != null) onInstallClick(retryUpdate) else onCheckClick()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("retry_update_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (phase.recoverableUpdate != null) "Try again" else "Check for updates")
                    }
                    OutlinedButton(
                        onClick = { onOpenReleasePage(phase.releasePageUrl) },
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open GitHub Releases")
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

private fun UpdateUiPhase.activeUpdateOrNull(): AvailableUpdate? = when (this) {
    is UpdateUiPhase.Available -> update
    is UpdateUiPhase.Downloading -> update
    is UpdateUiPhase.Verifying -> update
    is UpdateUiPhase.ReadyToInstall -> update
    is UpdateUiPhase.WaitingForPermission -> update
    is UpdateUiPhase.WaitingForInstaller -> update
    is UpdateUiPhase.InstallCancelled -> update
    is UpdateUiPhase.Failed -> recoverableUpdate
    else -> null
}
