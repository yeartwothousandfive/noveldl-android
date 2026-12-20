package com.noveldl.app.ui.plugins

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.repository.PluginVersionComparator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class PluginsTab(val label: String) {
    INSTALLED("Installed"),
    CATALOG("Catalog"),
    REPOSITORIES("Repos"),
}

data class InstalledPluginUiItem(
    val plugin: InstalledPluginEntity,
    val availableUpdateVersion: String? = null,
    val isBusy: Boolean = false,
) {
    val hasUpdate: Boolean get() = availableUpdateVersion != null
}

data class AvailablePluginUiItem(
    val plugin: AvailablePluginEntity,
    val repositoryName: String,
    val installedVersion: String? = null,
    val isBusy: Boolean = false,
) {
    val isInstalled: Boolean get() = installedVersion != null
    val hasUpdate: Boolean
        get() = installedVersion != null &&
            PluginVersionComparator.isNewer(plugin.version, installedVersion)
}

data class PluginsUiState(
    val selectedTab: PluginsTab = PluginsTab.INSTALLED,
    val searchQuery: String = "",
    val selectedLanguage: String = ALL_LANGUAGES,
    val availableLanguages: List<String> = listOf(ALL_LANGUAGES),
    val installedPlugins: List<InstalledPluginUiItem> = emptyList(),
    val catalogPlugins: List<AvailablePluginUiItem> = emptyList(),
    val totalCatalogCount: Int = 0,
    val repositories: List<PluginRepositoryEntity> = emptyList(),
    val updatableCount: Int = 0,
    val isRefreshingRepos: Boolean = false,
    val isAddingRepo: Boolean = false,
    val isImportingLocal: Boolean = false,
    val isUpdatingAll: Boolean = false,
    val addRepoError: String? = null,
    val snackbarMessage: String? = null,
) {
    companion object {
        const val ALL_LANGUAGES = "All"
    }
}

private data class PluginsInteractionState(
    val selectedTab: PluginsTab = PluginsTab.INSTALLED,
    val searchQuery: String = "",
    val selectedLanguage: String = PluginsUiState.ALL_LANGUAGES,
    val busyPluginIds: Set<String> = emptySet(),
    val isRefreshingRepos: Boolean = false,
    val isAddingRepo: Boolean = false,
    val isImportingLocal: Boolean = false,
    val isUpdatingAll: Boolean = false,
    val addRepoError: String? = null,
    val snackbarMessage: String? = null,
)

