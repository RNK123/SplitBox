package com.splitbox.installer.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DiscoveredFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

object StorageScanner {

    private val TARGET_EXTENSIONS = setOf("apk", "apks", "xapk", "apkm", "apkb")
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

        val seenPaths = HashSet<String>()
        val results = ArrayList<DiscoveredFile>()

        priorityDirs.filter { it.exists() && it.isDirectory }.forEach { dir ->
            walkLimited(dir, maxDepth = 3, seenPaths = seenPaths, out = results)
        }

        // Compléter avec la racine (profondeur 2) sans entrer dans les dossiers médias lourds
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in SKIP_ROOT_DIRS && !child.name.startsWith(".")) {
                walkLimited(child, maxDepth = 2, seenPaths = seenPaths, out = results)
            } else if (child.isFile) {
                collectFile(child, seenPaths, results)
            }
        }

        results.sortedByDescending { it.lastModified }
    }

    private fun walkLimited(
        dir: File,
        maxDepth: Int,
        seenPaths: HashSet<String>,
        out: MutableList<DiscoveredFile>
    ) {
        if (maxDepth < 0 || !dir.canRead()) return
        val children = dir.listFiles() ?: return
        for (child in children) {
            if (child.name.startsWith(".")) continue
            if (child.isDirectory) {
                if (maxDepth > 0) {
                    walkLimited(child, maxDepth - 1, seenPaths, out)
                }
            } else if (child.isFile) {
                collectFile(child, seenPaths, out)
            }
        }
    }

    private fun collectFile(
        file: File,
        seenPaths: HashSet<String>,
        out: MutableList<DiscoveredFile>
    ) {
        val ext = file.extension.lowercase()
        if (ext !in TARGET_EXTENSIONS) return
        val format = BundleFormat.fromFileName(file.name) ?: return
        val abs = file.absolutePath
        if (!seenPaths.add(abs)) return

        out.add(
            DiscoveredFile(
                path = abs,
                uriString = Uri.fromFile(file).toString(),
                name = file.name,
                sizeBytes = file.length(),
                lastModified = file.lastModified(),
                format = format,
                parentFolder = file.parentFile?.name ?: "Stockage"
            )
        )
    }
}
