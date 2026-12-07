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

@Composable
fun FormatBadge(format: BundleFormat, modifier: Modifier = Modifier) {
    val (bg, fg) = when (format) {
        BundleFormat.APK -> Color(0xFFE0E7FF) to Color(0xFF3730A3)
        BundleFormat.XAPK -> Color(0xFFCCFBF1) to Color(0xFF0F766E)
        BundleFormat.APKM -> Color(0xFFFEF3C7) to Color(0xFF92400E)
        BundleFormat.APKS -> Color(0xFFF3E8FF) to Color(0xFF6B21A8)
        BundleFormat.APKB -> Color(0xFFE0F2FE) to Color(0xFF0369A1)
        BundleFormat.ZIP -> Color(0xFFF1F5F9) to Color(0xFF334155)
    }

    Text(
        text = format.label,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = fg,
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.0f Ko".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f Mo".format(mb)
    val gb = mb / 1024.0
    return "%.2f Go".format(gb)
}
