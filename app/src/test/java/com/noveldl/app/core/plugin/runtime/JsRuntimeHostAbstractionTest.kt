package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsRuntimeHostAbstractionTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private fun createRuntime(fakeHost: FakeJsRuntimeHost): LnReaderJsRuntime {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val keyPair = kpg.generateKeyPair()
        return LnReaderJsRuntime(
            okHttpClient = OkHttpClient.Builder().build(),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = InMemoryPluginKeyValueStore(),
            json = json,
            pluginSignatureVerifier = PluginSignatureVerifier(keyPair.public),
            dispatcher = Dispatchers.IO,
            hostFactory = JsRuntimeHostFactory { fakeHost },
        )
    }

    @Test
    fun openSessionConfiguresHostLimitsBridgesAndExecutesCallsWithoutQuickJs() = runBlocking {
        val fakeHost = FakeJsRuntimeHost(
            onEvaluateString = { script, filename ->
                when {
                    script.startsWith("__loadPlugin(") -> {
                        assertEquals("fake-plugin.js", filename)
                        """{"id":"fake-plugin","name":"Fake Plugin","version":"1.0.0","site":"https://example.com","icon":""}"""
                    }
                    script.startsWith("__invokeResolveUrl(") -> {
                        assertEquals("fake-plugin-call.js", filename)
                        """{"__ok":true,"data":"https://example.com/novel/1"}"""
                    }
                    else -> error("Unexpected evaluation: $script")
                }
            },
        )
        val runtime = createRuntime(fakeHost)

        runtime.openSession("fake-plugin", "exports.default = {};", allowUnsigned = true).use { session ->
            assertEquals(LnReaderJsRuntime.MEMORY_LIMIT_BYTES, fakeHost.memoryLimit)
            assertEquals(LnReaderJsRuntime.MAX_STACK_SIZE_BYTES, fakeHost.maxStackSize)
            assertEquals(
                setOf("__native_dom", "__native_unescape", "__native_storage"),
                fakeHost.syncFunctions.keys,
            )
            assertEquals(setOf("__native_fetch"), fakeHost.asyncFunctions.keys)
            assertEquals(listOf("noveldl-bootstrap.js"), fakeHost.evaluatedScriptFilenames)
            assertEquals("Fake Plugin", session.metadata.name)

            val resolved = session.resolveUrl("/novel/1", isNovel = true)
            assertEquals("https://example.com/novel/1", resolved)
        }

        assertTrue(fakeHost.isClosed)
        assertEquals(1, fakeHost.closeCount)
    }

    @Test
    fun jsEvaluationExceptionIsMappedToPluginRuntimeExceptionWithStack() = runBlocking {
        val fakeHost = FakeJsRuntimeHost(
            onEvaluateString = { script, _ ->
                if (script.startsWith("__loadPlugin(")) {
                    """{"id":"err-plugin","name":"Err Plugin","version":"1.0.0","site":"https://example.com","icon":""}"""
                } else {
                    throw JsEvaluationException("TypeError: boom\n    at parseChapter (err-plugin.js:12)")
                }
            },
        )
        val runtime = createRuntime(fakeHost)

        var thrown: PluginRuntimeException? = null
        try {
            runtime.openSession("err-plugin", "exports.default = {};", allowUnsigned = true).use { session ->
                session.parseChapter("/ch/1")
            }
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected PluginRuntimeException", thrown != null)
        assertEquals("TypeError: boom", thrown!!.message)
        assertEquals("at parseChapter (err-plugin.js:12)", thrown.jsStack)
        assertTrue(fakeHost.isClosed)
    }

    @Test
    fun initializationFailureClosesHost() = runBlocking {
        val fakeHost = FakeJsRuntimeHost(
            onEvaluateString = { _, _ -> throw JsEvaluationException("SyntaxError: unexpected token") },
        )
        val runtime = createRuntime(fakeHost)

        var thrown: PluginRuntimeException? = null
        try {
            runtime.openSession("broken-plugin", "bad js", allowUnsigned = true)
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected PluginRuntimeException", thrown != null)
        assertTrue(thrown!!.message!!.contains("broken-plugin"))
        assertTrue(fakeHost.isClosed)
        assertEquals(1, fakeHost.closeCount)
    }

    private class FakeJsRuntimeHost(
        private val onEvaluateString: (script: String, filename: String) -> String,
    ) : JsRuntimeHost {
        override var memoryLimit: Long = 0L
        override var maxStackSize: Long = 0L
        override var isClosed: Boolean = false
            private set

        var closeCount: Int = 0
            private set
        val syncFunctions = linkedMapOf<String, (String) -> String>()
        val asyncFunctions = linkedMapOf<String, suspend (String) -> String>()
        val evaluatedScriptFilenames = mutableListOf<String>()

        override fun function(name: String, impl: (String) -> String) {
            syncFunctions[name] = impl
        }

        override fun asyncFunction(name: String, impl: suspend (String) -> String) {
            asyncFunctions[name] = impl
        }

        override suspend fun evaluateScript(script: String, filename: String) {
            evaluatedScriptFilenames += filename
        }

        override suspend fun evaluateString(script: String, filename: String): String =
            onEvaluateString(script, filename)

        override fun close() {
            closeCount++
            isClosed = true
        }
    }
}
