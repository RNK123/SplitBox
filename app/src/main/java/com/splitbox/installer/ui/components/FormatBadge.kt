package com.splitbox.installer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.splitbox.installer.model.BundleFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val BadgeShape = RoundedCornerShape(6.dp)
private val ShortDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("d MMM yyyy", Locale.FRENCH)
private val TimeOnlyFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("HH:mm", Locale.FRENCH)

@Composable
fun FormatBadge(format: BundleFormat, modifier: Modifier = Modifier) {
    val bg: Color
    val fg: Color
    when (format) {
        BundleFormat.APK -> {
            bg = Color(0xFFE0E7FF)
            fg = Color(0xFF3730A3)
        }
        BundleFormat.XAPK -> {
            bg = Color(0xFFCCFBF1)
            fg = Color(0xFF0F766E)
        }
        BundleFormat.APKM -> {
            bg = Color(0xFFFEF3C7)
            fg = Color(0xFF92400E)
        }
        BundleFormat.APKS -> {
            bg = Color(0xFFF3E8FF)
            fg = Color(0xFF6B21A8)
        }
        BundleFormat.APKB -> {
            bg = Color(0xFFE0F2FE)
            fg = Color(0xFF0369A1)
        }
        BundleFormat.ZIP -> {
            bg = Color(0xFFF1F5F9)
            fg = Color(0xFF334155)
        }
    }

    Text(
        text = format.label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = fg,
        modifier = modifier
            .clip(BadgeShape)
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.0f Ko".format(Locale.FRENCH, kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f Mo".format(Locale.FRENCH, mb)
    val gb = mb / 1024.0
    return "%.2f Go".format(Locale.FRENCH, gb)
}

/**
 * Thread-safe, allocation-lean French timestamp formatting using java.time (minSdk 28).
 */
fun formatFileTimestamp(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (timestampMs <= 0L) return "—"
    val diffMs = nowMs - timestampMs
    return when {
        diffMs in 0L until 60_000L -> "À l'instant"
        diffMs in 60_000L until 3_600_000L -> "Il y a ${diffMs / 60_000L} min"
        diffMs in 3_600_000L until 86_400_000L -> {
            val zone = ZoneId.systemDefault()
            val dt = Instant.ofEpochMilli(timestampMs).atZone(zone)
            val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            if (dt.toLocalDate() == today) {
                "Aujourd'hui · ${TimeOnlyFormatter.format(dt)}"
            } else {
                "Hier · ${TimeOnlyFormatter.format(dt)}"
            }
        }
        else -> {
            val dt = Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault())
            ShortDateFormatter.format(dt)
        }
    }
}
