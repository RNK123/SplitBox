package com.splitbox.installer.core

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DeviceProfile
import com.splitbox.installer.model.InspectedPackage
import com.splitbox.installer.model.InstalledAppInfo
import com.splitbox.installer.model.ObbEntry
import com.splitbox.installer.model.SplitApkEntry
import com.splitbox.installer.model.SplitCategory
import com.splitbox.installer.model.VersionComparison
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets

class BundleInspector(private val context: Context) {

    private val stagingDir by lazy { File(context.cacheDir, "staging") }

    private fun ensureStagingDir(): File = stagingDir.apply { if (!exists()) mkdirs() }

    fun clearStaging() {
        if (stagingDir.exists()) {
            stagingDir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    suspend fun inspect(uri: Uri, device: DeviceProfile): InspectedPackage = withContext(Dispatchers.IO) {
        clearStaging()
        val (fileName, fileSize) = queryDisplayNameAndSize(uri)
        val initialFormat = BundleFormat.fromFileName(fileName) ?: BundleFormat.ZIP

        if (initialFormat == BundleFormat.APK) {
            return@withContext inspectSingleApk(uri, fileName, fileSize)
        }

        // Essayer d'abord en accès direct via FileChannel (rapide, zéro copie)
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { descriptor ->
                val result = runCatching {
                    FileInputStream(descriptor.fileDescriptor).use { fis ->
                        val reader = FastZipReader(fis.channel)
                        inspectArchive(reader, uri.toString(), fileName, fileSize, initialFormat, device)
                    }
                }
                if (result.isSuccess) return@withContext result.getOrThrow()
            }
        }

        // Fallback si le ContentProvider n'est pas seekable : copie en staging
        val tempArchive = File(ensureStagingDir(), "bundle_tmp.zip")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempArchive).use { output ->
                    input.copyTo(output, bufferSize = 131072)
                }
            } ?: error("Impossible d'ouvrir le fichier sélectionné.")

