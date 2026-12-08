package com.splitbox.installer.core

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object DiagnosticLog {
    private const val LOG_FILENAME = "diagnostics.log"
    private const val DEFAULT_MAX_BYTES = 128L * 1024L

    private val lock = Any()
    @Volatile
    private var logFile: File? = null
    @Volatile
    private var maxBytes: Long = DEFAULT_MAX_BYTES
    @Volatile
    private var installed: Boolean = false

    fun install(context: Context, maxSizeBytes: Long = DEFAULT_MAX_BYTES) {
        installToFile(File(context.applicationContext.filesDir, LOG_FILENAME), maxSizeBytes)
    }

    internal fun installToFile(file: File, maxSizeBytes: Long = DEFAULT_MAX_BYTES) {
        synchronized(lock) {
            logFile = file
            maxBytes = if (maxSizeBytes > 256L) maxSizeBytes else DEFAULT_MAX_BYTES
            if (!installed) {
                val prev = Thread.getDefaultUncaughtExceptionHandler()
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    recordThrowable("FATAL", "uncaught:${thread.name}", throwable)
                    prev?.uncaughtException(thread, throwable)
                }
                installed = true
            }
        }
    }

    fun record(level: String, tag: String, message: String) {
        synchronized(lock) {
            val target = logFile ?: return
            writeLocked(target, maxBytes, level, tag, message)
        }
    }

    fun recordThrowable(level: String, tag: String, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val firstLines = sw.toString().lineSequence().take(8).joinToString(" | ")
        record(level, tag, firstLines)
    }

    fun readRecent(maxLines: Int = 50, fileOverride: File? = null): List<String> {
        val target = fileOverride ?: synchronized(lock) { logFile } ?: return emptyList()
        if (!target.exists()) return emptyList()
        val lines = runCatching { target.readLines() }.getOrDefault(emptyList())
        return if (maxLines > 0 && lines.size > maxLines) lines.takeLast(maxLines) else lines
    }

    private fun writeLocked(target: File, limitBytes: Long, level: String, tag: String, message: String) {
        runCatching {
            target.parentFile?.mkdirs()
            if (target.exists() && target.length() >= limitBytes) {
                val backup = File(target.parentFile, "${target.name}.1")
                if (backup.exists()) backup.delete()
                target.renameTo(backup)
            }
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val clean = message.replace('\r', ' ').replace('\n', ' ')
            target.appendText("[${fmt.format(Date())}] $level [$tag] $clean\n")
        }
    }
}
