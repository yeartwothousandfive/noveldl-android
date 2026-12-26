package com.noveldl.app.ui.source

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.browse.PluginBrowseService
import com.noveldl.app.core.common.AppError
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.NovelItem
import com.noveldl.app.core.plugin.model.PluginFilterCodec
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.model.PluginFilterValue
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class SourceBrowseMode(val label: String) {
    POPULAR("Popular"),
    LATEST("Latest"),
    SEARCH("Search"),
}

data class SourceCatalogUiState(
    val pluginId: String = "",
    val plugin: InstalledPlugin? = null,
    val mode: SourceBrowseMode = SourceBrowseMode.POPULAR,
    val searchQuery: String = "",
    val activeSearchQuery: String = "",
    val filterDefinitions: List<PluginFilterDefinition> = emptyList(),
    val filterValues: Map<String, PluginFilterValue> = emptyMap(),
    val activeFilterCount: Int = 0,
    val isFilterSheetOpen: Boolean = false,
    val novels: List<NovelItem> = emptyList(),
    val currentPage: Int = 0,
    val hasMorePages: Boolean = true,
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val errorMessage: String? = null,
    val isCloudflareError: Boolean = false,
    val challengeUrl: String? = null,
    val webViewUrl: String? = null,
)

@HiltViewModel
class SourceCatalogViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val browseService: PluginBrowseService,
) : ViewModel() {

    private val pluginId: String = savedStateHandle.get<String>("pluginId").orEmpty()
    private val _uiState = MutableStateFlow(SourceCatalogUiState(pluginId = pluginId))
    val uiState: StateFlow<SourceCatalogUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    @Volatile
    private var filtersLoaded: Boolean = false

    init {
        viewModelScope.launch {
            val plugin = browseService.getInstalledPlugin(pluginId)
            _uiState.update { it.copy(plugin = plugin) }
            if (plugin == null) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Plugin '$pluginId' is no longer installed.",
                    )
                }
            } else {
                loadFirstPage()
            }
        }
    }

    private fun applyLoadedFilters(definitions: List<PluginFilterDefinition>) {
        filtersLoaded = true
        if (definitions.isEmpty()) return
        val defaults = PluginFilterCodec.defaultValues(definitions)
        _uiState.update { current ->
            val mergedValues = defaults + current.filterValues.filterKeys { key ->
                definitions.any { it.key == key }
            }
            current.copy(
                filterDefinitions = definitions,
                filterValues = mergedValues,
                activeFilterCount = PluginFilterCodec.countActiveOverrides(
                    definitions,
                    mergedValues,
                ),
            )
        }
    }

    fun openFilterSheet() {
        if (_uiState.value.filterDefinitions.isEmpty()) return
        _uiState.update { it.copy(isFilterSheetOpen = true) }
    }

    fun dismissFilterSheet() {
        _uiState.update { it.copy(isFilterSheetOpen = false) }
    }

    fun applyFilters(newValues: Map<String, PluginFilterValue>) {
        val current = _uiState.value
        val definitions = current.filterDefinitions
        val defaults = PluginFilterCodec.defaultValues(definitions)
        val sanitized = defaults + newValues.filterKeys { key -> definitions.any { it.key == key } }
        val activeCount = PluginFilterCodec.countActiveOverrides(definitions, sanitized)
        val nextMode = when {
            current.mode == SourceBrowseMode.SEARCH -> SourceBrowseMode.POPULAR
            current.mode == SourceBrowseMode.LATEST && activeCount > 0 -> SourceBrowseMode.POPULAR
            else -> current.mode
        }
        _uiState.update {
            it.copy(
                mode = nextMode,
                activeSearchQuery = if (nextMode == SourceBrowseMode.SEARCH) it.activeSearchQuery else "",
                filterValues = sanitized,
                activeFilterCount = activeCount,
                isFilterSheetOpen = false,
                errorMessage = null,
                isCloudflareError = false,
            )
        }
        loadFirstPage()
    }

    fun resetFilters() {
        val current = _uiState.value
        val defaults = PluginFilterCodec.defaultValues(current.filterDefinitions)
        val hadActive = current.activeFilterCount > 0
        _uiState.update {
            it.copy(
                filterValues = defaults,
                activeFilterCount = 0,
                isFilterSheetOpen = false,
                errorMessage = if (hadActive) null else it.errorMessage,
                isCloudflareError = if (hadActive) false else it.isCloudflareError,
            )
        }
        if (hadActive && current.mode != SourceBrowseMode.SEARCH) {
            loadFirstPage()
        }
    }

    fun selectMode(mode: SourceBrowseMode) {
        if (mode == SourceBrowseMode.SEARCH) {
            _uiState.update { it.copy(mode = mode) }
            return
        }
        if (_uiState.value.mode == mode && _uiState.value.novels.isNotEmpty() && _uiState.value.errorMessage == null) {
            return
        }
        _uiState.update {
            it.copy(
                mode = mode,
                activeSearchQuery = "",
                errorMessage = null,
                isCloudflareError = false,
            )
        }
        loadFirstPage()
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun submitSearch() {
        val query = _uiState.value.searchQuery.trim()
        if (query.isEmpty()) {
            if (_uiState.value.mode == SourceBrowseMode.SEARCH) {
                selectMode(SourceBrowseMode.POPULAR)
            }
            return
        }
        _uiState.update {
            it.copy(
                mode = SourceBrowseMode.SEARCH,
                activeSearchQuery = query,
                errorMessage = null,
                isCloudflareError = false,
            )
        }
        loadFirstPage()
    }

    fun clearSearch() {
        _uiState.update {
            it.copy(
                searchQuery = "",
                activeSearchQuery = "",
                mode = SourceBrowseMode.POPULAR,
            )
        }
        loadFirstPage()
    }

    fun refresh() {
        loadFirstPage()
    }

    fun loadNextPage() {
        val current = _uiState.value
        if (current.isLoading || current.isLoadingMore || !current.hasMorePages) return
        if (current.plugin == null) return
        loadPage(page = current.currentPage + 1, reset = false)
    }

    fun openWebView(urlOverride: String? = null) {
        val candidate = urlOverride
            ?: _uiState.value.challengeUrl
            ?: _uiState.value.plugin?.site
            ?: return
        val safeUrl = NovelUrlMatcher.normalizeInputUrl(candidate)?.toString() ?: return
        _uiState.update { it.copy(webViewUrl = safeUrl) }
    }

    fun dismissWebView() {
        _uiState.update { it.copy(webViewUrl = null) }
    }

    fun onWebViewCookiesApplied() {
        val hadError = _uiState.value.errorMessage != null
        _uiState.update { it.copy(webViewUrl = null) }
        if (hadError || _uiState.value.novels.isEmpty()) {
            loadFirstPage()
        }
    }

    private fun loadFirstPage() {
        loadPage(page = 1, reset = true)
    }

    private fun loadPage(page: Int, reset: Boolean) {
        val state = _uiState.value
        val plugin = state.plugin ?: return

        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = reset,
                    isLoadingMore = !reset,
                    novels = if (reset) emptyList() else it.novels,
                    currentPage = if (reset) 0 else it.currentPage,
                    hasMorePages = if (reset) true else it.hasMorePages,
                    errorMessage = null,
                    isCloudflareError = false,
                    challengeUrl = null,
                )
            }

            val filtersJson = PluginFilterCodec.toFiltersJson(
                definitions = state.filterDefinitions,
                values = state.filterValues,
            )

            val result = when (state.mode) {
                SourceBrowseMode.POPULAR -> if (!filtersLoaded) {
                    browseService.fetchPopularNovelsWithFilters(
                        pluginId = plugin.id,
                        pageNo = page,
                        showLatest = false,
                        filtersJson = filtersJson,
                        onFiltersLoaded = ::applyLoadedFilters,
                    )
                } else {
                    browseService.fetchPopularNovels(
                        pluginId = plugin.id,
                        pageNo = page,
                        showLatest = false,
                        filtersJson = filtersJson,
                    )
                }

                SourceBrowseMode.LATEST -> if (!filtersLoaded) {
                    browseService.fetchPopularNovelsWithFilters(
                        pluginId = plugin.id,
                        pageNo = page,
                        showLatest = true,
                        filtersJson = filtersJson,
                        onFiltersLoaded = ::applyLoadedFilters,
                    )
                } else {
                    browseService.fetchPopularNovels(
                        pluginId = plugin.id,
                        pageNo = page,
                        showLatest = true,
                        filtersJson = filtersJson,
                    )
                }

                SourceBrowseMode.SEARCH -> browseService.searchNovels(
                    pluginId = plugin.id,
                    query = state.activeSearchQuery,
                    pageNo = page,
                )
            }

            result.onSuccess { pageResult ->
                _uiState.update { current ->
                    val existing = if (reset) emptyList() else current.novels
                    val existingKeys = existing.mapTo(HashSet()) { it.path.ifBlank { it.name } }
                    val uniqueNew = pageResult.items.filter { item ->
                        existingKeys.add(item.path.ifBlank { item.name })
                    }
                    // Prefer explicit plugin pagination signal when present; otherwise fall
                    // back to treating an empty or fully-duplicate page as end-of-catalog.
                    val nextHasMorePages = if (pageResult.hasExplicitPaginationSignal) {
                        pageResult.hasMorePages
                    } else {
                        pageResult.hasMorePages && uniqueNew.isNotEmpty()
                    }
                    current.copy(
                        novels = existing + uniqueNew,
                        currentPage = page,
                        hasMorePages = nextHasMorePages,
                        isLoading = false,
                        isLoadingMore = false,
                        errorMessage = null,
                        isCloudflareError = false,
                        challengeUrl = null,
                    )
                }
            }.onFailure { err ->
                val appError = AppError.fromThrowable(
                    error = err,
                    fallbackMessage = "Failed to load catalog.",
                    fallbackChallengeUrl = plugin.site,
                )
                val isCf = appError.isCloudflareChallenge
                _uiState.update { current ->
                    current.copy(
                        isLoading = false,
                        isLoadingMore = false,
                        errorMessage = appError.message,
                        isCloudflareError = isCf,
                        challengeUrl = if (isCf) appError.challengeUrlOr(plugin.site) else null,
                    )
                }
            }
        }
    }
}
