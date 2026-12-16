package com.splitbox.installer.core

import android.content.Context
import com.splitbox.installer.model.HistoryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class HistoryStore(context: Context) {

    private val file = File(context.filesDir, "install_history.json")
    private val tmpFile = File(context.filesDir, "install_history.json.tmp")
    private val mutex = Mutex()
    private var cached: List<HistoryEntry>? = null

    suspend fun load(): List<HistoryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            cached?.let { return@withLock it }
            val loaded = readFromDisk()
            cached = loaded
            loaded
        }
    }

    suspend fun add(entry: HistoryEntry): List<HistoryEntry> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val base = cached ?: readFromDisk()
            val updated = ArrayList<HistoryEntry>((base.size + 1).coerceAtMost(MAX_ENTRIES))
            updated.add(entry)
            val copyCount = (MAX_ENTRIES - 1).coerceAtMost(base.size)
            for (i in 0 until copyCount) {
                updated.add(base[i])
            }
            writeAtomically(updated)
            cached = updated
            updated
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        mutex.withLock {
            cached = emptyList()
            runCatching { file.delete() }
            runCatching { tmpFile.delete() }
        }
    }

    private fun readFromDisk(): List<HistoryEntry> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<HistoryEntry>>(file.readText())
        }.getOrElse { emptyList() }
    }

    private fun writeAtomically(entries: List<HistoryEntry>) {
        runCatching {
            val encoded = json.encodeToString(entries)
            file.parentFile?.mkdirs()
            tmpFile.writeText(encoded)
            if (!tmpFile.renameTo(file)) {
                file.writeText(encoded)
                tmpFile.delete()
            }
        }
    }

    companion object {
        private const val MAX_ENTRIES = 50
        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = false
        }
    }
}
