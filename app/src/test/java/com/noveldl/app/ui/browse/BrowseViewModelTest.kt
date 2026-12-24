package com.noveldl.app.ui.browse

import android.test.mock.MockContext
import com.noveldl.app.core.browse.PluginBrowseService
import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import com.noveldl.app.testing.MainDispatcherRule
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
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
class BrowseViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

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

    private fun plugin(id: String = "demo", site: String = "https://example.com"): InstalledPluginEntity =
        InstalledPluginEntity(
            id = id,
            name = "Demo",
            site = site,
            lang = "en",
            version = "1.0.0",
            iconUrl = "",
            scriptPath = "plugins/$id.js",
            installedAt = 1L,
            updatedAt = 1L,
        )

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
        val logger = AppLogger(TestContext())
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
    fun initialStateIsEmpty() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("", state.urlInput)
        assertTrue(state.urlMatches.isEmpty())
        assertFalse(state.isGlobalSearching)
        assertEquals("", state.activeSearchQuery)
    }

    @Test
    fun installedPluginsFlowIntoState() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        dao.items.value = listOf(plugin("a", "https://a.example.com"))
        advanceUntilIdle()

        assertEquals(listOf("a"), vm.uiState.value.installedPlugins.map { it.id })
    }

    @Test
    fun onUrlInputChangeMatchesInstalledPluginHost() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        dao.items.value = listOf(plugin("demo", "https://example.com"))
        advanceUntilIdle()

        vm.onUrlInputChange("https://example.com/novel/123")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state.isUrlValid)
        assertEquals("demo", state.urlMatches.firstOrNull()?.plugin?.id)
        assertEquals("example.com", state.parsedUrlHost)
    }

    @Test
    fun clearUrlInputResetsInputAndMatches() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        dao.items.value = listOf(plugin("demo", "https://example.com"))
        advanceUntilIdle()
        vm.onUrlInputChange("https://example.com/novel/123")
        advanceUntilIdle()

        vm.clearUrlInput()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("", state.urlInput)
        assertTrue(state.urlMatches.isEmpty())
    }

    @Test
    fun submitGlobalSearchWithoutPluginsShowsSnackbar() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        vm.onSearchQueryChange("dragon")
        vm.submitGlobalSearch()
        advanceUntilIdle()

        assertEquals("Install at least one plugin before searching.", vm.uiState.value.snackbarMessage)
        assertFalse(vm.uiState.value.isGlobalSearching)
    }

    @Test
    fun clearGlobalSearchResetsSearchState() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()
        vm.onSearchQueryChange("dragon")
        vm.submitGlobalSearch()
        advanceUntilIdle()

        vm.clearGlobalSearch()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("", state.activeSearchQuery)
        assertFalse(state.isGlobalSearching)
        assertTrue(state.globalSearchSections.isEmpty())
    }

    @Test
    fun clearSnackbarClearsMessage() = runTest(mainDispatcherRule.dispatcher) {
        val dao = FakeInstalledPluginDao()
        val vm = BrowseViewModel(buildService(dao))
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()
        vm.onSearchQueryChange("dragon")
        vm.submitGlobalSearch()
        advanceUntilIdle()

        vm.clearSnackbar()
        advanceUntilIdle()

        assertNull(vm.uiState.value.snackbarMessage)
    }
}
