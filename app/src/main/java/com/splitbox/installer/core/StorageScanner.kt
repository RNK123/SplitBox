package com.splitbox.installer.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.splitbox.installer.model.BatchDeleteResult
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DiscoveredFile
import com.splitbox.installer.model.FileDeleteResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

object StorageScanner {

    private val SKIP_ROOT_DIRS = setOf(
        "Android", "DCIM", "Pictures", "Movies", "Music", "Podcasts",
        "Ringtones", "Alarms", "Notifications", "Recordings", "Audiobooks"
    )

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    suspend fun scan(context: Context): List<DiscoveredFile> = withContext(Dispatchers.IO) {
        if (!hasStoragePermission(context)) return@withContext emptyList()

        val root = Environment.getExternalStorageDirectory()
        if (!root.exists() || !root.canRead()) return@withContext emptyList()

        val priorityDirs = listOf(
            File(root, "Download"),
            File(root, "Downloads"),
            File(root, "Documents"),
            File(root, "Telegram"),
            File(root, "WhatsApp/Media/WhatsApp Documents"),
            File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Documents")
        )

        val matched = walkDirectoriesForFiles(priorityDirs = priorityDirs, root = root)
        currentCoroutineContext().ensureActive()

        val results = ArrayList<DiscoveredFile>(matched.size)
        for ((file, format) in matched) {
            results.add(
                DiscoveredFile(
                    path = file.absolutePath,
                    uriString = Uri.fromFile(file).toString(),
                    name = file.name,
                    sizeBytes = file.length(),
                    lastModified = file.lastModified(),
                    format = format,
                    parentFolder = file.parentFile?.name ?: "Stockage"
                )
            )
        }
        results.sortByDescending { it.lastModified }
        results
    }

    suspend fun deleteFile(context: Context, file: DiscoveredFile): FileDeleteResult =
        withContext(Dispatchers.IO) {
            deleteFileInternal(context, file)
        }

    suspend fun deleteFiles(
        context: Context,
        files: Collection<DiscoveredFile>
    ): BatchDeleteResult = withContext(Dispatchers.IO) {
        if (files.isEmpty()) {
            return@withContext BatchDeleteResult(
                deletedPaths = emptySet(),
                deletedCount = 0,
                failedCount = 0,
                freedBytes = 0L,
                firstError = null
            )
        }

        val deletedPaths = LinkedHashSet<String>(files.size)
        var deletedCount = 0
        var failedCount = 0
        var freedBytes = 0L
        var firstError: String? = null

        for (file in files) {
            currentCoroutineContext().ensureActive()
            val res = deleteFileInternal(context, file)
            if (res.deleted) {
                deletedPaths.add(file.path.ifBlank { res.path })
                deletedCount++
                freedBytes += res.freedBytes
            } else {
                failedCount++
                if (firstError == null && res.error != null) {
                    firstError = res.error
                }
            }
        }

        BatchDeleteResult(
            deletedPaths = deletedPaths,
            deletedCount = deletedCount,
            failedCount = failedCount,
            freedBytes = freedBytes,
            firstError = firstError
        )
    }

    suspend fun deleteUri(
        context: Context,
        uriString: String,
        displayName: String,
        expectedSizeBytes: Long = 0L
    ): FileDeleteResult = withContext(Dispatchers.IO) {
        deleteUriInternal(context, uriString, displayName, expectedSizeBytes)
    }

    internal fun matchScanFormat(fileName: String): BundleFormat? {
        val format = BundleFormat.fromFileName(fileName) ?: return null
        return if (format == BundleFormat.ZIP) null else format
    }

