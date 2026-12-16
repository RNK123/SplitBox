package com.splitbox.installer.core

import android.content.Context
import com.splitbox.installer.BuildConfig
import com.splitbox.installer.model.AppUpdateInfo
import com.splitbox.installer.model.GitHubReleaseDto
import com.splitbox.installer.model.SemVer
import com.splitbox.installer.model.UpdateCheckResult
import com.splitbox.installer.model.UpdateDownloadProgress
import com.splitbox.installer.model.isNewerVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

private const val GITHUB_LATEST_RELEASE_URL =
    "https://api.github.com/repos/RNK123/SplitBox/releases/latest"
private const val GITHUB_RELEASES_FALLBACK_URL =
    "https://github.com/RNK123/SplitBox/releases/latest"
private const val PREFS_NAME = "splitbox_updater"
private const val KEY_ETAG = "latest_release_etag"
private const val KEY_CACHED_JSON = "latest_release_json"
private const val KEY_LAST_CHECK_MS = "last_check_ms"
private const val KEY_DISMISSED_VERSION = "dismissed_version"

private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 15_000
private const val MAX_REDIRECTS = 5
private const val MAX_JSON_BYTES = 512 * 1024
private const val MAX_SHA256_BYTES = 64 * 1024
private const val DOWNLOAD_BUFFER_SIZE = 64 * 1024
private const val PROGRESS_THROTTLE_MS = 75L

private val ALLOWED_DOWNLOAD_HOSTS = setOf(
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com"
)

private val releaseJson = Json {
    ignoreUnknownKeys = true
}

private val SHA256_LINE_REGEX = Regex("""^([0-9a-fA-F]{64})\s+\*?(.+)$""")

/**
 * Validates that a download or redirect URL uses HTTPS and points to an allowlisted GitHub host.
 */
fun isAllowedDownloadUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    if (uri.userInfo != null) return false
    if (uri.port != -1 && uri.port != 443) return false
    val host = uri.host?.lowercase() ?: return false
    return host in ALLOWED_DOWNLOAD_HOSTS
}

/**
 * Pure parser for GitHub `/releases/latest` JSON payload.
 */
fun parseReleaseJson(json: String, currentVersion: String): UpdateCheckResult {
    val dto = runCatching {
        releaseJson.decodeFromString<GitHubReleaseDto>(json)
    }.getOrElse {
        return UpdateCheckResult.Error("Réponse GitHub invalide.")
    }

    val tag = dto.tagName.trim()
    if (tag.isEmpty() || SemVer.parse(tag) == null) {
        return UpdateCheckResult.Error("Version distante invalide.")
    }

    val normalizedRemote = tag.trimStart('v', 'V')
    if (!isNewerVersion(tag, currentVersion)) {
        return UpdateCheckResult.UpToDate(
            currentVersion = currentVersion.trimStart('v', 'V'),
            latestVersion = normalizedRemote
        )
    }

    val apkAssets = dto.assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    val apkAsset = apkAssets.firstOrNull { it.name.startsWith("SplitBox-", ignoreCase = true) }
        ?: apkAssets.firstOrNull()
        ?: return UpdateCheckResult.Error("Aucun fichier APK trouvé dans cette version.")

    if (!isAllowedDownloadUrl(apkAsset.browserDownloadUrl)) {
        return UpdateCheckResult.Error("URL de téléchargement non autorisée.")
    }

    val sha256Asset = dto.assets.firstOrNull {
        it.name.equals("SHA256SUMS.txt", ignoreCase = true)
    }
    val validSha256Url = sha256Asset?.browserDownloadUrl?.takeIf { isAllowedDownloadUrl(it) }
    val validReleaseUrl = dto.htmlUrl.takeIf { isAllowedDownloadUrl(it) }
        ?: GITHUB_RELEASES_FALLBACK_URL

    val info = AppUpdateInfo(
        versionTag = tag,
        versionName = normalizedRemote,
        releaseTitle = dto.name?.trim().orEmpty().ifEmpty { "SplitBox $tag" },
        releaseNotes = dto.body?.trim().orEmpty(),
        releaseUrl = validReleaseUrl,
        publishedAt = dto.publishedAt?.trim().orEmpty(),
        apkFileName = apkAsset.name,
        apkDownloadUrl = apkAsset.browserDownloadUrl,
        apkSizeBytes = apkAsset.size,
        sha256Url = validSha256Url,
        isPreRelease = dto.prerelease
    )
    return UpdateCheckResult.UpdateAvailable(info)
}

