package com.example.updates

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.preferences.AppPreferencesRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Lifecycle-safe ViewModel coordinating automatic (24h throttled) and manual GitHub Release
 * update checks, streaming APK downloads, mandatory SHA-256 verification, and Android's
 * official package installer confirmation flow.
 */
class AppUpdateViewModel(
    private val updateRepository: GitHubUpdateRepository,
    private val preferencesRepository: AppPreferencesRepository
) : ViewModel() {

    private val initialInstalled = updateRepository.getInstalledAppInfo()
    private val _uiState = MutableStateFlow(
        UpdateUiState(
            installed = initialInstalled,
            canRequestPackageInstalls = updateRepository.canRequestPackageInstalls()
        )
    )
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    private var activeCheckJob: Job? = null
    private var activeDownloadJob: Job? = null
    private var autoCheckAttemptedThisSession = false

    init {
        // Observe persisted last-checked timestamp without triggering duplicate network calls.
        viewModelScope.launch {
            preferencesRepository.preferences.collect { prefs ->
                _uiState.update { current ->
                    val updatedPhase = if (
                        current.phase is UpdateUiPhase.Idle &&
                        UpdateLogic.isUpdateAvailable(
                            current.installed.versionCode,
                            prefs.lastKnownLatestVersionCode
                        ) &&
                        prefs.lastKnownLatestTag.isNotBlank()
                    ) {
                        current.phase
                    } else {
                        current.phase
                    }
                    current.copy(
                        lastCheckedMillis = prefs.lastUpdateCheckMillis,
                        phase = updatedPhase
                    )
                }
            }
        }
    }

    /**
     * Runs once per app session when at least 24 hours have passed since the last check.
     * Never downloads or installs an APK automatically.
     */
    fun autoCheckIfDue(lastCheckedMillis: Long) {
        if (autoCheckAttemptedThisSession) return
        if (!UpdateLogic.shouldAutoCheck(lastCheckedMillis, System.currentTimeMillis())) return
        autoCheckAttemptedThisSession = true
        checkForUpdates(isManual = false)
    }

    fun checkForUpdates(isManual: Boolean = true) {
        val currentPhase = _uiState.value.phase
        if (currentPhase is UpdateUiPhase.Checking ||
            currentPhase is UpdateUiPhase.Downloading ||
            currentPhase is UpdateUiPhase.Verifying
        ) {
            return
        }
        if (!isManual && currentPhase !is UpdateUiPhase.Idle && currentPhase !is UpdateUiPhase.UpToDate) {
            return
        }

        activeCheckJob?.cancel()
        activeCheckJob = viewModelScope.launch {
            val installed = updateRepository.getInstalledAppInfo()
            _uiState.update {
                it.copy(
                    installed = installed,
                    phase = UpdateUiPhase.Checking,
                    canRequestPackageInstalls = updateRepository.canRequestPackageInstalls()
                )
            }
            val now = System.currentTimeMillis()
            val result = updateRepository.checkLatestRelease()
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> {
                    preferencesRepository.recordUpdateCheck(
                        checkedAtMillis = now,
                        latestVersionCode = result.update.versionCode,
                        latestTag = result.update.tagName
                    )
                    // If a verified APK for this exact release is already cached, show ReadyToInstall immediately.
                    val cached = updateRepository.findCachedVerifiedApk(result.update)
                    val verifiedSha = result.update.expectedSha256
                    val nextPhase = if (cached != null && !verifiedSha.isNullOrBlank()) {
                        UpdateUiPhase.ReadyToInstall(
                            update = result.update,
                            apkFilePath = cached.absolutePath,
                            verifiedSha256 = verifiedSha
                        )
                    } else {
                        UpdateUiPhase.Available(result.update)
                    }
                    _uiState.update { it.copy(lastCheckedMillis = now, phase = nextPhase) }
                }

                is UpdateCheckResult.UpToDate -> {
                    preferencesRepository.recordUpdateCheck(
                        checkedAtMillis = now,
                        latestVersionCode = result.latestVersionCode,
                        latestTag = result.latestTagName
                    )
                    updateRepository.cleanupObsoleteDownloads()
                    _uiState.update {
                        it.copy(
                            lastCheckedMillis = now,
                            phase = UpdateUiPhase.UpToDate(
                                latestTagName = result.latestTagName,
                                latestVersionCode = result.latestVersionCode,
                                releasePageUrl = result.releasePageUrl
                            )
                        )
                    }
                }

                is UpdateCheckResult.Failed -> {
                    if (isManual) {
                        preferencesRepository.recordUpdateCheck(checkedAtMillis = now)
                    }
                    _uiState.update {
                        it.copy(
                            lastCheckedMillis = if (isManual) now else it.lastCheckedMillis,
                            phase = UpdateUiPhase.Failed(
                                message = result.message,
                                releasePageUrl = result.releasePageUrl
                            )
                        )
                    }
                }
            }
        }
    }

    fun downloadAndPrepareUpdate(update: AvailableUpdate) {
        if (activeDownloadJob?.isActive == true) return
        if (UpdateLogic.normalizeSha256(update.expectedSha256) == null) {
            _uiState.update {
                it.copy(
                    phase = UpdateUiPhase.Failed(
                        message = "This release is missing its official SHA-256 checksum, so in-app installation was stopped for safety. You can inspect it on GitHub Releases.",
                        releasePageUrl = update.releasePageUrl,
                        recoverableUpdate = update
                    )
                )
            }
            return
        }

        activeDownloadJob = viewModelScope.launch {
            // Reuse already-verified cached APK if present (never redownload unnecessarily).
            val cached = updateRepository.findCachedVerifiedApk(update)
            if (cached != null) {
                proceedToInstall(update, cached, update.expectedSha256.orEmpty())
                return@launch
            }

            _uiState.update {
                it.copy(
                    phase = UpdateUiPhase.Downloading(
                        update = update,
                        downloadedBytes = 0L,
                        totalBytes = update.apkSizeBytes
                    )
                )
            }

            val downloadResult = updateRepository.downloadApk(update) { downloaded, total ->
                _uiState.update { current ->
                    if (current.phase is UpdateUiPhase.Downloading) {
                        current.copy(
                            phase = UpdateUiPhase.Downloading(
                                update = update,
                                downloadedBytes = downloaded,
                                totalBytes = total
                            )
                        )
                    } else {
                        current
                    }
                }
            }

            val apkFile = downloadResult.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        phase = UpdateUiPhase.Failed(
                            message = err.message ?: "Download failed. Please try again.",
                            releasePageUrl = update.releasePageUrl,
                            recoverableUpdate = update
                        )
                    )
                }
                return@launch
            }

            _uiState.update { it.copy(phase = UpdateUiPhase.Verifying(update)) }

            val verifyResult = updateRepository.verifyDownloadedApk(apkFile, update)
            val verifiedSha = verifyResult.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        phase = UpdateUiPhase.Failed(
                            message = err.message ?: "APK integrity verification failed.",
                            releasePageUrl = update.releasePageUrl,
                            recoverableUpdate = update
                        )
                    )
                }
                return@launch
            }

            proceedToInstall(update, apkFile, verifiedSha)
        }
    }

    fun launchVerifiedInstall(update: AvailableUpdate, apkFilePath: String, verifiedSha256: String) {
        val file = File(apkFilePath)
        if (!file.exists()) {
            downloadAndPrepareUpdate(update)
            return
        }
        proceedToInstall(update, file, verifiedSha256)
    }

    private fun proceedToInstall(update: AvailableUpdate, apkFile: File, verifiedSha256: String) {
        val allowed = updateRepository.canRequestPackageInstalls()
        _uiState.update { it.copy(canRequestPackageInstalls = allowed) }
        if (!allowed) {
            _uiState.update {
                it.copy(
                    phase = UpdateUiPhase.WaitingForPermission(
                        update = update,
                        apkFilePath = apkFile.absolutePath,
                        verifiedSha256 = verifiedSha256
                    )
                )
            }
            return
        }

        val launchRes = updateRepository.launchInstaller(apkFile)
        launchRes.fold(
            onSuccess = {
                _uiState.update {
                    it.copy(
                        phase = UpdateUiPhase.WaitingForInstaller(
                            update = update,
                            apkFilePath = apkFile.absolutePath,
                            verifiedSha256 = verifiedSha256
                        )
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        phase = UpdateUiPhase.Failed(
                            message = err.message
                                ?: "Couldn't open Android's installer. You can install from GitHub Releases.",
                            releasePageUrl = update.releasePageUrl,
                            recoverableUpdate = update
                        )
                    )
                }
            }
        )
    }

    /**
     * Called when returning to AirMate from Android's "Install unknown apps" settings screen
     * or the official package installer confirmation screen.
     */
    fun onHostResumed() {
        val allowedNow = updateRepository.canRequestPackageInstalls()
        val installedNow = updateRepository.getInstalledAppInfo()
        val current = _uiState.value
        _uiState.update {
            it.copy(
                installed = installedNow,
                canRequestPackageInstalls = allowedNow
            )
        }
        when (val phase = current.phase) {
            is UpdateUiPhase.WaitingForPermission -> {
                if (allowedNow) {
                    launchVerifiedInstall(phase.update, phase.apkFilePath, phase.verifiedSha256)
                }
            }

            is UpdateUiPhase.WaitingForInstaller -> {
                if (!UpdateLogic.isUpdateAvailable(installedNow.versionCode, phase.update.versionCode)) {
                    // Installed version is now equal or newer — clear obsolete APK cache.
                    updateRepository.cleanupObsoleteDownloads()
                    _uiState.update {
                        it.copy(
                            phase = UpdateUiPhase.UpToDate(
                                latestTagName = phase.update.tagName,
                                latestVersionCode = installedNow.versionCode,
                                releasePageUrl = phase.update.releasePageUrl
                            )
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            phase = UpdateUiPhase.InstallCancelled(
                                update = phase.update,
                                apkFilePath = phase.apkFilePath,
                                verifiedSha256 = phase.verifiedSha256
                            )
                        )
                    }
                }
            }

            else -> Unit
        }
    }

    fun cancelDownload() {
        activeDownloadJob?.cancel()
        activeDownloadJob = null
        val phase = _uiState.value.phase
        if (phase is UpdateUiPhase.Downloading) {
            _uiState.update { it.copy(phase = UpdateUiPhase.Available(phase.update)) }
        }
    }

    fun createUnknownSourcesSettingsIntent() = updateRepository.createUnknownSourcesSettingsIntent()
}
