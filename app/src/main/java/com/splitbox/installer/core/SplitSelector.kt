package com.splitbox.installer.core

import com.splitbox.installer.model.DeviceProfile
import com.splitbox.installer.model.SplitApkEntry
import com.splitbox.installer.model.SplitCategory
import kotlin.math.abs

data class SplitSelectionResult(
    val splits: List<SplitApkEntry>,
    val abiWarning: String?
)

/**
 * Classifie les APK d'un bundle et sélectionne automatiquement les splits optimaux pour l'appareil.
 */
object SplitSelector {

    private val KNOWN_ABIS = setOf(
        "arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86", "mips", "mips64"
    )

    private val HYPHENATED_ABIS = listOf("arm64-v8a", "armeabi-v7a")

    private val DPI_ORDER = listOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640
    )

    private val DPI_SPECIAL = setOf("nodpi", "anydpi")

    internal fun isSafeEntryPath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.contains('\\') || path.contains('\u0000')) {
            return false
        }
        return path.split('/').none { it == ".." }
    }

    fun selectSplits(
        entries: List<ZipEntryMeta>,
        device: DeviceProfile
    ): SplitSelectionResult {
        val dedupedByPath = LinkedHashMap<String, ZipEntryMeta>(entries.size)
        for (entry in entries) {
            if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true) && isSafeEntryPath(entry.name)) {
                dedupedByPath[entry.name] = entry
            }
        }
        val apkEntries = dedupedByPath.values.toList()
        if (apkEntries.isEmpty()) {
            return SplitSelectionResult(emptyList(), null)
        }

        val normalizedAbis = device.supportedAbis
            .map { it.trim().lowercase().replace("-", "_") }
            .filter { it.isNotBlank() }
            .distinct()
        val normalizedLangs = device.languages
            .map { it.trim().lowercase().replace("-", "_") }
            .filter { it.isNotBlank() }
            .distinct()

        val parsed = apkEntries.map { entry -> classifyEntry(entry, apkEntries.size) }

        val byModule = parsed.groupBy { it.modulePrefix }
        val selectedPaths = HashSet<String>()
        var abiWarning: String? = null

        for ((_, moduleSplits) in byModule) {
            // Base / master toujours requis
            moduleSplits.filter { it.category == SplitCategory.BASE }.forEach {
                selectedPaths.add(it.entryPath)
            }

            // ABI: choisir la meilleure architecture supportée
            val abiSplits = moduleSplits.filter { it.category == SplitCategory.ABI }
            if (abiSplits.isNotEmpty()) {
                val bestAbi = normalizedAbis.firstNotNullOfOrNull { devAbi ->
                    abiSplits.firstOrNull { it.qualifier == devAbi }
                }
                if (bestAbi != null) {
                    selectedPaths.add(bestAbi.entryPath)
                } else {
                    val available = abiSplits.mapNotNull { it.qualifier }.distinct().joinToString(", ")
                    abiWarning = "Aucune architecture compatible trouvée ($available) pour ${normalizedAbis.firstOrNull() ?: "cet appareil"}."
                }
            }

            // DPI: correspondance exacte, sinon densité supérieure la plus proche, sinon la plus proche
            val dpiSplits = moduleSplits.filter { it.category == SplitCategory.DPI }
            if (dpiSplits.isNotEmpty()) {
                val exact = dpiSplits.firstOrNull { it.qualifier == device.densityBucket.lowercase() }
                val chosen = exact ?: pickBestDpi(dpiSplits, device.densityDpi)
                if (chosen != null) selectedPaths.add(chosen.entryPath)
            }

            // Langues: toutes les langues de l'appareil (+ anglais en secours si aucune ne correspond)
            val langSplits = moduleSplits.filter { it.category == SplitCategory.LANGUAGE }
            if (langSplits.isNotEmpty()) {
                val matched = langSplits.filter { split ->
                    val q = split.qualifier ?: return@filter false
                    val baseLang = q.substringBefore("_")
                    normalizedLangs.any { devLang ->
                        devLang == q || devLang == baseLang || devLang.substringBefore("_") == baseLang
                    }
                }
                if (matched.isNotEmpty()) {
                    matched.forEach { selectedPaths.add(it.entryPath) }
                } else {
                    (langSplits.firstOrNull { it.qualifier == "en" }
                        ?: langSplits.firstOrNull { it.qualifier?.startsWith("en_") == true })
                        ?.let { selectedPaths.add(it.entryPath) }
                }
            }

            // Modules fonctionnels / autres : sélectionnés par défaut
            moduleSplits.filter {
                it.category == SplitCategory.FEATURE || it.category == SplitCategory.OTHER
            }.forEach {
                selectedPaths.add(it.entryPath)
            }
        }

        val finalSplits = parsed.map { item ->
            val isCompatible = when (item.category) {
                SplitCategory.ABI -> item.qualifier in normalizedAbis
                else -> true
            }
            item.copy(
                selected = item.entryPath in selectedPaths,
                compatibleWithDevice = isCompatible
            )
        }.sortedWith(
            compareBy<SplitApkEntry> { it.category.ordinal }
                .thenBy { it.displayName.lowercase() }
        )

        return SplitSelectionResult(finalSplits, abiWarning)
    }

    private fun pickBestDpi(dpiSplits: List<SplitApkEntry>, targetDpi: Int): SplitApkEntry? {
        val ranked = dpiSplits.mapNotNull { split ->
            val q = split.qualifier ?: return@mapNotNull null
            val numeric = DPI_ORDER.firstOrNull { it.first == q }?.second
                ?: q.removeSuffix("dpi").toIntOrNull()
                ?: return@mapNotNull null
            split to numeric
        }
        if (ranked.isEmpty()) return dpiSplits.firstOrNull()

        val higherOrEqual = ranked.filter { it.second >= targetDpi }.minByOrNull { it.second }
        return higherOrEqual?.first ?: ranked.minByOrNull { abs(it.second - targetDpi) }?.first
    }

    private fun classifyEntry(entry: ZipEntryMeta, totalApks: Int): SplitApkEntry {
        val fileName = entry.name.substringAfterLast('/')
        val stem = if (fileName.endsWith(".apk", ignoreCase = true)) fileName.dropLast(4) else fileName
        val lowerStem = stem.lowercase()

        // Cas 1: base.apk ou <pkg>.apk unique / principal
        if (lowerStem == "base" || lowerStem == "base-master" || totalApks == 1) {
            return SplitApkEntry(
                entryPath = entry.name,
                displayName = fileName,
                sizeBytes = entry.uncompressedSize,
                category = SplitCategory.BASE,
                modulePrefix = "base",
                qualifier = null,
                selected = true,
                required = true,
                compatibleWithDevice = true
            )
        }

        // Cas 2: split_config.<q>.apk (APKM / SAI)
        if (lowerStem.startsWith("split_config.")) {
            val q = lowerStem.removePrefix("split_config.")
            return buildSplit("base", q, entry, fileName)
        }

        // Cas 3: config.<q>.apk (XAPK)
        if (lowerStem.startsWith("config.")) {
            val q = lowerStem.removePrefix("config.")
            return buildSplit("base", q, entry, fileName)
        }

        // Cas 4: bundletool <module>-master.apk ou <module>-<q>.apk
        if (lowerStem.endsWith("-master")) {
            val mod = lowerStem.removeSuffix("-master")
            return SplitApkEntry(
                entryPath = entry.name,
                displayName = fileName,
                sizeBytes = entry.uncompressedSize,
                category = SplitCategory.BASE,
                modulePrefix = mod,
                qualifier = null,
                selected = true,
                required = mod == "base",
                compatibleWithDevice = true
            )
        }

        for (hyphenAbi in HYPHENATED_ABIS) {
            val suffix = "-$hyphenAbi"
            if (lowerStem.endsWith(suffix) && lowerStem.length > suffix.length) {
                val mod = lowerStem.dropLast(suffix.length)
                return buildSplit(mod, hyphenAbi, entry, fileName)
            }
        }

        val dashIdx = lowerStem.lastIndexOf('-')
        if (dashIdx > 0) {
            val mod = lowerStem.substring(0, dashIdx)
            val q = lowerStem.substring(dashIdx + 1)
            if (isKnownQualifier(q)) {
                return buildSplit(mod, q, entry, fileName)
            }
        }

        // Cas 5a: <module>.config.<q>.apk (ex: feature_ar.config.arm64_v8a.apk)
        val configMarker = ".config."
        val configIdx = lowerStem.lastIndexOf(configMarker)
        if (configIdx > 0) {
            val mod = lowerStem.substring(0, configIdx)
            val q = lowerStem.substring(configIdx + configMarker.length)
            if (isKnownQualifier(q)) {
                return buildSplit(mod, q, entry, fileName)
            }
        }

        // Cas 5b: Si le nom ressemble à un package (ex: com.whatsapp.apk, com.example.app.apk) dans un XAPK
        val isPackageLikeBase = !lowerStem.startsWith("split_") && !lowerStem.startsWith("config.") && lowerStem.count { it == '.' } >= 2
        if (isPackageLikeBase) {
            return SplitApkEntry(
                entryPath = entry.name,
                displayName = fileName,
                sizeBytes = entry.uncompressedSize,
                category = SplitCategory.BASE,
                modulePrefix = "base",
                qualifier = null,
                selected = true,
                required = true,
                compatibleWithDevice = true
            )
        }

        // Cas 5c: <module>.<q>.apk
        val dotIdx = lowerStem.lastIndexOf('.')
        if (dotIdx > 0) {
            val mod = lowerStem.substring(0, dotIdx)
            val q = lowerStem.substring(dotIdx + 1)
            if (isKnownQualifier(q)) {
                return buildSplit(mod, q, entry, fileName)
            }
        }

        return SplitApkEntry(
            entryPath = entry.name,
            displayName = fileName,
            sizeBytes = entry.uncompressedSize,
            category = SplitCategory.FEATURE,
            modulePrefix = lowerStem,
            qualifier = null,
            selected = true,
            required = false,
            compatibleWithDevice = true
        )
    }

    private fun buildSplit(
        modulePrefix: String,
        rawQualifier: String,
        entry: ZipEntryMeta,
        fileName: String
    ): SplitApkEntry {
        val q = rawQualifier.lowercase().replace("-", "_")
        val category = classifyQualifier(q)
        return SplitApkEntry(
            entryPath = entry.name,
            displayName = fileName,
            sizeBytes = entry.uncompressedSize,
            category = category,
            modulePrefix = modulePrefix,
            qualifier = q,
            selected = false,
            required = false,
            compatibleWithDevice = true
        )
    }

    private fun isKnownQualifier(q: String): Boolean {
        val norm = q.lowercase().replace("-", "_")
        return classifyQualifier(norm) != SplitCategory.OTHER
    }

    private fun classifyQualifier(q: String): SplitCategory {
        if (q in KNOWN_ABIS) return SplitCategory.ABI
        if (DPI_ORDER.any { it.first == q } || q in DPI_SPECIAL || q.matches(Regex("\\d{2,4}dpi"))) {
            return SplitCategory.DPI
        }
        if (q.matches(Regex("[a-z]{2,3}(_r[a-z]{2})?"))) {
            return SplitCategory.LANGUAGE
        }
        return SplitCategory.OTHER
    }
}
