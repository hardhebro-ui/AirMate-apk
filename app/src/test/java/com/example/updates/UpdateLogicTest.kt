package com.example.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UpdateLogicTest {

    private val validSha = "a3f5c9e1b2d406187799aabbccddeeff00112233445566778899aabbccddeeff"
    private val otherSha = "1111111111111111111111111111111111111111111111111111111111111111"

    private val installedV10 = InstalledAppInfo(
        packageName = UpdateConstants.EXPECTED_PACKAGE_NAME,
        versionName = "0.0.5",
        versionCode = 10L
    )

    private fun releaseJson(
        tag: String = "v0.0.6",
        draft: Boolean = false,
        prerelease: Boolean = false,
        apkName: String = "AirMate-v0.0.6.apk",
        apkUrl: String = "https://github.com/hardhebro-ui/AirMate-apk/releases/download/v0.0.6/AirMate-v0.0.6.apk",
        includeApk: Boolean = true
    ): String {
        val apkEntry = if (includeApk) {
            """{"name":"$apkName","browser_download_url":"$apkUrl","size":42000000,"content_type":"application/vnd.android.package-archive"},"""
        } else {
            ""
        }
        return """
            {
              "tag_name": "$tag",
              "name": "AirMate $tag",
              "body": "In-app updater and bug fixes.\nSecond line.",
              "html_url": "https://github.com/hardhebro-ui/AirMate-apk/releases/tag/$tag",
              "draft": $draft,
              "prerelease": $prerelease,
              "published_at": "2026-12-24T10:00:00Z",
              "assets": [
                $apkEntry
                {"name":"SHA256SUMS.txt","browser_download_url":"https://github.com/hardhebro-ui/AirMate-apk/releases/download/$tag/SHA256SUMS.txt","size":88},
                {"name":"update-metadata.json","browser_download_url":"https://github.com/hardhebro-ui/AirMate-apk/releases/download/$tag/update-metadata.json","size":300}
              ]
            }
        """.trimIndent()
    }

    @Test
    fun versionComparison_usesNumericVersionCodeNotString() {
        assertTrue(UpdateLogic.isUpdateAvailable(installedVersionCode = 9L, latestVersionCode = 10L))
        assertFalse(UpdateLogic.isUpdateAvailable(installedVersionCode = 10L, latestVersionCode = 10L))
        assertFalse(UpdateLogic.isUpdateAvailable(installedVersionCode = 12L, latestVersionCode = 10L))
        assertFalse(UpdateLogic.isUpdateAvailable(installedVersionCode = 10L, latestVersionCode = 0L))
    }

    @Test
    fun parseReleaseMetadata_supportsLegacyStringAndExtendedIntegerVersionCode() {
        val legacyJson = """
            {
              "appName": "AirMate",
              "packageName": "com.aistudio.project.life",
              "version": "0.0.6",
              "versionCode": "12",
              "apk": "AirMate-v0.0.6.apk"
            }
        """.trimIndent()
        val legacy = UpdateLogic.parseReleaseMetadata(legacyJson).getOrThrow()
        assertEquals(12L, legacy.versionCode)
        assertNull(legacy.sha256)

        val extendedJson = """
            {
              "appName": "AirMate",
              "packageName": "com.aistudio.project.life",
              "version": "0.0.10",
              "versionCode": 25,
              "apk": "AirMate-v0.0.10.apk",
              "tag": "v0.0.10",
              "sha256": "$validSha",
              "apkSize": 41234567,
              "releaseUrl": "https://github.com/hardhebro-ui/AirMate-apk/releases/tag/v0.0.10",
              "prerelease": false
            }
        """.trimIndent()
        val ext = UpdateLogic.parseReleaseMetadata(extendedJson).getOrThrow()
        assertEquals(25L, ext.versionCode)
        assertEquals(validSha, ext.sha256)
        assertEquals("v0.0.10", ext.tagName)
        assertEquals(41234567L, ext.apkSizeBytes)
    }

    @Test
    fun parseReleaseMetadata_rejectsInvalidFields() {
        assertTrue(UpdateLogic.parseReleaseMetadata("{broken").isFailure)
        assertTrue(
            UpdateLogic.parseReleaseMetadata(
                """{"packageName":"com.aistudio.project.life","version":"1.0","versionCode":"abc","apk":"AirMate.apk"}"""
            ).isFailure
        )
        assertTrue(
            UpdateLogic.parseReleaseMetadata(
                """{"packageName":"com.aistudio.project.life","version":"1.0","versionCode":5,"apk":"../evil.apk"}"""
            ).isFailure
        )
        assertTrue(
            UpdateLogic.parseReleaseMetadata(
                """{"packageName":"com.aistudio.project.life","version":"1.0","versionCode":5,"apk":"AirMate.apk","sha256":"short"}"""
            ).isFailure
        )
    }

    @Test
    fun evaluateRelease_detectsAvailableUpdateWithSumsFallback() {
        val release = UpdateLogic.parseGitHubRelease(releaseJson()).getOrThrow()
        val metadata = UpdateLogic.parseReleaseMetadata(
            """{"appName":"AirMate","packageName":"com.aistudio.project.life","version":"0.0.6","versionCode":"12","apk":"AirMate-v0.0.6.apk"}"""
        ).getOrThrow()
        val sums = """
            $otherSha  other-file.apk
            $validSha  AirMate-v0.0.6.apk
        """.trimIndent()

        val result = UpdateLogic.evaluateRelease(installedV10, release, metadata, sums)
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val update = (result as UpdateCheckResult.UpdateAvailable).update
        assertEquals("v0.0.6", update.tagName)
        assertEquals(12L, update.versionCode)
        assertEquals(validSha, update.expectedSha256)
    }

    @Test
    fun evaluateRelease_returnsUpToDateForSameOrOlderVersionCode() {
        val release = UpdateLogic.parseGitHubRelease(releaseJson()).getOrThrow()
        val sameMeta = UpdateLogic.parseReleaseMetadata(
            """{"packageName":"com.aistudio.project.life","version":"0.0.6","versionCode":10,"apk":"AirMate-v0.0.6.apk"}"""
        ).getOrThrow()
        assertTrue(UpdateLogic.evaluateRelease(installedV10, release, sameMeta, null) is UpdateCheckResult.UpToDate)

        // Higher versionCode beats older semantic-looking name (authoritative versionCode rule).
        val higherCodeLowerSemver = UpdateLogic.parseReleaseMetadata(
            """{"packageName":"com.aistudio.project.life","version":"0.0.4","versionCode":11,"apk":"AirMate-v0.0.6.apk"}"""
        ).getOrThrow()
        assertTrue(UpdateLogic.evaluateRelease(installedV10, release, higherCodeLowerSemver, null) is UpdateCheckResult.UpdateAvailable)
    }

    @Test
    fun evaluateRelease_rejectsPrereleaseDraftMissingApkMissingMetaAndWrongPackage() {
        val validMeta = UpdateLogic.parseReleaseMetadata(
            """{"packageName":"com.aistudio.project.life","version":"0.0.6","versionCode":12,"apk":"AirMate-v0.0.6.apk"}"""
        ).getOrThrow()

        val pre = UpdateLogic.parseGitHubRelease(releaseJson(prerelease = true)).getOrThrow()
        assertEquals(
            CheckFailureReason.PRERELEASE_OR_DRAFT,
            (UpdateLogic.evaluateRelease(installedV10, pre, validMeta, null) as UpdateCheckResult.Failed).reason
        )

        val draft = UpdateLogic.parseGitHubRelease(releaseJson(draft = true)).getOrThrow()
        assertEquals(
            CheckFailureReason.PRERELEASE_OR_DRAFT,
            (UpdateLogic.evaluateRelease(installedV10, draft, validMeta, null) as UpdateCheckResult.Failed).reason
        )

        val noApk = UpdateLogic.parseGitHubRelease(releaseJson(includeApk = false)).getOrThrow()
        assertEquals(
            CheckFailureReason.MISSING_APK_ASSET,
            (UpdateLogic.evaluateRelease(installedV10, noApk, validMeta, null) as UpdateCheckResult.Failed).reason
        )

        val okRelease = UpdateLogic.parseGitHubRelease(releaseJson()).getOrThrow()
        assertEquals(
            CheckFailureReason.MISSING_METADATA,
            (UpdateLogic.evaluateRelease(installedV10, okRelease, null, null) as UpdateCheckResult.Failed).reason
        )

        val wrongPkgMeta = validMeta.copy(packageName = "com.other.app")
        assertEquals(
            CheckFailureReason.PACKAGE_MISMATCH,
            (UpdateLogic.evaluateRelease(installedV10, okRelease, wrongPkgMeta, null) as UpdateCheckResult.Failed).reason
        )

        val wrongApkMeta = validMeta.copy(apkFileName = "AirMate-other.apk")
        assertEquals(
            CheckFailureReason.MISSING_APK_ASSET,
            (UpdateLogic.evaluateRelease(installedV10, okRelease, wrongApkMeta, null) as UpdateCheckResult.Failed).reason
        )
    }

    @Test
    fun parseSha256ForAsset_matchesExactFilenameOnly() {
        val sums = """
            $otherSha  AirMate-v0.0.5.apk
            $validSha *./AirMate-v0.0.6.apk
        """.trimIndent()
        assertEquals(validSha, UpdateLogic.parseSha256ForAsset(sums, "AirMate-v0.0.6.apk"))
        assertNull(UpdateLogic.parseSha256ForAsset(sums, "AirMate-v0.0.6.apk.bak"))
        assertNull(UpdateLogic.parseSha256ForAsset(sums, "Missing.apk"))
        assertNull(UpdateLogic.parseSha256ForAsset("not-a-hash  AirMate-v0.0.6.apk", "AirMate-v0.0.6.apk"))
    }

    @Test
    fun sha256Verification_worksOnFilesAndRejectsTampering() {
        val tmp = File.createTempFile("airmate_update_test_", ".apk")
        try {
            tmp.writeText("sample-apk-payload")
            val digest = UpdateLogic.sha256Hex(tmp)
            assertNotNull(digest)
            assertTrue(UpdateLogic.verifySha256(digest, digest.uppercase()))
            assertFalse(UpdateLogic.verifySha256(digest, otherSha))
            assertFalse(UpdateLogic.verifySha256(digest, null))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun urlValidationAndAutoCheckThrottle() {
        assertTrue(UpdateLogic.isSafeHttpsDownloadUrl("https://github.com/hardhebro-ui/AirMate-apk/releases/download/v1/app.apk"))
        assertTrue(UpdateLogic.isSafeHttpsDownloadUrl("https://objects.githubusercontent.com/some/path"))
        assertFalse(UpdateLogic.isSafeHttpsDownloadUrl("http://github.com/hardhebro-ui/AirMate-apk/releases/download/v1/app.apk"))
        assertFalse(UpdateLogic.isSafeHttpsDownloadUrl("https://evil.example.com/app.apk"))
        assertFalse(UpdateLogic.isSafeHttpsDownloadUrl("https://user:pass@github.com/app.apk"))

        val dayMs = UpdateConstants.AUTO_CHECK_INTERVAL_MILLIS
        assertTrue(UpdateLogic.shouldAutoCheck(0L, 1_000_000L))
        assertFalse(UpdateLogic.shouldAutoCheck(1_000_000L, 1_000_000L + dayMs - 1L))
        assertTrue(UpdateLogic.shouldAutoCheck(1_000_000L, 1_000_000L + dayMs))
        assertTrue(UpdateLogic.shouldAutoCheck(2_000_000L, 1_000_000L))
    }
}
