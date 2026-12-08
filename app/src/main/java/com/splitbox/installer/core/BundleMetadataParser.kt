package com.splitbox.installer.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

@Serializable
data class XapkManifest(
    val name: String? = null,
    @SerialName("package_name") val packageName: String? = null,
    @SerialName("version_name") val versionName: String? = null,
    @SerialName("version_code") val versionCode: JsonPrimitive? = null,
    @SerialName("min_sdk_version") val minSdkVersion: JsonPrimitive? = null,
    val icon: String? = null,
    @SerialName("split_apks") val splitApks: List<XapkSplitApk> = emptyList(),
    val expansions: List<XapkExpansion> = emptyList()
)

@Serializable
data class XapkSplitApk(
    val file: String,
    val id: String? = null
)

@Serializable
data class XapkExpansion(
    val file: String,
    @SerialName("install_path") val installPath: String? = null,
    @SerialName("install_location") val installLocation: String? = null
)

@Serializable
data class ApkmInfo(
    @SerialName("app_name") val appName: String? = null,
    val pname: String? = null,
    @SerialName("release_version") val releaseVersion: String? = null,
    val versioncode: JsonPrimitive? = null,
    @SerialName("min_api") val minApi: JsonPrimitive? = null,
    @SerialName("apkm_version") val apkmVersion: Int? = null
)

@Serializable
data class SaiMeta(
    val label: String? = null,
    @SerialName("package") val packageName: String? = null,
    @SerialName("version_name") val versionName: String? = null,
    @SerialName("version_code") val versionCode: JsonPrimitive? = null
)

data class ParsedBundleMetadata(
    val appName: String? = null,
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long? = null,
    val minSdk: Int? = null,
    val iconEntryName: String? = null,
    val obbMappings: List<Pair<String, String>> = emptyList()
)

object BundleMetadataParser {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    fun parseXapkManifest(raw: String): ParsedBundleMetadata? = runCatching {
        val m = json.decodeFromString<XapkManifest>(raw)
        val obbs = m.expansions.mapNotNull { exp ->
            val src = exp.file.trim()
            val target = exp.installPath?.trim()?.trimStart('/')?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            if (!SplitSelector.isSafeEntryPath(src) || !SplitSelector.isSafeEntryPath(target)) {
                return@mapNotNull null
            }
            src to target
        }
        ParsedBundleMetadata(
            appName = m.name?.takeIf { it.isNotBlank() },
            packageName = m.packageName?.takeIf { it.isNotBlank() },
            versionName = m.versionName?.takeIf { it.isNotBlank() },
            versionCode = m.versionCode?.longOrNull ?: m.versionCode?.content?.toLongOrNull(),
            minSdk = m.minSdkVersion?.intOrNull ?: m.minSdkVersion?.content?.toIntOrNull(),
            iconEntryName = m.icon?.takeIf { it.isNotBlank() },
            obbMappings = obbs
        )
    }.getOrNull()

    fun parseApkmInfo(raw: String): ParsedBundleMetadata? = runCatching {
        val info = json.decodeFromString<ApkmInfo>(raw)
        ParsedBundleMetadata(
            appName = info.appName?.takeIf { it.isNotBlank() },
            packageName = info.pname?.takeIf { it.isNotBlank() },
            versionName = info.releaseVersion?.takeIf { it.isNotBlank() },
            versionCode = info.versioncode?.longOrNull ?: info.versioncode?.content?.toLongOrNull(),
            minSdk = info.minApi?.intOrNull ?: info.minApi?.content?.toIntOrNull()
        )
    }.getOrNull()

    fun parseSaiMeta(raw: String): ParsedBundleMetadata? = runCatching {
        val meta = json.decodeFromString<SaiMeta>(raw)
        ParsedBundleMetadata(
            appName = meta.label?.takeIf { it.isNotBlank() },
            packageName = meta.packageName?.takeIf { it.isNotBlank() },
            versionName = meta.versionName?.takeIf { it.isNotBlank() },
            versionCode = meta.versionCode?.longOrNull ?: meta.versionCode?.content?.toLongOrNull()
        )
    }.getOrNull()
}
