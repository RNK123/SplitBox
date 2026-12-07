package com.splitbox.installer.core

import android.content.Context
import com.splitbox.installer.model.HistoryEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class HistoryStore(context: Context) {

    private val file = File(context.filesDir, "install_history.json")
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = false
    }

    suspend fun load(): List<HistoryEntry> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext emptyList()
        runCatching {
            json.decodeFromString<List<HistoryEntry>>(file.readText())
        }.getOrElse { emptyList() }
    }

    suspend fun add(entry: HistoryEntry): List<HistoryEntry> = withContext(Dispatchers.IO) {
        val current = load().toMutableList()
        current.add(0, entry)
        val trimmed = current.take(50)
        runCatching {
            file.writeText(json.encodeToString(trimmed))
        }
        trimmed
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        runCatching { file.delete() }
    }
}
