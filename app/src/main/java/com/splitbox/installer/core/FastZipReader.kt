package com.splitbox.installer.core

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.min

data class ZipEntryMeta(
    val name: String,
    val compressedSize: Long,
    val uncompressedSize: Long,
    val method: Int,
    val localHeaderOffset: Long,
    val isDirectory: Boolean
)

/**
 * Lecteur ZIP rapide à accès aléatoire sur [FileChannel].
 * Lit uniquement le Central Directory et les entrées demandées sans décompresser l'archive complète.
 */
class FastZipReader(private val channel: FileChannel) {

    companion object {
        private const val EOCD_SIG = 0x06054b50
        private const val ZIP64_LOCATOR_SIG = 0x07064b50
        private const val ZIP64_EOCD_SIG = 0x06064b50
        private const val CD_HEADER_SIG = 0x02014b50
        private const val LOCAL_HEADER_SIG = 0x04034b50
        private const val METHOD_STORED = 0
        private const val METHOD_DEFLATED = 8
        private const val FAST_EOCD_SEARCH = 4096
        private const val MAX_EOCD_SEARCH = 65535 + 22
        private const val MIN_INFLATER_BUF = 4096L
        private const val MAX_INFLATER_BUF = 131072L
    }

    fun listEntries(): List<ZipEntryMeta> {
        val fileSize = channel.size()
        if (fileSize < 22) throw IOException("Fichier ZIP trop petit ($fileSize octets)")

        // Fast-path: la quasi-totalité des archives ont un commentaire vide ou court (< 4 Ko)
        val fastLen = min(fileSize, FAST_EOCD_SEARCH.toLong()).toInt()
        var tailOffset = fileSize - fastLen
        var tailBuf = readFullyAt(tailOffset, fastLen)
        tailBuf.order(ByteOrder.LITTLE_ENDIAN)
        var eocdPosInBuf = findEocdOffset(tailBuf, fastLen)

        if (eocdPosInBuf < 0 && fileSize > FAST_EOCD_SEARCH) {
            val fullLen = min(fileSize, MAX_EOCD_SEARCH.toLong()).toInt()
            tailOffset = fileSize - fullLen
            tailBuf = readFullyAt(tailOffset, fullLen)
            tailBuf.order(ByteOrder.LITTLE_ENDIAN)
            eocdPosInBuf = findEocdOffset(tailBuf, fullLen)
        }
        if (eocdPosInBuf < 0) throw IOException("Signature EOCD ZIP introuvable")

        var totalEntries = tailBuf.getShort(eocdPosInBuf + 10).toLong() and 0xFFFFL
        var cdSize = tailBuf.getInt(eocdPosInBuf + 12).toLong() and 0xFFFFFFFFL
        var cdOffset = tailBuf.getInt(eocdPosInBuf + 16).toLong() and 0xFFFFFFFFL

        val eocdAbsOffset = tailOffset + eocdPosInBuf
        if (eocdAbsOffset >= 20) {
            val locSig: Int
            val zip64EocdOffset: Long
            if (eocdPosInBuf >= 20) {
                // Déjà présent dans tailBuf : aucun appel système supplémentaire
                val locBase = eocdPosInBuf - 20
                locSig = tailBuf.getInt(locBase)
                zip64EocdOffset = tailBuf.getLong(locBase + 8)
            } else {
                val locBuf = readFullyAt(eocdAbsOffset - 20, 20)
                locBuf.order(ByteOrder.LITTLE_ENDIAN)
                locSig = locBuf.getInt(0)
                zip64EocdOffset = locBuf.getLong(8)
            }
            if (locSig == ZIP64_LOCATOR_SIG) {
                if (zip64EocdOffset < 0 || zip64EocdOffset > fileSize - 56) {
                    throw IOException("ZIP64 EOCD offset invalide ($zip64EocdOffset)")
                }
                val z64Buf = readFullyAt(zip64EocdOffset, 56)
                z64Buf.order(ByteOrder.LITTLE_ENDIAN)
                if (z64Buf.getInt(0) == ZIP64_EOCD_SIG) {
                    totalEntries = z64Buf.getLong(32)
                    cdSize = z64Buf.getLong(40)
                    cdOffset = z64Buf.getLong(48)
                }
            }
        }

        if (cdOffset < 0 || cdSize < 0 || cdOffset > fileSize || cdSize > fileSize - cdOffset || cdSize > Int.MAX_VALUE) {
            throw IOException("Central Directory ZIP invalide (offset=$cdOffset, size=$cdSize)")
        }

        // Lecture directe dans un seul tableau sans double copie
        val cdBuf = readFullyAt(cdOffset, cdSize.toInt()).order(ByteOrder.LITTLE_ENDIAN)
        val cdBytes = cdBuf.array()
        val cdLen = cdBytes.size

        val entries = ArrayList<ZipEntryMeta>(totalEntries.toInt().coerceIn(0, 4096))
        var pos = 0
        while (pos + 46 <= cdLen) {
            val sig = cdBuf.getInt(pos)
            if (sig != CD_HEADER_SIG) break

            val method = cdBuf.getShort(pos + 10).toInt() and 0xFFFF
            var compSize = cdBuf.getInt(pos + 20).toLong() and 0xFFFFFFFFL
            var uncompSize = cdBuf.getInt(pos + 24).toLong() and 0xFFFFFFFFL
            val nameLen = cdBuf.getShort(pos + 28).toInt() and 0xFFFF
            val extraLen = cdBuf.getShort(pos + 30).toInt() and 0xFFFF
            val commentLen = cdBuf.getShort(pos + 32).toInt() and 0xFFFF
            var localOffset = cdBuf.getInt(pos + 42).toLong() and 0xFFFFFFFFL

            val nameStart = pos + 46
            if (nameStart + nameLen + extraLen + commentLen > cdBytes.size) break
            val name = String(cdBytes, nameStart, nameLen, StandardCharsets.UTF_8)

            if (compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL || localOffset == 0xFFFFFFFFL) {
                val extraStart = nameStart + nameLen
                var ePos = extraStart
                val extraEnd = extraStart + extraLen
                while (ePos + 4 <= extraEnd) {
                    val headerId = cdBuf.getShort(ePos).toInt() and 0xFFFF
                    val dataSize = cdBuf.getShort(ePos + 2).toInt() and 0xFFFF
                    val fieldEnd = min(ePos + 4 + dataSize, extraEnd)
                    if (headerId == 0x0001) {
                        var fieldPos = ePos + 4
                        if (uncompSize == 0xFFFFFFFFL && fieldPos + 8 <= fieldEnd) {
                            uncompSize = cdBuf.getLong(fieldPos)
                            fieldPos += 8
                        }
                        if (compSize == 0xFFFFFFFFL && fieldPos + 8 <= fieldEnd) {
                            compSize = cdBuf.getLong(fieldPos)
                            fieldPos += 8
                        }
                        if (localOffset == 0xFFFFFFFFL && fieldPos + 8 <= fieldEnd) {
                            localOffset = cdBuf.getLong(fieldPos)
                        }
                        break
                    }
                    ePos += 4 + dataSize
                }
            }

            entries.add(
                ZipEntryMeta(
                    name = name,
                    compressedSize = compSize,
                    uncompressedSize = uncompSize,
                    method = method,
                    localHeaderOffset = localOffset,
                    isDirectory = name.endsWith("/")
                )
            )
            pos = nameStart + nameLen + extraLen + commentLen
        }
        return entries
    }

