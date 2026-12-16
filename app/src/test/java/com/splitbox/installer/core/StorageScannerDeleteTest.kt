package com.splitbox.installer.core

import com.splitbox.installer.model.BundleFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class StorageScannerDeleteTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun `deleteLocalFile deletes regular file and reports freed bytes`() {
        val apk = tmpDir.newFile("sample.apk")
        val payload = ByteArray(4096) { 0x2A }
        apk.writeBytes(payload)

        val result = StorageScanner.deleteLocalFile(apk)

        assertTrue(result.deleted)
        assertEquals(4096L, result.freedBytes)
        assertEquals("sample.apk", result.name)
        assertEquals(apk.absolutePath, result.path)
        assertNull(result.error)
        assertFalse(apk.exists())
    }

    @Test
    fun `deleteLocalFile refuses to delete directory`() {
        val dir = tmpDir.newFolder("nested_dir")
        val inside = File(dir, "keep.apk").apply { writeBytes(ByteArray(32)) }

        val result = StorageScanner.deleteLocalFile(dir)

        assertFalse(result.deleted)
        assertEquals(0L, result.freedBytes)
        assertNotNull(result.error)
        assertTrue(dir.exists())
        assertTrue(inside.exists())
    }

    @Test
    fun `deleteLocalFile handles missing file gracefully`() {
        val missing = File(tmpDir.root, "does_not_exist.xapk")

        val result = StorageScanner.deleteLocalFile(missing)

        assertFalse(result.deleted)
        assertEquals(0L, result.freedBytes)
        assertEquals("does_not_exist.xapk", result.name)
        assertNotNull(result.error)
    }

    @Test
    fun `matchScanFormat matches target bundle extensions case-insensitively and excludes zip`() {
        assertEquals(BundleFormat.APK, StorageScanner.matchScanFormat("app.apk"))
        assertEquals(BundleFormat.APK, StorageScanner.matchScanFormat("APP.APK"))
        assertEquals(BundleFormat.APKS, StorageScanner.matchScanFormat("bundle.ApKs"))
        assertEquals(BundleFormat.XAPK, StorageScanner.matchScanFormat("game.v1.XAPK"))
        assertEquals(BundleFormat.APKM, StorageScanner.matchScanFormat("app.apkm"))
        assertEquals(BundleFormat.APKB, StorageScanner.matchScanFormat("backup.APKB"))

        assertNull(StorageScanner.matchScanFormat("archive.zip"))
        assertNull(StorageScanner.matchScanFormat("archive.ZIP"))
        assertNull(StorageScanner.matchScanFormat("readme.txt"))
        assertNull(StorageScanner.matchScanFormat("noextension"))
        assertNull(StorageScanner.matchScanFormat("trailingdot."))
        assertNull(StorageScanner.matchScanFormat(""))
    }

    @Test
    fun `walkDirectoriesForFiles skips duplicate priority dirs hidden entries media dirs and symlink loops`() {
        val root = tmpDir.newFolder("storage")
        val download = File(root, "Download").apply { mkdirs() }
        val deepDownload = File(download, "a/b/c").apply { mkdirs() }
        val dcim = File(root, "DCIM").apply { mkdirs() }
        val hiddenDir = File(root, ".hidden").apply { mkdirs() }
        val customDir = File(root, "Apps").apply { mkdirs() }

        val dlApk = File(download, "app1.apk").apply { writeBytes(ByteArray(16)) }
        val deepXapk = File(deepDownload, "deep.xapk").apply { writeBytes(ByteArray(16)) }
        File(download, "archive.zip").apply { writeBytes(ByteArray(16)) }
        File(download, ".secret.apk").apply { writeBytes(ByteArray(16)) }
        File(dcim, "ignored.apk").apply { writeBytes(ByteArray(16)) }
        File(hiddenDir, "ignored2.apk").apply { writeBytes(ByteArray(16)) }
        val customApkm = File(customDir, "custom.apkm").apply { writeBytes(ByteArray(16)) }
        val rootApks = File(root, "root.apks").apply { writeBytes(ByteArray(16)) }

        // Create a symlink loop back to root inside Download
        runCatching {
            Files.createSymbolicLink(File(download, "loop_to_root").toPath(), root.toPath())
        }

        val found = StorageScanner.walkDirectoriesForFiles(
            priorityDirs = listOf(download),
            root = root
        )

        val paths = found.map { it.first.canonicalPath }
        assertEquals(paths.size, paths.toSet().size)
        assertEquals(
            setOf(
                dlApk.canonicalPath,
                deepXapk.canonicalPath,
                customApkm.canonicalPath,
                rootApks.canonicalPath
            ),
            paths.toSet()
        )
    }

    @Test
    fun `computeInSampleSize downsamples oversized icons to power of two`() {
        assertEquals(1, BundleInspector.computeInSampleSize(128, 128, 192))
        assertEquals(1, BundleInspector.computeInSampleSize(192, 192, 192))
        assertEquals(2, BundleInspector.computeInSampleSize(384, 384, 192))
        assertEquals(2, BundleInspector.computeInSampleSize(512, 512, 192))
        assertEquals(4, BundleInspector.computeInSampleSize(1024, 1024, 192))
        assertEquals(1, BundleInspector.computeInSampleSize(0, 0, 192))
    }
}
