package com.splitbox.installer.core

import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.DeviceProfile
import com.splitbox.installer.model.InstalledAppInfo
import com.splitbox.installer.model.VersionComparison
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundleInspectorTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    private val device = DeviceProfile(
        supportedAbis = listOf("arm64_v8a", "armeabi_v7a"),
        densityDpi = 440,
        densityBucket = "xxhdpi",
        languages = listOf("fr", "en"),
        sdkInt = 36,
        androidRelease = "16",
        deviceModel = "TestDevice"
    )

    private fun createZip(name: String, entries: Map<String, ByteArray>): File {
        val file = tmpDir.newFile(name)
        ZipOutputStream(FileOutputStream(file)).use { zos ->
            for ((path, data) in entries) {
                zos.putNextEntry(ZipEntry(path))
                if (!path.endsWith("/")) {
                    zos.write(data)
                }
                zos.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `detects xapk format parses metadata selects splits and resolves valid obbs`() {
        val manifest = """
            {
              "name": "Demo XAPK",
              "package_name": "com.example.demo",
              "version_name": "3.0.0",
              "version_code": 300,
              "min_sdk_version": 26,
              "expansions": [
                { "file": "Android/obb/com.example.demo/main.300.obb", "install_path": "Android/obb/com.example.demo/main.300.obb" },
                { "file": "Android/obb/com.example.demo/missing.obb", "install_path": "Android/obb/com.example.demo/missing.obb" },
                { "file": "Android/obb/com.example.demo/main.300.obb", "install_path": "../../evil.obb" }
              ]
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val zip = createZip(
            "bundle.zip",
            mapOf(
                "manifest.json" to manifest,
                "com.example.demo.apk" to ByteArray(100),
                "config.arm64_v8a.apk" to ByteArray(50),
                "config.x86.apk" to ByteArray(50),
                "Android/obb/com.example.demo/main.300.obb" to ByteArray(256)
            )
        )

        RandomAccessFile(zip, "r").use { raf ->
            val core = BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.ZIP, device)
            assertEquals(BundleFormat.XAPK, core.format)
            assertNotNull(core.metadata)
            assertEquals("com.example.demo", core.metadata!!.packageName)
            assertEquals(1, core.obbFiles.size)
            assertEquals("Android/obb/com.example.demo/main.300.obb", core.obbFiles[0].installPath)
            assertEquals(256L, core.obbFiles[0].sizeBytes)

            val selected = core.selection.splits.filter { it.selected }.map { it.displayName }.toSet()
            assertEquals(setOf("com.example.demo.apk", "config.arm64_v8a.apk"), selected)
        }
    }

    @Test
    fun `detects apkm format from info json`() {
        val info = """
            {
              "app_name": "APKM App",
              "pname": "com.example.apkm",
              "release_version": "1.5",
              "versioncode": 15,
              "min_api": 28
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)

        val zip = createZip(
            "sample.zip",
            mapOf(
                "info.json" to info,
                "base.apk" to ByteArray(64),
                "split_config.arm64_v8a.apk" to ByteArray(32)
            )
        )

        RandomAccessFile(zip, "r").use { raf ->
            val core = BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.ZIP, device)
            assertEquals(BundleFormat.APKM, core.format)
            assertEquals("com.example.apkm", core.metadata?.packageName)
            assertEquals(15L, core.metadata?.versionCode)
        }
    }

    @Test
    fun `detects apks format from sai v2 and v1 metadata with v2 precedence`() {
        val saiV1 = """{"package":"org.example.v1","label":"V1","version_code":1}""".toByteArray()
        val saiV2 = """{"package":"org.example.v2","label":"V2","version_code":2}""".toByteArray()

        val zipBoth = createZip(
            "both_sai.zip",
            mapOf(
                "meta.sai_v1.json" to saiV1,
                "meta.sai_v2.json" to saiV2,
                "base.apk" to ByteArray(32)
            )
        )
        RandomAccessFile(zipBoth, "r").use { raf ->
            val core = BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.ZIP, device)
            assertEquals(BundleFormat.APKS, core.format)
            assertEquals("org.example.v2", core.metadata?.packageName)
        }

        val zipV1Only = createZip(
            "v1_only.zip",
            mapOf(
                "meta.sai_v1.json" to saiV1,
                "base.apk" to ByteArray(32)
            )
        )
        RandomAccessFile(zipV1Only, "r").use { raf ->
            val core = BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.ZIP, device)
            assertEquals(BundleFormat.APKS, core.format)
            assertEquals("org.example.v1", core.metadata?.packageName)
        }
    }

    @Test
    fun `tolerates malformed manifest json and preserves initial format when no manifest exists`() {
        val malformedZip = createZip(
            "bad_manifest.xapk",
            mapOf(
                "manifest.json" to "{corrupted".toByteArray(),
                "base.apk" to ByteArray(32)
            )
        )
        RandomAccessFile(malformedZip, "r").use { raf ->
            val core = BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.XAPK, device)
            assertEquals(BundleFormat.XAPK, core.format)
            assertNull(core.metadata)
            assertEquals(1, core.selection.splits.size)
        }

        val plainApks = createZip(
            "plain.apks",
            mapOf(
                "splits/base-master.apk" to ByteArray(32),
                "splits/base-arm64_v8a.apk" to ByteArray(16)
            )
        )
        RandomAccessFile(plainApks, "r").use { raf ->
            val core = BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.APKS, device)
            assertEquals(BundleFormat.APKS, core.format)
            assertNull(core.metadata)
            assertTrue(core.obbFiles.isEmpty())
            assertEquals(2, core.selection.splits.size)
        }
    }

    @Test
    fun `fails when archive contains no valid apk entries`() {
        val noApks = createZip(
            "no_apks.zip",
            mapOf(
                "readme.txt" to "hello".toByteArray(),
                "../escape.apk" to ByteArray(16)
            )
        )

        RandomAccessFile(noApks, "r").use { raf ->
            try {
                BundleInspector.inspectArchiveCore(FastZipReader(raf.channel), BundleFormat.ZIP, device)
                fail("Expected IllegalStateException when no valid APKs exist")
            } catch (_: IllegalStateException) {
                // expected
            }
        }
    }

    @Test
    fun `compares installed and candidate versions accurately`() {
        assertEquals(VersionComparison.NEW_INSTALL, BundleInspector.compareVersions(100L, null))
        assertEquals(VersionComparison.NEW_INSTALL, BundleInspector.compareVersions(null, null))

        val installed = InstalledAppInfo(versionName = "1.0", versionCode = 100L)
        assertEquals(VersionComparison.UPDATE, BundleInspector.compareVersions(null, installed))
        assertEquals(VersionComparison.UPDATE, BundleInspector.compareVersions(101L, installed))
        assertEquals(VersionComparison.SAME_VERSION, BundleInspector.compareVersions(100L, installed))
        assertEquals(VersionComparison.DOWNGRADE, BundleInspector.compareVersions(99L, installed))
    }
}
