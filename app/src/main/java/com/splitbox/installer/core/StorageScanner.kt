package com.splitbox.installer.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import androidx.core.content.ContextCompat
import com.splitbox.installer.model.BatchDeleteResult
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DiscoveredFile
import com.splitbox.installer.model.FileDeleteResult
import com.splitbox.installer.model.FileRenameResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.UUID

object StorageScanner {

    private val SKIP_ROOT_DIRS = setOf(
        "Android", "DCIM", "Pictures", "Movies", "Music", "Podcasts",
        "Ringtones", "Alarms", "Notifications", "Recordings", "Audiobooks"
    )

    private const val MAX_FILENAME_BYTES = 255
    private val FORBIDDEN_NAME_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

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

    suspend fun renameFile(
        context: Context,
        file: DiscoveredFile,
        newNameInput: String
    ): FileRenameResult = withContext(Dispatchers.IO) {
        val targetName = buildTargetFileName(file.name, newNameInput)
        if (file.path.isNotBlank() && !file.uriString.startsWith("content://", ignoreCase = true)) {
            val local = renameLocalFile(File(file.path), targetName)
            if (local.renamed) {
                val newFile = File(local.newPath)
                runCatching {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(local.oldPath, local.newPath),
                        null,
                        null
                    )
                }
                local.copy(newUriString = Uri.fromFile(newFile).toString())
            } else {
                local
            }
        } else {
            renameContentUriInternal(context, file, targetName)
        }
    }

    fun splitFileName(fileName: String): Pair<String, String> {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0 && dot < fileName.length - 1) {
            fileName.substring(0, dot) to fileName.substring(dot)
        } else {
            fileName to ""
        }
    }

    fun buildTargetFileName(currentName: String, rawBaseInput: String): String {
        val trimmed = rawBaseInput.trim()
        val (_, extension) = splitFileName(currentName)
        if (extension.isEmpty()) return trimmed
        if (trimmed.isEmpty()) return ""
        return if (trimmed.endsWith(extension, ignoreCase = true) && trimmed.length > extension.length) {
            trimmed.substring(0, trimmed.length - extension.length) + extension
        } else {
            trimmed + extension
        }
    }

    fun validateFileName(newName: String, currentName: String? = null): String? {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            return "Le nom du fichier ne peut pas être vide."
        }
        val (base, _) = splitFileName(trimmed)
        if (base.isBlank()) {
            return "Le nom du fichier ne peut pas être vide."
        }
        if (trimmed.startsWith(".")) {
            return "Le nom ne peut pas commencer par un point."
        }
        if (trimmed == "." || trimmed == "..") {
            return "Nom de fichier invalide."
        }
        for (ch in trimmed) {
            if (ch.code < 32 || ch in FORBIDDEN_NAME_CHARS) {
                return "Le nom contient des caractères non autorisés."
            }
        }
        if (trimmed.toByteArray(Charsets.UTF_8).size > MAX_FILENAME_BYTES) {
            return "Le nom du fichier est trop long."
        }
        if (currentName != null && trimmed == currentName) {
            return "Le nouveau nom est identique à l'actuel."
        }
        return null
    }

    internal fun renameLocalFile(file: File, newName: String): FileRenameResult {
        val oldPath = file.absolutePath
        val trimmedName = newName.trim()
        val validationError = validateFileName(trimmedName, currentName = file.name)
        if (validationError != null) {
            return FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = BundleFormat.fromFileName(file.name),
                renamed = false,
                error = validationError
            )
        }
        if (!file.exists()) {
            return FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = BundleFormat.fromFileName(file.name),
                renamed = false,
                error = "Le fichier n'existe plus."
            )
        }
        if (file.isDirectory) {
            return FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = null,
                renamed = false,
                error = "Impossible de renommer un dossier."
            )
        }
        if (!file.isFile) {
            return FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = null,
                renamed = false,
                error = "Cet élément n'est pas un fichier renommable."
            )
        }
        val parent = file.parentFile
            ?: return FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = BundleFormat.fromFileName(file.name),
                renamed = false,
                error = "Dossier parent introuvable."
            )

        val target = File(parent, trimmedName)
        val samePhysicalFile = if (target.exists()) {
            runCatching { Files.isSameFile(file.toPath(), target.toPath()) }.getOrDefault(false)
        } else {
            false
        }
        if (target.exists() && !samePhysicalFile) {
            return FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = BundleFormat.fromFileName(file.name),
                renamed = false,
                error = "Un fichier nommé « $trimmedName » existe déjà dans ce dossier."
            )
        }

        return try {
            val success = if (samePhysicalFile) {
                val temp = File(parent, ".splitbox_rename_${UUID.randomUUID()}.tmp")
                if (!file.renameTo(temp)) {
                    false
                } else if (temp.renameTo(target)) {
                    true
                } else {
                    temp.renameTo(file)
                    false
                }
            } else {
                file.renameTo(target)
            }

            if (success) {
                FileRenameResult(
                    oldPath = oldPath,
                    newPath = target.absolutePath,
                    newName = target.name,
                    newUriString = "",
                    newFormat = BundleFormat.fromFileName(target.name),
                    renamed = true,
                    error = null
                )
            } else {
                FileRenameResult(
                    oldPath = oldPath,
                    newPath = oldPath,
                    newName = file.name,
                    newUriString = "",
                    newFormat = BundleFormat.fromFileName(file.name),
                    renamed = false,
                    error = "Renommage refusé par le système (vérifiez l'accès au stockage)."
                )
            }
        } catch (_: SecurityException) {
            FileRenameResult(
                oldPath = oldPath,
                newPath = oldPath,
                newName = file.name,
                newUriString = "",
                newFormat = BundleFormat.fromFileName(file.name),
                renamed = false,
                error = "Permission refusée pour renommer ce fichier."
            )
        }
    }

    private fun renameContentUriInternal(
        context: Context,
        file: DiscoveredFile,
        newName: String
    ): FileRenameResult {
        val validationError = validateFileName(newName, currentName = file.name)
        if (validationError != null) {
            return FileRenameResult(
                oldPath = file.path,
                newPath = file.path,
                newName = file.name,
                newUriString = file.uriString,
                newFormat = file.format,
                renamed = false,
                error = validationError
            )
        }
        val uri = runCatching { Uri.parse(file.uriString) }.getOrNull()
            ?: return FileRenameResult(
                oldPath = file.path,
                newPath = file.path,
                newName = file.name,
                newUriString = file.uriString,
                newFormat = file.format,
                renamed = false,
                error = "URI de fichier invalide."
            )
        return try {
            val renamedUri = DocumentsContract.renameDocument(context.contentResolver, uri, newName)
            if (renamedUri != null) {
                FileRenameResult(
                    oldPath = file.path,
                    newPath = renamedUri.path ?: file.path,
                    newName = newName,
                    newUriString = renamedUri.toString(),
                    newFormat = BundleFormat.fromFileName(newName),
                    renamed = true,
                    error = null
                )
            } else {
                FileRenameResult(
                    oldPath = file.path,
                    newPath = file.path,
                    newName = file.name,
                    newUriString = file.uriString,
                    newFormat = file.format,
                    renamed = false,
                    error = "Impossible de renommer ce fichier via le fournisseur de contenu."
                )
            }
        } catch (_: SecurityException) {
            FileRenameResult(
                oldPath = file.path,
                newPath = file.path,
                newName = file.name,
                newUriString = file.uriString,
                newFormat = file.format,
                renamed = false,
                error = "Permission refusée pour renommer ce fichier."
            )
        } catch (_: UnsupportedOperationException) {
            FileRenameResult(
                oldPath = file.path,
                newPath = file.path,
                newName = file.name,
                newUriString = file.uriString,
                newFormat = file.format,
                renamed = false,
                error = "Le renommage n'est pas pris en charge pour cette source."
            )
        } catch (e: Exception) {
            FileRenameResult(
                oldPath = file.path,
                newPath = file.path,
                newName = file.name,
                newUriString = file.uriString,
                newFormat = file.format,
                renamed = false,
                error = "Impossible de renommer le fichier : ${e.message ?: "erreur inconnue"}."
            )
        }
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
