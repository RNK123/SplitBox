package com.splitbox.installer.core

import com.splitbox.installer.model.BundleFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StorageScannerRenameTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun `splitFileName separates base name and extension`() {
        assertEquals("my_app" to ".apk", StorageScanner.splitFileName("my_app.apk"))
        assertEquals("game.v1.2" to ".xapk", StorageScanner.splitFileName("game.v1.2.xapk"))
        assertEquals("noextension" to "", StorageScanner.splitFileName("noextension"))
        assertEquals(".hidden" to "", StorageScanner.splitFileName(".hidden"))
    }

    @Test
    fun `buildTargetFileName preserves extension and avoids duplicate extension`() {
        assertEquals("new_name.apk", StorageScanner.buildTargetFileName("old.apk", "new_name"))
        assertEquals("new_name.apk", StorageScanner.buildTargetFileName("old.apk", "  new_name  "))
        assertEquals("new_name.apk", StorageScanner.buildTargetFileName("old.apk", "new_name.apk"))
        assertEquals("new_name.apk", StorageScanner.buildTargetFileName("old.apk", "new_name.APK"))
        assertEquals("new_name.XAPK", StorageScanner.buildTargetFileName("old.XAPK", "new_name.xapk"))
        assertEquals("", StorageScanner.buildTargetFileName("old.apk", "   "))
    }

    @Test
    fun `validateFileName rejects invalid names and accepts valid ones`() {
        assertNull(StorageScanner.validateFileName("App_v2.0 (arm64).apk", currentName = "old.apk"))

        assertNotNull(StorageScanner.validateFileName(""))
        assertNotNull(StorageScanner.validateFileName("   "))
        assertNotNull(StorageScanner.validateFileName(".apk"))
        assertNotNull(StorageScanner.validateFileName(".hidden.apk"))
        assertNotNull(StorageScanner.validateFileName(".."))
        assertNotNull(StorageScanner.validateFileName("bad/name.apk"))
        assertNotNull(StorageScanner.validateFileName("bad\\name.apk"))
        assertNotNull(StorageScanner.validateFileName("bad:name.apk"))
        assertNotNull(StorageScanner.validateFileName("bad*name?.apk"))
        assertNotNull(StorageScanner.validateFileName("bad\u0000name.apk"))
        assertNotNull(StorageScanner.validateFileName("same.apk", currentName = "same.apk"))

        val tooLong = "a".repeat(252) + ".apk" // 256 bytes
        assertNotNull(StorageScanner.validateFileName(tooLong))
    }

    @Test
    fun `renameLocalFile renames file and preserves contents`() {
        val original = tmpDir.newFile("old_app.xapk")
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        original.writeBytes(payload)

        val result = StorageScanner.renameLocalFile(original, "renamed_app.xapk")

        assertTrue(result.renamed)
        assertNull(result.error)
        assertEquals("renamed_app.xapk", result.newName)
        assertEquals(BundleFormat.XAPK, result.newFormat)
        assertFalse(original.exists())

        val renamed = File(result.newPath)
        assertTrue(renamed.exists())
        assertArrayEquals(payload, renamed.readBytes())
    }

    @Test
    fun `renameLocalFile handles case-only rename`() {
        val original = tmpDir.newFile("sample.apk")
        val payload = "apk-bytes".toByteArray()
        original.writeBytes(payload)

        val result = StorageScanner.renameLocalFile(original, "Sample.apk")

        assertTrue(result.renamed)
        assertNull(result.error)
        assertEquals("Sample.apk", result.newName)
        val renamed = File(result.newPath)
        assertTrue(renamed.exists())
        assertArrayEquals(payload, renamed.readBytes())
    }

    @Test
    fun `renameLocalFile refuses to overwrite an existing sibling file`() {
        val first = tmpDir.newFile("first.apk").apply { writeText("first") }
        val second = tmpDir.newFile("second.apk").apply { writeText("second") }

        val result = StorageScanner.renameLocalFile(first, "second.apk")

        assertFalse(result.renamed)
        assertNotNull(result.error)
        assertTrue(first.exists())
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
    }

    @Test
    fun `renameLocalFile refuses directory and missing file`() {
        val dir = tmpDir.newFolder("some_dir")
        val dirResult = StorageScanner.renameLocalFile(dir, "other_dir")
        assertFalse(dirResult.renamed)
        assertNotNull(dirResult.error)
        assertTrue(dir.exists())

        val missing = File(tmpDir.root, "missing.apkm")
        val missingResult = StorageScanner.renameLocalFile(missing, "new.apkm")
        assertFalse(missingResult.renamed)
        assertNotNull(missingResult.error)
    }
}
