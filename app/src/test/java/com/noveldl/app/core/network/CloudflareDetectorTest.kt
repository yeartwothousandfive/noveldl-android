package com.noveldl.app.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareDetectorTest {

    @Test
    fun detectsCfMitigatedHeader() {
        val signal = CloudflareDetector.detectChallenge(
            url = "https://example.com/novel/1",
            statusCode = 403,
            headers = mapOf("cf-mitigated" to "challenge", "server" to "cloudflare"),
            body = "<html><body>Blocked</body></html>",
        )
        assertNotNull(signal)
        assertEquals(403, signal!!.httpStatus)
        assertEquals("https://example.com/novel/1", signal.url)
    }

    @Test
    fun detectsTurnstileChallengeEvenOn200Status() {
        val signal = CloudflareDetector.detectChallenge(
            url = "https://example.com/search",
            statusCode = 200,
            headers = emptyMap(),
            body = "<html><head><title>Just a moment...</title></head><body><div class=\"cf-turnstile\"></div></body></html>",
        )
        assertNotNull(signal)
        assertEquals(403, signal!!.httpStatus)
    }

    @Test
    fun ignoresNormalHtmlAndNonCloudflare404() {
        val okPage = CloudflareDetector.detectChallenge(
            url = "https://example.com/novel/star-forge",
            statusCode = 200,
            headers = mapOf("server" to "cloudflare"),
            body = "<html><head><title>Star Forge - Chapter 1</title></head><body><p>Hello world</p></body></html>",
        )
        assertNull(okPage)

        val notFound = CloudflareDetector.detectChallenge(
            url = "https://example.com/missing",
            statusCode = 404,
            headers = mapOf("server" to "nginx"),
            body = "<html><head><title>404 Not Found</title></head><body>Missing</body></html>",
        )
        assertNull(notFound)
    }

    @Test
    fun detectsChallengeTitlesAccurately() {
        assertTrue(CloudflareDetector.isChallengePageTitle("Just a moment..."))
        assertTrue(CloudflareDetector.isChallengePageTitle("Attention Required! | Cloudflare"))
        assertTrue(CloudflareDetector.isChallengePageTitle("Bot Verification"))
        assertFalse(CloudflareDetector.isChallengePageTitle("Star Forge - Read Online"))
        assertFalse(CloudflareDetector.isChallengePageTitle(null))
        assertFalse(CloudflareDetector.isChallengePageTitle(""))
    }
}
