package com.splitbox.installer.core

import android.content.pm.PackageInstaller
import com.splitbox.installer.model.BundleFormat
import com.splitbox.installer.model.InspectedPackage
import com.splitbox.installer.model.ObbEntry
import com.splitbox.installer.model.SplitApkEntry
import com.splitbox.installer.model.SplitCategory
import com.splitbox.installer.model.VersionComparison
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelpersAndModelsTest {

    @Test
    fun `detects bundle format from filenames case-insensitively`() {
        assertEquals(BundleFormat.APK, BundleFormat.fromFileName("app.apk"))
        assertEquals(BundleFormat.APKS, BundleFormat.fromFileName("bundle.APKS"))
        assertEquals(BundleFormat.XAPK, BundleFormat.fromFileName("Game.v2.Xapk"))
        assertEquals(BundleFormat.APKM, BundleFormat.fromFileName("app-release.apkm"))
        assertEquals(BundleFormat.APKB, BundleFormat.fromFileName("backup.apkb"))
        assertEquals(BundleFormat.ZIP, BundleFormat.fromFileName("archive.ZIP"))
        assertNull(BundleFormat.fromFileName("notes.txt"))
        assertNull(BundleFormat.fromFileName("noextension"))
        assertNull(BundleFormat.fromFileName(""))
    }

    @Test
    fun `normalizes abi strings and maps dpi buckets at boundaries`() {
        assertEquals("arm64_v8a", DeviceProfileProvider.normalizeAbi("  ARM64-v8a "))
        assertEquals("armeabi_v7a", DeviceProfileProvider.normalizeAbi("armeabi-v7a"))
        assertEquals("x86_64", DeviceProfileProvider.normalizeAbi("x86_64"))

        assertEquals("ldpi", DeviceProfileProvider.dpiToBucket(100))
        assertEquals("ldpi", DeviceProfileProvider.dpiToBucket(120))
        assertEquals("mdpi", DeviceProfileProvider.dpiToBucket(121))
        assertEquals("mdpi", DeviceProfileProvider.dpiToBucket(160))
        assertEquals("tvdpi", DeviceProfileProvider.dpiToBucket(213))
        assertEquals("hdpi", DeviceProfileProvider.dpiToBucket(240))
        assertEquals("xhdpi", DeviceProfileProvider.dpiToBucket(320))
        assertEquals("xxhdpi", DeviceProfileProvider.dpiToBucket(440))
        assertEquals("xxhdpi", DeviceProfileProvider.dpiToBucket(480))
        assertEquals("xxxhdpi", DeviceProfileProvider.dpiToBucket(481))
        assertEquals("xxxhdpi", DeviceProfileProvider.dpiToBucket(640))
    }

    @Test
    fun `computes selected splits and total selected size including obbs`() {
        val pkg = InspectedPackage(
            uriString = "file:///tmp/app.xapk",
            fileName = "app.xapk",
            fileSizeBytes = 10_000L,
            format = BundleFormat.XAPK,
            appName = "Demo",
            packageName = "com.example.demo",
            versionName = "1.0",
            versionCode = 1L,
            minSdk = 28,
            iconBitmap = null,
            splits = listOf(
                SplitApkEntry("base.apk", "base.apk", 3000L, SplitCategory.BASE, "base", null, true, true, true),
                SplitApkEntry("arm64.apk", "arm64.apk", 2000L, SplitCategory.ABI, "base", "arm64_v8a", true, false, true),
                SplitApkEntry("x86.apk", "x86.apk", 2500L, SplitCategory.ABI, "base", "x86", false, false, false)
            ),
            obbFiles = listOf(
                ObbEntry("main.obb", "Android/obb/com.example.demo/main.obb", 4000L)
            ),
            installedInfo = null,
            versionComparison = VersionComparison.NEW_INSTALL,
            abiWarning = null
        )

        assertEquals(listOf("base.apk", "arm64.apk"), pkg.selectedSplits.map { it.displayName })
        assertEquals(9000L, pkg.selectedSizeBytes)
    }

    @Test
    fun `maps package installer failure statuses and fallbacks`() {
        assertTrue(BundleInstallerEngine.mapFailureMessage(PackageInstaller.STATUS_FAILURE_ABORTED, null).contains("annulée"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(PackageInstaller.STATUS_FAILURE_BLOCKED, null).contains("bloquée"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(PackageInstaller.STATUS_FAILURE_CONFLICT, null).contains("Conflit"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, null).contains("incompatible"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(PackageInstaller.STATUS_FAILURE_INVALID, null).contains("invalide"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(PackageInstaller.STATUS_FAILURE_STORAGE, null).contains("stockage"))

        assertEquals("Custom error", BundleInstallerEngine.mapFailureMessage(999, "Custom error"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(999, "   ").contains("999"))
        assertTrue(BundleInstallerEngine.mapFailureMessage(999, null).contains("999"))
    }
}
