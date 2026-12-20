package com.noveldl.app.core.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentCookieJarTest {

    @Test
    fun importsWebViewCookieHeaderAndPersistsAcrossRestarts() {
        var now = 1_000_000L
        val persistence = InMemoryCookiePersistence()
        val jar1 = PersistentCookieJar(persistence = persistence, clock = { now })

        val url = "https://novel.example.com/chapter/1".toHttpUrl()
        jar1.importCookieHeader(url.toString(), "cf_clearance=abc123; session_id=xyz789")

        val loaded = jar1.loadForRequest(url)
        assertEquals(2, loaded.size)
        assertEquals("abc123", loaded.first { it.name == "cf_clearance" }.value)

        // Recreate jar backed by the same persistence store to verify persistence across restarts.
        val jar2 = PersistentCookieJar(persistence = persistence, clock = { now })
        val reloaded = jar2.loadForRequest(url)
        assertEquals(2, reloaded.size)
        assertEquals("xyz789", reloaded.first { it.name == "session_id" }.value)

        // Advance past default TTL (24h) and verify expired cookies are pruned.
        now += 25L * 60L * 60L * 1000L
        assertTrue(jar2.loadForRequest(url).isEmpty())
    }

    @Test
    fun clearForHostOnlyClearsMatchingDomain() {
        val jar = PersistentCookieJar()
        val urlA = "https://alpha.example.com/".toHttpUrl()
        val urlB = "https://beta.example.com/".toHttpUrl()

        jar.importCookieHeader(urlA.toString(), "a=1")
        jar.importCookieHeader(urlB.toString(), "b=2")

        jar.clearForHost("alpha.example.com")

        assertTrue(jar.loadForRequest(urlA).isEmpty())
        assertEquals(1, jar.loadForRequest(urlB).size)
    }

    @Test
    fun hasClearanceCookieAndCookieHeaderForUrlWork() {
        val jar = PersistentCookieJar()
        val url = "https://novel.example.com/book/1"
        assertFalse(jar.hasClearanceCookie(url))
        assertEquals("", jar.cookieHeaderForUrl(url))

        jar.importCookieHeader(url, "session=ok; cf_clearance=token_123")
        assertTrue(jar.hasClearanceCookie(url))
        assertTrue(jar.cookieHeaderForUrl(url).contains("cf_clearance=token_123"))
        assertTrue(jar.cookieHeaderForUrl(url).contains("session=ok"))
    }
}
