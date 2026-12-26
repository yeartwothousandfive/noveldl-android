package com.noveldl.app.ui.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.browse.GlobalSearchPluginOutcome
import com.noveldl.app.core.browse.MatchedNovelUrl
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.browse.PluginBrowseService
import com.noveldl.app.core.common.AppError
import com.noveldl.app.core.plugin.model.InstalledPlugin
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WebViewChallengeRequest(
    val url: String,
    val title: String,
    val retryPluginId: String? = null,
)

data class GlobalSearchSectionUi(
    val plugin: InstalledPlugin,
    val outcome: GlobalSearchPluginOutcome,
)

data class BrowseUiState(
    val installedPlugins: List<InstalledPlugin> = emptyList(),
    val urlInput: String = "",
    val isUrlValid: Boolean = false,
    val parsedUrlHost: String? = null,
    val urlMatches: List<MatchedNovelUrl> = emptyList(),
    val searchQuery: String = "",
    val activeSearchQuery: String = "",
    val globalSearchSections: List<GlobalSearchSectionUi> = emptyList(),
    val isGlobalSearching: Boolean = false,
    val webViewRequest: WebViewChallengeRequest? = null,
    val snackbarMessage: String? = null,
)

private data class BrowseInteractionState(
    val urlInput: String = "",
    val searchQuery: String = "",
    val activeSearchQuery: String = "",
    val searchOutcomesByPluginId: Map<String, GlobalSearchPluginOutcome> = emptyMap(),
    val isGlobalSearching: Boolean = false,
    val webViewRequest: WebViewChallengeRequest? = null,
    val snackbarMessage: String? = null,
)

@HiltViewModel
class BrowseViewModel @Inject constructor(
    private val browseService: PluginBrowseService,
) : ViewModel() {

    private val interaction = MutableStateFlow(BrowseInteractionState())
    private var globalSearchJob: Job? = null

    val uiState: StateFlow<BrowseUiState> = combine(
        browseService.observeInstalledPlugins(),
        interaction,
    ) { installed, ui ->
        val normalizedUrl = NovelUrlMatcher.normalizeInputUrl(ui.urlInput)
        val matches = if (normalizedUrl != null) {
            NovelUrlMatcher.matchInstalledPlugins(ui.urlInput, installed)
        } else {
            emptyList()
        }

        val sections = if (ui.activeSearchQuery.isNotBlank()) {
            installed.mapNotNull { plugin ->
                val outcome = ui.searchOutcomesByPluginId[plugin.id] ?: return@mapNotNull null
                GlobalSearchSectionUi(plugin = plugin, outcome = outcome)
            }
        } else {
            emptyList()
        }

        BrowseUiState(
            installedPlugins = installed,
            urlInput = ui.urlInput,
            isUrlValid = normalizedUrl != null,
            parsedUrlHost = normalizedUrl?.let { NovelUrlMatcher.extractDisplayHost(it.toString()) },
            urlMatches = matches,
            searchQuery = ui.searchQuery,
            activeSearchQuery = ui.activeSearchQuery,
            globalSearchSections = sections,
            isGlobalSearching = ui.isGlobalSearching,
            webViewRequest = ui.webViewRequest,
            snackbarMessage = ui.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = BrowseUiState(),
    )

    fun onUrlInputChange(value: String) {
        interaction.update { it.copy(urlInput = value) }
    }

    fun clearUrlInput() {
        interaction.update { it.copy(urlInput = "") }
    }

    fun onSearchQueryChange(value: String) {
        interaction.update { it.copy(searchQuery = value) }
        if (value.isBlank() && interaction.value.activeSearchQuery.isNotBlank()) {
            clearGlobalSearch()
        }
    }

    fun submitGlobalSearch() {
        val query = interaction.value.searchQuery.trim()
        if (query.isEmpty()) {
            clearGlobalSearch()
            return
        }
        val plugins = uiState.value.installedPlugins
        if (plugins.isEmpty()) {
            interaction.update {
                it.copy(snackbarMessage = "Install at least one plugin before searching.")
            }
            return
        }

        globalSearchJob?.cancel()
        interaction.update {
            it.copy(
                activeSearchQuery = query,
                searchOutcomesByPluginId = plugins.associate { p ->
                    p.id to GlobalSearchPluginOutcome.Loading
                },
                isGlobalSearching = true,
            )
        }

        globalSearchJob = viewModelScope.launch {
            try {
                browseService.searchAcrossPlugins(plugins, query).collect { update ->
                    interaction.update { state ->
                        if (state.activeSearchQuery != query) return@update state
                        state.copy(
                            searchOutcomesByPluginId = state.searchOutcomesByPluginId +
                                (update.plugin.id to update.outcome),
                        )
                    }
                }
            } finally {
                interaction.update { state ->
                    if (state.activeSearchQuery == query) {
                        state.copy(isGlobalSearching = false)
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun retryPluginSearch(pluginId: String) {
        val query = interaction.value.activeSearchQuery.trim()
        if (query.isEmpty()) return
        val plugin = uiState.value.installedPlugins.firstOrNull { it.id == pluginId } ?: return

        viewModelScope.launch {
            interaction.update { state ->
                state.copy(
                    searchOutcomesByPluginId = state.searchOutcomesByPluginId +
                        (pluginId to GlobalSearchPluginOutcome.Loading),
                )
            }
            val result = browseService.searchNovels(pluginId, query, pageNo = 1)
            val outcome = result.fold(
                onSuccess = { page -> GlobalSearchPluginOutcome.Success(page.items) },
                onFailure = { err ->
                    val appError = AppError.fromThrowable(
                        error = err,
                        fallbackMessage = "Search failed",
                        fallbackChallengeUrl = plugin.site,
                    )
                    GlobalSearchPluginOutcome.Error(
                        message = appError.message,
                        isCloudflareChallenge = appError.isCloudflareChallenge,
                        challengeUrl = appError.challengeUrlOr(plugin.site),
                        error = appError,
                    )
                },
            )
            interaction.update { state ->
                if (state.activeSearchQuery != query) return@update state
                state.copy(
                    searchOutcomesByPluginId = state.searchOutcomesByPluginId + (pluginId to outcome),
                )
            }
        }
    }

    fun clearGlobalSearch() {
        globalSearchJob?.cancel()
        interaction.update {
            it.copy(
                searchQuery = "",
                activeSearchQuery = "",
                searchOutcomesByPluginId = emptyMap(),
                isGlobalSearching = false,
            )
        }
    }

    fun openWebView(url: String, title: String, retryPluginId: String? = null) {
        val safeUrl = NovelUrlMatcher.normalizeInputUrl(url)?.toString()
        if (safeUrl == null) {
            interaction.update { it.copy(snackbarMessage = "Source does not provide a valid URL.") }
            return
        }
        interaction.update {
            it.copy(
                webViewRequest = WebViewChallengeRequest(
                    url = safeUrl,
                    title = title,
                    retryPluginId = retryPluginId,
                ),
            )
        }
    }

    fun dismissWebView() {
        interaction.update { it.copy(webViewRequest = null) }
    }

    fun onWebViewCookiesApplied() {
        val retryId = interaction.value.webViewRequest?.retryPluginId
        interaction.update {
            it.copy(
                webViewRequest = null,
                snackbarMessage = "Cookies synced from WebView.",
            )
        }
        if (retryId != null) {
            retryPluginSearch(retryId)
        }
    }

    fun showMessage(message: String) {
        interaction.update { it.copy(snackbarMessage = message) }
    }

    fun clearSnackbar() {
        interaction.update { it.copy(snackbarMessage = null) }
    }
}
