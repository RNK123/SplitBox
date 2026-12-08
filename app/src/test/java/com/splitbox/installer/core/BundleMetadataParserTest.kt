package com.splitbox.installer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BundleMetadataParserTest {

    @Test
    fun `parses xapk manifest json`() {
        val raw = """
            {
              "xapk_version": 2,
              "package_name": "com.example.game",
              "name": "Super Game",
              "version_code": "1042",
              "version_name": "2.4.1",
              "min_sdk_version": "24",
              "icon": "icon.png",
              "expansions": [
                {
                  "file": "Android/obb/com.example.game/main.1042.com.example.game.obb",
                  "install_location": "EXTERNAL_STORAGE",
                  "install_path": "/Android/obb/com.example.game/main.1042.com.example.game.obb"
                }
              ]
            }
        """.trimIndent()

        val parsed = BundleMetadataParser.parseXapkManifest(raw)
        assertNotNull(parsed)
        assertEquals("Super Game", parsed!!.appName)
        assertEquals("com.example.game", parsed.packageName)
        assertEquals("2.4.1", parsed.versionName)
        assertEquals(1042L, parsed.versionCode)
        assertEquals(24, parsed.minSdk)
        assertEquals("icon.png", parsed.iconEntryName)
        assertEquals(
            listOf("Android/obb/com.example.game/main.1042.com.example.game.obb" to "Android/obb/com.example.game/main.1042.com.example.game.obb"),
            parsed.obbMappings
        )
    }

    @Test
    fun `parses xapk numeric fields and filters unsafe or blank obb paths`() {
        val raw = """
            {
              "package_name": "   ",
              "name": "",
              "version_code": 9001,
              "min_sdk_version": 28,
              "expansions": [
                { "file": "good.obb", "install_path": "Android/obb/pkg/main.obb" },
                { "file": "evil1.obb", "install_path": "../../etc/evil" },
                { "file": "evil2.obb", "install_path": "Android/obb/../../../escape.obb" },
                { "file": "../evil3.obb", "install_path": "Android/obb/pkg/ok.obb" },
                { "file": "evil4.obb", "install_path": "Android\\obb\\win.obb" },
                { "file": "blank.obb", "install_path": "   " }
              ]
            }
        """.trimIndent()

        val parsed = BundleMetadataParser.parseXapkManifest(raw)
        assertNotNull(parsed)
        assertNull(parsed!!.appName)
        assertNull(parsed.packageName)
        assertEquals(9001L, parsed.versionCode)
        assertEquals(28, parsed.minSdk)
        assertEquals(listOf("good.obb" to "Android/obb/pkg/main.obb"), parsed.obbMappings)
    }

    @Test
    fun `parses apkm info json`() {
        val raw = """
            {
              "apkm_version": 1,
              "app_name": "Example App",
              "pname": "com.example.app",
              "release_version": "5.1.0",
              "versioncode": 50100,
              "min_api": 26
            }
        """.trimIndent()

        val parsed = BundleMetadataParser.parseApkmInfo(raw)
        assertNotNull(parsed)
        assertEquals("Example App", parsed!!.appName)
        assertEquals("com.example.app", parsed.packageName)
        assertEquals("5.1.0", parsed.versionName)
        assertEquals(50100L, parsed.versionCode)
        assertEquals(26, parsed.minSdk)
    }

    @Test
    fun `parses apkm info json with string numbers and blank values`() {
        val raw = """
            {
              "app_name": " ",
              "pname": "com.example.str",
              "release_version": "",
              "versioncode": "777",
              "min_api": "29"
            }
        """.trimIndent()

        val parsed = BundleMetadataParser.parseApkmInfo(raw)
        assertNotNull(parsed)
        assertNull(parsed!!.appName)
        assertEquals("com.example.str", parsed.packageName)
        assertNull(parsed.versionName)
        assertEquals(777L, parsed.versionCode)
        assertEquals(29, parsed.minSdk)
    }

    @Test
    fun `parses sai meta json`() {
        val raw = """
            {
              "package": "org.example.sai",
              "label": "SAI App",
              "version_name": "1.2.3",
              "version_code": 123
            }
        """.trimIndent()

        val parsed = BundleMetadataParser.parseSaiMeta(raw)
        assertNotNull(parsed)
        assertEquals("SAI App", parsed!!.appName)
        assertEquals("org.example.sai", parsed.packageName)
        assertEquals("1.2.3", parsed.versionName)
        assertEquals(123L, parsed.versionCode)
    }

    @Test
    fun `handles empty objects and malformed manifests gracefully`() {
        val emptyXapk = BundleMetadataParser.parseXapkManifest("{}")
        assertNotNull(emptyXapk)
        assertNull(emptyXapk!!.packageName)
        assertTrue(emptyXapk.obbMappings.isEmpty())

        val emptyApkm = BundleMetadataParser.parseApkmInfo("{}")
        assertNotNull(emptyApkm)
        assertNull(emptyApkm!!.versionCode)

        val emptySai = BundleMetadataParser.parseSaiMeta("{}")
        assertNotNull(emptySai)
        assertNull(emptySai!!.appName)

        for (bad in listOf("", "   ", "{not valid json", "[]", "null")) {
            assertNull("XAPK should return null for: $bad", BundleMetadataParser.parseXapkManifest(bad))
            assertNull("APKM should return null for: $bad", BundleMetadataParser.parseApkmInfo(bad))
            assertNull("SAI should return null for: $bad", BundleMetadataParser.parseSaiMeta(bad))
        }
    }
}