    internal fun walkDirectoriesForFiles(
        priorityDirs: List<File>,
        root: File,
        skipRootDirs: Set<String> = SKIP_ROOT_DIRS
    ): List<Pair<File, BundleFormat>> {
        val visitedDirs = HashSet<String>(64)
        visitedDirs.add(runCatching { root.canonicalPath }.getOrElse { root.absolutePath })
        val seenPaths = HashSet<String>(64)
        val results = ArrayList<Pair<File, BundleFormat>>()

        for (dir in priorityDirs) {
            if (dir.exists() && dir.isDirectory) {
                walkLimited(
                    dir = dir,
                    maxDepth = 3,
                    visitedDirs = visitedDirs,
                    seenPaths = seenPaths,
                    out = results
                )
            }
        }

        // Compléter avec la racine (profondeur 2) sans re-parcourir les dossiers déjà visités ni les dossiers médias lourds
        val rootChildren = root.listFiles() ?: return results
        for (child in rootChildren) {
            val name = child.name
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                if (name !in skipRootDirs) {
                    walkLimited(
                        dir = child,
                        maxDepth = 2,
                        visitedDirs = visitedDirs,
                        seenPaths = seenPaths,
                        out = results
                    )
                }
            } else if (child.isFile) {
                collectFile(child, seenPaths, results)
            }
        }
        return results
    }

    internal fun deleteLocalFile(file: File): FileDeleteResult {
        val absPath = file.absolutePath
        val name = file.name
        if (!file.exists()) {
            return FileDeleteResult(
                path = absPath,
                name = name,
                deleted = false,
                freedBytes = 0L,
                error = "Le fichier n'existe plus."
            )
        }
        if (file.isDirectory) {
            return FileDeleteResult(
                path = absPath,
                name = name,
                deleted = false,
                freedBytes = 0L,
                error = "Impossible de supprimer un dossier."
            )
        }
        if (!file.isFile) {
            return FileDeleteResult(
                path = absPath,
                name = name,
                deleted = false,
                freedBytes = 0L,
                error = "Cet élément n'est pas un fichier supprimable."
            )
        }

        val size = file.length().coerceAtLeast(0L)
        return try {
            if (file.delete()) {
                FileDeleteResult(
                    path = absPath,
                    name = name,
                    deleted = true,
                    freedBytes = size,
                    error = null
                )
            } else {
                FileDeleteResult(
                    path = absPath,
                    name = name,
                    deleted = false,
                    freedBytes = 0L,
                    error = "Suppression refusée par le système (vérifiez l'accès au stockage)."
                )
            }
        } catch (_: SecurityException) {
            FileDeleteResult(
                path = absPath,
                name = name,
                deleted = false,
                freedBytes = 0L,
                error = "Permission refusée pour supprimer ce fichier."
            )
        }
    }

    private fun deleteFileInternal(context: Context, file: DiscoveredFile): FileDeleteResult {
        if (file.path.isNotBlank() && !file.uriString.startsWith("content://", ignoreCase = true)) {
            val local = deleteLocalFile(File(file.path))
            return if (local.name.isBlank()) local.copy(name = file.name) else local
        }
        return deleteUriInternal(context, file.uriString, file.name, file.sizeBytes)
    }

    private fun deleteUriInternal(
        context: Context,
        uriString: String,
        displayName: String,
        expectedSizeBytes: Long
    ): FileDeleteResult {
        val trimmed = uriString.trim()
        if (trimmed.isEmpty()) {
            return FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "Chemin du fichier invalide."
            )
        }

        // Chemin brut local (/storage/...)
        if (trimmed.startsWith("/")) {
            val res = deleteLocalFile(File(trimmed))
            return if (displayName.isNotBlank() && res.name.isBlank()) res.copy(name = displayName) else res
        }

        val uri = runCatching { Uri.parse(trimmed) }.getOrNull()
            ?: return FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "URI de fichier invalide."
            )

        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme == "file") {
            val path = uri.path
            if (path.isNullOrBlank()) {
                return FileDeleteResult(
                    path = uriString,
                    name = displayName,
                    deleted = false,
                    freedBytes = 0L,
                    error = "Chemin du fichier introuvable."
                )
            }
            val res = deleteLocalFile(File(path))
            return if (displayName.isNotBlank() && res.name.isBlank()) res.copy(name = displayName) else res
        }

        if (scheme != "content") {
            return FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "Source de fichier non prise en charge pour la suppression."
            )
        }

        return try {
            val resolver = context.contentResolver
            var deleted = false
            if (DocumentsContract.isDocumentUri(context, uri)) {
                deleted = DocumentsContract.deleteDocument(resolver, uri)
            }
            if (!deleted) {
                deleted = resolver.delete(uri, null, null) > 0
            }
            if (deleted) {
                FileDeleteResult(
                    path = uriString,
                    name = displayName,
                    deleted = true,
                    freedBytes = expectedSizeBytes.coerceAtLeast(0L),
                    error = null
                )
            } else {
                FileDeleteResult(
                    path = uriString,
                    name = displayName,
                    deleted = false,
                    freedBytes = 0L,
                    error = "Impossible de supprimer ce fichier via le fournisseur de contenu."
                )
            }
        } catch (_: SecurityException) {
            FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "Permission refusée pour supprimer ce fichier."
            )
        } catch (_: UnsupportedOperationException) {
            FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "La suppression n'est pas prise en charge pour cette source."
            )
        } catch (_: IllegalArgumentException) {
            FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "La suppression n'est pas prise en charge pour cette source."
            )
        } catch (e: Exception) {
            FileDeleteResult(
                path = uriString,
                name = displayName,
                deleted = false,
                freedBytes = 0L,
                error = "Impossible de supprimer le fichier : ${e.message ?: "erreur inconnue"}."
            )
        }
    }

    private fun walkLimited(
        dir: File,
        maxDepth: Int,
        visitedDirs: HashSet<String>,
        seenPaths: HashSet<String>,
        out: MutableList<Pair<File, BundleFormat>>
    ) {
        if (maxDepth < 0 || !dir.canRead()) return
        val dirKey = runCatching { dir.canonicalPath }.getOrElse { dir.absolutePath }
        if (!visitedDirs.add(dirKey)) return

        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.name.startsWith(".")) continue
            if (child.isDirectory) {
                if (maxDepth > 0) {
                    walkLimited(child, maxDepth - 1, visitedDirs, seenPaths, out)
                }
            } else if (child.isFile) {
                collectFile(child, seenPaths, out)
            }
        }
    }

    private fun collectFile(
        file: File,
        seenPaths: HashSet<String>,
        out: MutableList<Pair<File, BundleFormat>>
    ) {
        val format = matchScanFormat(file.name) ?: return
        val key = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        if (!seenPaths.add(key)) return
        out.add(file to format)
    }
}
