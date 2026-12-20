package com.noveldl.app.core.browse

import com.noveldl.app.core.database.entity.InstalledPluginEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NovelUrlMatcherTest {

    private fun plugin(
        id: String,
        name: String,
        site: String,
    ) = InstalledPluginEntity(
        id = id,
        name = name,
        site = site,
        lang = "English",
        version = "1.0.0",
        iconUrl = "",
        scriptPath = "/tmp/$id.js",
        installedAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun normalizeInputUrlHandlesBareHostsAndBlocksUnsafeSchemes() {
        assertEquals(
            "https://example.com/novel/star-forge",
            NovelUrlMatcher.normalizeInputUrl("example.com/novel/star-forge")?.toString(),
        )
        assertEquals(
            "https://www.example.com/book/123?tab=chapters",
            NovelUrlMatcher.normalizeInputUrl("  https://www.example.com/book/123?tab=chapters  ")?.toString(),
        )
        assertNull(NovelUrlMatcher.normalizeInputUrl(""))
        assertNull(NovelUrlMatcher.normalizeInputUrl("not a url"))
        assertNull(NovelUrlMatcher.normalizeInputUrl("javascript:alert(1)"))
        assertNull(NovelUrlMatcher.normalizeInputUrl("file:///etc/passwd"))
    }

    @Test
    fun matchInstalledPluginsRanksExactHostAndBasePathHighest() {
        val plugins = listOf(
            plugin("en-site", "Example EN", "https://example.com/en/"),
            plugin("fr-site", "Example FR", "https://example.com/fr/"),
            plugin("root-site", "Example Root", "https://www.example.com"),
            plugin("other", "Other Site", "https://other.org"),
        )

        val enMatches = NovelUrlMatcher.matchInstalledPlugins(
            rawUrl = "https://example.com/en/novel/star-forge?page=1",
            installedPlugins = plugins,
        )
        assertEquals(2, enMatches.size)
        assertEquals("en-site", enMatches[0].plugin.id)
        assertEquals("novel/star-forge?page=1", enMatches[0].novelPath)
        assertEquals("root-site", enMatches[1].plugin.id)
        assertEquals("/en/novel/star-forge?page=1", enMatches[1].novelPath)

        val noMatch = NovelUrlMatcher.matchInstalledPlugins(
            rawUrl = "https://uninstalled.example.net/book/1",
            installedPlugins = plugins,
        )
        assertTrue(noMatch.isEmpty())
    }

    @Test
    fun matchInstalledPluginsHandlesWwwAndSubdomains() {
        val plugins = listOf(
            plugin("apex", "Apex Novel", "https://novels.example.com/"),
        )

        val wwwMatch = NovelUrlMatcher.matchInstalledPlugins(
            rawUrl = "https://www.novels.example.com/story/abc",
            installedPlugins = plugins,
        )
        assertEquals(1, wwwMatch.size)
        assertEquals("story/abc", wwwMatch[0].novelPath)

        val mobileMatch = NovelUrlMatcher.matchInstalledPlugins(
            rawUrl = "https://m.novels.example.com/story/abc",
            installedPlugins = plugins,
        )
        assertEquals(1, mobileMatch.size)
        assertEquals("story/abc", mobileMatch[0].novelPath)
    }

    @Test
    fun extractNovelPathRespectsTrailingSlashConvention() {
        val url = NovelUrlMatcher.normalizeInputUrl("https://site.test/book/42?ref=home")
        assertNotNull(url)

        assertEquals(
            "book/42?ref=home",
            NovelUrlMatcher.extractNovelPath(url!!, "https://site.test/"),
        )
        assertEquals(
            "/book/42?ref=home",
            NovelUrlMatcher.extractNovelPath(url, "https://site.test"),
        )
    }

    @Test
    fun resolveHttpUrlResolvesRelativeAndProtocolRelativeUrlsSafely() {
        assertEquals(
            "https://site.test/img/cover.jpg",
            NovelUrlMatcher.resolveHttpUrl("/img/cover.jpg", "https://site.test/"),
        )
        assertEquals(
            "https://cdn.site.test/cover.webp",
            NovelUrlMatcher.resolveHttpUrl("//cdn.site.test/cover.webp", "https://site.test"),
        )
        assertEquals(
            "https://other.test/a.png",
            NovelUrlMatcher.resolveHttpUrl("https://other.test/a.png", "https://site.test"),
        )
        assertNull(NovelUrlMatcher.resolveHttpUrl("javascript:alert(1)", "https://site.test"))
        assertNull(NovelUrlMatcher.resolveHttpUrl("   ", "https://site.test"))
    }
}
