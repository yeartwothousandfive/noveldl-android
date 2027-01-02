package com.noveldl.app.core.plugin.repository

import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.model.AvailablePlugin
import com.noveldl.app.core.plugin.model.PluginBackupPayload
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginRepositoryManagerExportImportTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private class FakeRepoDao : PluginRepositoryDao {
        private val items = mutableListOf<PluginRepositoryEntity>()
        private val flow = MutableStateFlow<List<PluginRepositoryEntity>>(emptyList())
        private var nextId = 1L

        override fun observeAll(): Flow<List<PluginRepositoryEntity>> = flow
        override suspend fun getAllEnabled(): List<PluginRepositoryEntity> = items.filter { it.enabled }
        override suspend fun getById(id: Long): PluginRepositoryEntity? = items.firstOrNull { it.id == id }
        override suspend fun getByUrl(url: String): PluginRepositoryEntity? = items.firstOrNull { it.url == url }
        override suspend fun insert(repository: PluginRepositoryEntity): Long {
            val inserted = repository.copy(id = nextId++)
            items.add(inserted)
            flow.value = items.toList()
            return inserted.id
        }
        override suspend fun update(repository: PluginRepositoryEntity) = Unit
        override suspend fun setEnabled(id: Long, enabled: Boolean) = Unit
        override suspend fun markSynced(id: Long, pluginCount: Int, syncedAt: Long) = Unit
        override suspend fun markError(id: Long, error: String) = Unit
        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
            flow.value = items.toList()
        }
    }

    private class FakeAvailableDao : AvailablePluginDao {
        override fun observeAllFromEnabledRepos(): Flow<List<AvailablePluginEntity>> = MutableStateFlow(emptyList())
        override suspend fun getEnabledByPluginId(pluginId: String): List<AvailablePluginEntity> = emptyList()
        override suspend fun getByRepoId(repoId: Long): List<AvailablePluginEntity> = emptyList()
        override suspend fun deleteByRepoId(repoId: Long) = Unit
        override suspend fun insertAll(plugins: List<AvailablePluginEntity>) = Unit
    }

    private class FakeInstalledDao : InstalledPluginDao {
        private val items = linkedMapOf<String, InstalledPluginEntity>()
        override fun observeAll(): Flow<List<InstalledPluginEntity>> = MutableStateFlow(items.values.toList())
        override suspend fun getAll(): List<InstalledPluginEntity> = items.values.toList()
        override suspend fun getById(id: String): InstalledPluginEntity? = items[id]
        override suspend fun upsert(plugin: InstalledPluginEntity) {
            items[plugin.id] = plugin
        }
        override suspend fun clearSourceRepo(repoId: Long) = Unit
        override suspend fun deleteById(id: String) {
            items.remove(id)
        }
    }

    private fun buildManager(
        repoDao: FakeRepoDao = FakeRepoDao(),
        installedDao: FakeInstalledDao = FakeInstalledDao(),
        allowPrivateNetworkHosts: Boolean = false,
    ): PluginRepositoryManager {
        val client = OkHttpClient.Builder().build()
        val keyStore = InMemoryPluginKeyValueStore()
        val runtime = LnReaderJsRuntime(
            okHttpClient = client,
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test/1.0"),
            keyValueStore = keyStore,
            json = json,
            dispatcher = Dispatchers.IO,
            allowPrivateNetworkHosts = allowPrivateNetworkHosts,
        )
        return PluginRepositoryManager(
            repositoryDao = repoDao,
            availablePluginDao = FakeAvailableDao(),
            installedPluginDao = installedDao,
            okHttpClient = client,
            scriptStorage = PluginScriptStorage(tempFolder.newFolder("scripts_${System.nanoTime()}")),
            keyValueStore = keyStore,
            jsRuntime = runtime,
            json = json,
            logger = AppLogger(TestContext(tempFolder.newFolder("logs_${System.nanoTime()}"))),
            allowPrivateNetworkHosts = allowPrivateNetworkHosts,
        )
    }

    @Test
    fun exportAndImportRoundTripRepositoriesWithoutExportingScriptContents() = runBlocking {
        val sourceRepoDao = FakeRepoDao()
        val sourceInstalledDao = FakeInstalledDao()
        sourceRepoDao.insert(
            PluginRepositoryEntity(
                url = "https://plugins.example.com/v1/plugins.min.json",
                name = "Example Repo",
                enabled = true,
                pluginCount = 2,
                lastSyncedAt = 1000L,
            ),
        )
        sourceInstalledDao.upsert(
            InstalledPluginEntity(
                id = "chronicle-source",
                name = "Chronicle Source",
                site = "https://chronicle.example.com/",
                lang = "English",
                version = "1.2.3",
                iconUrl = "",
                scriptPath = "/private/chronicle-source.js",
                sourceRepoId = 1L,
                sourceUrl = "https://plugins.example.com/v1/chronicle-source.js",
                installedAt = 1000L,
                updatedAt = 2000L,
            ),
        )

        val sourceManager = buildManager(sourceRepoDao, sourceInstalledDao)
        val exportedJson = sourceManager.exportPlugins().getOrThrow()

        // Script paths/code must not be exported.
        assertFalse(exportedJson.contains("/private/chronicle-source.js"))
        val parsed = json.decodeFromString<PluginBackupPayload>(exportedJson)
        assertEquals(PluginBackupPayload.CURRENT_VERSION, parsed.version)
        assertEquals(1, parsed.repositories.size)
        assertEquals(1, parsed.installedPlugins.size)
        assertEquals("chronicle-source", parsed.installedPlugins.first().id)

        // Import into a clean target manager restores repositories and skips duplicates on retry.
        val targetRepoDao = FakeRepoDao()
        val targetManager = buildManager(targetRepoDao, FakeInstalledDao())

        val firstImportCount = targetManager.importPlugins(exportedJson).getOrThrow()
        assertEquals(1, firstImportCount)
        assertEquals("Example Repo", targetRepoDao.getByUrl("https://plugins.example.com/v1/plugins.min.json")?.name)

        val secondImportCount = targetManager.importPlugins(exportedJson).getOrThrow()
        assertEquals(0, secondImportCount)
    }

    @Test
    fun importRejectsMalformedBlankAndUnsupportedVersionJson() = runBlocking {
        val manager = buildManager()
        assertTrue(manager.importPlugins("").isFailure)
        assertTrue(manager.importPlugins("{not valid json").isFailure)
        assertTrue(manager.importPlugins("""{"version": 99, "repositories": []}""").isFailure)
        assertTrue(manager.importPlugins("""{"version": 1, "repositories": [], "installedPlugins": []}""").isFailure)
    }

    @Test
    fun installPluginAcceptsUnsignedRepositoryPlugin() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val script = """
                exports.default = {
                  id: 'unsigned-repo-plugin',
                  name: 'Unsigned Repo Plugin',
                  version: '1.0.0',
                  site: 'https://chronicle.example.com/',
                  icon: '',
                };
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(script))

            val installedDao = FakeInstalledDao()
            val available = AvailablePlugin(
                repoId = 1L,
                pluginId = "unsigned-repo-plugin",
                name = "Unsigned Repo Plugin",
                site = "https://chronicle.example.com/",
                lang = "English",
                version = "1.0.0",
                url = server.url("/plugins/unsigned-repo-plugin.js").toString(),
                iconUrl = "",
                signature = null,
            )

            // Default SSRF-guarded manager must reject loopback plugin URLs.
            val guardedManager = buildManager(installedDao = installedDao, allowPrivateNetworkHosts = false)
            assertTrue(guardedManager.installPlugin(available).isFailure)
            assertEquals(0, server.requestCount)

            val manager = buildManager(installedDao = installedDao, allowPrivateNetworkHosts = true)
            val installed = manager.installPlugin(available).getOrThrow()

            assertEquals("unsigned-repo-plugin", installed.id)
            assertEquals("Unsigned Repo Plugin", installed.name)
            assertFalse(installed.isLocalImport)
            assertEquals("unsigned-repo-plugin", installedDao.getById("unsigned-repo-plugin")?.id)
            assertEquals(script, manager.readInstalledPluginScript("unsigned-repo-plugin").getOrThrow())
        } finally {
            server.shutdown()
        }
    }
}
