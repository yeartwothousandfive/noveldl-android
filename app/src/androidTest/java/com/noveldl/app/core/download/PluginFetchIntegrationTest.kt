package com.noveldl.app.core.download

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.noveldl.app.core.network.InMemoryCookiePersistence
import com.noveldl.app.core.network.PersistentCookieJar
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec

@RunWith(AndroidJUnit4::class)
class PluginFetchIntegrationTest {

    private lateinit var context: Context
    private lateinit var server: MockWebServer

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun pluginFetchPersistsResponseCookiesAndSendsThemOnSubsequentRequests() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Set-Cookie", "cf_clearance=integration_clear_token; Path=/")
                .setBody("<article>Chapter One</article>"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("<article>Chapter Two</article>"),
        )

        val cookieJar = PersistentCookieJar(InMemoryCookiePersistence())
        val client = OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .build()
        val keyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()

        val runtime = LnReaderJsRuntime(
            okHttpClient = client,
            userAgentProvider = StaticUserAgentProvider("NovelDL-AndroidTest/1.0"),
            keyValueStore = InMemoryPluginKeyValueStore(),
            json = json,
            pluginSignatureVerifier = PluginSignatureVerifier(keyPair.public),
            dispatcher = Dispatchers.IO,
            context = context,
            allowPrivateNetworkHosts = true,
        )

        val pluginScript = """
            const { fetchText } = require('@libs/fetch');
            class IntegrationPlugin {
                constructor() {
                    this.id = 'integration-fetch';
                    this.name = 'Integration Fetch';
                    this.site = '$baseUrl/';
                    this.version = '1.0.0';
                }
                async parseChapter(chapterPath) {
                    return await fetchText(this.site + chapterPath);
                }
            }
            exports.default = new IntegrationPlugin();
        """.trimIndent()

        runtime.openSession(
            pluginId = "integration-fetch",
            scriptCode = pluginScript,
            allowUnsigned = true,
        ).use { session ->
            val firstHtml = session.parseChapter("ch/1")
            assertTrue(firstHtml.contains("Chapter One"))
            assertTrue(cookieJar.hasClearanceCookie("$baseUrl/ch/1"))

            val secondHtml = session.parseChapter("ch/2")
            assertTrue(secondHtml.contains("Chapter Two"))
        }

        server.takeRequest()
        val secondRequest = server.takeRequest()
        assertEquals(
            "cf_clearance=integration_clear_token",
            secondRequest.getHeader("Cookie"),
        )
    }
}