/**
 * Pure parser for standard `sha256sum` files (`<64-hex>  <filename>` or `<64-hex> *<filename>`).
 */
fun parseSha256Sums(content: String, targetFileName: String): String? {
    val cleanTarget = targetFileName.trim().substringAfterLast('/')
    if (cleanTarget.isEmpty()) return null

    for (rawLine in content.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val match = SHA256_LINE_REGEX.matchEntire(line) ?: continue
        val hash = match.groupValues[1].lowercase()
        val rawName = match.groupValues[2].trim().removePrefix("./")
        val baseName = rawName.substringAfterLast('/')
        if (rawName == cleanTarget || baseName == cleanTarget) {
            return hash
        }
    }
    return null
}

class AppUpdater(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val updatesDir = File(appContext.cacheDir, "updates")

    fun shouldAutoCheck(cooldownMs: Long = DEFAULT_COOLDOWN_MS): Boolean {
        val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        if (lastCheck <= 0L) return true
        return (System.currentTimeMillis() - lastCheck) >= cooldownMs
    }

    fun dismissVersion(version: String) {
        prefs.edit().putString(KEY_DISMISSED_VERSION, version.trimStart('v', 'V')).apply()
    }

    fun isVersionDismissed(version: String): Boolean {
        val dismissed = prefs.getString(KEY_DISMISSED_VERSION, null) ?: return false
        return dismissed == version.trimStart('v', 'V')
    }

    suspend fun checkForUpdate(
        currentVersion: String = BuildConfig.VERSION_NAME,
        force: Boolean = false
    ): UpdateCheckResult = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val cachedEtag = prefs.getString(KEY_ETAG, null)
            val cachedJson = prefs.getString(KEY_CACHED_JSON, null)

            connection = (URL(GITHUB_LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "SplitBox-Android/$currentVersion")
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                if (!force && !cachedEtag.isNullOrBlank() && !cachedJson.isNullOrBlank()) {
                    setRequestProperty("If-None-Match", cachedEtag)
                }
            }

            val code = connection.responseCode
            when (code) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
                    if (!cachedJson.isNullOrBlank()) {
                        parseReleaseJson(cachedJson, currentVersion)
                    } else {
                        UpdateCheckResult.Error("Cache de mise à jour vide.")
                    }
                }

                HttpURLConnection.HTTP_OK -> {
                    val body = readBoundedText(connection, MAX_JSON_BYTES)
                    val newEtag = connection.getHeaderField("ETag")
                    prefs.edit()
                        .putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                        .putString(KEY_CACHED_JSON, body)
                        .apply {
                            if (!newEtag.isNullOrBlank()) {
                                putString(KEY_ETAG, newEtag)
                            }
                        }
                        .apply()
                    parseReleaseJson(body, currentVersion)
                }

                HttpURLConnection.HTTP_FORBIDDEN -> {
                    DiagnosticLog.record("WARN", "AppUpdater", "GitHub API HTTP 403 (rate limit)")
                    UpdateCheckResult.Error("Limite de requêtes GitHub atteinte. Réessayez plus tard.")
                }

                HttpURLConnection.HTTP_NOT_FOUND -> {
                    DiagnosticLog.record("WARN", "AppUpdater", "GitHub API HTTP 404")
                    UpdateCheckResult.Error("Aucune version publiée trouvée sur GitHub.")
                }

                else -> {
                    DiagnosticLog.record("WARN", "AppUpdater", "GitHub API HTTP $code")
                    UpdateCheckResult.Error("Erreur serveur GitHub (HTTP $code).")
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            DiagnosticLog.record("WARN", "AppUpdater", "Network error: ${e.message}")
            UpdateCheckResult.Error("Impossible de contacter GitHub. Vérifiez votre connexion.")
        } catch (e: Exception) {
            DiagnosticLog.recordThrowable("WARN", "AppUpdater", e)
            UpdateCheckResult.Error("Erreur lors de la vérification des mises à jour.")
        } finally {
            connection?.disconnect()
        }
    }

    suspend fun downloadUpdate(
        info: AppUpdateInfo,
        onProgress: (UpdateDownloadProgress) -> Unit
    ): File = withContext(Dispatchers.IO) {
        if (!isAllowedDownloadUrl(info.apkDownloadUrl)) {
            throw IOException("URL de téléchargement non autorisée.")
        }

        cleanupUpdateCache()
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            throw IOException("Impossible de créer le dossier de cache des mises à jour.")
        }

        val safeName = sanitizeFileName(info.apkFileName)
        val partFile = File(updatesDir, "$safeName.part")
        val finalFile = File(updatesDir, safeName)

        var connection: HttpURLConnection? = null
        try {
            connection = openValidatedConnection(info.apkDownloadUrl)
            val contentLength = connection.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)

            var downloaded = 0L
            val startTimeNs = System.nanoTime()
            var lastProgressEmitMs = 0L

            connection.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read

                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastProgressEmitMs >= PROGRESS_THROTTLE_MS) {
                            lastProgressEmitMs = nowMs
                            onProgress(buildProgress(downloaded, contentLength, startTimeNs))
                        }
                    }
                    output.flush()
                }
            }

            onProgress(buildProgress(downloaded, contentLength.coerceAtLeast(downloaded), startTimeNs))

            val computedSha256 = digest.digest().joinToString("") { "%02x".format(it) }

            val shaUrl = info.sha256Url
            if (shaUrl != null) {
                val sumsText = fetchSha256Sums(shaUrl)
                val expectedSha256 = parseSha256Sums(sumsText, info.apkFileName)
                    ?: throw IOException("Empreinte SHA-256 introuvable pour ${info.apkFileName}.")
                if (!computedSha256.equals(expectedSha256, ignoreCase = true)) {
                    throw IOException("Vérification SHA-256 échouée : fichier corrompu ou modifié.")
                }
            }

            if (finalFile.exists()) {
                finalFile.delete()
            }
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            finalFile
        } catch (t: Throwable) {
            runCatching { partFile.delete() }
            if (t is CancellationException) throw t
            DiagnosticLog.record("WARN", "AppUpdater", "Download failed: ${t.message}")
            throw t
        } finally {
            connection?.disconnect()
        }
    }

    fun cleanupUpdateCache() {
        if (!updatesDir.exists()) return
        updatesDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".apk", ignoreCase = true) ||
                file.name.endsWith(".part", ignoreCase = true)
            ) {
                runCatching { file.delete() }
            }
        }
    }

    private fun fetchSha256Sums(shaUrl: String): String {
        var conn: HttpURLConnection? = null
        return try {
            conn = openValidatedConnection(shaUrl)
            readBoundedText(conn, MAX_SHA256_BYTES)
        } finally {
            conn?.disconnect()
        }
    }

    private fun openValidatedConnection(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            if (!isAllowedDownloadUrl(currentUrl)) {
                throw IOException("Redirection vers une URL non autorisée.")
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "SplitBox-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirection invalide (en-tête Location manquant).")
                }
                currentUrl = URI(currentUrl).resolve(location).toString()
                continue
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                throw IOException("Échec du téléchargement (HTTP $code).")
            }
            return conn
        }
        throw IOException("Trop de redirections lors du téléchargement.")
    }

    private fun readBoundedText(conn: HttpURLConnection, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        conn.inputStream.use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IOException("Réponse trop volumineuse.")
                }
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun buildProgress(
        downloaded: Long,
        totalBytes: Long,
        startTimeNs: Long
    ): UpdateDownloadProgress {
        val elapsedSec = ((System.nanoTime() - startTimeNs) / 1_000_000_000.0).coerceAtLeast(0.001)
        val speed = (downloaded / elapsedSec).toLong().coerceAtLeast(0L)
        val progress = if (totalBytes > 0L) {
            (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }
        return UpdateDownloadProgress(
            downloadedBytes = downloaded,
            totalBytes = totalBytes,
            progress = progress,
            speedBytesPerSec = speed
        )
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        return if (base.endsWith(".apk", ignoreCase = true) && base.length > 4) {
            base
        } else {
            "SplitBox-update.apk"
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 6L * 60L * 60L * 1000L
    }
}
