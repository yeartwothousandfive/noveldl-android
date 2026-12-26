package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.network.StaticUserAgentProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class JsRuntimeFetchBridgeSsrfTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun buildBridge(
        dnsResolver: (String) -> Array<InetAddress> = { host ->
            arrayOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
        },
    ): JsRuntimeFetchBridge = JsRuntimeFetchBridge(
        okHttpClient = OkHttpClient.Builder().build(),
        userAgentProvider = StaticUserAgentProvider("NovelDL-Test/1.0"),
        json = json,
        allowPrivateNetworkHosts = false,
        dnsResolver = dnsResolver,
    )

    @Test
    fun blocksLocalhostPrivateLinkLocalMulticastAndIpv6Loopback() = runBlocking {
        val bridge = buildBridge()
        val blockedUrls = listOf(
            "http://localhost:8080/admin",
            "http://api.localhost/secret",
            "http://127.0.0.1/status",
            "http://10.0.2.2:8080/dev",
            "http://10.0.0.1/",
            "http://172.16.0.1/",
            "http://192.168.1.1/router",
            "http://169.254.169.254/latest/meta-data/",
            "http://0.0.0.0/",
            "http://224.0.0.1/",
            "http://[::1]:8080/",
            "http://[fc00::1]/",
            "http://[fe80::1]/",
            "http://[::ffff:127.0.0.1]/",
        )

        for (url in blockedUrls) {
            val raw = bridge.execute(json.encodeToString(NativeFetchRequest(url = url)))
            val response = json.decodeFromString<NativeFetchResponse>(raw)
            assertFalse("Expected $url to be blocked", response.ok)
            assertEquals("Blocked URL", response.statusText)
            assertEquals("Blocked URL", response.error)
        }
    }

    @Test
    fun blocksDomainResolvingToPrivateIpAndAllowsPublicIpClassification() = runBlocking {
        val bridge = buildBridge(
            dnsResolver = { host ->
                when (host) {
                    "internal.example.test" -> arrayOf(
                        InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 168.toByte(), 1, 50)),
                    )
                    else -> arrayOf(
                        InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                    )
                }
            },
        )

        val blockedRaw = bridge.execute(
            json.encodeToString(NativeFetchRequest(url = "https://internal.example.test/novel")),
        )
        val blocked = json.decodeFromString<NativeFetchResponse>(blockedRaw)
        assertFalse(blocked.ok)
        assertEquals("Blocked URL", blocked.error)

        val publicIp = InetAddress.getByAddress("93.184.216.34", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        assertFalse(SsrfGuard.isPrivateOrReservedAddress(publicIp))
        assertFalse(SsrfGuard.isBlockedHostName("reader.example.com"))
        assertTrue(SsrfGuard.isBlockedHostName("localhost"))
    }

    @Test
    fun novelUrlMatcherGatesLocalhostByFlag() {
        assertNull(
            NovelUrlMatcher.normalizeInputUrl(
                rawInput = "http://localhost:8080/novel/test",
                allowLocalhost = false,
            ),
        )
        assertNull(
            NovelUrlMatcher.normalizeInputUrl(
                rawInput = "http://sub.localhost/novel/test",
                allowLocalhost = false,
            ),
        )
        assertNotNull(
            NovelUrlMatcher.normalizeInputUrl(
                rawInput = "http://localhost:8080/novel/test",
                allowLocalhost = true,
            ),
        )
    }
}
