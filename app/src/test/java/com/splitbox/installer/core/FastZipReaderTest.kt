package com.splitbox.installer.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FastZipReaderTest {

    @get:Rule
    val tmpDir = TemporaryFolder()

    @Test
    fun `reads stored and deflated entries accurately`() {
        val tempZip = tmpDir.newFile("stored_deflated.zip")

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

    @Test
    fun `reads empty zip archive cleanly`() {
        val emptyZip = tmpDir.newFile("empty.zip")
        // Minimal valid 22-byte EOCD with 0 entries
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50)
            putShort(0) // disk number
            putShort(0) // cd start disk
            putShort(0) // entries on disk
            putShort(0) // total entries
            putInt(0)   // cd size
            putInt(0)   // cd offset
            putShort(0) // comment length
        }.array()
        emptyZip.writeBytes(eocd)

        RandomAccessFile(emptyZip, "r").use { raf ->
            val entries = FastZipReader(raf.channel).listEntries()
            assertTrue(entries.isEmpty())
        }
    }

    @Test
    fun `reads zip with comment directories and utf8 entry names`() {
        val zip = tmpDir.newFile("comment_utf8.zip")
        val payload = "bonjour-éàü".toByteArray(StandardCharsets.UTF_8)

        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            zos.setComment("SplitBox test archive comment with extra padding!")
            zos.putNextEntry(ZipEntry("splits/"))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("splits/données-fr.apk"))
            zos.write(payload)
            zos.closeEntry()
        }

        RandomAccessFile(zip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)
            val entries = reader.listEntries()
            assertEquals(2, entries.size)
            assertTrue(entries[0].isDirectory)
            assertEquals("splits/", entries[0].name)
            assertFalse(entries[1].isDirectory)
            assertEquals("splits/données-fr.apk", entries[1].name)
            assertArrayEquals(payload, reader.readEntryBytes(entries[1]))
        }
    }

    @Test
    fun `reads synthetic zip64 archive with zip64 eocd and extra field`() {
        val zip = tmpDir.newFile("zip64.zip")
        val payload = "zip64-payload-content".toByteArray(StandardCharsets.UTF_8)
        val entryName = "base.apk".toByteArray(StandardCharsets.UTF_8)
        val crc = CRC32().apply { update(payload) }.value.toInt()

        val out = ByteArrayOutputStream()
        fun writeLE(buf: ByteBuffer) = out.write(buf.array())

        // Local file header at offset 0
        val lfhOffset = 0L
        val lfh = ByteBuffer.allocate(30 + entryName.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x04034b50)
            putShort(45) // version needed (4.5 for ZIP64)
            putShort(0)
            putShort(0)  // STORED
            putShort(0)
            putShort(0)
            putInt(crc)
            putInt(payload.size)
            putInt(payload.size)
            putShort(entryName.size.toShort())
            putShort(0)
            put(entryName)
        }
        writeLE(lfh)
        out.write(payload)

        // Central directory with 0xFFFFFFFF sentinels and ZIP64 extra field (headerId 0x0001)
        val cdOffset = out.size().toLong()
        val extra = ByteBuffer.allocate(4 + 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001)
            putShort(24)
            putLong(payload.size.toLong()) // uncompressed
            putLong(payload.size.toLong()) // compressed
            putLong(lfhOffset)             // local header offset
        }.array()

        val cdh = ByteBuffer.allocate(46 + entryName.size + extra.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x02014b50)
            putShort(45)
            putShort(45)
            putShort(0)
            putShort(0) // STORED
            putShort(0)
            putShort(0)
            putInt(crc)
            putInt(-1) // 0xFFFFFFFF -> ZIP64
            putInt(-1) // 0xFFFFFFFF -> ZIP64
            putShort(entryName.size.toShort())
            putShort(extra.size.toShort())
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0)
            putInt(-1) // 0xFFFFFFFF -> ZIP64
            put(entryName)
            put(extra)
        }
        writeLE(cdh)
        val cdSize = out.size().toLong() - cdOffset

        // ZIP64 EOCD record (56 bytes)
        val z64EocdOffset = out.size().toLong()
        val z64Eocd = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06064b50)
            putLong(44L) // remaining size
            putShort(45)
            putShort(45)
            putInt(0)
            putInt(0)
            putLong(1L) // entries on disk
            putLong(1L) // total entries
            putLong(cdSize)
            putLong(cdOffset)
        }
        writeLE(z64Eocd)

        // ZIP64 EOCD Locator (20 bytes)
        val z64Locator = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x07064b50)
            putInt(0)
            putLong(z64EocdOffset)
            putInt(1)
        }
        writeLE(z64Locator)

        // Standard EOCD (22 bytes) with 0xFFFF / 0xFFFFFFFF sentinels
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(-1)
            putShort(-1)
            putInt(-1)
            putInt(-1)
            putShort(0)
        }
        writeLE(eocd)

        zip.writeBytes(out.toByteArray())

        RandomAccessFile(zip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)
            val entries = reader.listEntries()
            assertEquals(1, entries.size)
            assertEquals("base.apk", entries[0].name)
            assertEquals(payload.size.toLong(), entries[0].compressedSize)
            assertEquals(payload.size.toLong(), entries[0].uncompressedSize)
            assertEquals(0L, entries[0].localHeaderOffset)
            assertArrayEquals(payload, reader.readEntryBytes(entries[0]))
        }
    }

    @Test
    fun `rejects file smaller than minimum eocd size`() {
        val tiny = tmpDir.newFile("tiny.zip")
        tiny.writeBytes(ByteArray(10))

        RandomAccessFile(tiny, "r").use { raf ->
            assertThrowsIO { FastZipReader(raf.channel).listEntries() }
        }
    }

    @Test
    fun `rejects non-zip file without eocd signature`() {
        val garbage = tmpDir.newFile("garbage.zip")
        garbage.writeBytes(ByteArray(128) { 0x42 })

        RandomAccessFile(garbage, "r").use { raf ->
            assertThrowsIO { FastZipReader(raf.channel).listEntries() }
        }
    }

    @Test
    fun `rejects corrupt central directory bounds and overflow`() {
        val corrupt = tmpDir.newFile("corrupt_cd.zip")
        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(1)
            putShort(1)
            putInt(500) // cdSize > fileSize
            putInt(0)
            putShort(0)
        }.array()
        corrupt.writeBytes(eocd)

        RandomAccessFile(corrupt, "r").use { raf ->
            assertThrowsIO { FastZipReader(raf.channel).listEntries() }
        }
    }

    @Test
    fun `rejects zip64 locator pointing to negative or out-of-bounds offset`() {
        val badZ64 = tmpDir.newFile("bad_z64.zip")
        val buf = ByteBuffer.allocate(42).order(ByteOrder.LITTLE_ENDIAN).apply {
            // ZIP64 locator with negative offset
            putInt(0x07064b50)
            putInt(0)
            putLong(-100L)
            putInt(1)
            // EOCD
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0)
            putInt(0)
            putShort(0)
        }.array()
        badZ64.writeBytes(buf)

        RandomAccessFile(badZ64, "r").use { raf ->
            assertThrowsIO { FastZipReader(raf.channel).listEntries() }
        }
    }

    @Test
    fun `handles truncated zip64 extra field without out-of-bounds crash`() {
        val zip = tmpDir.newFile("truncated_extra.zip")
        val name = "base.apk".toByteArray(StandardCharsets.UTF_8)
        // Extra field declares headerId 0x0001 and dataSize=24, but only 4 bytes of data exist
        val extra = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0001)
            putShort(24) // bogus size larger than extraLen
            putInt(0)
        }.array()

        val cdh = ByteBuffer.allocate(46 + name.size + extra.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x02014b50)
            putShort(45)
            putShort(45)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0)
            putInt(-1) // sentinel triggers extra-field scan
            putInt(-1)
            putShort(name.size.toShort())
            putShort(extra.size.toShort())
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0)
            putInt(0)
            put(name)
            put(extra)
        }.array()

        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(1)
            putShort(1)
            putInt(cdh.size)
            putInt(0)
            putShort(0)
        }.array()

        zip.writeBytes(cdh + eocd)

        RandomAccessFile(zip, "r").use { raf ->
            val entries = FastZipReader(raf.channel).listEntries()
            assertEquals(1, entries.size)
            assertEquals("base.apk", entries[0].name)
        }
    }

    @Test
    fun `rejects invalid local header truncated payload and unsupported compression method`() {
        val zip = tmpDir.newFile("invalid_entry.zip")
        zip.writeBytes(ByteArray(64) { 0 })

        RandomAccessFile(zip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)

            // Bad local header signature
            val badSig = ZipEntryMeta("a.apk", 4, 4, 0, 0L, false)
            assertThrowsIO { reader.openEntryStream(badSig) }

            // Negative local header offset
            val negOff = ZipEntryMeta("a.apk", 4, 4, 0, -5L, false)
            assertThrowsIO { reader.openEntryStream(negOff) }

            // Out-of-bounds local header offset
            val oobOff = ZipEntryMeta("a.apk", 4, 4, 0, 50L, false)
            assertThrowsIO { reader.openEntryStream(oobOff) }
        }

        // Write a valid local header, then test truncated payload & unsupported method
        val validHdrZip = tmpDir.newFile("valid_hdr.zip")
        val hdr = ByteBuffer.allocate(34).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x04034b50)
            putShort(20)
            putShort(0)
            putShort(0)
            putShort(0)
            putShort(0)
            putInt(0)
            putInt(4)
            putInt(4)
            putShort(0)
            putShort(0)
            putInt(0x11223344) // 4 bytes payload
        }.array()
        validHdrZip.writeBytes(hdr)

        RandomAccessFile(validHdrZip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)

            val truncated = ZipEntryMeta("a.apk", 100, 100, 0, 0L, false)
            assertThrowsIO { reader.openEntryStream(truncated) }

            val badMethod = ZipEntryMeta("a.apk", 4, 4, 9, 0L, false)
            assertThrowsIO { reader.openEntryStream(badMethod) }
        }
    }

    @Test
    fun `enforces maxBytes including values below 256 and forged uncompressed size`() {
        val zip = tmpDir.newFile("maxbytes.zip")
        val smallData = "hello-splitbox".toByteArray(StandardCharsets.UTF_8)
        val largerData = "A".repeat(512).toByteArray(StandardCharsets.UTF_8)

        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            zos.putNextEntry(ZipEntry("small.txt"))
            zos.write(smallData)
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("large.txt"))
            zos.write(largerData)
            zos.closeEntry()
        }

        RandomAccessFile(zip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)
            val entries = reader.listEntries()
            val small = entries.first { it.name == "small.txt" }
            val large = entries.first { it.name == "large.txt" }

            // maxBytes < 256 used to throw IllegalArgumentException from coerceIn(256, maxBytes)
            assertArrayEquals(smallData, reader.readEntryBytes(small, maxBytes = 64))

            // Declared size exceeds maxBytes
            assertThrowsIO { reader.readEntryBytes(large, maxBytes = 100) }

            // Forged small uncompressedSize in header still caught while streaming decompressed bytes
            val forged = large.copy(uncompressedSize = 10)
            assertThrowsIO { reader.readEntryBytes(forged, maxBytes = 100) }
        }
    }

    @Test
    fun `supports single-byte reads and zero-length reads on entry stream`() {
        val zip = tmpDir.newFile("stream_ops.zip")
        val data = byteArrayOf(0x00, 0x7F, 0x80.toByte(), 0xFF.toByte())

        ZipOutputStream(FileOutputStream(zip)).use { zos ->
            val entry = ZipEntry("raw.bin").apply {
                method = ZipEntry.STORED
                size = data.size.toLong()
                compressedSize = data.size.toLong()
                crc = CRC32().apply { update(data) }.value
            }
            zos.putNextEntry(entry)
            zos.write(data)
            zos.closeEntry()
        }

        RandomAccessFile(zip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)
            val entry = reader.listEntries().single()
            reader.openEntryStream(entry).use { stream ->
                assertEquals(0, stream.read(ByteArray(4), 0, 0))
                assertEquals(0x00, stream.read())
                assertEquals(0x7F, stream.read())
                assertEquals(0x80, stream.read())
                assertEquals(0xFF, stream.read())
                assertEquals(-1, stream.read())
                assertEquals(0, stream.read(ByteArray(4), 0, 0))
            }
        }
    }

    @Test
    fun `lists duplicate and path-traversal raw entries without crashing`() {
        val zip = tmpDir.newFile("dup_and_traversal.zip")
        writeRawStoredZip(
            zip,
            listOf(
                "base.apk" to "first".toByteArray(),
                "base.apk" to "second".toByteArray(),
                "../evil.apk" to "nope".toByteArray()
            )
        )

        RandomAccessFile(zip, "r").use { raf ->
            val reader = FastZipReader(raf.channel)
            val entries = reader.listEntries()
            assertEquals(3, entries.size)
            assertEquals(listOf("base.apk", "base.apk", "../evil.apk"), entries.map { it.name })
            assertArrayEquals("first".toByteArray(), reader.readEntryBytes(entries[0]))
            assertArrayEquals("second".toByteArray(), reader.readEntryBytes(entries[1]))
        }
    }

    private fun assertThrowsIO(block: () -> Unit) {
        try {
            block()
            fail("Expected IOException")
        } catch (_: IOException) {
            // expected
        }
    }

    private fun writeRawStoredZip(file: File, items: List<Pair<String, ByteArray>>) {
        val out = ByteArrayOutputStream()
        val cd = ByteArrayOutputStream()

        for ((nameStr, payload) in items) {
            val name = nameStr.toByteArray(StandardCharsets.UTF_8)
            val offset = out.size()
            val crc = CRC32().apply { update(payload) }.value.toInt()

            val lfh = ByteBuffer.allocate(30 + name.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x04034b50)
                putShort(20)
                putShort(0)
                putShort(0)
                putShort(0)
                putShort(0)
                putInt(crc)
                putInt(payload.size)
                putInt(payload.size)
                putShort(name.size.toShort())
                putShort(0)
                put(name)
            }.array()
            out.write(lfh)
            out.write(payload)

            val cdh = ByteBuffer.allocate(46 + name.size).order(ByteOrder.LITTLE_ENDIAN).apply {
                putInt(0x02014b50)
                putShort(20)
                putShort(20)
                putShort(0)
                putShort(0)
                putShort(0)
                putShort(0)
                putInt(crc)
                putInt(payload.size)
                putInt(payload.size)
                putShort(name.size.toShort())
                putShort(0)
                putShort(0)
                putShort(0)
                putShort(0)
                putInt(0)
                putInt(offset)
                put(name)
            }.array()
            cd.write(cdh)
        }

        val cdOffset = out.size()
        val cdBytes = cd.toByteArray()
        out.write(cdBytes)

        val eocd = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x06054b50)
            putShort(0)
            putShort(0)
            putShort(items.size.toShort())
            putShort(items.size.toShort())
            putInt(cdBytes.size)
            putInt(cdOffset)
            putShort(0)
        }.array()
        out.write(eocd)
        file.writeBytes(out.toByteArray())
    }
}
