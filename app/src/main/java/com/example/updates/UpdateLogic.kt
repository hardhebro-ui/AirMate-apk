package com.example.updates

import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure, framework-independent update logic: GitHub release parsing, metadata parsing,
 * SHA256SUMS matching, authoritative versionCode comparison, URL validation, and hashing.
 */
object UpdateLogic {

    private val SHA256_REGEX = Regex("^[a-fA-F0-9]{64}$")

    fun isUpdateAvailable(installedVersionCode: Long, latestVersionCode: Long): Boolean {
        if (latestVersionCode <= 0L || installedVersionCode < 0L) return false
        return latestVersionCode > installedVersionCode
    }

    fun shouldAutoCheck(
        lastCheckMillis: Long,
        nowMillis: Long,
        intervalMillis: Long = UpdateConstants.AUTO_CHECK_INTERVAL_MILLIS
    ): Boolean {
        if (lastCheckMillis <= 0L) return true
        if (nowMillis < lastCheckMillis) return true
        return (nowMillis - lastCheckMillis) >= intervalMillis
    }

    fun isSafeHttpsDownloadUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return try {
            val uri = URI(url.trim())
            if (!uri.scheme.equals("https", ignoreCase = true)) return false
            val host = uri.host?.lowercase(Locale.ROOT) ?: return false
            if (host !in UpdateConstants.ALLOWED_GITHUB_HOSTS) return false
            if (uri.userInfo != null) return false
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isSafeFileName(fileName: String): Boolean {
        if (fileName.isBlank()) return false
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return false
        if (fileName.contains('\u0000')) return false
        return true
    }

    fun normalizeSha256(raw: String?): String? {
        val cleaned = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        return cleaned.takeIf { SHA256_REGEX.matches(it) }
    }

    fun parseGitHubRelease(json: String): Result<GitHubRelease> = runCatching {
        val root = UpdateJsonParser.parseObject(json)
        val tagName = (root["tag_name"] as? String)?.trim().orEmpty()
        if (tagName.isEmpty()) {
            throw IllegalArgumentException("GitHub release is missing tag_name.")
        }
        val htmlUrl = (root["html_url"] as? String)?.trim().orEmpty()
            .ifEmpty { UpdateConstants.RELEASES_PAGE_URL }
        val rawAssets = (root["assets"] as? List<*>).orEmpty()
        val assets = rawAssets.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            val assetName = (obj["name"] as? String)?.trim().orEmpty()
            val downloadUrl = (obj["browser_download_url"] as? String)?.trim().orEmpty()
            val sizeBytes = numberToLong(obj["size"]) ?: 0L
            val contentType = (obj["content_type"] as? String)?.trim().orEmpty()
            if (assetName.isEmpty() || downloadUrl.isEmpty()) return@mapNotNull null
            GitHubReleaseAsset(
                name = assetName,
                browserDownloadUrl = downloadUrl,
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                contentType = contentType
            )
        }
        GitHubRelease(
            tagName = tagName,
            name = (root["name"] as? String)?.trim().orEmpty().ifEmpty { tagName },
            body = (root["body"] as? String).orEmpty().trim(),
            htmlUrl = if (isSafeHttpsDownloadUrl(htmlUrl)) htmlUrl else UpdateConstants.RELEASES_PAGE_URL,
            isDraft = (root["draft"] as? Boolean) ?: false,
            isPrerelease = (root["prerelease"] as? Boolean) ?: false,
            publishedAt = (root["published_at"] as? String)?.trim().orEmpty(),
            assets = assets
        )
    }

