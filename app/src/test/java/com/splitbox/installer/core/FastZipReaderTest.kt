package com.splitbox.installer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FastZipReaderTest {

    @Test
    fun `reads stored and deflated entries accurately`() {
        val tempZip = File.createTempFile("splitbox_test_", ".zip")
        tempZip.deleteOnExit()

        val storedData = "base-apk-binary-content-1234567890".toByteArray(StandardCharsets.UTF_8)
        val deflatedData = ("split-config-arm64-v8a-".repeat(200)).toByteArray(StandardCharsets.UTF_8)

        ZipOutputStream(FileOutputStream(tempZip)).use { zos ->
            val storedEntry = ZipEntry("base.apk").apply {
                method = ZipEntry.STORED
                size = storedData.size.toLong()
                compressedSize = storedData.size.toLong()
                crc = CRC32().apply { update(storedData) }.value
            }
            zos.putNextEntry(storedEntry)
            zos.write(storedData)
            zos.closeEntry()

            val deflatedEntry = ZipEntry("splits/base-arm64_v8a.apk").apply {
                method = ZipEntry.DEFLATED
            }
            zos.putNextEntry(deflatedEntry)
            zos.write(deflatedData)
            zos.closeEntry()
        }

        RandomAccessFile(tempZip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)
            val entries = reader.listEntries()
            assertEquals(2, entries.size)

            val base = entries.first { it.name == "base.apk" }
            val split = entries.first { it.name == "splits/base-arm64_v8a.apk" }

            assertArrayEquals(storedData, reader.readEntryBytes(base))

            val out = ByteArrayOutputStream()
            reader.openEntryStream(split).use { it.copyTo(out) }
            assertArrayEquals(deflatedData, out.toByteArray())
        }
    }
}
