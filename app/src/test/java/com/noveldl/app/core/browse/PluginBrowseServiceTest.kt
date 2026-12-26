package com.noveldl.app.core.browse

import com.noveldl.app.core.common.AppError
import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import com.noveldl.app.testing.TestContext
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
import org.junit.Assert.assertFalse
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
            allowPrivateNetworkHosts = true,
        )
        val logger = AppLogger(TestContext(tempFolder.newFolder("logs")))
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
        const { load } = require('cheerio');
        const { fetchText } = require('@libs/fetch');

        class DemoPlugin {
          constructor() {
            this.id = "demo-plugin";
            this.name = "Demo Plugin";
            this.site = "$site";
            this.version = "1.0.0";
            this.icon = "";
          }

          async popularNovels(pageNo, options) {
            const html = await fetchText("$site/popular?page=" + pageNo);
            const ${'$'} = load(html);
            const list = [];
            ${'$'}('.novel-card').each((_, el) => {
              const card = ${'$'}(el);
              list.push({
                name: " " + card.find('a').text() + " ",
                path: card.find('a').attr('href'),
                cover: card.find('img').attr('data-src'),
              });
            });
            return list;
          }

          async searchNovels(searchTerm, pageNo) {
            const html = await fetchText("$site/search?q=" + encodeURIComponent(searchTerm) + "&page=" + pageNo);
            const ${'$'} = load(html);
            const list = [];
            ${'$'}('.novel-card').each((_, el) => {
              const card = ${'$'}(el);
              list.push({
                name: " " + card.find('a').text() + " ",
                path: card.find('a').attr('href'),
                cover: card.find('img').attr('data-src'),
              });
            });
            return list;
          }

          async parseNovel(novelPath) {
            return { name: "Novel", path: novelPath, cover: "/img/cover.jpg", chapters: [] };
          }

          resolveUrl(path, isNovel) {
            return "$site" + path;
          }
        }
        exports.default = new DemoPlugin();
    """.trimIndent()

    private suspend fun installDemoPlugin(id: String = "demo-plugin"): InstalledPluginEntity {
        val site = server.url("").toString().trimEnd('/')
        val script = demoScript(site)
        val scriptPath = scriptStorage.saveScript(id, script).absolutePath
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
        val page = result.getOrThrow()
        assertEquals(emptyList<Any>(), page.items)
        assertFalse(page.hasMorePages)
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
        val page = result.getOrThrow()
        val novels = page.items
        assertEquals(1, novels.size)
        assertEquals("Star Forge", novels[0].name)
        assertEquals("${plugin.site}/img/star.jpg", novels[0].cover)
        assertTrue(page.hasMorePages)
        assertFalse(page.hasExplicitPaginationSignal)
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
        val page = result.getOrThrow()
        val novels = page.items
        assertEquals("${plugin.site}/img/star.jpg", novels.single().cover)
        assertEquals("/novel/star-forge", novels.single().path)
        assertTrue(page.hasMorePages)
        assertFalse(page.hasExplicitPaginationSignal)
    }

    @Test
    fun fetchPopularNovelsCarriesExplicitPaginationSignalWhenPluginProvidesIt() = runBlocking {
        val site = server.url("").toString().trimEnd('/')
        val paginatedScript = """
            class PaginatedPlugin {
              constructor() {
                this.id = "paginated-plugin";
                this.name = "Paginated Plugin";
                this.site = "$site";
                this.version = "1.0.0";
                this.icon = "";
              }
              async popularNovels(pageNo) {
                if (pageNo === 1) {
                  return {
                    novels: [{ name: "Book One", path: "/novel/1", cover: "/c1.jpg" }],
                    hasNextPage: true,
                    totalPages: 2,
                  };
                }
                return {
                  novels: [{ name: "Book Two", path: "/novel/2", cover: "/c2.jpg" }],
                  hasNextPage: false,
                  totalPages: 2,
                };
              }
            }
            exports.default = new PaginatedPlugin();
        """.trimIndent()
        val scriptPath = scriptStorage.saveScript("paginated-plugin", paginatedScript).absolutePath
        installedDao.upsert(
            installedPlugin(
                id = "paginated-plugin",
                site = site,
                scriptPath = scriptPath,
                signature = sign(paginatedScript),
            ),
        )

        val page1 = service.fetchPopularNovels("paginated-plugin", pageNo = 1, showLatest = false).getOrThrow()
        assertEquals(1, page1.items.size)
        assertTrue(page1.hasExplicitPaginationSignal)
        assertTrue(page1.hasMorePages)
        assertEquals(2, page1.totalPages)

        val page2 = service.fetchPopularNovels("paginated-plugin", pageNo = 2, showLatest = false).getOrThrow()
        assertEquals(1, page2.items.size)
        assertTrue(page2.hasExplicitPaginationSignal)
        assertFalse(page2.hasMorePages)
        assertEquals(2, page2.totalPages)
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

    private fun installedPluginDomain(
        id: String = "demo-plugin",
        site: String = server.url("/").toString().trimEnd('/'),
    ): InstalledPlugin = InstalledPlugin(
        id = id,
        name = "Demo Plugin",
        site = site,
        lang = "en",
        version = "1.0.0",
        iconUrl = "",
        installedAt = 1L,
        updatedAt = 1L,
    )

    @Test
    fun searchAcrossPluginsSkipsBlankQuery() = runBlocking {
        val plugin = installedPluginDomain()
        val updates = service.searchAcrossPlugins(listOf(plugin), query = "   ").toList()
        assertTrue(updates.isEmpty())
    }

    @Test
    fun searchAcrossPluginsEmitsLoadingThenErrorForMissingPlugin() = runBlocking {
        val plugin = installedPluginDomain(id = "missing")
        // Not in DAO / no script -> will fail
        val updates = service.searchAcrossPlugins(listOf(plugin), query = "abc").toList()

        assertEquals(2, updates.size)
        assertTrue(updates[0].outcome is GlobalSearchPluginOutcome.Loading)
        val errorOutcome = updates[1].outcome as GlobalSearchPluginOutcome.Error
        assertTrue(errorOutcome.error is AppError)
        assertEquals(plugin.id, updates[0].plugin.id)
        assertEquals(plugin.id, updates[1].plugin.id)
    }
}
