package com.splitbox.installer.core

import com.splitbox.installer.model.DeviceProfile
import com.splitbox.installer.model.SplitCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitSelectorTest {

    private val pixelDevice = DeviceProfile(
        supportedAbis = listOf("arm64_v8a", "armeabi_v7a"),
        densityDpi = 440,
        densityBucket = "xxhdpi",
        languages = listOf("fr", "en"),
        sdkInt = 37,
        androidRelease = "17",
        deviceModel = "CPH2769"
    )

    private fun meta(name: String, size: Long = 1000L, isDirectory: Boolean = false) =
        ZipEntryMeta(name, size, size, 0, 0L, isDirectory)

    @Test
    fun `selects optimal splits for apkm bundle`() {
        val entries = listOf(
            meta("base.apk", 50_000_000L),
            meta("split_config.arm64_v8a.apk", 20_000_000L),
            meta("split_config.armeabi_v7a.apk", 18_000_000L),
            meta("split_config.x86_64.apk", 21_000_000L),
            meta("split_config.xhdpi.apk", 4_000_000L),
            meta("split_config.xxhdpi.apk", 5_000_000L),
            meta("split_config.xxxhdpi.apk", 6_000_000L),
            meta("split_config.fr.apk", 500_000L),
            meta("split_config.de.apk", 500_000L)
        )

        val result = SplitSelector.selectSplits(entries, pixelDevice)
        assertNull(result.abiWarning)
        val selected = result.splits.filter { it.selected }.map { it.displayName }.toSet()

        assertEquals(
            setOf(
                "base.apk",
                "split_config.arm64_v8a.apk",
                "split_config.xxhdpi.apk",
                "split_config.fr.apk"
            ),
            selected
        )
    }

    @Test
    fun `warns when no abi matches device`() {
        val entries = listOf(
            meta("base.apk"),
            meta("split_config.x86_64.apk"),
            meta("split_config.x86.apk")
        )

        val result = SplitSelector.selectSplits(entries, pixelDevice)
        assertNotNull(result.abiWarning)
        val selected = result.splits.filter { it.selected }.map { it.displayName }
        assertEquals(listOf("base.apk"), selected)
        assertTrue(result.splits.filter { it.category == SplitCategory.ABI }.none { it.compatibleWithDevice })
    }

    @Test
    fun `handles bundletool multi-module splits`() {
        val entries = listOf(
            meta("splits/base-master.apk"),
            meta("splits/base-arm64_v8a.apk"),
            meta("splits/base-armeabi_v7a.apk"),
            meta("splits/feature_camera-master.apk"),
            meta("splits/feature_camera-arm64_v8a.apk"),
            meta("splits/feature_camera-x86.apk")
        )

        val result = SplitSelector.selectSplits(entries, pixelDevice)
        val selected = result.splits.filter { it.selected }.map { it.displayName }.toSet()
        assertTrue("base-master.apk" in selected)
        assertTrue("base-arm64_v8a.apk" in selected)
        assertTrue("feature_camera-master.apk" in selected)
        assertTrue("feature_camera-arm64_v8a.apk" in selected)
        assertTrue("feature_camera-x86.apk" !in selected)
    }

    @Test
    fun `returns empty result when archive has no valid apk files`() {
        val entries = listOf(
            meta("manifest.json"),
            meta("icon.png"),
            meta("fake.apk/", isDirectory = true)
        )

        val result = SplitSelector.selectSplits(entries, pixelDevice)
        assertTrue(result.splits.isEmpty())
        assertNull(result.abiWarning)
    }

    @Test
    fun `filters out path-traversal entries and deduplicates duplicate entry paths`() {
        val entries = listOf(
            meta("../evil.apk", 100L),
            meta("splits/../../escape.apk", 100L),
            meta("/absolute/base.apk", 100L),
            meta("win\\path\\base.apk", 100L),
            meta("base.apk", 1000L),
            meta("base.apk", 2000L),
            meta("split_config.arm64_v8a.apk", 500L)
        )

        val result = SplitSelector.selectSplits(entries, pixelDevice)
        assertEquals(2, result.splits.size)
        val base = result.splits.first { it.entryPath == "base.apk" }
        assertEquals(2000L, base.sizeBytes)
        assertTrue(result.splits.none { it.entryPath.contains("..") || it.entryPath.startsWith("/") || it.entryPath.contains("\\") })
    }

    @Test
    fun `classifies single apk and mixed-case apk extensions accurately`() {
        val single = SplitSelector.selectSplits(listOf(meta("custom_app.Apk", 4200L)), pixelDevice)
        assertEquals(1, single.splits.size)
        assertEquals(SplitCategory.BASE, single.splits[0].category)
        assertTrue(single.splits[0].required)
        assertTrue(single.splits[0].selected)

        val mixed = SplitSelector.selectSplits(
            listOf(
                meta("Base.Apk"),
                meta("split_config.ARM64_V8A.APK"),
                meta("split_config.X86.Apk")
            ),
            pixelDevice
        )
        val base = mixed.splits.first { it.displayName == "Base.Apk" }
        assertEquals(SplitCategory.BASE, base.category)
        assertTrue(base.selected)
        val arm64 = mixed.splits.first { it.displayName == "split_config.ARM64_V8A.APK" }
        assertEquals(SplitCategory.ABI, arm64.category)
        assertTrue(arm64.selected)
    }

    @Test
    fun `keeps xapk package-like base apk with short final segment as base`() {
        val entries = listOf(
            meta("com.example.app.apk", 10_000L),
            meta("config.arm64_v8a.apk", 3_000L),
            meta("config.armeabi_v7a.apk", 2_500L),
            meta("feature_ar.config.arm64_v8a.apk", 1_000L),
            meta("feature_ar.config.fr.apk", 200L)
        )

        val result = SplitSelector.selectSplits(entries, pixelDevice)
        val base = result.splits.first { it.displayName == "com.example.app.apk" }
        assertEquals(SplitCategory.BASE, base.category)
        assertTrue(base.required)
        assertTrue(base.selected)

        val selected = result.splits.filter { it.selected }.map { it.displayName }.toSet()
        assertEquals(
            setOf(
                "com.example.app.apk",
                "config.arm64_v8a.apk",
                "feature_ar.config.arm64_v8a.apk",
                "feature_ar.config.fr.apk"
            ),
            selected
        )
    }

    @Test
    fun `falls back to secondary supported abi and handles hyphenated abi names`() {
        val hyphenDevice = pixelDevice.copy(supportedAbis = listOf("arm64-v8a", "armeabi-v7a"))
        val entries = listOf(
            meta("base.apk"),
            meta("base-armeabi-v7a.apk"),
            meta("base-x86_64.apk")
        )

        val result = SplitSelector.selectSplits(entries, hyphenDevice)
        assertNull(result.abiWarning)
        val v7a = result.splits.first { it.displayName == "base-armeabi-v7a.apk" }
        val x86 = result.splits.first { it.displayName == "base-x86_64.apk" }
        assertEquals(SplitCategory.ABI, v7a.category)
        assertEquals("armeabi_v7a", v7a.qualifier)
        assertTrue(v7a.selected)
        assertTrue(v7a.compatibleWithDevice)
        assertFalse(x86.selected)
        assertFalse(x86.compatibleWithDevice)
    }

    @Test
    fun `picks next higher dpi then closest lower dpi and handles numeric or nodpi splits`() {
        // Device is 440 dpi (xxhdpi): no xxhdpi -> picks xxxhdpi (640 >= 440) over xhdpi (320)
        val higherFallback = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.xhdpi.apk"),
                meta("split_config.xxxhdpi.apk")
            ),
            pixelDevice
        )
        assertTrue(higherFallback.splits.first { it.displayName == "split_config.xxxhdpi.apk" }.selected)
        assertFalse(higherFallback.splits.first { it.displayName == "split_config.xhdpi.apk" }.selected)

        // All DPIs lower than 440 -> picks closest (hdpi 240)
        val lowerFallback = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.ldpi.apk"),
                meta("split_config.mdpi.apk"),
                meta("split_config.hdpi.apk")
            ),
            pixelDevice
        )
        assertTrue(lowerFallback.splits.first { it.displayName == "split_config.hdpi.apk" }.selected)

        // Numeric DPI splits (420dpi, 560dpi) -> picks 560dpi (>= 440)
        val numericDpi = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.420dpi.apk"),
                meta("split_config.560dpi.apk")
            ),
            pixelDevice
        )
        assertTrue(numericDpi.splits.first { it.displayName == "split_config.560dpi.apk" }.selected)

        // Special nodpi fallback
        val nodpiOnly = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.nodpi.apk")
            ),
            pixelDevice
        )
        assertTrue(nodpiOnly.splits.first { it.displayName == "split_config.nodpi.apk" }.selected)
    }

    @Test
    fun `matches regional locales and falls back to english when device languages are absent`() {
        // Regional matching & multiple device languages
        val ptDevice = pixelDevice.copy(languages = listOf("PT-BR", "ja"))
        val regional = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.pt_rbr.apk"),
                meta("split_config.ja.apk"),
                meta("split_config.de.apk")
            ),
            ptDevice
        )
        val selectedRegional = regional.splits.filter { it.selected }.map { it.displayName }.toSet()
        assertEquals(setOf("base.apk", "split_config.pt_rbr.apk", "split_config.ja.apk"), selectedRegional)

        // Fallback to English ("en")
        val trDevice = pixelDevice.copy(languages = listOf("tr"))
        val fallbackEn = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.en.apk"),
                meta("split_config.es.apk")
            ),
            trDevice
        )
        assertTrue(fallbackEn.splits.first { it.displayName == "split_config.en.apk" }.selected)
        assertFalse(fallbackEn.splits.first { it.displayName == "split_config.es.apk" }.selected)

        // Fallback to regional English ("en_rus") when bare "en" absent
        val fallbackEnRegional = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.en_rus.apk"),
                meta("split_config.de.apk")
            ),
            trDevice
        )
        assertTrue(fallbackEnRegional.splits.first { it.displayName == "split_config.en_rus.apk" }.selected)

        // Neither device language nor English present -> selects none cleanly
        val noLangMatch = SplitSelector.selectSplits(
            listOf(
                meta("base.apk"),
                meta("split_config.de.apk")
            ),
            trDevice
        )
        assertFalse(noLangMatch.splits.first { it.displayName == "split_config.de.apk" }.selected)
    }
}
