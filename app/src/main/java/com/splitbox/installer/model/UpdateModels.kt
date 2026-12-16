package com.splitbox.installer.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Pure Kotlin Semantic Versioning representation (major.minor.patch[-preRelease]).
 */
data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList()
) : Comparable<SemVer> {

    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)

        val thisHasPre = preRelease.isNotEmpty()
        val otherHasPre = other.preRelease.isNotEmpty()
        if (!thisHasPre && !otherHasPre) return 0
        if (!thisHasPre) return 1 // Release > pre-release
        if (!otherHasPre) return -1

        val minSize = minOf(preRelease.size, other.preRelease.size)
        for (i in 0 until minSize) {
            val a = preRelease[i]
            val b = other.preRelease[i]
            if (a == b) continue
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            return when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1 // Numeric identifiers have lower precedence than non-numeric
                bNum != null -> 1
                else -> a.compareTo(b)
            }
        }
        return preRelease.size.compareTo(other.preRelease.size)
    }

    override fun toString(): String {
        val base = "$major.$minor.$patch"
        return if (preRelease.isEmpty()) base else "$base-${preRelease.joinToString(".")}"
    }

    companion object {
        private val SEMVER_REGEX = Regex(
            """^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$"""
        )

        fun parse(raw: String): SemVer? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val match = SEMVER_REGEX.matchEntire(trimmed) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val patch = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
            val preRaw = match.groupValues[4]
            val preParts = if (preRaw.isEmpty()) {
                emptyList()
            } else {
                val parts = preRaw.split('.')
                if (parts.any { it.isEmpty() }) return null
                parts
            }
            return SemVer(major, minor, patch, preParts)
        }
    }
}

fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
    val remote = SemVer.parse(remoteTag) ?: return false
    val current = SemVer.parse(currentVersion) ?: return false
    return remote > current
}

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("name") val name: String? = null,
    @SerialName("body") val body: String? = null,
    @SerialName("html_url") val htmlUrl: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("prerelease") val prerelease: Boolean = false,
    @SerialName("assets") val assets: List<GitHubAssetDto> = emptyList()
)

@Serializable
data class GitHubAssetDto(
    @SerialName("name") val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    @SerialName("size") val size: Long = 0L
)

data class AppUpdateInfo(
    val versionTag: String,
    val versionName: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val releaseUrl: String,
    val publishedAt: String,
    val apkFileName: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long,
    val sha256Url: String?,
    val isPreRelease: Boolean
)

data class UpdateDownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val progress: Float,
    val speedBytesPerSec: Long
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val info: AppUpdateInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val currentVersion: String) : UpdateUiState
    data class Available(val info: AppUpdateInfo) : UpdateUiState
    data class Downloading(val info: AppUpdateInfo, val progress: UpdateDownloadProgress) : UpdateUiState
    data class ReadyToInstall(
        val info: AppUpdateInfo,
        val apkFile: File,
        val sha256Verified: Boolean
    ) : UpdateUiState
    data class Error(val message: String, val info: AppUpdateInfo? = null) : UpdateUiState
}
