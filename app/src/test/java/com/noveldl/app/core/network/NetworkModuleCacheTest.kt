package com.noveldl.app.core.network

import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.runtime.JsRuntimeFetchBridge
import com.noveldl.app.core.plugin.runtime.NativeFetchRequest
import com.noveldl.app.core.plugin.runtime.NativeFetchResponse
import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NetworkModuleCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun buildClient(): Pair<okhttp3.OkHttpClient, TestContext> {
        val filesDir = tempFolder.newFolder("files-${System.nanoTime()}")
        val cacheDir = tempFolder.newFolder("cache-${System.nanoTime()}")
        val context = TestContext(filesDirOverride = filesDir, cacheDirOverride = cacheDir)
        val client = NetworkModule.provideOkHttpClient(
            context = context,
            cookieJar = PersistentCookieJar(InMemoryCookiePersistence()),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            appLogger = AppLogger(context),
        )
        return client to context
    }

    @Test
    fun provideOkHttpClientConfiguresSizeCappedDiskCache() {
        val (client, context) = buildClient()
        try {
            val cache = client.cache
            assertNotNull("Expected OkHttpClient to have a disk cache", cache)
            assertEquals(NetworkModule.HTTP_CACHE_MAX_SIZE_BYTES, cache!!.maxSize())
            assertEquals(File(context.cacheDir, NetworkModule.HTTP_CACHE_DIR_NAME), cache.directory)
        } finally {
            client.cache?.close()
        }
    }

    @Test
    fun fetchBridgeDoesNotForceMaxAgeZeroAndServesCacheableResponsesFromCache() = runBlocking {
        val (client, _) = buildClient()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Cache-Control", "public, max-age=60")
                    .setBody("cached-catalog-payload"),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("fresh-catalog-payload"),
            )

            val bridge = JsRuntimeFetchBridge(
                okHttpClient = client,
                userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
                json = json,
                allowPrivateNetworkHosts = true,
            )
            val url = server.url("/catalog/page/1").toString()

            val firstJson = bridge.execute(json.encodeToString(NativeFetchRequest(url = url)))
            val first = json.decodeFromString<NativeFetchResponse>(firstJson)
            assertTrue(first.ok)
            assertEquals("cached-catalog-payload", first.bodyText)

            val recordedFirst = server.takeRequest()
            assertNull(
                "Default plugin fetch must not force Cache-Control: max-age=0",
                recordedFirst.getHeader("Cache-Control"),
            )

            // Second request should be served from OkHttp's disk cache without hitting origin.
            val secondJson = bridge.execute(json.encodeToString(NativeFetchRequest(url = url)))
            val second = json.decodeFromString<NativeFetchResponse>(secondJson)
            assertTrue(second.ok)
            assertEquals("cached-catalog-payload", second.bodyText)
            assertEquals(1, server.requestCount)

            // Explicit per-request Cache-Control: no-cache bypasses the cache.
            val bypassJson = bridge.execute(
                json.encodeToString(
                    NativeFetchRequest(
                        url = url,
                        headers = mapOf("Cache-Control" to "no-cache"),
                    ),
                ),
            )
            val bypassed = json.decodeFromString<NativeFetchResponse>(bypassJson)
            assertTrue(bypassed.ok)
            assertEquals("fresh-catalog-payload", bypassed.bodyText)
            assertEquals(2, server.requestCount)
            assertEquals("no-cache", server.takeRequest().getHeader("Cache-Control"))
        } finally {
            client.cache?.close()
        }
    }
}
