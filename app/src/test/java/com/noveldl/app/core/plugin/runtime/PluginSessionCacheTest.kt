package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class PluginSessionCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private class TrackingFakeHost(
        val id: Int,
        private val onCall: suspend (script: String) -> String,
    ) : JsRuntimeHost {
        override var memoryLimit: Long = 0L
        override var maxStackSize: Long = 0L
        override var isClosed: Boolean = false
            private set

        val closeCount = AtomicInteger(0)

        override fun function(name: String, impl: (String) -> String) = Unit
        override fun asyncFunction(name: String, impl: suspend (String) -> String) = Unit
        override suspend fun evaluateScript(script: String, filename: String) = Unit
        override suspend fun evaluateString(script: String, filename: String): String = onCall(script)
        override fun close() {
            closeCount.incrementAndGet()
            isClosed = true
        }
    }

    private fun createRuntime(
        maxCachedSessions: Int = 4,
        onCall: suspend (hostId: Int, script: String) -> String = { _, script ->
            if (script.startsWith("__loadPlugin(")) {
                """{"id":"p","name":"P","version":"1.0.0","site":"https://example.test","icon":""}"""
            } else {
                """{"__ok":true,"data":"https://example.test/resolved"}"""
            }
        },
    ): Triple<LnReaderJsRuntime, AtomicInteger, CopyOnWriteArrayList<TrackingFakeHost>> {
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val pair = kpg.generateKeyPair()
        val createdCount = AtomicInteger(0)
        val hosts = CopyOnWriteArrayList<TrackingFakeHost>()
        val runtime = LnReaderJsRuntime(
            okHttpClient = OkHttpClient.Builder().build(),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = InMemoryPluginKeyValueStore(),
            json = json,
            pluginSignatureVerifier = PluginSignatureVerifier(pair.public),
            dispatcher = Dispatchers.IO,
            hostFactory = JsRuntimeHostFactory {
                val id = createdCount.incrementAndGet()
                TrackingFakeHost(id) { script -> onCall(id, script) }.also { hosts += it }
            },
            maxCachedSessions = maxCachedSessions,
        )
        return Triple(runtime, createdCount, hosts)
    }

    @Test
    fun withCachedSessionReusesWarmHostAcrossCalls() = runBlocking {
        val (runtime, createdCount, hosts) = createRuntime()

        val first = runtime.withCachedSession("demo", "script-v1", allowUnsigned = true) { session ->
            session.resolveUrl("/a")
        }
        val second = runtime.withCachedSession("demo", "script-v1", allowUnsigned = true) { session ->
            session.resolveUrl("/b")
        }

        assertEquals("https://example.test/resolved", first)
        assertEquals("https://example.test/resolved", second)
        assertEquals(1, createdCount.get())
        assertEquals(1, runtime.cachedSessionCount())
        assertFalse(hosts.single().isClosed)

        runtime.closeCachedSessions()
        assertEquals(0, runtime.cachedSessionCount())
        assertTrue(hosts.single().isClosed)
    }

    @Test
    fun invalidateSessionClosesOldHostAndRecreatesOnNextCall() = runBlocking {
        val (runtime, createdCount, hosts) = createRuntime()

        runtime.withCachedSession("demo", "script-v1", allowUnsigned = true) { it.resolveUrl("/a") }
        assertEquals(1, createdCount.get())

        runtime.invalidateSession("demo")
        assertTrue(hosts[0].isClosed)
        assertEquals(0, runtime.cachedSessionCount())

        runtime.withCachedSession("demo", "script-v1", allowUnsigned = true) { it.resolveUrl("/b") }
        assertEquals(2, createdCount.get())
        assertFalse(hosts[1].isClosed)
        runtime.closeCachedSessions()
    }

    @Test
    fun lruEvictionBoundsCachedSessionsAndClosesEvictedHost() = runBlocking {
        val (runtime, createdCount, hosts) = createRuntime(maxCachedSessions = 2)

        runtime.withCachedSession("p1", "s1", allowUnsigned = true) { it.resolveUrl("/1") }
        runtime.withCachedSession("p2", "s2", allowUnsigned = true) { it.resolveUrl("/2") }
        // Touch p1 so p2 becomes least-recently-used.
        runtime.withCachedSession("p1", "s1", allowUnsigned = true) { it.resolveUrl("/1b") }
        runtime.withCachedSession("p3", "s3", allowUnsigned = true) { it.resolveUrl("/3") }

        assertEquals(3, createdCount.get())
        assertEquals(2, runtime.cachedSessionCount())
        assertFalse("p1 should remain cached", hosts[0].isClosed)
        assertTrue("p2 should be evicted and closed", hosts[1].isClosed)
        assertFalse("p3 should remain cached", hosts[2].isClosed)
        runtime.closeCachedSessions()
    }

    @Test
    fun invalidateDuringActiveCallDefersCloseUntilCallCompletes() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val (runtime, _, hosts) = createRuntime { _, script ->
            if (script.startsWith("__loadPlugin(")) {
                """{"id":"demo","name":"Demo","version":"1.0.0","site":"https://example.test","icon":""}"""
            } else {
                entered.complete(Unit)
                proceed.await()
                """{"__ok":true,"data":"https://example.test/ok"}"""
            }
        }

        val activeJob = async {
            runtime.withCachedSession("demo", "s1", allowUnsigned = true) { it.resolveUrl("/slow") }
        }
        entered.await()

        runtime.invalidateSession("demo")
        assertFalse("Host must stay open while call is still in-flight", hosts.single().isClosed)

        proceed.complete(Unit)
        assertEquals("https://example.test/ok", activeJob.await())
        assertTrue("Host must close immediately after in-flight call finishes", hosts.single().isClosed)
        assertEquals(1, hosts.single().closeCount.get())
    }

    @Test
    fun concurrentCallsShareCachedSessionSafely() = runBlocking {
        val (runtime, createdCount, hosts) = createRuntime()
        // Warm cache first.
        runtime.withCachedSession("demo", "s1", allowUnsigned = true) { it.resolveUrl("/warm") }

        val results = (1..8).map { i ->
            async(Dispatchers.Default) {
                runtime.withCachedSession("demo", "s1", allowUnsigned = true) { session ->
                    session.resolveUrl("/item/$i")
                }
            }
        }.awaitAll()

        assertEquals(8, results.size)
        assertTrue(results.all { it == "https://example.test/resolved" })
        assertEquals(1, createdCount.get())
        assertFalse(hosts.single().isClosed)
        runtime.closeCachedSessions()
    }

    @Test
    fun cachedSessionRejectsUnsignedCallWhenAllowUnsignedIsFalse() = runBlocking {
        val (runtime, _, _) = createRuntime()
        runtime.withCachedSession("demo", "s1", allowUnsigned = true) { it.resolveUrl("/ok") }

        var rejected: Throwable? = null
        try {
            runtime.withCachedSession("demo", "s1", signature = null, allowUnsigned = false) {
                it.resolveUrl("/blocked")
            }
        } catch (e: PluginRuntimeException) {
            rejected = e
        }

        assertTrue("Expected PluginRuntimeException for missing signature", rejected is PluginRuntimeException)
        runtime.closeCachedSessions()
    }

    @Test
    fun repositoryManagerCachesPluginScriptAndEvictsOnUninstall() = runBlocking {
        val installedDao = object : InstalledPluginDao {
            val items = MutableStateFlow<List<InstalledPluginEntity>>(emptyList())
            override fun observeAll(): Flow<List<InstalledPluginEntity>> = items
            override suspend fun getAll(): List<InstalledPluginEntity> = items.value
            override suspend fun getById(id: String): InstalledPluginEntity? = items.value.firstOrNull { it.id == id }
            override suspend fun upsert(plugin: InstalledPluginEntity) {
                items.value = items.value.filterNot { it.id == plugin.id } + plugin
            }
            override suspend fun clearSourceRepo(repoId: Long) = Unit
            override suspend fun deleteById(id: String) {
                items.value = items.value.filterNot { it.id == id }
            }
        }
        val repoDao = object : PluginRepositoryDao {
            override fun observeAll(): Flow<List<PluginRepositoryEntity>> = MutableStateFlow(emptyList())
            override suspend fun getAllEnabled(): List<PluginRepositoryEntity> = emptyList()
            override suspend fun getById(id: Long): PluginRepositoryEntity? = null
            override suspend fun getByUrl(url: String): PluginRepositoryEntity? = null
            override suspend fun insert(repository: PluginRepositoryEntity): Long = 1L
            override suspend fun update(repository: PluginRepositoryEntity) = Unit
            override suspend fun setEnabled(id: Long, enabled: Boolean) = Unit
            override suspend fun markSynced(id: Long, pluginCount: Int, syncedAt: Long) = Unit
            override suspend fun markError(id: Long, error: String) = Unit
            override suspend fun deleteById(id: Long) = Unit
        }
        val availableDao = object : AvailablePluginDao {
            override fun observeAllFromEnabledRepos(): Flow<List<AvailablePluginEntity>> = MutableStateFlow(emptyList())
            override suspend fun getEnabledByPluginId(pluginId: String): List<AvailablePluginEntity> = emptyList()
            override suspend fun getByRepoId(repoId: Long): List<AvailablePluginEntity> = emptyList()
            override suspend fun deleteByRepoId(repoId: Long) = Unit
            override suspend fun insertAll(plugins: List<AvailablePluginEntity>) = Unit
        }

        val (runtime, _, hosts) = createRuntime()
        val scriptStorage = PluginScriptStorage(tempFolder.newFolder("scripts"))
        val manager = PluginRepositoryManager(
            repositoryDao = repoDao,
            availablePluginDao = availableDao,
            installedPluginDao = installedDao,
            okHttpClient = OkHttpClient.Builder().build(),
            scriptStorage = scriptStorage,
            keyValueStore = InMemoryPluginKeyValueStore(),
            jsRuntime = runtime,
            json = json,
            logger = AppLogger(TestContext(tempFolder.newFolder("logs"))),
        )

        val savedFile = scriptStorage.saveScript("demo", "exports.default = { id: 'demo' };")
        installedDao.upsert(
            InstalledPluginEntity(
                id = "demo",
                name = "Demo",
                site = "https://example.test",
                lang = "en",
                version = "1.0.0",
                iconUrl = "",
                scriptPath = savedFile.absolutePath,
                installedAt = 1L,
                updatedAt = 1L,
            ),
        )

        // First read populates script cache.
        val firstRead = manager.readInstalledPluginScript("demo").getOrThrow()
        assertEquals("exports.default = { id: 'demo' };", firstRead)

        // Delete disk file; cached read must still succeed without disk I/O.
        assertTrue(File(savedFile.absolutePath).delete())
        val cachedRead = manager.readInstalledPluginScript("demo").getOrThrow()
        assertEquals(firstRead, cachedRead)

        // Warm a session, then uninstall -> both script cache and runtime session are evicted.
        runtime.withCachedSession("demo", firstRead, allowUnsigned = true) { it.resolveUrl("/x") }
        assertFalse(hosts.single().isClosed)

        manager.uninstallPlugin("demo")
        assertTrue("Uninstall must close cached runtime session", hosts.single().isClosed)
        assertTrue(
            "Script cache must be evicted on uninstall",
            manager.readInstalledPluginScript("demo").isFailure,
        )
    }
}
