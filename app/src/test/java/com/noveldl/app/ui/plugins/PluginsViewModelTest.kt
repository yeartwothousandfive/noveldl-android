package com.noveldl.app.ui.plugins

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
import com.noveldl.app.testing.TestContext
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PluginsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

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
        val items = MutableStateFlow<List<PluginRepositoryEntity>>(emptyList())
        override fun observeAll(): Flow<List<PluginRepositoryEntity>> = items
        override suspend fun getAllEnabled(): List<PluginRepositoryEntity> = items.value.filter { it.enabled }
        override suspend fun getById(id: Long): PluginRepositoryEntity? = items.value.firstOrNull { it.id == id }
        override suspend fun getByUrl(url: String): PluginRepositoryEntity? = items.value.firstOrNull { it.url == url }
        override suspend fun insert(repository: PluginRepositoryEntity): Long {
            val nextId = (items.value.maxOfOrNull { it.id } ?: 0L) + 1L
            items.value = items.value + repository.copy(id = nextId)
            return nextId
        }
        override suspend fun update(repository: PluginRepositoryEntity) {
            items.value = items.value.map { if (it.id == repository.id) repository else it }
        }
        override suspend fun setEnabled(id: Long, enabled: Boolean) {
            items.value = items.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        }
        override suspend fun markSynced(id: Long, pluginCount: Int, syncedAt: Long) {
            items.value = items.value.map { if (it.id == id) it.copy(pluginCount = pluginCount, lastSyncedAt = syncedAt, lastError = null) else it }
        }
        override suspend fun markError(id: Long, error: String) {
            items.value = items.value.map { if (it.id == id) it.copy(lastError = error) else it }
        }
        override suspend fun deleteById(id: Long) { items.value = items.value.filterNot { it.id == id } }
    }

    private class FakeAvailablePluginDao : AvailablePluginDao {
        val items = MutableStateFlow<List<AvailablePluginEntity>>(emptyList())
        override fun observeAllFromEnabledRepos(): Flow<List<AvailablePluginEntity>> = items
        override suspend fun getEnabledByPluginId(pluginId: String): List<AvailablePluginEntity> = emptyList()
        override suspend fun getByRepoId(repoId: Long): List<AvailablePluginEntity> = items.value.filter { it.repoId == repoId }
        override suspend fun deleteByRepoId(repoId: Long) { items.value = items.value.filterNot { it.repoId == repoId } }
        override suspend fun insertAll(plugins: List<AvailablePluginEntity>) { items.value = items.value + plugins }
    }

    private fun buildManager(
        repoDao: FakePluginRepositoryDao = FakePluginRepositoryDao(),
        availableDao: FakeAvailablePluginDao = FakeAvailablePluginDao(),
        installedDao: FakeInstalledPluginDao = FakeInstalledPluginDao(),
    ): PluginRepositoryManager {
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
        return PluginRepositoryManager(
            repositoryDao = repoDao,
            availablePluginDao = availableDao,
            installedPluginDao = installedDao,
            okHttpClient = client,
            scriptStorage = PluginScriptStorage(tempFolder.newFolder("scripts-${System.nanoTime()}")),
            keyValueStore = keyStore,
            jsRuntime = runtime,
            json = json,
            logger = logger,
        )
    }

    @Test
    fun initialStateDefaults() = runTest(mainDispatcherRule.dispatcher) {
        val vm = PluginsViewModel(buildManager())
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals(PluginsTab.INSTALLED, state.selectedTab)
        assertEquals("", state.searchQuery)
        assertEquals(PluginsUiState.ALL_LANGUAGES, state.selectedLanguage)
        assertTrue(state.installedPlugins.isEmpty())
        assertTrue(state.catalogPlugins.isEmpty())
        assertNull(state.snackbarMessage)
        assertNull(state.addRepoError)
    }

    @Test
    fun onSearchQueryChangeUpdatesState() = runTest(mainDispatcherRule.dispatcher) {
        val vm = PluginsViewModel(buildManager())
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        vm.onSearchQueryChange("novel")
        advanceUntilIdle()

        assertEquals("novel", vm.uiState.value.searchQuery)
    }

    @Test
    fun onLanguageSelectedUpdatesState() = runTest(mainDispatcherRule.dispatcher) {
        val availableDao = FakeAvailablePluginDao().apply {
            items.value = listOf(
                AvailablePluginEntity(
                    repoId = 1L,
                    pluginId = "demo",
                    name = "Demo",
                    site = "https://example.com",
                    lang = "en",
                    version = "1.0.0",
                    url = "https://example.com/demo.js",
                    iconUrl = "",
                ),
            )
        }
        val vm = PluginsViewModel(buildManager(availableDao = availableDao))
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        vm.onLanguageSelected("en")
        advanceUntilIdle()

        assertEquals("en", vm.uiState.value.selectedLanguage)
    }

    @Test
    fun clearAddRepoErrorClearsError() = runTest(mainDispatcherRule.dispatcher) {
        val vm = PluginsViewModel(buildManager())
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        // Trigger an invalid add to populate addRepoError via ViewModel logic
        vm.addRepository(url = "not-a-url", customName = "", onSuccess = {})
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.addRepoError)

        vm.clearAddRepoError()
        advanceUntilIdle()

        assertNull(vm.uiState.value.addRepoError)
    }

    @Test
    fun clearSnackbarClearsMessage() = runTest(mainDispatcherRule.dispatcher) {
        val vm = PluginsViewModel(buildManager())
        backgroundScope.launch { vm.uiState.collect() }
        advanceUntilIdle()

        vm.clearSnackbar()
        advanceUntilIdle()

        assertNull(vm.uiState.value.snackbarMessage)
    }
}
