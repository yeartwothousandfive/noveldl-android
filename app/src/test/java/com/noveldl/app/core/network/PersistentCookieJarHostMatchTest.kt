package com.noveldl.app.core.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentCookieJarHostMatchTest {

    @Test
    fun importedCookiesAreHostOnlyAndDoNotMatchSubdomainsOrParent() {
        val jar = PersistentCookieJar()
        val exactUrl = "https://reader.example.com/chapter/1".toHttpUrl()
        val subUrl = "https://cdn.reader.example.com/chapter/1".toHttpUrl()
        val siblingUrl = "https://other.example.com/chapter/1".toHttpUrl()
        val parentUrl = "https://example.com/chapter/1".toHttpUrl()

        jar.importCookieHeader(exactUrl.toString(), "cf_clearance=strict_token; session=abc")

        val exactCookies = jar.loadForRequest(exactUrl)
        assertEquals(2, exactCookies.size)
        assertTrue(exactCookies.all { it.hostOnly })
        assertTrue(exactCookies.all { it.domain == "reader.example.com" })

        assertTrue(jar.loadForRequest(subUrl).isEmpty())
        assertTrue(jar.loadForRequest(siblingUrl).isEmpty())
        assertTrue(jar.loadForRequest(parentUrl).isEmpty())
    }

    @Test
    fun importRejectsParentDomainExplicitParameterAndDomainAttribute() {
        val jar = PersistentCookieJar()
        val url = "https://reader.example.com/novel/1".toHttpUrl()

        jar.importCookieHeader(
            urlString = url.toString(),
            rawCookieHeader = "cf_clearance=leaked",
            cookieDomain = "example.com",
        )
        assertTrue(jar.loadForRequest(url).isEmpty())

        jar.importCookieHeader(
            urlString = url.toString(),
            rawCookieHeader = "cf_clearance=leaked; Domain=.example.com; Path=/",
        )
        assertTrue(jar.loadForRequest(url).isEmpty())

        jar.importCookieHeader(
            urlString = url.toString(),
            rawCookieHeader = "cf_clearance=ok_token; Domain=reader.example.com; Path=/; Secure",
            cookieDomain = "reader.example.com",
        )
        val loaded = jar.loadForRequest(url)
        assertEquals(1, loaded.size)
        assertEquals("cf_clearance", loaded.first().name)
        assertEquals("ok_token", loaded.first().value)
        assertTrue(loaded.first().hostOnly)
    }
}