@HiltViewModel
class PluginsViewModel @Inject constructor(
    private val repositoryManager: PluginRepositoryManager,
) : ViewModel() {

    private val interaction = MutableStateFlow(PluginsInteractionState())

    val uiState: StateFlow<PluginsUiState> = combine(
        repositoryManager.observeRepositories(),
        repositoryManager.observeInstalledPlugins(),
        repositoryManager.observeAvailablePlugins(),
        interaction,
    ) { repos, installed, available, ui ->
        val repoNameById = repos.associate { it.id to it.name }
        val installedById = installed.associateBy { it.id }

        // Deduplicate available plugins across multiple enabled repos by keeping highest version.
        val bestAvailableById = LinkedHashMap<String, AvailablePluginEntity>()
        for (item in available) {
            val existing = bestAvailableById[item.pluginId]
            if (existing == null || PluginVersionComparator.isNewer(item.version, existing.version)) {
                bestAvailableById[item.pluginId] = item
            }
        }
        val deduplicatedAvailable = bestAvailableById.values.sortedWith(
            compareBy(String.CASE_INSENSITIVE_ORDER) { it.name },
        )

        val languages = buildList {
            add(PluginsUiState.ALL_LANGUAGES)
            deduplicatedAvailable
                .map { it.lang.ifBlank { "Unknown" } }
                .distinct()
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .forEach { add(it) }
        }
        val effectiveLanguage = if (ui.selectedLanguage in languages) {
            ui.selectedLanguage
        } else {
            PluginsUiState.ALL_LANGUAGES
        }

        val installedItems = installed.map { entity ->
            val remote = bestAvailableById[entity.id]
            val updateVer = if (
                remote != null && PluginVersionComparator.isNewer(remote.version, entity.version)
            ) {
                remote.version
            } else {
                null
            }
            InstalledPluginUiItem(
                plugin = entity,
                availableUpdateVersion = updateVer,
                isBusy = entity.id in ui.busyPluginIds,
            )
        }

        val query = ui.searchQuery.trim()
        val filteredCatalog = deduplicatedAvailable
            .asSequence()
            .filter { item ->
                effectiveLanguage == PluginsUiState.ALL_LANGUAGES ||
                    item.lang.equals(effectiveLanguage, ignoreCase = true)
            }
            .filter { item ->
                query.isEmpty() ||
                    item.name.contains(query, ignoreCase = true) ||
                    item.pluginId.contains(query, ignoreCase = true) ||
                    item.site.contains(query, ignoreCase = true) ||
                    item.lang.contains(query, ignoreCase = true)
            }
            .map { item ->
                AvailablePluginUiItem(
                    plugin = item,
                    repositoryName = repoNameById[item.repoId] ?: "Repository",
                    installedVersion = installedById[item.pluginId]?.version,
                    isBusy = item.pluginId in ui.busyPluginIds,
                )
            }
            .toList()

        PluginsUiState(
            selectedTab = ui.selectedTab,
            searchQuery = ui.searchQuery,
            selectedLanguage = effectiveLanguage,
            availableLanguages = languages,
            installedPlugins = installedItems,
            catalogPlugins = filteredCatalog,
            totalCatalogCount = deduplicatedAvailable.size,
            repositories = repos,
            updatableCount = installedItems.count { it.hasUpdate },
            isRefreshingRepos = ui.isRefreshingRepos,
            isAddingRepo = ui.isAddingRepo,
            isImportingLocal = ui.isImportingLocal,
            isUpdatingAll = ui.isUpdatingAll,
            addRepoError = ui.addRepoError,
            snackbarMessage = ui.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = PluginsUiState(),
    )

    fun selectTab(tab: PluginsTab) {
        interaction.update { it.copy(selectedTab = tab) }
    }

    fun onSearchQueryChange(query: String) {
        interaction.update { it.copy(searchQuery = query) }
    }

    fun onLanguageSelected(language: String) {
        interaction.update { it.copy(selectedLanguage = language) }
    }

    fun clearAddRepoError() {
        interaction.update { it.copy(addRepoError = null) }
    }

    fun clearSnackbar() {
        interaction.update { it.copy(snackbarMessage = null) }
    }

    fun addRepository(url: String, customName: String, onSuccess: () -> Unit) {
        if (interaction.value.isAddingRepo) return
        viewModelScope.launch {
            interaction.update { it.copy(isAddingRepo = true, addRepoError = null) }
            val result = repositoryManager.addRepository(url, customName)
            result.onSuccess { repo ->
                interaction.update {
                    it.copy(
                        isAddingRepo = false,
                        selectedTab = PluginsTab.CATALOG,
                        snackbarMessage = "Added ${repo.name} (${repo.pluginCount} plugins)",
                    )
                }
                onSuccess()
            }.onFailure { err ->
                interaction.update {
                    it.copy(
                        isAddingRepo = false,
                        addRepoError = err.message ?: "Failed to add repository.",
                    )
                }
            }
        }
    }

    fun refreshAllRepositories() {
        if (interaction.value.isRefreshingRepos) return
        viewModelScope.launch {
            interaction.update { it.copy(isRefreshingRepos = true) }
            val summary = repositoryManager.refreshAllRepositories()
            val message = when {
                summary.totalRepos == 0 -> "No enabled repositories to refresh."
                summary.failedRepos == 0 ->
                    "Synced ${summary.succeededRepos} repo(s) (${summary.totalPlugins} plugins)."
                summary.succeededRepos == 0 ->
                    "Failed to sync ${summary.failedRepos} repo(s). Cached catalog retained."
                else ->
                    "Synced ${summary.succeededRepos}/${summary.totalRepos} repos (${summary.failedRepos} failed)."
            }
            interaction.update {
                it.copy(isRefreshingRepos = false, snackbarMessage = message)
            }
        }
    }

    fun refreshRepository(repoId: Long) {
        if (interaction.value.isRefreshingRepos) return
        viewModelScope.launch {
            interaction.update { it.copy(isRefreshingRepos = true) }
            val result = repositoryManager.refreshRepository(repoId)
            val message = result.fold(
                onSuccess = { count -> "Repository synced ($count plugins)." },
                onFailure = { err -> err.message ?: "Repository sync failed." },
            )
            interaction.update {
                it.copy(isRefreshingRepos = false, snackbarMessage = message)
            }
        }
    }

    fun setRepositoryEnabled(repoId: Long, enabled: Boolean) {
        viewModelScope.launch {
            repositoryManager.setRepositoryEnabled(repoId, enabled)
        }
    }

    fun removeRepository(repoId: Long) {
        viewModelScope.launch {
            repositoryManager.removeRepository(repoId)
            interaction.update { it.copy(snackbarMessage = "Repository removed.") }
        }
    }

    fun installPlugin(plugin: AvailablePluginEntity) {
        if (plugin.pluginId in interaction.value.busyPluginIds) return
        viewModelScope.launch {
            interaction.update { it.copy(busyPluginIds = it.busyPluginIds + plugin.pluginId) }
            val result = repositoryManager.installPlugin(plugin)
            val message = result.fold(
                onSuccess = { installed -> "Installed ${installed.name} v${installed.version}" },
                onFailure = { err -> "Failed to install ${plugin.name}: ${err.message}" },
            )
            interaction.update {
                it.copy(
                    busyPluginIds = it.busyPluginIds - plugin.pluginId,
                    snackbarMessage = message,
                )
            }
        }
    }

    fun updatePlugin(pluginId: String, pluginName: String) {
        if (pluginId in interaction.value.busyPluginIds) return
        viewModelScope.launch {
            interaction.update { it.copy(busyPluginIds = it.busyPluginIds + pluginId) }
            val result = repositoryManager.updatePlugin(pluginId)
            val message = result.fold(
                onSuccess = { updated -> "Updated ${updated.name} to v${updated.version}" },
                onFailure = { err -> "Failed to update $pluginName: ${err.message}" },
            )
            interaction.update {
                it.copy(
                    busyPluginIds = it.busyPluginIds - pluginId,
                    snackbarMessage = message,
                )
            }
        }
    }

    fun updateAllPlugins() {
        if (interaction.value.isUpdatingAll) return
        val targets = uiState.value.installedPlugins.filter { it.hasUpdate }
        if (targets.isEmpty()) return

        viewModelScope.launch {
            interaction.update { it.copy(isUpdatingAll = true) }
            var updated = 0
            var failed = 0
            for (item in targets) {
                interaction.update { it.copy(busyPluginIds = it.busyPluginIds + item.plugin.id) }
                val res = repositoryManager.updatePlugin(item.plugin.id)
                if (res.isSuccess) updated++ else failed++
                interaction.update { it.copy(busyPluginIds = it.busyPluginIds - item.plugin.id) }
            }
            val message = if (failed == 0) {
                "Updated $updated plugin(s)."
            } else {
                "Updated $updated plugin(s); $failed failed."
            }
            interaction.update {
                it.copy(isUpdatingAll = false, snackbarMessage = message)
            }
        }
    }

    fun uninstallPlugin(pluginId: String, pluginName: String) {
        if (pluginId in interaction.value.busyPluginIds) return
        viewModelScope.launch {
            interaction.update { it.copy(busyPluginIds = it.busyPluginIds + pluginId) }
            repositoryManager.uninstallPlugin(pluginId)
            interaction.update {
                it.copy(
                    busyPluginIds = it.busyPluginIds - pluginId,
                    snackbarMessage = "Uninstalled $pluginName",
                )
            }
        }
    }

    fun importLocalPlugin(fileName: String, rawScript: String) {
        if (interaction.value.isImportingLocal) return
        viewModelScope.launch {
            interaction.update { it.copy(isImportingLocal = true) }
            val result = repositoryManager.importLocalPlugin(fileName, rawScript)
            val message = result.fold(
                onSuccess = { installed -> "Imported ${installed.name} v${installed.version}" },
                onFailure = { err -> "Local import failed: ${err.message}" },
            )
            interaction.update {
                it.copy(
                    isImportingLocal = false,
                    selectedTab = if (result.isSuccess) PluginsTab.INSTALLED else it.selectedTab,
                    snackbarMessage = message,
                )
            }
        }
    }

    fun showErrorMessage(message: String) {
        interaction.update { it.copy(snackbarMessage = message) }
    }
}
