package com.splitbox.installer.core

import android.content.Context
import android.os.Build
import android.os.LocaleList
import com.splitbox.installer.model.DeviceProfile

object DeviceProfileProvider {

    fun get(context: Context): DeviceProfile {
        val abis = Build.SUPPORTED_ABIS.map { normalizeAbi(it) }.distinct()
        val dpi = context.resources.displayMetrics.densityDpi
        val bucket = dpiToBucket(dpi)
        val locales = LocaleList.getDefault()
        val langs = buildList {
            for (i in 0 until locales.size()) {
                val lang = locales[i].language.lowercase()
                if (lang.isNotBlank() && lang !in this) add(lang)
            }
            if (isEmpty()) add("fr")
        }
        return DeviceProfile(
            supportedAbis = abis,
            densityDpi = dpi,
            densityBucket = bucket,
            languages = langs,
            sdkInt = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE ?: Build.VERSION.SDK_INT.toString(),
            deviceModel = Build.MODEL ?: "Android"
        )
    }

    fun normalizeAbi(abi: String): String =
        abi.trim().lowercase().replace('-', '_')

    fun dpiToBucket(dpi: Int): String = when {
        dpi <= 120 -> "ldpi"
        dpi <= 160 -> "mdpi"
        dpi <= 213 -> "tvdpi"
        dpi <= 240 -> "hdpi"
        dpi <= 320 -> "xhdpi"
        dpi <= 480 -> "xxhdpi"
        else -> "xxxhdpi"
    }
}