    fun openEntryStream(entry: ZipEntryMeta): InputStream {
        val fileSize = channel.size()
        if (entry.localHeaderOffset < 0 || entry.localHeaderOffset > fileSize - 30) {
            throw IOException("Local File Header hors limites pour ${entry.name}")
        }
        val localHdr = readFullyAt(entry.localHeaderOffset, 30)
        localHdr.order(ByteOrder.LITTLE_ENDIAN)
        if (localHdr.getInt(0) != LOCAL_HEADER_SIG) {
            throw IOException("Local File Header invalide pour ${entry.name}")
        }
        val localNameLen = localHdr.getShort(26).toInt() and 0xFFFF
        val localExtraLen = localHdr.getShort(28).toInt() and 0xFFFF
        val dataOffset = entry.localHeaderOffset + 30L + localNameLen + localExtraLen
        if (entry.compressedSize < 0 || dataOffset > fileSize || entry.compressedSize > fileSize - dataOffset) {
            throw IOException("Données ZIP tronquées pour ${entry.name}")
        }

        val bounded = ChannelSliceInputStream(channel, dataOffset, entry.compressedSize)
        return when (entry.method) {
            METHOD_STORED -> bounded
            METHOD_DEFLATED -> {
                val inflBufSize = entry.compressedSize.coerceIn(MIN_INFLATER_BUF, MAX_INFLATER_BUF).toInt()
                object : InflaterInputStream(bounded, Inflater(true), inflBufSize) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            inf.end()
                        }
                    }
                }
            }
            else -> throw IOException("Méthode de compression ZIP non supportée (${entry.method}) pour ${entry.name}")
        }
    }

    fun readEntryBytes(entry: ZipEntryMeta, maxBytes: Int = 8 * 1024 * 1024): ByteArray {
        require(maxBytes >= 0) { "maxBytes doit être positif ($maxBytes)" }
        if (entry.uncompressedSize < 0 || entry.uncompressedSize > maxBytes) {
            throw IOException("Entrée ${entry.name} trop volumineuse (${entry.uncompressedSize} octets)")
        }
        val initialCap = entry.uncompressedSize.toInt().coerceIn(min(256, maxBytes), maxBytes)
        val out = ExactByteArrayOutputStream(initialCap)
        val chunkSize = entry.uncompressedSize.toInt().coerceIn(512, 16384)
        openEntryStream(entry).use { input ->
            val buf = ByteArray(chunkSize)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (read == 0) continue
                total += read
                if (total > maxBytes) throw IOException("Entrée ${entry.name} dépasse $maxBytes octets")
                out.write(buf, 0, read)
            }
        }
        return out.toByteArrayExact()
    }

    private fun findEocdOffset(buf: ByteBuffer, searchLen: Int): Int {
        for (i in searchLen - 22 downTo 0) {
            if (buf.getInt(i) == EOCD_SIG) {
                val commentLen = buf.getShort(i + 20).toInt() and 0xFFFF
                if (i + 22 + commentLen == searchLen) {
                    return i
                }
            }
        }
        return -1
    }

    private class ExactByteArrayOutputStream(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
        fun toByteArrayExact(): ByteArray = if (count == buf.size) buf else toByteArray()
    }

    private fun readFullyAt(offset: Long, length: Int): ByteBuffer {
        if (offset < 0 || length < 0) {
            throw IOException("Offset ou longueur ZIP invalide (offset=$offset, length=$length)")
        }
        val buf = ByteBuffer.allocate(length)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n < 0) throw EOFException("Fin de fichier inattendue à l'offset $pos")
            pos += n
        }
        buf.flip()
        return buf
    }

    private class ChannelSliceInputStream(
        private val channel: FileChannel,
        startOffset: Long,
        length: Long
    ) : InputStream() {
        private var currentPos = startOffset
        private var remaining = length
        private var singleByteBuf: ByteBuffer? = null
        private var cachedArray: ByteArray? = null
        private var cachedBuf: ByteBuffer? = null

        override fun read(): Int {
            if (remaining <= 0) return -1
            val buf = singleByteBuf ?: ByteBuffer.allocate(1).also { singleByteBuf = it }
            buf.clear()
            val n = channel.read(buf, currentPos)
            if (n <= 0) return -1
            currentPos += n
            remaining -= n
            return buf.get(0).toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0) return -1
            val toRead = min(len.toLong(), remaining).toInt()
            if (toRead <= 0) return 0
            val buf = if (b === cachedArray) {
                cachedBuf!!.apply {
                    clear()
                    position(off)
                    limit(off + toRead)
                }
            } else {
                ByteBuffer.wrap(b, off, toRead).also {
                    cachedArray = b
                    cachedBuf = it
                }
            }
            val n = channel.read(buf, currentPos)
            if (n <= 0) return -1
            currentPos += n
            remaining -= n
            return n
        }
    }
}
