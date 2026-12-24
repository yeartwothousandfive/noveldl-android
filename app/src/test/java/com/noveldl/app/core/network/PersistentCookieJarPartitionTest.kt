package com.noveldl.app.core.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersistentCookieJarPartitionTest {

    @Test
    fun cookiesArePartitionedByRegistrableDomain() {
        var now = 1_000_000L
        val persistence = InMemoryCookiePersistence()
        val jar = PersistentCookieJar(persistence = persistence, clock = { now })

        val urlA = "https://novel.source-a.com/chapter/1".toHttpUrl()
        val urlB = "https://novel.source-b.com/chapter/1".toHttpUrl()

        jar.importCookieHeader(urlA.toString(), "cf_clearance=a-cookie; session=a-session")
        jar.importCookieHeader(urlB.toString(), "cf_clearance=b-cookie; session=b-session")

        val cookiesA = jar.loadForRequest(urlA)
        assertEquals(2, cookiesA.size)
        assertEquals("a-cookie", cookiesA.first { it.name == "cf_clearance" }.value)
        assertEquals("a-session", cookiesA.first { it.name == "session" }.value)
        assertTrue(cookiesA.none { it.name == "b-cookie" || it.name == "b-session" })

        val cookiesB = jar.loadForRequest(urlB)
        assertEquals(2, cookiesB.size)
        assertEquals("b-cookie", cookiesB.first { it.name == "cf_clearance" }.value)
        assertEquals("b-session", cookiesB.first { it.name == "session" }.value)
        assertTrue(cookiesB.none { it.name == "a-cookie" || it.name == "a-session" })
    }

    @Test
    fun sameRegistrableDomainSharesCookies() {
        var now = 1_000_000L
        val persistence = InMemoryCookiePersistence()
        val jar = PersistentCookieJar(persistence = persistence, clock = { now })

        val url1 = "https://a.novel.example.com/chapter/1".toHttpUrl()
        val url2 = "https://b.novel.example.com/chapter/1".toHttpUrl()

        val sharedDomainCookie = Cookie.Builder()
            .name("cf_clearance")
            .value("shared-cookie")
            .domain("novel.example.com")
            .path("/")
            .expiresAt(now + 86_400_000)
            .build()
        jar.saveFromResponse(url1, listOf(sharedDomainCookie))

        assertEquals(1, jar.loadForRequest(url1).size)
        assertEquals(1, jar.loadForRequest(url2).size)
        assertEquals("shared-cookie", jar.loadForRequest(url2).first().value)
    }

    @Test
    fun ipAddressesArePartitionedPerHost() {
        var now = 1_000_000L
        val persistence = InMemoryCookiePersistence()
        val jar = PersistentCookieJar(persistence = persistence, clock = { now })

        val url1 = "https://127.0.0.1/chapter/1".toHttpUrl()
        val url2 = "https://127.0.0.2/chapter/1".toHttpUrl()

        jar.importCookieHeader(url1.toString(), "local=cookie1")
        jar.importCookieHeader(url2.toString(), "local=cookie2")

        assertEquals(1, jar.loadForRequest(url1).size)
        assertEquals("cookie1", jar.loadForRequest(url1).first().value)
        assertEquals(1, jar.loadForRequest(url2).size)
        assertEquals("cookie2", jar.loadForRequest(url2).first().value)
    }

    @Test
    fun expiredCookiesArePrunedPerPartition() {
        var now = 1_000_000L
        val persistence = InMemoryCookiePersistence()
        val jar = PersistentCookieJar(persistence = persistence, clock = { now })

        val urlA = "https://novel.source-a.com/chapter/1".toHttpUrl()
        val urlB = "https://novel.source-b.com/chapter/1".toHttpUrl()
        jar.importCookieHeader(urlA.toString(), "a=1")
        jar.importCookieHeader(urlB.toString(), "b=2")

        // Advance past the default 24h TTL: all cookies expire, both partitions pruned.
        now += 25L * 60L * 60L * 1000L
        assertTrue(jar.loadForRequest(urlA).isEmpty())
        assertTrue(jar.loadForRequest(urlB).isEmpty())
    }
}
