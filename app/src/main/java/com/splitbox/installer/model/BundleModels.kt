package com.splitbox.installer.model

import android.graphics.Bitmap
import com.splitbox.installer.core.ZipEntryMeta
import kotlinx.serialization.Serializable

enum class BundleFormat(val label: String) {
    APK("APK"),
    APKS("APKS"),
    XAPK("XAPK"),
    APKM("APKM"),
    APKB("APKB"),
    ZIP("ZIP");

    companion object {
        fun fromFileName(name: String): BundleFormat? {
            val lower = name.lowercase()
            return when {
                lower.endsWith(".apk") -> APK
                lower.endsWith(".apks") -> APKS
                lower.endsWith(".xapk") -> XAPK
                lower.endsWith(".apkm") -> APKM
                lower.endsWith(".apkb") -> APKB
                lower.endsWith(".zip") -> ZIP
                else -> null
            }
        }
    }
}

enum class SplitCategory(val label: String) {
    BASE("Base"),
    ABI("Architecture"),
    DPI("Écran"),
    LANGUAGE("Langue"),
    FEATURE("Module"),
    OTHER("Autre")
}

data class SplitApkEntry(
    val entryPath: String,
    val displayName: String,
    val sizeBytes: Long,
    val category: SplitCategory,
    val modulePrefix: String,
    val qualifier: String?,
    val selected: Boolean,
    val required: Boolean,
    val compatibleWithDevice: Boolean
)

data class ObbEntry(
    val entryPath: String,
    val installPath: String,
    val sizeBytes: Long
)

data class InstalledAppInfo(
    val versionName: String?,
    val versionCode: Long
)

enum class VersionComparison(val label: String) {
    NEW_INSTALL("Nouvelle installation"),
    UPDATE("Mise à jour"),
    SAME_VERSION("Même version"),
    DOWNGRADE("Version antérieure")
}

data class DeviceProfile(
    val supportedAbis: List<String>,
    val densityDpi: Int,
    val densityBucket: String,
    val languages: List<String>,
    val sdkInt: Int,
    val androidRelease: String,
    val deviceModel: String
)

data class InspectedPackage(
    val uriString: String,
    val fileName: String,
    val fileSizeBytes: Long,
    val format: BundleFormat,
    val appName: String,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long?,
    val minSdk: Int?,
    val iconBitmap: Bitmap?,
    val splits: List<SplitApkEntry>,
    val obbFiles: List<ObbEntry>,
    val installedInfo: InstalledAppInfo?,
    val versionComparison: VersionComparison,
    val abiWarning: String?,
    val cachedSingleApkPath: String? = null,
    val cachedZipEntries: Map<String, ZipEntryMeta> = emptyMap()
) {
    val selectedSplits: List<SplitApkEntry>
        get() = splits.filter { it.selected }

    val selectedSizeBytes: Long
        get() = selectedSplits.sumOf { it.sizeBytes } + obbFiles.sumOf { it.sizeBytes }
}

sealed interface InstallState {
    data object Idle : InstallState
    data class Inspecting(val fileName: String) : InstallState
    data class Ready(val pkg: InspectedPackage) : InstallState
    data class Installing(
        val pkg: InspectedPackage,
        val stage: String,
        val progress: Float,
        val currentItem: String,
        val writtenBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long = 0L
    ) : InstallState
    data class AwaitingConfirmation(val pkg: InspectedPackage) : InstallState
    data class Success(
        val pkg: InspectedPackage,
        val installedPackageName: String?,
        val warningNote: String? = null
    ) : InstallState
    data class Error(
        val pkg: InspectedPackage?,
        val title: String,
        val message: String,
        val technicalDetail: String? = null
    ) : InstallState
}

data class DiscoveredFile(
    val path: String,
    val uriString: String,
    val name: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val format: BundleFormat,
    val parentFolder: String
)

@Serializable
data class HistoryEntry(
    val id: String,
    val appName: String,
    val packageName: String?,
    val versionName: String?,
    val fileName: String,
    val uriString: String,
    val format: String,
    val timestampMs: Long,
    val success: Boolean,
    val errorSummary: String? = null
)
