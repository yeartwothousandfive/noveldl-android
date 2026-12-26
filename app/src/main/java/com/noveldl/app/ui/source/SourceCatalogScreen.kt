package com.noveldl.app.ui.source

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.ui.components.CloudflareErrorCard
import com.noveldl.app.ui.components.NovelGridCard
import com.noveldl.app.ui.webview.CloudflareWebViewDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceCatalogScreen(
    onBack: () -> Unit,
    onOpenNovel: (pluginId: String, novelPath: String, name: String, cover: String?) -> Unit,
    viewModel: SourceCatalogViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val keyboardController = LocalSoftwareKeyboardController.current

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                title = {
                    Column {
                        Text(
                            text = state.plugin?.name ?: state.pluginId,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val host = NovelUrlMatcher.extractDisplayHost(state.plugin?.site)
                        if (host.isNotBlank()) {
                            Text(
                                text = host,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    if (!state.plugin?.site.isNullOrBlank()) {
                        IconButton(onClick = { viewModel.openWebView(state.plugin?.site) }) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = "Open source in WebView",
                            )
                        }
                    }
                    IconButton(
                        onClick = viewModel::refresh,
                        enabled = !state.isLoading,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = viewModel::onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                placeholder = { Text("Search ${state.plugin?.name ?: "source"}") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = "Search source catalog") },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = viewModel::clearSearch) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        viewModel.submitSearch()
                    },
                ),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.mode == SourceBrowseMode.POPULAR,
                    onClick = { viewModel.selectMode(SourceBrowseMode.POPULAR) },
                    label = { Text(SourceBrowseMode.POPULAR.label) },
                )
                FilterChip(
                    selected = state.mode == SourceBrowseMode.LATEST,
                    onClick = { viewModel.selectMode(SourceBrowseMode.LATEST) },
                    label = { Text(SourceBrowseMode.LATEST.label) },
                )
                if (state.filterDefinitions.isNotEmpty()) {
                    FilterChip(
                        selected = state.activeFilterCount > 0 && state.mode != SourceBrowseMode.SEARCH,
                        onClick = viewModel::openFilterSheet,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = "Filter catalog",
                                modifier = Modifier.size(FilterChipDefaults.IconSize),
                            )
                        },
                        label = {
                            Text(
                                text = if (state.activeFilterCount > 0) {
                                    "Filters (${state.activeFilterCount})"
                                } else {
                                    "Filters"
                                },
                            )
                        },
                    )
                }
                if (state.activeSearchQuery.isNotBlank()) {
                    FilterChip(
                        selected = state.mode == SourceBrowseMode.SEARCH,
                        onClick = { viewModel.submitSearch() },
                        label = {
                            Text(
                                text = "\"${state.activeSearchQuery}\"",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            when {
                state.isLoading && state.novels.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                state.errorMessage != null && state.novels.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        CloudflareErrorCard(
                            message = state.errorMessage.orEmpty(),
                            isCloudflareChallenge = state.isCloudflareError,
                            onVerifyClick = { viewModel.openWebView(state.challengeUrl) },
                            onRetryClick = viewModel::refresh,
                        )
                    }
                }

                state.novels.isEmpty() -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "No novels found",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = if (state.mode == SourceBrowseMode.SEARCH) {
                                    "Try a different search term or browse Popular / Latest."
                                } else {
                                    "This source returned an empty list. If it is behind Cloudflare, try opening WebView."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 112.dp),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        itemsIndexed(
                            items = state.novels,
                            key = { idx, novel -> "$idx:${novel.path}" },
                        ) { _, novel ->
                            NovelGridCard(
                                novel = novel,
                                onClick = {
                                    onOpenNovel(
                                        state.pluginId,
                                        novel.path,
                                        novel.name,
                                        novel.cover,
                                    )
                                },
                            )
                        }

                        if (state.errorMessage != null) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "page-error") {
                                CloudflareErrorCard(
                                    message = state.errorMessage.orEmpty(),
                                    isCloudflareChallenge = state.isCloudflareError,
                                    onVerifyClick = { viewModel.openWebView(state.challengeUrl) },
                                    onRetryClick = viewModel::loadNextPage,
                                )
                            }
                        } else if (state.hasMorePages) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "load-more") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (state.isLoadingMore) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(28.dp),
                                            strokeWidth = 2.5.dp,
                                        )
                                    } else {
                                        OutlinedButton(onClick = viewModel::loadNextPage) {
                                            Text("Load Page ${state.currentPage + 1}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.isFilterSheetOpen && state.filterDefinitions.isNotEmpty()) {
        SourceCatalogFilterSheet(
            definitions = state.filterDefinitions,
            currentValues = state.filterValues,
            onDismiss = viewModel::dismissFilterSheet,
            onApply = viewModel::applyFilters,
            onReset = viewModel::resetFilters,
        )
    }

    state.webViewUrl?.let { url ->
        CloudflareWebViewDialog(
            initialUrl = url,
            title = state.plugin?.name ?: "Source Verification",
            onDismiss = viewModel::dismissWebView,
            onCookiesApplied = viewModel::onWebViewCookiesApplied,
        )
    }
}
