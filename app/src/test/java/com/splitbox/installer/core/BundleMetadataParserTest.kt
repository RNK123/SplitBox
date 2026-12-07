package com.splitbox.installer.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
                  "install_path": "Android/obb/com.example.game/main.1042.com.example.game.obb"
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
        assertEquals(1, parsed.obbMappings.size)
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
}
