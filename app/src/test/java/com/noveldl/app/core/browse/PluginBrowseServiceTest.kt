package com.noveldl.app.core.browse

import android.test.mock.MockContext
import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginBrowseServiceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var installedDao: FakeInstalledPluginDao
    private lateinit var service: PluginBrowseService
    private lateinit var scriptStorage: PluginScriptStorage
    private lateinit var testPrivateKey: java.security.PrivateKey
    private lateinit var runtime: LnReaderJsRuntime

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    private class TestContext : MockContext() {
        override fun getPackageName(): String = "com.noveldl.app.test"
        override fun getApplicationContext(): android.content.Context = this
    }

    private class FakeInstalledPluginDao : InstalledPluginDao {
        val items = MutableStateFlow<List<InstalledPluginEntity>>(emptyList())
        override fun observeAll(): Flow<List<InstalledPluginEntity>> = items
        override suspend fun getAll(): List<InstalledPluginEntity> = items.value
        override suspend fun getById(id: String): InstalledPluginEntity? = items.value.firstOrNull { it.id == id }
        override suspend fun upsert(plugin: InstalledPluginEntity) {
            items.value = items.value.filterNot { it.id == plugin.id } + plugin
        }
        override suspend fun clearSourceRepo(repoId: Long) {
            items.value = items.value.map { if (it.sourceRepoId == repoId) it.copy(sourceRepoId = null) else it }
        }
        override suspend fun deleteById(id: String) {
            items.value = items.value.filterNot { it.id == id }
        }
    }

    private class FakePluginRepositoryDao : PluginRepositoryDao {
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

    private class FakeAvailablePluginDao : AvailablePluginDao {
        override fun observeAllFromEnabledRepos(): Flow<List<AvailablePluginEntity>> = MutableStateFlow(emptyList())
        override suspend fun getEnabledByPluginId(pluginId: String): List<AvailablePluginEntity> = emptyList()
        override suspend fun getByRepoId(repoId: Long): List<AvailablePluginEntity> = emptyList()
        override suspend fun deleteByRepoId(repoId: Long) = Unit
        override suspend fun insertAll(plugins: List<AvailablePluginEntity>) = Unit
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        installedDao = FakeInstalledPluginDao()
        scriptStorage = PluginScriptStorage(tempFolder.newFolder("scripts"))

        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val pair = kpg.generateKeyPair()
        testPrivateKey = pair.private

        val keyStore = InMemoryPluginKeyValueStore()
        val client = OkHttpClient.Builder().build()
        runtime = LnReaderJsRuntime(
            okHttpClient = client,
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = keyStore,
            json = json,
            pluginSignatureVerifier = PluginSignatureVerifier(pair.public),
            dispatcher = Dispatchers.IO,
        )
        val logger = AppLogger(TestContext())
        val repoManager = PluginRepositoryManager(
            repositoryDao = FakePluginRepositoryDao(),
            availablePluginDao = FakeAvailablePluginDao(),
            installedPluginDao = installedDao,
            okHttpClient = client,
            scriptStorage = scriptStorage,
            keyValueStore = keyStore,
            jsRuntime = runtime,
            json = json,
            logger = logger,
        )
        service = PluginBrowseService(
            installedPluginDao = installedDao,
            repositoryManager = repoManager,
            jsRuntime = runtime,
            logger = logger,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sign(scriptCode: String): String {
        val sig = Signature.getInstance("SHA256withECDSA").apply {
            initSign(testPrivateKey)
            update(scriptCode.toByteArray(Charsets.UTF_8))
        }
        return Base64.getEncoder().encodeToString(sig.sign())
    }

    private fun installedPlugin(
        id: String = "demo-plugin",
        site: String = server.url("/").toString().trimEnd('/'),
        scriptPath: String = "plugins/demo.js",
        signature: String? = null,
    ): InstalledPluginEntity = InstalledPluginEntity(
        id = id,
        name = "Demo Plugin",
        site = site,
        lang = "en",
        version = "1.0.0",
        iconUrl = "",
        scriptPath = scriptPath,
        signature = signature,
        installedAt = 1L,
        updatedAt = 1L,
    )

    private fun demoScript(site: String): String = """
        class DemoPlugin {
          static id = "demo-plugin";
          static name = "Demo Plugin";
          static site = "$site";
          static version = "1.0.0";
          static icon = "";

          async popularNovels(pageNo, options) {
            const html = await fetch("$site/popular?page=" + pageNo).then(r => r.text());
            const doc = new DOMParser().parseFromString(html, "text/html");
            return Array.from(doc.querySelectorAll('.novel-card')).map((el) => ({
              name: " " + el.querySelector('a').text + " ",
              path: el.querySelector('a').getAttribute('href'),
              cover: el.querySelector('img').getAttribute('data-src'),
            }));
          }

          async searchNovels(searchTerm, pageNo) {
            const html = await fetch("$site/search?q=" + encodeURIComponent(searchTerm) + "&page=" + pageNo).then(r => r.text());
            const doc = new DOMParser().parseFromString(html, "text/html");
            return Array.from(doc.querySelectorAll('.novel-card')).map((el) => ({
              name: el.querySelector('a').text,
              path: el.querySelector('a').getAttribute('href'),
              cover: el.querySelector('img').getAttribute('data-src'),
            }));
          }

          async parseNovel(novelPath) {
            return { name: "Novel", path: novelPath, cover: "/img/cover.jpg", chapters: [] };
          }

          resolveUrl(path, isNovel) {
            return "$site" + path;
          }
        }
        export default new DemoPlugin();
    """.trimIndent()

    private suspend fun installDemoPlugin(id: String = "demo-plugin"): InstalledPluginEntity {
        val site = server.url("").toString().trimEnd('/')
        val script = demoScript(site)
        val scriptPath = "plugins/$id.js"
        scriptStorage.writeScript(scriptPath, script)
        val plugin = installedPlugin(id = id, site = site, scriptPath = scriptPath, signature = sign(script))
        installedDao.upsert(plugin)
        return plugin
    }

    @Test
    fun observeInstalledPluginsDelegatesToDao() = runBlocking {
        val plugin = installedPlugin()
        installedDao.upsert(plugin)

        val observed = service.observeInstalledPlugins().first()

        assertEquals(listOf(plugin.id), observed.map { it.id })
    }

    @Test
    fun searchNovelsReturnsEmptyForBlankQueryWithoutTouchingPlugin() = runBlocking {
        val result = service.searchNovels(pluginId = "missing", query = "   ", pageNo = 1)

        assertTrue(result.isSuccess)
        assertEquals(emptyList<Any>(), result.getOrNull())
    }

    @Test
    fun searchNovelsNormalizesNamesAndCovers() = runBlocking {
        val plugin = installDemoPlugin()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/search?q=Star&page=1" -> MockResponse().setBody(
                        """
                        <html><body>
                          <div class="novel-card">
                            <a href="/novel/star-forge"> Star Forge </a>
                            <img data-src="/img/star.jpg" />
                          </div>
                        </body></html>
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = service.searchNovels(plugin.id, query = "Star", pageNo = 1)

        assertTrue(result.isSuccess)
        val novels = result.getOrThrow()
        assertEquals(1, novels.size)
        assertEquals("Star Forge", novels[0].name)
        assertEquals("${plugin.site}/img/star.jpg", novels[0].cover)
    }

    @Test
    fun fetchPopularNovelsNormalizesRelativeCovers() = runBlocking {
        val plugin = installDemoPlugin()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/popular?page=1" -> MockResponse().setBody(
                        """
                        <html><body>
                          <div class="novel-card">
                            <a href="/novel/star-forge">Star Forge</a>
                            <img data-src="/img/star.jpg" />
                          </div>
                        </body></html>
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val result = service.fetchPopularNovels(plugin.id, pageNo = 1, showLatest = false)

        assertTrue(result.isSuccess)
        val novels = result.getOrThrow()
        assertEquals("${plugin.site}/img/star.jpg", novels.single().cover)
        assertEquals("/novel/star-forge", novels.single().path)
    }

    @Test
    fun fetchNovelDetailsResolvesRelativeCoverAndUrl() = runBlocking {
        val plugin = installDemoPlugin()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse().setResponseCode(404)
        }

        val result = service.fetchNovelDetails(plugin.id, novelPath = "/novel/star-forge")

        assertTrue(result.isSuccess)
        val detail = result.getOrThrow()
        assertEquals("${plugin.site}/img/cover.jpg", detail.novel.cover)
        assertEquals("${plugin.site}/novel/star-forge", detail.resolvedUrl)
        assertEquals(plugin.id, detail.plugin.id)
    }

    @Test
    fun searchAcrossPluginsSkipsBlankQuery() = runBlocking {
        val plugin = installedPlugin()
        val updates = service.searchAcrossPlugins(listOf(plugin), query = "   ").toList()
        assertTrue(updates.isEmpty())
    }

    @Test
    fun searchAcrossPluginsEmitsLoadingThenErrorForMissingPlugin() = runBlocking {
        val plugin = installedPlugin(id = "missing", scriptPath = "plugins/missing.js")
        // Not in DAO / no script -> will fail
        val updates = service.searchAcrossPlugins(listOf(plugin), query = "abc").toList()

        assertEquals(2, updates.size)
        assertTrue(updates[0].outcome is GlobalSearchPluginOutcome.Loading)
        assertTrue(updates[1].outcome is GlobalSearchPluginOutcome.Error)
        assertEquals(plugin.id, updates[0].plugin.id)
        assertEquals(plugin.id, updates[1].plugin.id)
    }
}