    fun parseReleaseMetadata(json: String): Result<ReleaseMetadata> = runCatching {
        val root = UpdateJsonParser.parseObject(json)
        val packageName = (root["packageName"] as? String)?.trim().orEmpty()
        if (packageName.isEmpty()) {
            throw IllegalArgumentException("Release metadata is missing packageName.")
        }
        val versionName = (root["version"] as? String)?.trim()
            ?: (root["versionName"] as? String)?.trim()
            ?: ""
        if (versionName.isEmpty()) {
            throw IllegalArgumentException("Release metadata is missing version.")
        }
        val versionCode = parseFlexibleLong(root["versionCode"])
            ?: throw IllegalArgumentException("Release metadata has missing or invalid versionCode.")
        if (versionCode <= 0L) {
            throw IllegalArgumentException("Release metadata versionCode must be positive.")
        }
        val apkFileName = (root["apk"] as? String)?.trim()
            ?: (root["apkFileName"] as? String)?.trim()
            ?: ""
        if (!isSafeFileName(apkFileName) || !apkFileName.endsWith(".apk", ignoreCase = true)) {
            throw IllegalArgumentException("Release metadata has missing or invalid APK filename.")
        }
        val rawSha = (root["sha256"] as? String)?.trim()
        val normalizedSha = if (!rawSha.isNullOrEmpty()) {
            normalizeSha256(rawSha)
                ?: throw IllegalArgumentException("Release metadata contains an invalid SHA-256 checksum.")
        } else {
            null
        }
        ReleaseMetadata(
            appName = (root["appName"] as? String)?.trim().orEmpty().ifEmpty { "AirMate" },
            packageName = packageName,
            versionName = versionName,
            versionCode = versionCode,
            apkFileName = apkFileName,
            tagName = (root["tag"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            sha256 = normalizedSha,
            releaseUrl = (root["releaseUrl"] as? String)?.trim()?.takeIf { isSafeHttpsDownloadUrl(it) },
            apkSizeBytes = parseFlexibleLong(root["apkSize"])?.takeIf { it > 0L },
            prerelease = (root["prerelease"] as? Boolean) ?: false
        )
    }

    /**
     * Parses GNU `sha256sum` output and returns the lowercase 64-hex digest for the EXACT APK filename.
     * Supports standard two-space text mode (`hash  file.apk`) and binary mode (`hash *file.apk`),
     * and strips a single leading `./` if present. Never matches a different asset's hash.
     */
    fun parseSha256ForAsset(sha256SumsText: String, exactApkFileName: String): String? {
        if (!isSafeFileName(exactApkFileName)) return null
        val target = exactApkFileName.trim()
        for (rawLine in sha256SumsText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val match = Regex("^([a-fA-F0-9]{64})\\s+\\*?(.+)$").matchEntire(line) ?: continue
            val hash = match.groupValues[1].lowercase(Locale.ROOT)
            val fileToken = match.groupValues[2].trim().removePrefix("./")
            if (fileToken == target) {
                return hash
            }
        }
        return null
    }

    /**
     * Prefers verified metadata SHA-256; falls back to exact filename match in SHA256SUMS.txt.
     */
    fun resolveExpectedSha256(
        metadata: ReleaseMetadata,
        sha256SumsText: String?,
        apkFileName: String
    ): String? {
        normalizeSha256(metadata.sha256)?.let { return it }
        if (!sha256SumsText.isNullOrBlank()) {
            return parseSha256ForAsset(sha256SumsText, apkFileName)
        }
        return null
    }

    fun selectApkAsset(release: GitHubRelease, metadata: ReleaseMetadata?): GitHubReleaseAsset? {
        val targetName = metadata?.apkFileName
        if (!targetName.isNullOrBlank()) {
            release.assets.firstOrNull { it.name == targetName && it.name.endsWith(".apk", ignoreCase = true) }
                ?.let { return it }
            // Metadata specifies a filename that isn't attached — fail safely instead of picking a wrong APK.
            return null
        }
        return release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
    }

    fun evaluateRelease(
        installed: InstalledAppInfo,
        release: GitHubRelease,
        metadata: ReleaseMetadata?,
        sha256SumsText: String?
    ): UpdateCheckResult {
        if (release.isDraft || release.isPrerelease) {
            return UpdateCheckResult.Failed(
                reason = CheckFailureReason.PRERELEASE_OR_DRAFT,
                message = "The latest release is not a stable public build yet.",
                releasePageUrl = release.htmlUrl
            )
        }
        if (metadata == null) {
            return UpdateCheckResult.Failed(
                reason = CheckFailureReason.MISSING_METADATA,
                message = "Release metadata (${UpdateConstants.METADATA_ASSET_NAME}) is missing from ${release.tagName}.",
                releasePageUrl = release.htmlUrl
            )
        }
        if (metadata.prerelease) {
            return UpdateCheckResult.Failed(
                reason = CheckFailureReason.PRERELEASE_OR_DRAFT,
                message = "Release ${release.tagName} is marked as a prerelease.",
                releasePageUrl = release.htmlUrl
            )
        }
        if (metadata.packageName != UpdateConstants.EXPECTED_PACKAGE_NAME) {
            return UpdateCheckResult.Failed(
                reason = CheckFailureReason.PACKAGE_MISMATCH,
                message = "Release package name does not match AirMate (${UpdateConstants.EXPECTED_PACKAGE_NAME}).",
                releasePageUrl = release.htmlUrl
            )
        }
        val apkAsset = selectApkAsset(release, metadata)
            ?: return UpdateCheckResult.Failed(
                reason = CheckFailureReason.MISSING_APK_ASSET,
                message = "No matching APK file (${metadata.apkFileName}) was found in ${release.tagName}.",
                releasePageUrl = release.htmlUrl
            )
        if (!isSafeHttpsDownloadUrl(apkAsset.browserDownloadUrl)) {
            return UpdateCheckResult.Failed(
                reason = CheckFailureReason.INVALID_METADATA,
                message = "APK download URL is not a trusted HTTPS GitHub link.",
                releasePageUrl = release.htmlUrl
            )
        }
        if (!isUpdateAvailable(installed.versionCode, metadata.versionCode)) {
            return UpdateCheckResult.UpToDate(
                latestTagName = metadata.tagName ?: release.tagName,
                latestVersionName = metadata.versionName,
                latestVersionCode = metadata.versionCode,
                releasePageUrl = release.htmlUrl
            )
        }
        val expectedSha = resolveExpectedSha256(metadata, sha256SumsText, apkAsset.name)
        return UpdateCheckResult.UpdateAvailable(
            AvailableUpdate(
                tagName = metadata.tagName ?: release.tagName,
                versionName = metadata.versionName,
                versionCode = metadata.versionCode,
                apkFileName = apkAsset.name,
                apkDownloadUrl = apkAsset.browserDownloadUrl,
                apkSizeBytes = if (apkAsset.sizeBytes > 0L) apkAsset.sizeBytes else (metadata.apkSizeBytes ?: 0L),
                expectedSha256 = expectedSha,
                releaseNotes = release.body,
                releasePageUrl = release.htmlUrl,
                publishedAt = release.publishedAt
            )
        )
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.toHexLower()
    }

    fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                md.update(buffer, 0, read)
            }
        }
        return md.digest().toHexLower()
    }

    fun verifySha256(actualHex: String?, expectedHex: String?): Boolean {
        val actual = normalizeSha256(actualHex) ?: return false
        val expected = normalizeSha256(expectedHex) ?: return false
        return MessageDigest.isEqual(
            actual.toByteArray(Charsets.US_ASCII),
            expected.toByteArray(Charsets.US_ASCII)
        )
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        return when {
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatTimestamp(millis: Long): String {
        if (millis <= 0L) return "Never checked"
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(millis))
    }

    private fun parseFlexibleLong(raw: Any?): Long? = when (raw) {
        is Long -> raw
        is Int -> raw.toLong()
        is Number -> numberToLong(raw)
        is String -> raw.trim().toLongOrNull()
        else -> null
    }

    private fun numberToLong(raw: Any?): Long? = when (raw) {
        is Long -> raw
        is Int -> raw.toLong()
        is Double -> if (raw.isFinite() && raw == raw.toLong().toDouble()) raw.toLong() else null
        else -> null
    }

    private fun ByteArray.toHexLower(): String {
        val hexChars = "0123456789abcdef"
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = hexChars[v ushr 4]
            chars[i * 2 + 1] = hexChars[v and 0x0F]
        }
        return String(chars)
    }
}
