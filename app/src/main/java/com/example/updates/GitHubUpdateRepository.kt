package com.example.updates

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Handles HTTPS communication with the public GitHub Releases API, safe redirect-checked
 * streaming APK downloads into app-private cache storage, SHA-256 + package verification,
 * and launching Android's official package installer via FileProvider.
 *
 * Contains NO GitHub tokens, NO broad storage permissions, and NO silent installation bypasses.
 */
class GitHubUpdateRepository(private val context: Context) {

    private val updatesDir: File
        get() = File(context.cacheDir, UpdateConstants.CACHE_SUBDIR).apply {
            if (!exists()) mkdirs()
        }

    fun getInstalledAppInfo(): InstalledAppInfo {
        return try {
            val info = getPackageInfoCompat(context.packageName)
            InstalledAppInfo(
                packageName = context.packageName,
                versionName = info.versionName ?: "1.0",
                versionCode = PackageInfoCompat.getLongVersionCode(info)
            )
        } catch (_: Exception) {
            InstalledAppInfo(
                packageName = context.packageName,
                versionName = "1.0",
                versionCode = 1L
            )
        }
    }

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun isNetworkAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Exception) {
            false
        }
    }

    suspend fun checkLatestRelease(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val installed = getInstalledAppInfo()
        if (!isNetworkAvailable()) {
            return@withContext UpdateCheckResult.Failed(
                reason = CheckFailureReason.NETWORK_UNAVAILABLE,
                message = "No internet connection. Connect to Wi-Fi or mobile data and try again."
            )
        }

        val releaseResp = httpGetText(
            url = UpdateConstants.LATEST_RELEASE_API_URL,
            accept = "application/vnd.github+json",
            maxBytes = UpdateConstants.MAX_METADATA_BYTES
        )

        val releaseJson = when (releaseResp) {
            is HttpTextResult.Success -> releaseResp.body
            is HttpTextResult.Error -> return@withContext UpdateCheckResult.Failed(
                reason = releaseResp.reason,
                message = releaseResp.message
            )
        }

        val release = UpdateLogic.parseGitHubRelease(releaseJson).getOrElse {
            return@withContext UpdateCheckResult.Failed(
                reason = CheckFailureReason.INVALID_METADATA,
                message = "Could not read GitHub release details."
            )
        }

        if (release.isDraft || release.isPrerelease) {
            return@withContext UpdateCheckResult.Failed(
                reason = CheckFailureReason.PRERELEASE_OR_DRAFT,
                message = "No stable public release is available yet.",
                releasePageUrl = release.htmlUrl
            )
        }

        val metadataAsset = release.assets.firstOrNull {
            it.name.equals(UpdateConstants.METADATA_ASSET_NAME, ignoreCase = true)
        } ?: return@withContext UpdateCheckResult.Failed(
            reason = CheckFailureReason.MISSING_METADATA,
            message = "Release ${release.tagName} does not include ${UpdateConstants.METADATA_ASSET_NAME}.",
            releasePageUrl = release.htmlUrl
        )

        val metadataResp = httpGetText(
            url = metadataAsset.browserDownloadUrl,
            accept = "application/json, text/plain",
            maxBytes = UpdateConstants.MAX_METADATA_BYTES
        )
        val metadataJson = when (metadataResp) {
            is HttpTextResult.Success -> metadataResp.body
            is HttpTextResult.Error -> return@withContext UpdateCheckResult.Failed(
                reason = metadataResp.reason,
                message = "Couldn't download release metadata: ${metadataResp.message}",
                releasePageUrl = release.htmlUrl
            )
        }

        val metadata = UpdateLogic.parseReleaseMetadata(metadataJson).getOrElse { err ->
            return@withContext UpdateCheckResult.Failed(
                reason = CheckFailureReason.INVALID_METADATA,
                message = err.message ?: "Release metadata format is invalid.",
                releasePageUrl = release.htmlUrl
            )
        }

        // Only fetch SHA256SUMS.txt if metadata didn't already carry a verified checksum.
        val checksumsText = if (UpdateLogic.normalizeSha256(metadata.sha256) == null) {
            val sumsAsset = release.assets.firstOrNull {
                it.name.equals(UpdateConstants.CHECKSUMS_ASSET_NAME, ignoreCase = true)
            }
            if (sumsAsset != null) {
                when (val sumsResp = httpGetText(
                    url = sumsAsset.browserDownloadUrl,
                    accept = "text/plain",
                    maxBytes = UpdateConstants.MAX_METADATA_BYTES
                )) {
                    is HttpTextResult.Success -> sumsResp.body
                    is HttpTextResult.Error -> null
                }
            } else {
                null
            }
        } else {
            null
        }

        UpdateLogic.evaluateRelease(
            installed = installed,
            release = release,
            metadata = metadata,
            sha256SumsText = checksumsText
        )
    }

    /**
     * Checks whether a verified copy of [update] is already cached locally.
     */
    suspend fun findCachedVerifiedApk(update: AvailableUpdate): File? = withContext(Dispatchers.IO) {
        if (!UpdateLogic.isSafeFileName(update.apkFileName)) return@withContext null
        val expectedSha = UpdateLogic.normalizeSha256(update.expectedSha256) ?: return@withContext null
        val candidate = File(updatesDir, update.apkFileName)
        if (!candidate.exists() || !candidate.isFile || candidate.length() <= 0L) return@withContext null
        val actualSha = try {
            UpdateLogic.sha256Hex(candidate)
        } catch (_: Exception) {
            return@withContext null
        }
        if (!UpdateLogic.verifySha256(actualSha, expectedSha)) {
            candidate.delete()
            return@withContext null
        }
        if (!verifyApkArchive(candidate, update.versionCode).isSuccess) {
            candidate.delete()
            return@withContext null
        }
        candidate
    }

    /**
     * Streams the APK directly into app-private cache storage with real byte progress.
     */
    suspend fun downloadApk(
        update: AvailableUpdate,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (!UpdateLogic.isSafeFileName(update.apkFileName)) {
                throw SecurityException("Invalid APK filename in release metadata.")
            }
            if (!UpdateLogic.isSafeHttpsDownloadUrl(update.apkDownloadUrl)) {
                throw SecurityException("Refusing to download APK from an untrusted URL.")
            }
            if (!isNetworkAvailable()) {
                throw IOException("No internet connection. Please reconnect and try again.")
            }

            cleanupObsoleteDownloads(keepFileName = update.apkFileName)

            val targetFile = File(updatesDir, update.apkFileName)
            val partFile = File(updatesDir, "${update.apkFileName}.part")
            if (partFile.exists()) partFile.delete()

            val conn = openRedirectedHttpsConnection(
                startUrl = update.apkDownloadUrl,
                accept = "application/vnd.android.package-archive, application/octet-stream"
            )
            try {
                val code = conn.responseCode
                if (code == 403 || code == 429) {
                    throw IOException("GitHub temporarily limited download requests. Please try again shortly.")
                }
                if (code !in 200..299) {
                    throw IOException("Download failed (HTTP $code). Try again or open the GitHub Release page.")
                }
                val contentLength = conn.contentLengthLong
                if (contentLength > UpdateConstants.MAX_APK_SIZE_BYTES) {
                    throw IOException("APK file exceeds the allowed safety size limit.")
                }
                val totalExpected = when {
                    contentLength > 0L -> contentLength
                    update.apkSizeBytes > 0L -> update.apkSizeBytes
                    else -> -1L
                }

                var downloaded = 0L
                val buffer = ByteArray(32 * 1024)
                var lastReportMs = 0L

                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            downloaded += read
                            if (downloaded > UpdateConstants.MAX_APK_SIZE_BYTES) {
                                throw IOException("Downloaded file exceeded the safety size limit.")
                            }
                            output.write(buffer, 0, read)
                            val now = System.currentTimeMillis()
                            if (now - lastReportMs >= 100L) {
                                onProgress(downloaded, totalExpected)
                                lastReportMs = now
                            }
                        }
                        output.flush()
                    }
                }
                onProgress(downloaded, if (totalExpected > 0L) totalExpected else downloaded)

                if (downloaded <= 0L) {
                    throw IOException("Downloaded APK file is empty.")
                }
                if (contentLength > 0L && downloaded != contentLength) {
                    throw IOException("Download was interrupted before completing. Please try again.")
                }

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    partFile.copyTo(targetFile, overwrite = true)
                    partFile.delete()
                }
                targetFile
            } catch (err: Throwable) {
                if (partFile.exists()) partFile.delete()
                throw err
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * Verifies SHA-256 digest against the official release checksum, then verifies the APK
     * archive's package name matches `com.aistudio.project.life` and versionCode is strictly newer.
     */
    suspend fun verifyDownloadedApk(apkFile: File, update: AvailableUpdate): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val expectedSha = UpdateLogic.normalizeSha256(update.expectedSha256)
                    ?: throw SecurityException(
                        "Official SHA-256 checksum is missing for ${update.apkFileName}. Open the GitHub Release page to verify manually."
                    )
                if (!apkFile.exists() || apkFile.length() <= 0L) {
                    throw IOException("Downloaded APK file could not be found.")
                }
                val actualSha = UpdateLogic.sha256Hex(apkFile)
                if (!UpdateLogic.verifySha256(actualSha, expectedSha)) {
                    apkFile.delete()
                    throw SecurityException(
                        "Security check failed: the downloaded APK checksum does not match GitHub's official SHA-256. The file was deleted."
                    )
                }
                verifyApkArchive(apkFile, update.versionCode).getOrElse { err ->
                    apkFile.delete()
                    throw err
                }
                actualSha
            }
        }

    fun verifyApkArchive(apkFile: File, expectedMinVersionCode: Long): Result<Unit> = runCatching {
        val archiveInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
        } ?: throw IllegalStateException("Downloaded file is not a valid Android APK package.")

        if (archiveInfo.packageName != UpdateConstants.EXPECTED_PACKAGE_NAME) {
            throw SecurityException(
                "Package mismatch: expected ${UpdateConstants.EXPECTED_PACKAGE_NAME}, found ${archiveInfo.packageName}."
            )
        }
        val archiveCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        val installedCode = getInstalledAppInfo().versionCode
        if (!UpdateLogic.isUpdateAvailable(installedCode, archiveCode)) {
            throw IllegalStateException("Downloaded APK is not newer than the installed version.")
        }
        if (archiveCode < expectedMinVersionCode) {
            throw IllegalStateException("Downloaded APK versionCode ($archiveCode) does not match release metadata ($expectedMinVersionCode).")
        }
    }

    fun launchInstaller(apkFile: File): Result<Unit> = runCatching {
        if (!apkFile.exists()) {
            throw IOException("Verified APK file is no longer available. Please download it again.")
        }
        val authority = "${context.packageName}.fileprovider"
        val contentUri: Uri = FileProvider.getUriForFile(context, authority, apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            throw IllegalStateException("No Android package installer was found on this device.")
        }
    }

    fun createUnknownSourcesSettingsIntent(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            null
        }
    }

    fun cleanupObsoleteDownloads(keepFileName: String? = null) {
        try {
            updatesDir.listFiles()?.forEach { file ->
                if (file.name == keepFileName) return@forEach
                file.delete()
            }
        } catch (_: Exception) {
            // Non-critical cache cleanup
        }
    }

    private sealed interface HttpTextResult {
        data class Success(val body: String) : HttpTextResult
        data class Error(val reason: CheckFailureReason, val message: String) : HttpTextResult
    }

    private fun httpGetText(url: String, accept: String, maxBytes: Long): HttpTextResult {
        if (!UpdateLogic.isSafeHttpsDownloadUrl(url)) {
            return HttpTextResult.Error(
                reason = CheckFailureReason.INVALID_METADATA,
                message = "Refused non-HTTPS or untrusted release URL."
            )
        }
        var conn: HttpURLConnection? = null
        return try {
            conn = openRedirectedHttpsConnection(url, accept)
            val code = conn.responseCode
            when {
                code == 404 -> HttpTextResult.Error(
                    reason = CheckFailureReason.NOT_FOUND,
                    message = "No published stable release was found on GitHub yet."
                )
                code == 429 || (code == 403 && conn.getHeaderField("X-RateLimit-Remaining") == "0") ->
                    HttpTextResult.Error(
                        reason = CheckFailureReason.RATE_LIMITED,
                        message = "GitHub rate limit reached. Please try again in a few minutes."
                    )
                code !in 200..299 -> HttpTextResult.Error(
                    reason = CheckFailureReason.HTTP_ERROR,
                    message = "GitHub returned HTTP $code. Please try again later."
                )
                else -> {
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8 * 1024)
                    var total = 0L
                    conn.inputStream.use { input ->
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > maxBytes) {
                                return HttpTextResult.Error(
                                    reason = CheckFailureReason.INVALID_METADATA,
                                    message = "Release metadata file exceeded safe size limits."
                                )
                            }
                            out.write(buf, 0, read)
                        }
                    }
                    HttpTextResult.Success(out.toString(Charsets.UTF_8.name()))
                }
            }
        } catch (_: IOException) {
            HttpTextResult.Error(
                reason = CheckFailureReason.NETWORK_UNAVAILABLE,
                message = "Couldn't reach GitHub. Check your internet connection and try again."
            )
        } catch (err: Exception) {
            HttpTextResult.Error(
                reason = CheckFailureReason.UNKNOWN,
                message = err.localizedMessage ?: "Unexpected error while checking for updates."
            )
        } finally {
            conn?.disconnect()
        }
    }

    private fun openRedirectedHttpsConnection(
        startUrl: String,
        accept: String,
        maxRedirects: Int = 5
    ): HttpURLConnection {
        var currentUrl = startUrl
        repeat(maxRedirects + 1) { attempt ->
            if (!UpdateLogic.isSafeHttpsDownloadUrl(currentUrl)) {
                throw SecurityException("Blocked redirect to untrusted host.")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                useCaches = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "AirMate-Android")
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank() || attempt >= maxRedirects) {
                    throw IOException("Too many redirects while contacting GitHub.")
                }
                val nextUri = URL(URL(currentUrl), location).toString()
                currentUrl = nextUri
            } else {
                return conn
            }
        }
        throw IOException("Too many redirects while contacting GitHub.")
    }

    @Suppress("DEPRECATION")
    private fun getPackageInfoCompat(packageName: String): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            context.packageManager.getPackageInfo(packageName, 0)
        }
    }
}
