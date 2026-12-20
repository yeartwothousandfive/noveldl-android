package com.noveldl.app.core.plugin.repository

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginManifestParserAndVersionTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    @Test
    fun normalizeRepositoryUrlRewritesGithubBlobToRaw() {
        val blobUrl = "https://github.com/example-org/example-plugins/blob/v3.0.0/dist/plugins.min.json"
        val normalized = PluginManifestParser.normalizeRepositoryUrl(blobUrl)
        assertEquals(
            "https://raw.githubusercontent.com/example-org/example-plugins/v3.0.0/dist/plugins.min.json",
            normalized,
        )
        assertEquals(
            "example-org/example-plugins",
            PluginManifestParser.deriveRepositoryName(normalized),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun normalizeRepositoryUrlRejectsFileScheme() {
        PluginManifestParser.normalizeRepositoryUrl("file:///sdcard/plugins.min.json")
    }

    @Test
    fun parseManifestDeduplicatesByKeepingHighestVersionAndFiltersInvalidEntries() {
        val raw = """
            [
              {
                "id": "demo-source",
                "name": "Demo Source",
                "site": "https://demo.example",
                "lang": "English",
                "version": "1.2.0",
                "url": "https://cdn.example/demo-1.2.0.js",
                "iconUrl": "https://cdn.example/demo.png",
                "unknownExtraField": true
              },
              {
                "id": "demo-source",
                "name": "Demo Source",
                "site": "https://demo.example",
                "lang": "English",
                "version": "1.10.0",
                "url": "https://cdn.example/demo-1.10.0.js",
                "iconUrl": "https://cdn.example/demo.png"
              },
              {
                "id": "bad-scheme",
                "name": "Bad Scheme",
                "site": "https://evil.example",
                "lang": "English",
                "version": "1.0.0",
                "url": "javascript:alert(1)"
              }
            ]
        """.trimIndent()

        val parsed = PluginManifestParser.parseManifest(raw, json)
        assertEquals(1, parsed.size)
        assertEquals("demo-source", parsed[0].id)
        assertEquals("1.10.0", parsed[0].version)
        assertEquals("https://cdn.example/demo-1.10.0.js", parsed[0].url)
    }

    @Test
    fun semanticVersionComparisonHandlesMultiDigitAndPrerelease() {
        assertTrue(PluginVersionComparator.isNewer("2.10.0", "2.2.0"))
        assertFalse(PluginVersionComparator.isNewer("2.2.0", "2.10.0"))
        assertTrue(PluginVersionComparator.isNewer("1.0.0", "1.0.0-beta.2"))
        assertTrue(PluginVersionComparator.isNewer("1.0.0-beta.10", "1.0.0-beta.2"))
        assertEquals(0, PluginVersionComparator.compare("v1.2", "1.2.0"))
    }
}
