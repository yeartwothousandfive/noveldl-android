package com.noveldl.app.ui.source

import androidx.lifecycle.SavedStateHandle
import com.noveldl.app.core.browse.PluginBrowseService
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
import com.noveldl.app.core.plugin.model.NovelItem
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import com.noveldl.app.testing.MainDispatcherRule
import com.noveldl.app.testing.TestContext
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SourceCatalogViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeInstalledPluginDao : InstalledPluginDao {
        val items = MutableStateFlow<List<InstalledPluginEntity>>(emptyList())
        override fun observeAll(): Flow<List<InstalledPluginEntity>> = items
        override suspend fun getAll(): List<InstalledPluginEntity> = items.value
        override suspend fun getById(id: String): InstalledPluginEntity? = items.value.firstOrNull { it.id == id }
        override suspend fun upsert(plugin: InstalledPluginEntity) { items.value = items.value.filterNot { it.id == plugin.id } + plugin }
        override suspend fun clearSourceRepo(repoId: Long) { items.value = items.value.map { if (it.sourceRepoId == repoId) it.copy(sourceRepoId = null) else it } }
        override suspend fun deleteById(id: String) { items.value = items.value.filterNot { it.id == id } }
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

    private fun buildService(installedDao: FakeInstalledPluginDao): PluginBrowseService {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val pair = kpg.generateKeyPair()
        val keyStore = InMemoryPluginKeyValueStore()
        val client = OkHttpClient.Builder().build()
        val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }
        val runtime = LnReaderJsRuntime(
            okHttpClient = client,
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = keyStore,
            json = json,
            pluginSignatureVerifier = PluginSignatureVerifier(pair.public),
            dispatcher = Dispatchers.IO,
        )
        val logger = AppLogger(TestContext(tempFolder.newFolder("logs-${System.nanoTime()}")))
        val repoManager = PluginRepositoryManager(
            repositoryDao = FakePluginRepositoryDao(),
            availablePluginDao = FakeAvailablePluginDao(),
            installedPluginDao = installedDao,
            okHttpClient = client,
            scriptStorage = PluginScriptStorage(tempFolder.newFolder("scripts-${System.nanoTime()}")),
            keyValueStore = keyStore,
            jsRuntime = runtime,
            json = json,
            logger = logger,
        )
        return PluginBrowseService(installedDao, repoManager, runtime, logger)
    }

    @Test
    fun missingPluginShowsErrorState() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = SourceCatalogViewModel(
            savedStateHandle = SavedStateHandle(mapOf("pluginId" to "missing")),
            browseService = buildService(dao),
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertNull(state.plugin)
        assertFalse(state.isLoading)
        assertEquals("Plugin 'missing' is no longer installed.", state.errorMessage)
    }

    @Test
    fun initialStateUsesSavedPluginId() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = SourceCatalogViewModel(
            savedStateHandle = SavedStateHandle(mapOf("pluginId" to "demo")),
            browseService = buildService(dao),
        )
        // before/after init settles (missing plugin path)
        advanceUntilIdle()

        assertEquals("demo", vm.uiState.value.pluginId)
    }

    @Test
    fun cloudflareAppErrorSetsCloudflareUiState() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val pair = kpg.generateKeyPair()
        val keyStore = InMemoryPluginKeyValueStore()
        val client = OkHttpClient.Builder().build()
        val json = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true; explicitNulls = false }
        val runtime = LnReaderJsRuntime(
            okHttpClient = client,
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = keyStore,
            json = json,
            pluginSignatureVerifier = PluginSignatureVerifier(pair.public),
            dispatcher = Dispatchers.IO,
        )
        val logger = AppLogger(TestContext(tempFolder.newFolder("logs-cf-${System.nanoTime()}")))
        val repoManager = PluginRepositoryManager(
            repositoryDao = FakePluginRepositoryDao(),
            availablePluginDao = FakeAvailablePluginDao(),
            installedPluginDao = dao,
            okHttpClient = client,
            scriptStorage = PluginScriptStorage(tempFolder.newFolder("scripts-cf-${System.nanoTime()}")),
            keyValueStore = keyStore,
            jsRuntime = runtime,
            json = json,
            logger = logger,
        )
        val cloudflareService = object : PluginBrowseService(dao, repoManager, runtime, logger) {
            override suspend fun getInstalledPlugin(pluginId: String): InstalledPlugin = InstalledPlugin(
                id = pluginId,
                name = "Demo",
                site = "https://example.test",
                lang = "en",
                version = "1.0.0",
                iconUrl = "",
            )

            override suspend fun fetchPopularNovelsWithFilters(
                pluginId: String,
                pageNo: Int,
                showLatest: Boolean,
                filtersJson: String?,
                onFiltersLoaded: (List<PluginFilterDefinition>) -> Unit,
            ): Result<List<NovelItem>> = Result.failure(
                AppError.Cloudflare(
                    challengeUrl = "https://example.test/challenge",
                    message = "Cloudflare verification needed",
                ),
            )
        }

        val vm = SourceCatalogViewModel(
            savedStateHandle = SavedStateHandle(mapOf("pluginId" to "demo")),
            browseService = cloudflareService,
        )
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.isCloudflareError)
        assertEquals("https://example.test/challenge", state.challengeUrl)
        assertEquals("Cloudflare verification needed", state.errorMessage)
    }
}
