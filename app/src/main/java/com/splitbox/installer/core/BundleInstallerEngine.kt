package com.splitbox.installer.core

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.InspectedPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class InstallProgress(
    val stage: String,
    val progress: Float,
    val currentItem: String,
    val writtenBytes: Long,
    val totalBytes: Long,
    val speedBytesPerSec: Long = 0L
)

class BundleInstallerEngine(private val context: Context) {

    suspend fun install(
        pkg: InspectedPackage,
        onProgress: (InstallProgress) -> Unit
    ): Pair<Int, String?> = withContext(Dispatchers.IO) {
        val selectedSplits = pkg.selectedSplits
        require(selectedSplits.isNotEmpty()) { "Aucun module APK sélectionné." }

        var obbWarning: String? = null
        if (pkg.obbFiles.isNotEmpty()) {
            obbWarning = extractObbsIfPossible(pkg, onProgress)
        }

        val packageInstaller = context.packageManager.packageInstaller
        val totalApkBytes = selectedSplits.sumOf { it.sizeBytes.coerceAtLeast(0L) }

        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            pkg.packageName?.let { setAppPackageName(it) }
            if (totalApkBytes > 0L) setSize(totalApkBytes)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                setPackageSource(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE)
            }
        }

        val sessionId = packageInstaller.createSession(params)
        val session = packageInstaller.openSession(sessionId)

        try {
            if (pkg.format == BundleFormat.APK) {
                streamSingleApk(pkg, session, totalApkBytes, onProgress)
            } else {
                streamBundleSplits(pkg, session, totalApkBytes, onProgress)
            }

            onProgress(
                InstallProgress(
                    stage = "Finalisation de la session…",
                    progress = 1f,
                    currentItem = pkg.appName,
                    writtenBytes = totalApkBytes,
                    totalBytes = totalApkBytes
                )
            )

            val callbackIntent = Intent(context, InstallResultReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val pendingIntent = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
            session.commit(pendingIntent.intentSender)
            session.close()
            sessionId to obbWarning
        } catch (t: Throwable) {
            runCatching { session.abandon() }
            runCatching { session.close() }
            throw t
        }
    }

    private fun streamSingleApk(
        pkg: InspectedPackage,
        session: PackageInstaller.Session,
        totalBytes: Long,
        onProgress: (InstallProgress) -> Unit
    ) {
        val cachedFile = pkg.cachedSingleApkPath?.let { File(it) }?.takeIf { it.exists() }
        val input = if (cachedFile != null) {
            FileInputStream(cachedFile)
        } else {
            context.contentResolver.openInputStream(Uri.parse(pkg.uriString))
                ?: error("Impossible de lire l'APK.")
        }

        input.use { stream ->
            session.openWrite("00_base.apk", 0, if (totalBytes > 0) totalBytes else -1L).use { out ->
                copyWithProgress(stream, out, pkg.fileName, 0L, totalBytes, onProgress)
                session.fsync(out)
            }
        }
    }

    private fun streamBundleSplits(
        pkg: InspectedPackage,
        session: PackageInstaller.Session,
        totalBytes: Long,
        onProgress: (InstallProgress) -> Unit
    ) {
        val uri = Uri.parse(pkg.uriString)
        val stagedTmp = File(context.cacheDir, "staging/bundle_tmp.zip")

        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    streamSplitsFromReader(FastZipReader(fis.channel), pkg, session, totalBytes, onProgress)
                    return
                }
            }
        }

        if (!stagedTmp.exists()) {
            stagedTmp.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(stagedTmp).use { out -> input.copyTo(out, 65536) }
            } ?: error("Impossible d'ouvrir le bundle.")
        }

        FileInputStream(stagedTmp).use { fis ->
            streamSplitsFromReader(FastZipReader(fis.channel), pkg, session, totalBytes, onProgress)
        }
    }

    private fun streamSplitsFromReader(
        reader: FastZipReader,
        pkg: InspectedPackage,
        session: PackageInstaller.Session,
        totalBytes: Long,
        onProgress: (InstallProgress) -> Unit
    ) {
        val entryMap = pkg.cachedZipEntries.ifEmpty { reader.listEntries().associateBy { it.name } }
        var writtenSoFar = 0L

        pkg.selectedSplits.forEachIndexed { index, split ->
            val entry = entryMap[split.entryPath]
                ?: error("Module introuvable dans l'archive : ${split.entryPath}")
            val safeName = "${index.toString().padStart(2, '0')}_${split.entryPath.replace('/', '_')}"
            val sizeHint = if (entry.uncompressedSize > 0) entry.uncompressedSize else -1L

            reader.openEntryStream(entry).use { input ->
                session.openWrite(safeName, 0, sizeHint).use { out ->
                    writtenSoFar = copyWithProgress(
                        input = input,
                        out = out,
                        itemName = split.displayName,
                        baseWritten = writtenSoFar,
                        totalBytes = totalBytes,
                        onProgress = onProgress
                    )
                    session.fsync(out)
                }
            }
        }
    }

    private fun copyWithProgress(
        input: java.io.InputStream,
        out: java.io.OutputStream,
        itemName: String,
        baseWritten: Long,
        totalBytes: Long,
        onProgress: (InstallProgress) -> Unit
    ): Long {
        val buf = ByteArray(262144)
        var written = baseWritten
        var lastEmitTime = System.currentTimeMillis()
        var lastEmitBytes = baseWritten
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            out.write(buf, 0, read)
            written += read

            val now = System.currentTimeMillis()
            val dt = now - lastEmitTime
            if (dt >= 80L) {
                val speed = ((written - lastEmitBytes) * 1000L) / dt.coerceAtLeast(1L)
                lastEmitTime = now
                lastEmitBytes = written
                val progress = if (totalBytes > 0) (written.toFloat() / totalBytes).coerceIn(0f, 0.99f) else 0f
                onProgress(
                    InstallProgress(
                        stage = "Extraction et écriture des modules…",
                        progress = progress,
                        currentItem = itemName,
                        writtenBytes = written,
                        totalBytes = totalBytes,
                        speedBytesPerSec = speed
                    )
                )
            }
        }
        return written
    }

    private fun extractObbsIfPossible(
        pkg: InspectedPackage,
        onProgress: (InstallProgress) -> Unit
    ): String? {
        val result = runCatching {
            val extRoot = Environment.getExternalStorageDirectory()
            val uri = Uri.parse(pkg.uriString)
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return@runCatching
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    val reader = FastZipReader(fis.channel)
                    val entryMap = reader.listEntries().associateBy { it.name }
                    pkg.obbFiles.forEach { obb ->
                        val entry = entryMap[obb.entryPath] ?: return@forEach
                        val dest = File(extRoot, obb.installPath)
                        dest.parentFile?.mkdirs()
                        onProgress(
                            InstallProgress(
                                stage = "Copie des données OBB…",
                                progress = 0.05f,
                                currentItem = dest.name,
                                writtenBytes = 0L,
                                totalBytes = obb.sizeBytes
                            )
                        )
                        reader.openEntryStream(entry).use { input ->
                            FileOutputStream(dest).use { out -> input.copyTo(out, 65536) }
                        }
                    }
                }
            }
        }
        return if (result.isFailure) {
            "Application installée, mais les fichiers OBB n'ont pas pu être copiés (accès Android/obb restreint)."
        } else null
    }

    companion object {
        fun mapFailureMessage(status: Int, rawMessage: String?): String = when (status) {
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation annulée par l'utilisateur."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Installation bloquée par le système ou Play Protect."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Conflit avec une version déjà installée (signature différente)."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "Package incompatible avec cet appareil ou cette version d'Android."
            PackageInstaller.STATUS_FAILURE_INVALID -> "Fichier APK ou bundle corrompu ou invalide."
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Espace de stockage insuffisant pour installer l'application."
            else -> rawMessage?.takeIf { it.isNotBlank() } ?: "L'installation a échoué (code $status)."
        }
    }
}
