package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.network.BlockedHostException
import com.noveldl.app.core.network.SsrfGuard
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.ui.webview.CloudflareWebViewViewModel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class JsRuntimeFetchBridgeSsrfTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun buildBridge(
        allowPrivateNetworkHosts: Boolean = false,
        maxResponseBytes: Int = JsRuntimeFetchBridge.DEFAULT_MAX_RESPONSE_BYTES,
        dnsResolver: (String) -> Array<InetAddress> = { host ->
            arrayOf(InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
        },
    ): JsRuntimeFetchBridge = JsRuntimeFetchBridge(
        okHttpClient = OkHttpClient.Builder().build(),
        userAgentProvider = StaticUserAgentProvider("NovelDL-Test/1.0"),
        json = json,
        allowPrivateNetworkHosts = allowPrivateNetworkHosts,
        dnsResolver = dnsResolver,
        maxResponseBytes = maxResponseBytes,
    )

    @Test
    fun blocksLocalhostPrivateLinkLocalMulticastIpv6TransitionAndReservedRanges() = runBlocking {
        val bridge = buildBridge()
        val blockedUrls = listOf(
            "http://localhost:8080/admin",
            "http://api.localhost/secret",
            "http://127.0.0.1/status",
            "http://10.0.2.2:8080/dev",
            "http://10.0.0.1/",
            "http://172.16.0.1/",
            "http://192.0.0.1/",
            "http://192.168.1.1/router",
            "http://198.18.0.1/",
            "http://169.254.169.254/latest/meta-data/",
            "http://0.0.0.0/",
            "http://224.0.0.1/",
            "http://[::1]:8080/",
            "http://[fc00::1]/",
            "http://[fe80::1]/",
            "http://[::ffff:127.0.0.1]/",
            "http://[::127.0.0.1]/",
            "http://[::ffff:0:127.0.0.1]/",
            "http://[64:ff9b::127.0.0.1]/",
            "http://[64:ff9b:1::1]/",
            "http://[2002:7f00:1::1]/",
            "http://[2001::1]/",
            "http://[100::1]/",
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
    fun blocksPrivateDnsFailClosedOnDnsErrorOrTimeoutAndAllowsPublicIp() = runBlocking {
        val bridge = buildBridge(
            dnsResolver = { host ->
                when (host) {
                    "internal.example.test" -> arrayOf(
                        InetAddress.getByAddress(host, byteArrayOf(192.toByte(), 168.toByte(), 1, 50)),
                    )
                    "dns-error.example.test" -> throw UnknownHostException("nxdomain")
                    else -> arrayOf(
                        InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                    )
                }
            },
        )

        val blocked = json.decodeFromString<NativeFetchResponse>(
            bridge.execute(json.encodeToString(NativeFetchRequest(url = "https://internal.example.test/novel"))),
        )
        assertFalse(blocked.ok)
        assertEquals("Blocked URL", blocked.error)

        val dnsFailed = json.decodeFromString<NativeFetchResponse>(
            bridge.execute(json.encodeToString(NativeFetchRequest(url = "https://dns-error.example.test/novel"))),
        )
        assertFalse(dnsFailed.ok)
        assertEquals("Blocked URL", dnsFailed.error)

        assertTrue(
            SsrfGuard.isHostBlockedForSsrf(
                host = "slow.example.test",
                dnsResolver = {
                    Thread.sleep(2_000L)
                    arrayOf(InetAddress.getByAddress(it, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)))
                },
                timeoutMs = 50L,
            ),
        )

        val publicIp = InetAddress.getByAddress("93.184.216.34", byteArrayOf(93, 184.toByte(), 216.toByte(), 34))
        assertFalse(SsrfGuard.isPrivateOrReservedAddress(publicIp))
        assertFalse(SsrfGuard.isBlockedHostName("reader.example.com"))
        assertTrue(SsrfGuard.isBlockedHostName("localhost"))
    }

    @Test
    fun networkInterceptorBlocksRedirectToPrivateOrNat64Target() {
        val guarded = SsrfGuard.guardClient(
            client = OkHttpClient.Builder().build(),
            dnsResolver = { host ->
                when (host) {
                    "rebind.example.test" -> arrayOf(
                        InetAddress.getByAddress(host, byteArrayOf(10, 0, 0, 5)),
                    )
                    else -> arrayOf(
                        InetAddress.getByAddress(host, byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                    )
                }
            },
        )
        val networkInterceptor = guarded.networkInterceptors.first()

        val redirectTargets = listOf(
            "http://127.0.0.1/secret",
            "http://[64:ff9b::169.254.169.254]/latest/meta-data/",
            "https://rebind.example.test/admin",
        )
        for (location in redirectTargets) {
            val req = Request.Builder().url("https://reader.example.com/start").build()
            val chain = fakeRedirectChain(req, location)
            val err = runCatching { networkInterceptor.intercept(chain) }.exceptionOrNull()
            assertTrue("Expected redirect to $location to throw BlockedHostException, got $err", err is BlockedHostException)
        }
    }

    @Test
    fun fetchBridgeRejectsOversizedDeclaredAndChunkedResponses() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val bridge = buildBridge(allowPrivateNetworkHosts = true, maxResponseBytes = 64)
            server.enqueue(MockResponse().setResponseCode(200).setBody("a".repeat(128)))
            server.enqueue(MockResponse().setResponseCode(200).setChunkedBody("b".repeat(128), 16))
            server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

            val declaredResp = json.decodeFromString<NativeFetchResponse>(
                bridge.execute(json.encodeToString(NativeFetchRequest(url = server.url("/big").toString()))),
            )
            assertFalse(declaredResp.ok)
            assertEquals("Response Too Large", declaredResp.statusText)

            val chunkedResp = json.decodeFromString<NativeFetchResponse>(
                bridge.execute(json.encodeToString(NativeFetchRequest(url = server.url("/chunked").toString()))),
            )
            assertFalse(chunkedResp.ok)
            assertEquals("Response Too Large", chunkedResp.statusText)

            val smallResp = json.decodeFromString<NativeFetchResponse>(
                bridge.execute(json.encodeToString(NativeFetchRequest(url = server.url("/small").toString()))),
            )
            assertTrue(smallResp.ok)
            assertEquals("ok", smallResp.bodyText)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun novelUrlMatcherAndWebViewGuardEnforceSsrfAndRegistrableDomainCookies() {
        assertNull(NovelUrlMatcher.normalizeInputUrl("http://localhost:8080/novel/test", allowLocalhost = false))
        assertNull(NovelUrlMatcher.normalizeInputUrl("http://sub.localhost/novel/test", allowLocalhost = false))
        assertNull(NovelUrlMatcher.normalizeInputUrl("http://127.0.0.1/novel/test", allowLocalhost = false))
        assertNull(NovelUrlMatcher.normalizeInputUrl("http://192.168.1.1/novel/test", allowLocalhost = false))
        assertNull(NovelUrlMatcher.normalizeInputUrl("http://[::1]:8080/novel/test", allowLocalhost = false))
        assertNull(NovelUrlMatcher.normalizeInputUrl("http://router.local/novel/test", allowLocalhost = false))
        assertNotNull(NovelUrlMatcher.normalizeInputUrl("http://localhost:8080/novel/test", allowLocalhost = true))

        assertTrue(CloudflareWebViewViewModel.isNavigationUrlAllowed("https://reader.example.com/novel"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("https://127.0.0.1/admin"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("http://2130706433/secret"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("http://0x7f000001/secret"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("http://0177.0.0.1/secret"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("http://127.1/secret"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("http://intranet/admin"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("http://[64:ff9b::10.0.0.1]/"))
        assertFalse(CloudflareWebViewViewModel.isNavigationUrlAllowed("javascript:alert(1)"))

        val allowed = CloudflareWebViewViewModel.filterAllowedCookieUrls(
            initialUrl = "https://www.example.com/novel/1",
            candidateUrls = listOf(
                "https://www.example.com/novel/1",
                "https://m.example.com/novel/1",
                "https://other.example.net/login",
                "http://127.0.0.1/admin",
            ),
        )
        assertEquals(
            listOf("https://www.example.com/novel/1", "https://m.example.com/novel/1"),
            allowed,
        )
    }

    @Test
    fun pluginKeyValueStoreIsolatesDelimiterCollisionsEnforcesQuotasAndAllowlistsNamespaces() {
        val store = InMemoryPluginKeyValueStore(
            maxKeyLength = 32,
            maxValueBytes = 64,
            maxEntriesPerPlugin = 2,
            maxBytesPerPlugin = 100,
        )

        // Delimiter collision isolation: plugin "foo" vs "foo::local"
        store.set("foo", "local", "k:1", "\"v1\"", null)
        store.set("foo::local", "local", "k:1", "\"v2\"", null)
        store.clearPlugin("foo")
        assertNull(store.get("foo", "local", "k:1"))
        assertEquals("\"v2\"", store.get("foo::local", "local", "k:1"))

        // Per-value byte cap and per-plugin entry/byte quota enforcement
        store.set("p1", "local", "a", "\"ok\"", null)
        store.set("p1", "local", "too-big", "\"" + "x".repeat(80) + "\"", null)
        assertNull(store.get("p1", "local", "too-big"))

        store.set("p1", "storage", "b", "\"ok2\"", null)
        store.set("p1", "local", "c", "\"third-entry-blocked\"", null)
        assertNull(store.get("p1", "local", "c"))
        assertEquals(listOf("a"), store.getAllKeys("p1", "local"))

        // Runtime storage namespace allowlist rejects arbitrary namespaces
        val runtime = LnReaderJsRuntime(
            okHttpClient = OkHttpClient.Builder().build(),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test/1.0"),
            keyValueStore = store,
            json = json,
        )
        runtime.handleStorageOp(
            "p2",
            """{"op":"set","namespace":"evil::local","key":"k","valueJson":"\"v\""}""",
        )
        assertEquals(
            "",
            runtime.handleStorageOp("p2", """{"op":"get","namespace":"evil::local","key":"k"}"""),
        )
        assertEquals(
            "[]",
            runtime.handleStorageOp("p2", """{"op":"keys","namespace":"evil::local"}"""),
        )
    }

    private fun fakeRedirectChain(request: Request, location: String): Interceptor.Chain =
        object : Interceptor.Chain {
            override fun request(): Request = request
            override fun proceed(request: Request): Response = Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(302)
                .message("Found")
                .header("Location", location)
                .body("".toResponseBody())
                .build()

            override fun connection(): Connection? = null
            override fun call(): Call = error("unused")
            override fun connectTimeoutMillis(): Int = 1000
            override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun readTimeoutMillis(): Int = 1000
            override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
            override fun writeTimeoutMillis(): Int = 1000
            override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        }
}
