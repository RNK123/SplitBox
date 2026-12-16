package com.splitbox.installer.core

import com.splitbox.installer.model.SemVer
import com.splitbox.installer.model.UpdateCheckResult
import com.splitbox.installer.model.isNewerVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun semVer_parsesStandardPrefixAndPreRelease() {
        assertEquals(SemVer(1, 2, 3), SemVer.parse("v1.2.3"))
        assertEquals(SemVer(1, 2, 3), SemVer.parse("1.2.3"))
        assertEquals(SemVer(1, 2, 0), SemVer.parse("1.2"))
        assertEquals(SemVer(2, 0, 0, listOf("beta", "1")), SemVer.parse("v2.0.0-beta.1"))
        assertEquals(SemVer(1, 0, 0), SemVer.parse("V1.0.0+build.42"))
        assertNull(SemVer.parse(""))
        assertNull(SemVer.parse("not-a-version"))
        assertNull(SemVer.parse("1.2.3-"))
    }

    @Test
    fun semVer_ordersCorrectly() {
        assertTrue(isNewerVersion("v1.2.4", "1.2.3"))
        assertTrue(isNewerVersion("v1.3.0", "1.2.9"))
        assertTrue(isNewerVersion("v2.0.0", "1.9.9"))
        assertFalse(isNewerVersion("v1.2.3", "1.2.3"))
        assertFalse(isNewerVersion("v1.2.2", "1.2.3"))

        // Release > pre-release
        assertTrue(isNewerVersion("v1.2.3", "1.2.3-rc.1"))
        assertFalse(isNewerVersion("v1.2.3-rc.1", "1.2.3"))

        // Numeric vs numeric and numeric vs lexical pre-release
        assertTrue(isNewerVersion("1.2.3-rc.10", "1.2.3-rc.2"))
        assertTrue(isNewerVersion("1.2.3-beta.1", "1.2.3-alpha.9"))
        assertTrue(isNewerVersion("1.2.3-alpha", "1.2.3-1"))
    }

    @Test
    fun parseReleaseJson_detectsNewerVersionAndAssets() {
        val json = """
            {
              "tag_name": "v1.4.0",
              "name": "SplitBox 1.4.0",
              "body": "- Nouveau moteur\n- Corrections",
              "html_url": "https://github.com/RNK123/SplitBox/releases/tag/v1.4.0",
              "published_at": "2026-05-01T12:00:00Z",
              "prerelease": false,
              "assets": [
                {
                  "name": "other.apk",
                  "browser_download_url": "https://github.com/RNK123/SplitBox/releases/download/v1.4.0/other.apk",
                  "size": 1000
                },
                {
                  "name": "SplitBox-1.4.0-android.apk",
                  "browser_download_url": "https://github.com/RNK123/SplitBox/releases/download/v1.4.0/SplitBox-1.4.0-android.apk",
                  "size": 4500000
                },
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://github.com/RNK123/SplitBox/releases/download/v1.4.0/SHA256SUMS.txt",
                  "size": 128
                }
              ]
            }
        """.trimIndent()

        val result = parseReleaseJson(json, "1.3.0")
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        val info = (result as UpdateCheckResult.UpdateAvailable).info
        assertEquals("v1.4.0", info.versionTag)
        assertEquals("1.4.0", info.versionName)
        assertEquals("SplitBox-1.4.0-android.apk", info.apkFileName)
        assertEquals(4500000L, info.apkSizeBytes)
        assertEquals(
            "https://github.com/RNK123/SplitBox/releases/download/v1.4.0/SHA256SUMS.txt",
            info.sha256Url
        )
    }

    @Test
    fun parseReleaseJson_returnsUpToDateWhenSameOrOlder() {
        val json = """
            {
              "tag_name": "v1.3.0",
              "assets": []
            }
        """.trimIndent()

        val result = parseReleaseJson(json, "1.3.0")
        assertTrue(result is UpdateCheckResult.UpToDate)
        val upToDate = result as UpdateCheckResult.UpToDate
        assertEquals("1.3.0", upToDate.currentVersion)
        assertEquals("1.3.0", upToDate.latestVersion)
    }

    @Test
    fun parseReleaseJson_errorsWhenApkMissingOrUrlDisallowed() {
        val noApkJson = """
            {
              "tag_name": "v2.0.0",
              "assets": [
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://github.com/RNK123/SplitBox/releases/download/v2.0.0/SHA256SUMS.txt",
                  "size": 90
                }
              ]
            }
        """.trimIndent()
        assertTrue(parseReleaseJson(noApkJson, "1.0.0") is UpdateCheckResult.Error)

        val httpApkJson = """
            {
              "tag_name": "v2.0.0",
              "assets": [
                {
                  "name": "SplitBox-2.0.0-android.apk",
                  "browser_download_url": "http://github.com/RNK123/SplitBox/releases/download/v2.0.0/SplitBox-2.0.0-android.apk",
                  "size": 1234
                }
              ]
            }
        """.trimIndent()
        assertTrue(parseReleaseJson(httpApkJson, "1.0.0") is UpdateCheckResult.Error)
    }

    @Test
    fun parseSha256Sums_handlesStandardAsteriskAndMalformedLines() {
        val hashA = "a".repeat(64)
        val hashB = "0123456789abcdef".repeat(4)
        val content = """
            # comment line
            malformed line here
            $hashA  SplitBox-1.4.0-android.apk
            $hashB *./SplitBox-1.5.0-android.apk
        """.trimIndent()

        assertEquals(hashA, parseSha256Sums(content, "SplitBox-1.4.0-android.apk"))
        assertEquals(hashB, parseSha256Sums(content, "SplitBox-1.5.0-android.apk"))
        assertNull(parseSha256Sums(content, "SplitBox-9.9.9-android.apk"))
    }

    @Test
    fun isAllowedDownloadUrl_enforcesHttpsAndStrictHostAllowlist() {
        assertTrue(isAllowedDownloadUrl("https://github.com/RNK123/SplitBox/releases/download/v1.0.0/SplitBox.apk"))
        assertTrue(isAllowedDownloadUrl("https://api.github.com/repos/RNK123/SplitBox/releases/latest"))
        assertTrue(isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/foo.apk"))
        assertTrue(isAllowedDownloadUrl("https://release-assets.githubusercontent.com/foo.apk"))
        assertTrue(isAllowedDownloadUrl("https://github-releases.githubusercontent.com/foo.apk"))

        assertFalse(isAllowedDownloadUrl("http://github.com/RNK123/SplitBox/releases/download/v1.0.0/SplitBox.apk"))
        assertFalse(isAllowedDownloadUrl("https://evilgithub.com/SplitBox.apk"))
        assertFalse(isAllowedDownloadUrl("https://github.com.evil.com/SplitBox.apk"))
        assertFalse(isAllowedDownloadUrl("https://user@github.com/SplitBox.apk"))
        assertFalse(isAllowedDownloadUrl("https://github.com:8443/SplitBox.apk"))
        assertFalse(isAllowedDownloadUrl(""))
    }
}
