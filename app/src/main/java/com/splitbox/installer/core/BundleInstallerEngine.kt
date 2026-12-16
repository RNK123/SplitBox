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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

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

        val job = currentCoroutineContext()[Job]
        job?.ensureActive()

        val sharedBuffer = ByteArray(STREAM_BUFFER_SIZE)
        val emitter = ProgressEmitter(onProgress)

        var obbWarning: String? = null
        if (pkg.obbFiles.isNotEmpty()) {
            obbWarning = extractObbsIfPossible(pkg, sharedBuffer, emitter, job)
        }

        job?.ensureActive()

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
                streamSingleApk(pkg, session, totalApkBytes, sharedBuffer, emitter, job)
            } else {
                streamBundleSplits(pkg, session, totalApkBytes, sharedBuffer, emitter, job)
            }

            job?.ensureActive()

            emitter.emit(
                stage = "Finalisation de la session…",
                progress = 1f,
                currentItem = pkg.appName,
                writtenBytes = totalApkBytes,
                totalBytes = totalApkBytes,
                force = true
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
        buffer: ByteArray,
        emitter: ProgressEmitter,
        job: Job?
    ) {
        val cachedFile = pkg.cachedSingleApkPath?.let { File(it) }?.takeIf { it.exists() }
        val input = if (cachedFile != null) {
            FileInputStream(cachedFile)
        } else {
            context.contentResolver.openInputStream(Uri.parse(pkg.uriString))
                ?: error("Impossible de lire l'APK.")
        }

        emitter.emit(
            stage = STAGE_EXTRACT_AND_WRITE,
            progress = 0f,
            currentItem = pkg.fileName,
            writtenBytes = 0L,
            totalBytes = totalBytes,
            force = true
        )

        input.use { stream ->
            session.openWrite("00_base.apk", 0, if (totalBytes > 0) totalBytes else -1L).use { out ->
                copyWithProgress(
                    input = stream,
                    out = out,
                    buffer = buffer,
                    stage = STAGE_EXTRACT_AND_WRITE,
                    itemName = pkg.fileName,
                    baseWritten = 0L,
                    totalBytes = totalBytes,
                    emitter = emitter,
                    job = job
                )
                session.fsync(out)
            }
        }
    }

    private fun streamBundleSplits(
        pkg: InspectedPackage,
        session: PackageInstaller.Session,
        totalBytes: Long,
        buffer: ByteArray,
        emitter: ProgressEmitter,
        job: Job?
    ) {
        val uri = Uri.parse(pkg.uriString)
        val stagedTmp = File(context.cacheDir, "staging/bundle_tmp.zip")

        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { fis ->
                    streamSplitsFromReader(
                        reader = FastZipReader(fis.channel),
                        pkg = pkg,
                        session = session,
                        totalBytes = totalBytes,
                        buffer = buffer,
                        emitter = emitter,
                        job = job
                    )
                    return
                }
            }
        }

        if (!stagedTmp.exists()) {
            stagedTmp.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(stagedTmp).use { out ->
                    var read: Int
                    while (true) {
                        job?.ensureActive()
                        read = input.read(buffer)
                        if (read < 0) break
                        if (read > 0) out.write(buffer, 0, read)
                    }
                }
            } ?: error("Impossible d'ouvrir le bundle.")
        }

        FileInputStream(stagedTmp).use { fis ->
            streamSplitsFromReader(
                reader = FastZipReader(fis.channel),
                pkg = pkg,
                session = session,
                totalBytes = totalBytes,
                buffer = buffer,
                emitter = emitter,
                job = job
            )
        }
    }

    private fun streamSplitsFromReader(
        reader: FastZipReader,
        pkg: InspectedPackage,
        session: PackageInstaller.Session,
        totalBytes: Long,
        buffer: ByteArray,
        emitter: ProgressEmitter,
        job: Job?
    ) {
        val entryMap = pkg.cachedZipEntries.ifEmpty { reader.listEntries().associateBy { it.name } }
        var writtenSoFar = 0L
        val selectedSplits = pkg.selectedSplits

        emitter.emit(
            stage = STAGE_EXTRACT_AND_WRITE,
            progress = 0f,
            currentItem = selectedSplits.first().displayName,
            writtenBytes = 0L,
            totalBytes = totalBytes,
            force = true
        )

        selectedSplits.forEachIndexed { index, split ->
            job?.ensureActive()
            val entry = entryMap[split.entryPath]
                ?: error("Module introuvable dans l'archive : ${split.entryPath}")
            val safeName = "${index.toString().padStart(2, '0')}_${split.entryPath.replace('/', '_')}"
            val sizeHint = if (entry.uncompressedSize > 0) entry.uncompressedSize else -1L

            reader.openEntryStream(entry).use { input ->
                session.openWrite(safeName, 0, sizeHint).use { out ->
                    writtenSoFar = copyWithProgress(
                        input = input,
                        out = out,
                        buffer = buffer,
                        stage = STAGE_EXTRACT_AND_WRITE,
                        itemName = split.displayName,
                        baseWritten = writtenSoFar,
                        totalBytes = totalBytes,
                        emitter = emitter,
                        job = job
                    )
                    session.fsync(out)
                }
            }
        }
    }

    private fun copyWithProgress(
        input: InputStream,
        out: OutputStream,
        buffer: ByteArray,
        stage: String,
        itemName: String,
        baseWritten: Long,
        totalBytes: Long,
        emitter: ProgressEmitter,
        job: Job?
    ): Long {
        var written = baseWritten
        while (true) {
            job?.ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            out.write(buffer, 0, read)
            written += read

            val progress = if (totalBytes > 0L) (written.toFloat() / totalBytes).coerceIn(0f, 0.99f) else 0f
            emitter.emit(
                stage = stage,
                progress = progress,
                currentItem = itemName,
                writtenBytes = written,
                totalBytes = totalBytes,
                force = false
            )
        }
        return written
    }

    private fun extractObbsIfPossible(
        pkg: InspectedPackage,
        buffer: ByteArray,
        emitter: ProgressEmitter,
        job: Job?
    ): String? {
        return try {
            val extRoot = Environment.getExternalStorageDirectory()
            val uri = Uri.parse(pkg.uriString)
            val stagedTmp = File(context.cacheDir, "staging/bundle_tmp.zip")

            val extractFromReader: (FastZipReader) -> Unit = { reader ->
                val entryMap = pkg.cachedZipEntries.ifEmpty { reader.listEntries().associateBy { it.name } }
                val totalObbBytes = pkg.obbFiles.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                var writtenObbBytes = 0L

                for (obb in pkg.obbFiles) {
                    job?.ensureActive()
                    val entry = entryMap[obb.entryPath] ?: continue
                    val dest = File(extRoot, obb.installPath)
                    dest.parentFile?.mkdirs()
                    emitter.emit(
                        stage = STAGE_OBB_COPY,
                        progress = if (totalObbBytes > 0L) (writtenObbBytes.toFloat() / totalObbBytes).coerceIn(0f, 0.99f) else 0.05f,
                        currentItem = dest.name,
                        writtenBytes = writtenObbBytes,
                        totalBytes = totalObbBytes,
                        force = true
                    )
                    reader.openEntryStream(entry).use { input ->
                        FileOutputStream(dest).use { out ->
                            writtenObbBytes = copyWithProgress(
                                input = input,
                                out = out,
                                buffer = buffer,
                                stage = STAGE_OBB_COPY,
                                itemName = dest.name,
                                baseWritten = writtenObbBytes,
                                totalBytes = totalObbBytes,
                                emitter = emitter,
                                job = job
                            )
                        }
                    }
                }
            }

            val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
            if (pfd != null) {
                pfd.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).use { fis ->
                        extractFromReader(FastZipReader(fis.channel))
                    }
                }
            } else if (stagedTmp.exists()) {
                FileInputStream(stagedTmp).use { fis ->
                    extractFromReader(FastZipReader(fis.channel))
                }
            }
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            "Application installée, mais les fichiers OBB n'ont pas pu être copiés (accès Android/obb restreint)."
        }
    }

    private class ProgressEmitter(
        private val onProgress: (InstallProgress) -> Unit
    ) {
        private var lastEmitNanos: Long = 0L
        private var lastEmitBytes: Long = 0L
        private var lastStage: String? = null

        fun emit(
            stage: String,
            progress: Float,
            currentItem: String,
            writtenBytes: Long,
            totalBytes: Long,
            force: Boolean
        ) {
            val now = System.nanoTime()
            val stageChanged = stage != lastStage
            val elapsedNs = now - lastEmitNanos
            if (!force && !stageChanged && lastEmitNanos != 0L && elapsedNs < PROGRESS_THROTTLE_NS) {
                return
            }

            val speed = if (!stageChanged && lastEmitNanos != 0L && elapsedNs > 0L && writtenBytes >= lastEmitBytes) {
                ((writtenBytes - lastEmitBytes) * 1_000_000_000L) / elapsedNs
            } else {
                0L
            }

            lastEmitNanos = now
            lastEmitBytes = writtenBytes
            lastStage = stage

            onProgress(
                InstallProgress(
                    stage = stage,
                    progress = progress,
                    currentItem = currentItem,
                    writtenBytes = writtenBytes,
                    totalBytes = totalBytes,
                    speedBytesPerSec = speed
                )
            )
        }
    }

    companion object {
        private const val STREAM_BUFFER_SIZE = 262144
        private const val PROGRESS_THROTTLE_NS = 75_000_000L
        private const val STAGE_EXTRACT_AND_WRITE = "Extraction et écriture des modules…"
        private const val STAGE_OBB_COPY = "Copie des données OBB…"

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
