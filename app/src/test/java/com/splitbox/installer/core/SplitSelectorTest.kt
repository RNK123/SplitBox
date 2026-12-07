package com.splitbox.installer.core

import com.splitbox.installer.model.DeviceProfile
import org.junit.Assert.assertEquals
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

    private fun meta(name: String, size: Long = 1000L) =
        ZipEntryMeta(name, size, size, 0, 0L, false)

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
}
