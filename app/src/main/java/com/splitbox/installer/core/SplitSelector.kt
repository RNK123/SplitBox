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

    private val DPI_MAP = mapOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640
    )

    private val DPI_SPECIAL = setOf("nodpi", "anydpi")

    private val SPLIT_COMPARATOR = compareBy<SplitApkEntry> { it.category.ordinal }
        .thenComparator { a, b -> a.displayName.compareTo(b.displayName, ignoreCase = true) }

    internal fun isSafeEntryPath(path: String): Boolean {
        if (path.isBlank() || path.startsWith("/") || path.indexOf('\\') >= 0 || path.indexOf('\u0000') >= 0) {
            return false
        }
        var start = 0
        val len = path.length
        while (start <= len) {
            val slash = path.indexOf('/', start)
            val end = if (slash < 0) len else slash
            if (end - start == 2 && path[start] == '.' && path[start + 1] == '.') {
                return false
            }
            if (slash < 0) break
            start = slash + 1
        }
        return true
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
        if (dedupedByPath.isEmpty()) {
            return SplitSelectionResult(emptyList(), null)
        }
        val apkEntries = dedupedByPath.values

        val normalizedAbis = ArrayList<String>(device.supportedAbis.size)
        val normalizedAbiSet = HashSet<String>(device.supportedAbis.size)
        for (rawAbi in device.supportedAbis) {
            val norm = rawAbi.trim().lowercase().replace('-', '_')
            if (norm.isNotEmpty() && normalizedAbiSet.add(norm)) {
                normalizedAbis.add(norm)
            }
        }

        val normalizedLangSet = HashSet<String>(device.languages.size)
        val normalizedBaseLangSet = HashSet<String>(device.languages.size)
        for (rawLang in device.languages) {
            val norm = rawLang.trim().lowercase().replace('-', '_')
            if (norm.isNotEmpty()) {
                normalizedLangSet.add(norm)
                normalizedBaseLangSet.add(norm.substringBefore('_'))
            }
        }

        val totalApks = apkEntries.size
        val parsed = ArrayList<SplitApkEntry>(totalApks)
        for (entry in apkEntries) {
            parsed.add(classifyEntry(entry, totalApks))
        }

        val byModule = parsed.groupBy { it.modulePrefix }
        val selectedPaths = HashSet<String>(totalApks)
        val targetDensityBucket = device.densityBucket.lowercase()
        var abiWarning: String? = null

        for ((_, moduleSplits) in byModule) {
            val abiSplits = ArrayList<SplitApkEntry>()
            val dpiSplits = ArrayList<SplitApkEntry>()
            val langSplits = ArrayList<SplitApkEntry>()

            for (split in moduleSplits) {
                when (split.category) {
                    SplitCategory.BASE,
                    SplitCategory.FEATURE,
                    SplitCategory.OTHER -> selectedPaths.add(split.entryPath)
                    SplitCategory.ABI -> abiSplits.add(split)
                    SplitCategory.DPI -> dpiSplits.add(split)
                    SplitCategory.LANGUAGE -> langSplits.add(split)
                }
            }

            // ABI: choisir la meilleure architecture supportée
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
            if (dpiSplits.isNotEmpty()) {
                val exact = dpiSplits.firstOrNull { it.qualifier == targetDensityBucket }
                val chosen = exact ?: pickBestDpi(dpiSplits, device.densityDpi)
                if (chosen != null) selectedPaths.add(chosen.entryPath)
            }

            // Langues: toutes les langues de l'appareil (+ anglais en secours si aucune ne correspond)
            if (langSplits.isNotEmpty()) {
                var matchedAny = false
                for (split in langSplits) {
                    val q = split.qualifier ?: continue
                    val baseLang = q.substringBefore('_')
                    if (q in normalizedLangSet || baseLang in normalizedLangSet || baseLang in normalizedBaseLangSet) {
                        selectedPaths.add(split.entryPath)
                        matchedAny = true
                    }
                }
                if (!matchedAny) {
                    val fallbackEn = langSplits.firstOrNull { it.qualifier == "en" }
                        ?: langSplits.firstOrNull { it.qualifier?.startsWith("en_") == true }
                    if (fallbackEn != null) {
                        selectedPaths.add(fallbackEn.entryPath)
                    }
                }
            }
        }

        val finalSplits = ArrayList<SplitApkEntry>(parsed.size)
        for (item in parsed) {
            val isCompatible = when (item.category) {
                SplitCategory.ABI -> item.qualifier != null && item.qualifier in normalizedAbiSet
                else -> true
            }
            finalSplits.add(
                item.copy(
                    selected = item.entryPath in selectedPaths,
                    compatibleWithDevice = isCompatible
                )
            )
        }
        finalSplits.sortWith(SPLIT_COMPARATOR)

        return SplitSelectionResult(finalSplits, abiWarning)
    }

    private fun pickBestDpi(dpiSplits: List<SplitApkEntry>, targetDpi: Int): SplitApkEntry? {
        var bestHigher: SplitApkEntry? = null
        var bestHigherDpi = Int.MAX_VALUE
        var bestClosest: SplitApkEntry? = null
        var bestClosestDiff = Int.MAX_VALUE
        var anyNumeric = false

        for (split in dpiSplits) {
            val q = split.qualifier ?: continue
            val numeric = DPI_MAP[q]
                ?: (if (q.endsWith("dpi")) q.substring(0, q.length - 3).toIntOrNull() else null)
                ?: continue
            anyNumeric = true
            if (numeric >= targetDpi && numeric < bestHigherDpi) {
                bestHigher = split
                bestHigherDpi = numeric
            }
            val diff = abs(numeric - targetDpi)
            if (diff < bestClosestDiff) {
                bestClosest = split
                bestClosestDiff = diff
            }
        }
        if (!anyNumeric) return dpiSplits.firstOrNull()
        return bestHigher ?: bestClosest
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
            val suffixLen = hyphenAbi.length + 1
            if (lowerStem.length > suffixLen &&
                lowerStem[lowerStem.length - suffixLen] == '-' &&
                lowerStem.endsWith(hyphenAbi)
            ) {
                val mod = lowerStem.substring(0, lowerStem.length - suffixLen)
                return buildSplit(mod, hyphenAbi, entry, fileName)
            }
        }

        val dashIdx = lowerStem.lastIndexOf('-')
        if (dashIdx > 0) {
            val mod = lowerStem.substring(0, dashIdx)
            val q = lowerStem.substring(dashIdx + 1)
            buildSplitIfKnown(mod, q, entry, fileName)?.let { return it }
        }

        // Cas 5a: <module>.config.<q>.apk (ex: feature_ar.config.arm64_v8a.apk)
        val configMarker = ".config."
        val configIdx = lowerStem.lastIndexOf(configMarker)
        if (configIdx > 0) {
            val mod = lowerStem.substring(0, configIdx)
            val q = lowerStem.substring(configIdx + configMarker.length)
            buildSplitIfKnown(mod, q, entry, fileName)?.let { return it }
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
            buildSplitIfKnown(mod, q, entry, fileName)?.let { return it }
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

    private fun buildSplitIfKnown(
        modulePrefix: String,
        rawQualifier: String,
        entry: ZipEntryMeta,
        fileName: String
    ): SplitApkEntry? {
        val q = rawQualifier.replace('-', '_')
        val category = classifyQualifier(q)
        if (category == SplitCategory.OTHER) return null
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

    private fun buildSplit(
        modulePrefix: String,
        rawQualifier: String,
        entry: ZipEntryMeta,
        fileName: String
    ): SplitApkEntry {
        val q = rawQualifier.replace('-', '_')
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

    private fun classifyQualifier(q: String): SplitCategory {
        if (q in KNOWN_ABIS) return SplitCategory.ABI
        if (q in DPI_MAP || q in DPI_SPECIAL || isNumericDpi(q)) {
            return SplitCategory.DPI
        }
        if (isLanguageQualifier(q)) {
            return SplitCategory.LANGUAGE
        }
        return SplitCategory.OTHER
    }

    private fun isNumericDpi(q: String): Boolean {
        val len = q.length
        if (len !in 5..7 || !q.endsWith("dpi")) return false
        for (i in 0 until len - 3) {
            if (q[i] !in '0'..'9') return false
        }
        return true
    }

    private fun isLanguageQualifier(q: String): Boolean {
        val len = q.length
        if (len == 2 || len == 3) {
            for (i in 0 until len) {
                if (q[i] !in 'a'..'z') return false
            }
            return true
        }
        if (len == 6 || len == 7) {
            val langLen = len - 4
            for (i in 0 until langLen) {
                if (q[i] !in 'a'..'z') return false
            }
            return q[langLen] == '_' &&
                q[langLen + 1] == 'r' &&
                q[langLen + 2] in 'a'..'z' &&
                q[langLen + 3] in 'a'..'z'
        }
        return false
    }
}
