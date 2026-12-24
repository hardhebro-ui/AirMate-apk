package com.example.updates

/**
 * Shared constants and immutable models for AirMate's GitHub Releases in-app updater.
 */
object UpdateConstants {
    const val GITHUB_OWNER = "hardhebro-ui"
    const val GITHUB_REPO = "AirMate-apk"
    const val EXPECTED_PACKAGE_NAME = "com.aistudio.project.life"

    const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val RELEASES_PAGE_URL =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"

    const val METADATA_ASSET_NAME = "update-metadata.json"
    const val CHECKSUMS_ASSET_NAME = "SHA256SUMS.txt"

    const val AUTO_CHECK_INTERVAL_MILLIS: Long = 24L * 60L * 60L * 1000L // 24 hours
    const val CACHE_SUBDIR = "updates"
    const val MAX_APK_SIZE_BYTES: Long = 250L * 1024L * 1024L // 250 MB safety cap
    const val MAX_METADATA_BYTES: Long = 512L * 1024L // 512 KB safety cap

    val ALLOWED_GITHUB_HOSTS: Set<String> = setOf(
        "github.com",
        "api.github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com",
        "codeload.github.com"
    )
}

data class InstalledAppInfo(
    val packageName: String,
    val versionName: String,
    val versionCode: Long
)

data class GitHubReleaseAsset(
    val name: String,
    val browserDownloadUrl: String,
    val sizeBytes: Long,
    val contentType: String = ""
)

data class GitHubRelease(
    val tagName: String,
    val name: String,
    val body: String,
    val htmlUrl: String,
    val isDraft: Boolean,
    val isPrerelease: Boolean,
    val publishedAt: String,
    val assets: List<GitHubReleaseAsset>
)

data class ReleaseMetadata(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val apkFileName: String,
    val tagName: String? = null,
    val sha256: String? = null,
    val releaseUrl: String? = null,
    val apkSizeBytes: Long? = null,
    val prerelease: Boolean = false
)

data class AvailableUpdate(
    val tagName: String,
    val versionName: String,
    val versionCode: Long,
    val apkFileName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val expectedSha256: String?,
    val releaseNotes: String,
    val releasePageUrl: String,
    val publishedAt: String
)

enum class CheckFailureReason {
    NETWORK_UNAVAILABLE,
    RATE_LIMITED,
    NOT_FOUND,
    PRERELEASE_OR_DRAFT,
    MISSING_APK_ASSET,
    MISSING_METADATA,
    INVALID_METADATA,
    PACKAGE_MISMATCH,
    HTTP_ERROR,
    UNKNOWN
}

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val update: AvailableUpdate) : UpdateCheckResult
    data class UpToDate(
        val latestTagName: String,
        val latestVersionName: String,
        val latestVersionCode: Long,
        val releasePageUrl: String
    ) : UpdateCheckResult
    data class Failed(
        val reason: CheckFailureReason,
        val message: String,
        val releasePageUrl: String = UpdateConstants.RELEASES_PAGE_URL
    ) : UpdateCheckResult
}

sealed interface UpdateUiPhase {
    data object Idle : UpdateUiPhase
    data object Checking : UpdateUiPhase
    data class UpToDate(
        val latestTagName: String,
        val latestVersionCode: Long,
        val releasePageUrl: String
    ) : UpdateUiPhase
    data class Available(val update: AvailableUpdate) : UpdateUiPhase
    data class Downloading(
        val update: AvailableUpdate,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : UpdateUiPhase {
        val progressFraction: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else -1f
    }
    data class Verifying(val update: AvailableUpdate) : UpdateUiPhase
    data class ReadyToInstall(
        val update: AvailableUpdate,
        val apkFilePath: String,
        val verifiedSha256: String
    ) : UpdateUiPhase
    data class WaitingForPermission(
        val update: AvailableUpdate,
        val apkFilePath: String,
        val verifiedSha256: String
    ) : UpdateUiPhase
    data class WaitingForInstaller(
        val update: AvailableUpdate,
        val apkFilePath: String,
        val verifiedSha256: String
    ) : UpdateUiPhase
    data class InstallCancelled(
        val update: AvailableUpdate,
        val apkFilePath: String,
        val verifiedSha256: String
    ) : UpdateUiPhase
    data class Failed(
        val message: String,
        val releasePageUrl: String = UpdateConstants.RELEASES_PAGE_URL,
        val recoverableUpdate: AvailableUpdate? = null
    ) : UpdateUiPhase
}

data class UpdateUiState(
    val installed: InstalledAppInfo = InstalledAppInfo(
        packageName = UpdateConstants.EXPECTED_PACKAGE_NAME,
        versionName = "1.0",
        versionCode = 1L
    ),
    val lastCheckedMillis: Long = 0L,
    val phase: UpdateUiPhase = UpdateUiPhase.Idle,
    val canRequestPackageInstalls: Boolean = true
) {
    val hasUpdateBadge: Boolean
        get() = phase is UpdateUiPhase.Available ||
            phase is UpdateUiPhase.Downloading ||
            phase is UpdateUiPhase.Verifying ||
            phase is UpdateUiPhase.ReadyToInstall ||
            phase is UpdateUiPhase.WaitingForPermission ||
            phase is UpdateUiPhase.WaitingForInstaller ||
            phase is UpdateUiPhase.InstallCancelled
}