            val actualSize = if (fileSize > 0) fileSize else tempArchive.length()
            FileInputStream(tempArchive).use { fis ->
                val reader = FastZipReader(fis.channel)
                inspectArchive(reader, uri.toString(), fileName, actualSize, initialFormat, device)
            }
        } catch (t: Throwable) {
            tempArchive.delete()
            throw t
        }
    }

    private fun inspectSingleApk(uri: Uri, fileName: String, fileSize: Long): InspectedPackage {
        val directFile = if (uri.scheme == "file") uri.path?.let { File(it) }?.takeIf { it.exists() && it.canRead() } else null
        val targetApk = if (directFile != null) {
            directFile
        } else {
            File(ensureStagingDir(), "single_app.apk").also { stagedApk ->
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(stagedApk).use { output ->
                        input.copyTo(output, bufferSize = 262144)
                    }
                } ?: error("Impossible de lire le fichier APK.")
            }
        }

        val actualSize = if (fileSize > 0) fileSize else targetApk.length()
        val archiveInfo = queryArchiveInfo(targetApk.absolutePath)
        val installed = archiveInfo?.packageName?.let { queryInstalledInfo(it) }
        val comparison = compareVersions(archiveInfo?.versionCode, installed)

        return InspectedPackage(
            uriString = uri.toString(),
            fileName = fileName,
            fileSizeBytes = actualSize,
            format = BundleFormat.APK,
            appName = archiveInfo?.appName ?: fileName.removeSuffix(".apk"),
            packageName = archiveInfo?.packageName,
            versionName = archiveInfo?.versionName,
            versionCode = archiveInfo?.versionCode,
            minSdk = archiveInfo?.minSdk,
            iconBitmap = archiveInfo?.icon,
            splits = listOf(
                SplitApkEntry(
                    entryPath = targetApk.name,
                    displayName = fileName,
                    sizeBytes = actualSize,
                    category = SplitCategory.BASE,
                    modulePrefix = "base",
                    qualifier = null,
                    selected = true,
                    required = true,
                    compatibleWithDevice = true
                )
            ),
            obbFiles = emptyList(),
            installedInfo = installed,
            versionComparison = comparison,
            abiWarning = null,
            cachedSingleApkPath = targetApk.absolutePath
        )
    }

    private fun inspectArchive(
        reader: FastZipReader,
        uriString: String,
        fileName: String,
        fileSize: Long,
        initialFormat: BundleFormat,
        device: DeviceProfile
    ): InspectedPackage {
        val core = inspectArchiveCore(reader, initialFormat, device)
        val entryByName = core.entryByLowerName
        val entryByExactName = core.entryByExactName
        val detectedFormat = core.format
        val metadata = core.metadata
        val selection = core.selection

        var iconBitmap: Bitmap? = null
        val iconEntryName = metadata?.iconEntryName?.lowercase() ?: "icon.png"
        entryByName[iconEntryName]?.let { iconEntry ->
            runCatching {
                val bytes = reader.readEntryBytes(iconEntry, maxBytes = 4 * 1024 * 1024)
                iconBitmap = decodeSampledIcon(bytes, MAX_ICON_SIZE_PX)
            }
        }

        // Si pas de métadonnées complètes ou pas d'icône, inspecter rapidement l'APK de base
        var apkArchiveInfo: ArchiveApkInfo? = null
        if (metadata?.packageName == null || iconBitmap == null) {
            val baseSplit = selection.splits.firstOrNull { it.category == SplitCategory.BASE } ?: selection.splits.first()
            val baseEntry = entryByExactName[baseSplit.entryPath]
            if (baseEntry != null) {
                val tmpBase = File(ensureStagingDir(), "base_inspect.apk")
                try {
                    runCatching {
                        reader.openEntryStream(baseEntry).use { input ->
                            FileOutputStream(tmpBase).use { out -> input.copyTo(out, 131072) }
                        }
                        apkArchiveInfo = queryArchiveInfo(tmpBase.absolutePath, loadIcon = iconBitmap == null)
                    }
                } finally {
                    tmpBase.delete()
                }
            }
        }

        val pkgName = metadata?.packageName ?: apkArchiveInfo?.packageName
        val appName = metadata?.appName ?: apkArchiveInfo?.appName ?: fileName.substringBeforeLast('.')
        val versionName = metadata?.versionName ?: apkArchiveInfo?.versionName
        val versionCode = metadata?.versionCode ?: apkArchiveInfo?.versionCode
        val minSdk = metadata?.minSdk ?: apkArchiveInfo?.minSdk
        val finalIcon = iconBitmap ?: apkArchiveInfo?.icon

        val installed = pkgName?.let { queryInstalledInfo(it) }
        val comparison = compareVersions(versionCode, installed)

        return InspectedPackage(
            uriString = uriString,
            fileName = fileName,
            fileSizeBytes = fileSize,
            format = detectedFormat,
            appName = appName,
            packageName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            minSdk = minSdk,
            iconBitmap = finalIcon,
            splits = selection.splits,
            obbFiles = core.obbFiles,
            installedInfo = installed,
            versionComparison = comparison,
            abiWarning = selection.abiWarning,
            cachedZipEntries = entryByExactName
        )
    }

    private data class ArchiveApkInfo(
        val appName: String?,
        val packageName: String?,
        val versionName: String?,
        val versionCode: Long?,
        val minSdk: Int?,
        val icon: Bitmap?
    )

    private fun queryArchiveInfo(apkPath: String, loadIcon: Boolean = true): ArchiveApkInfo? {
        val pm = context.packageManager
        val pkgInfo: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, 0)
        } ?: return null

        val appInfo = pkgInfo.applicationInfo
        appInfo?.sourceDir = apkPath
        appInfo?.publicSourceDir = apkPath

        val label = appInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
        val icon = if (loadIcon) appInfo?.loadIcon(pm)?.let { drawableToBitmap(it, MAX_ICON_SIZE_PX) } else null
        val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.versionCode.toLong()
        }

        return ArchiveApkInfo(
            appName = label,
            packageName = pkgInfo.packageName,
            versionName = pkgInfo.versionName,
            versionCode = vCode,
            minSdk = appInfo?.minSdkVersion,
            icon = icon
        )
    }

    private fun queryInstalledInfo(packageName: String): InstalledAppInfo? = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, 0)
        }
        val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        InstalledAppInfo(versionName = info.versionName, versionCode = code)
    }.getOrNull()

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "package.apk"
        var size = -1L
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIdx >= 0) {
                                cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                            }
                            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                                size = cursor.getLong(sizeIdx)
                            }
                        }
                    }
            }
        } else if (uri.scheme == "file") {
            uri.path?.let { path ->
                val f = File(path)
                if (f.exists()) {
                    name = f.name
                    size = f.length()
                }
            }
        }
        return name to size
    }

    private fun decodeSampledIcon(bytes: ByteArray, maxSizePx: Int = MAX_ICON_SIZE_PX): Bitmap? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(srcW, srcH, maxSizePx)
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        if (decoded.width <= maxSizePx && decoded.height <= maxSizePx) {
            return decoded
        }
        val scale = minOf(maxSizePx.toFloat() / decoded.width, maxSizePx.toFloat() / decoded.height)
        val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun drawableToBitmap(drawable: Drawable, maxSizePx: Int = MAX_ICON_SIZE_PX): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val bmp = drawable.bitmap
            if (bmp.width <= maxSizePx && bmp.height <= maxSizePx) {
                return bmp
            }
            val scale = minOf(maxSizePx.toFloat() / bmp.width, maxSizePx.toFloat() / bmp.height)
            val targetW = (bmp.width * scale).toInt().coerceAtLeast(1)
            val targetH = (bmp.height * scale).toInt().coerceAtLeast(1)
            return Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
        }
        val rawW = drawable.intrinsicWidth
        val rawH = drawable.intrinsicHeight
        val (w, h) = if (rawW > 0 && rawH > 0) {
            if (rawW <= maxSizePx && rawH <= maxSizePx) {
                rawW.coerceAtLeast(64) to rawH.coerceAtLeast(64)
            } else {
                val scale = minOf(maxSizePx.toFloat() / rawW, maxSizePx.toFloat() / rawH)
                (rawW * scale).toInt().coerceAtLeast(1) to (rawH * scale).toInt().coerceAtLeast(1)
            }
        } else {
            maxSizePx to maxSizePx
        }
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    internal data class ArchiveInspectionCore(
        val format: BundleFormat,
        val metadata: ParsedBundleMetadata?,
        val selection: SplitSelectionResult,
        val obbFiles: List<ObbEntry>,
        val entries: List<ZipEntryMeta>,
        val entryByLowerName: Map<String, ZipEntryMeta>,
        val entryByExactName: Map<String, ZipEntryMeta> = emptyMap()
    )

    companion object {
        internal const val MAX_ICON_SIZE_PX = 192

        internal fun computeInSampleSize(srcWidth: Int, srcHeight: Int, maxSizePx: Int = MAX_ICON_SIZE_PX): Int {
            if (srcWidth <= 0 || srcHeight <= 0 || maxSizePx <= 0) return 1
            var inSampleSize = 1
            var halfW = srcWidth / 2
            var halfH = srcHeight / 2
            while ((halfW / inSampleSize) >= maxSizePx && (halfH / inSampleSize) >= maxSizePx) {
                inSampleSize *= 2
            }
            return inSampleSize
        }

        internal fun compareVersions(newCode: Long?, installed: InstalledAppInfo?): VersionComparison {
            if (installed == null) return VersionComparison.NEW_INSTALL
            if (newCode == null) return VersionComparison.UPDATE
            return when {
                newCode > installed.versionCode -> VersionComparison.UPDATE
                newCode == installed.versionCode -> VersionComparison.SAME_VERSION
                else -> VersionComparison.DOWNGRADE
            }
        }

        internal fun inspectArchiveCore(
            reader: FastZipReader,
            initialFormat: BundleFormat,
            device: DeviceProfile
        ): ArchiveInspectionCore {
            val entries = reader.listEntries()
            val entryByExactName = HashMap<String, ZipEntryMeta>(entries.size)
            val entryByName = HashMap<String, ZipEntryMeta>(entries.size)
            for (entry in entries) {
                entryByExactName[entry.name] = entry
                entryByName[entry.name.lowercase()] = entry
            }

            var detectedFormat = initialFormat
            var metadata: ParsedBundleMetadata? = null

            entryByName["manifest.json"]?.let { entry ->
                detectedFormat = BundleFormat.XAPK
                metadata = runCatching {
                    val raw = String(reader.readEntryBytes(entry), StandardCharsets.UTF_8)
                    BundleMetadataParser.parseXapkManifest(raw)
                }.getOrNull()
            }

            if (metadata == null) {
                entryByName["info.json"]?.let { entry ->
                    detectedFormat = BundleFormat.APKM
                    metadata = runCatching {
                        val raw = String(reader.readEntryBytes(entry), StandardCharsets.UTF_8)
                        BundleMetadataParser.parseApkmInfo(raw)
                    }.getOrNull()
                }
            }

            if (metadata == null) {
                val saiEntry = entryByName["meta.sai_v2.json"] ?: entryByName["meta.sai_v1.json"]
                if (saiEntry != null) {
                    detectedFormat = BundleFormat.APKS
                    metadata = runCatching {
                        val raw = String(reader.readEntryBytes(saiEntry), StandardCharsets.UTF_8)
                        BundleMetadataParser.parseSaiMeta(raw)
                    }.getOrNull()
                }
            }

            val selection = SplitSelector.selectSplits(entries, device)
            if (selection.splits.isEmpty()) {
                error("Aucun fichier APK trouvé dans cette archive.")
            }

            val obbs = metadata?.obbMappings?.mapNotNull { (entryPath, installPath) ->
                val obbEntry = entryByExactName[entryPath]?.takeIf { !it.isDirectory }
                    ?: return@mapNotNull null
                ObbEntry(
                    entryPath = obbEntry.name,
                    installPath = installPath,
                    sizeBytes = obbEntry.uncompressedSize
                )
            }.orEmpty()

            return ArchiveInspectionCore(
                format = detectedFormat,
                metadata = metadata,
                selection = selection,
                obbFiles = obbs,
                entries = entries,
                entryByLowerName = entryByName,
                entryByExactName = entryByExactName
            )
        }
    }
}
