package com.noveldl.app.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noveldl.app.core.browse.GlobalSearchPluginOutcome
import com.noveldl.app.core.browse.MatchedNovelUrl
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.NovelItem
import com.noveldl.app.ui.components.NovelGridCard
import com.noveldl.app.ui.components.PluginSourceIcon
import com.noveldl.app.ui.webview.CloudflareWebViewDialog

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    onNavigateToPlugins: () -> Unit,
    onOpenSource: (pluginId: String) -> Unit,
    onOpenNovel: (pluginId: String, novelPath: String, name: String, cover: String?) -> Unit,
    viewModel: BrowseViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val clipboardManager = LocalClipboardManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    fun tryOpenPastedUrl() {
        keyboardController?.hide()
        when {
            state.urlInput.isBlank() -> Unit
            !state.isUrlValid -> viewModel.showMessage("Enter a valid http:// or https:// novel URL.")
            state.urlMatches.isEmpty() -> viewModel.showMessage(
                "No installed plugin matches ${state.parsedUrlHost ?: "that host"}.",
            )
            state.urlMatches.size == 1 -> {
                val match = state.urlMatches.first()
                onOpenNovel(match.plugin.id, match.novelPath, "", null)
            }
            else -> viewModel.showMessage("Multiple plugins match. Pick one below.")
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("NovelDL") },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item(key = "paste-url-card") {
                PasteUrlCard(
                    urlInput = state.urlInput,
                    isUrlValid = state.isUrlValid,
                    parsedHost = state.parsedUrlHost,
                    matches = state.urlMatches,
                    hasInstalledPlugins = state.installedPlugins.isNotEmpty(),
                    onUrlChange = viewModel::onUrlInputChange,
                    onPasteClick = {
                        val clip = clipboardManager.getText()?.text?.trim().orEmpty()
                        if (clip.isNotBlank()) {
                            viewModel.onUrlInputChange(clip)
                        } else {
                            viewModel.showMessage("Clipboard is empty.")
                        }
                    },
                    onClearClick = viewModel::clearUrlInput,
                    onSubmitUrl = { tryOpenPastedUrl() },
                    onMatchSelected = { match ->
                        keyboardController?.hide()
                        onOpenNovel(match.plugin.id, match.novelPath, "", null)
                    },
                    onNavigateToPlugins = onNavigateToPlugins,
                )
            }

            if (state.installedPlugins.isEmpty()) {
                item(key = "empty-sources") {
                    EmptySourcesCard(onNavigateToPlugins = onNavigateToPlugins)
                }
            } else {
                item(key = "global-search-bar") {
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = viewModel::onSearchQueryChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Search across ${state.installedPlugins.size} source(s)") },
                        placeholder = { Text("Novel title or keyword") },
                        leadingIcon = {
                            Icon(imageVector = Icons.Rounded.Search, contentDescription = "Search sources")
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (state.searchQuery.isNotEmpty()) {
                                    IconButton(onClick = viewModel::clearGlobalSearch) {
                                        Icon(
                                            imageVector = Icons.Rounded.Clear,
                                            contentDescription = "Clear search",
                                        )
                                    }
                                }
                                if (state.searchQuery.isNotBlank()) {
                                    IconButton(
                                        onClick = {
                                            keyboardController?.hide()
                                            viewModel.submitGlobalSearch()
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                            contentDescription = "Run search",
                                        )
                                    }
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                keyboardController?.hide()
                                viewModel.submitGlobalSearch()
                            },
                        ),
                    )
                }

                if (state.activeSearchQuery.isNotBlank()) {
                    item(key = "global-search-header") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Results for \"${state.activeSearchQuery}\"",
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = viewModel::clearGlobalSearch) {
                                    Text("Done")
                                }
                            }
                            if (state.isGlobalSearching) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }

                    items(
                        items = state.globalSearchSections,
                        key = { "search-${it.plugin.id}" },
                    ) { section ->
                        GlobalSearchSectionCard(
                            section = section,
                            onBrowseSource = { onOpenSource(section.plugin.id) },
                            onOpenNovel = { novel ->
                                onOpenNovel(
                                    section.plugin.id,
                                    novel.path,
                                    novel.name,
                                    novel.cover,
                                )
                            },
                            onRetry = { viewModel.retryPluginSearch(section.plugin.id) },
                            onVerifyCloudflare = { url ->
                                viewModel.openWebView(
                                    url = url,
                                    title = section.plugin.name,
                                    retryPluginId = section.plugin.id,
                                )
                            },
                        )
                    }
                } else {
                    item(key = "sources-section-header") {
                        Text(
                            text = "Installed Sources (${state.installedPlugins.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp),
                        )
                    }

                    items(
                        items = state.installedPlugins,
                        key = { it.id },
                    ) { plugin ->
                        InstalledSourceCard(
                            plugin = plugin,
                            onClick = { onOpenSource(plugin.id) },
                            onOpenWebView = {
                                viewModel.openWebView(
                                    url = plugin.site,
                                    title = plugin.name,
                                )
                            },
                        )
                    }
                }
            }
        }
    }

    state.webViewRequest?.let { req ->
        CloudflareWebViewDialog(
            initialUrl = req.url,
            title = req.title,
            onDismiss = viewModel::dismissWebView,
            onCookiesApplied = viewModel::onWebViewCookiesApplied,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PasteUrlCard(
    urlInput: String,
    isUrlValid: Boolean,
    parsedHost: String?,
    matches: List<MatchedNovelUrl>,
    hasInstalledPlugins: Boolean,
    onUrlChange: (String) -> Unit,
    onPasteClick: () -> Unit,
    onClearClick: () -> Unit,
    onSubmitUrl: () -> Unit,
    onMatchSelected: (MatchedNovelUrl) -> Unit,
    onNavigateToPlugins: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = urlInput,
                onValueChange = onUrlChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Paste novel URL") },
                placeholder = { Text("https://example.com/novel/...") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Link,
                        contentDescription = "Novel URL",
                    )
                },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (urlInput.isEmpty()) {
                            IconButton(onClick = onPasteClick) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPaste,
                                    contentDescription = "Paste from clipboard",
                                )
                            }
                        } else {
                            IconButton(onClick = onClearClick) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "Clear URL",
                                )
                            }
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onSubmitUrl() }),
            )

            if (urlInput.isNotBlank()) {
                when {
                    !isUrlValid -> {
                        Text(
                            text = "Enter a full novel URL (http:// or https://) to auto-match an installed source.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    matches.size == 1 -> {
                        val match = matches.first()
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Matched: ${match.plugin.name}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = match.novelPath,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                FilledTonalButton(onClick = { onMatchSelected(match) }) {
                                    Text("Open")
                                }
                            }
                        }
                    }

                    matches.size > 1 -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Multiple plugins match ${parsedHost.orEmpty()}. Choose one:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                matches.forEach { match ->
                                    AssistChip(
                                        onClick = { onMatchSelected(match) },
                                        label = { Text(match.plugin.name) },
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (hasInstalledPlugins) {
                                    "No installed plugin matches ${parsedHost.orEmpty()}."
                                } else {
                                    "Install a plugin for ${parsedHost.orEmpty()} first."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onNavigateToPlugins) {
                                Text("Plugins")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptySourcesCard(
    onNavigateToPlugins: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Extension,
                contentDescription = null,
                modifier = Modifier.size(44.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = "No sources installed yet",
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = "NovelDL ships with zero built-in scrapers. Import an " +
                    "LNReader-compatible plugin repository to browse, search, " +
                    "or download novels into EPUB 3.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(4.dp))
            FilledTonalButton(onClick = onNavigateToPlugins) {
                Text("Import Plugin Repository")
            }
        }
    }
}

@Composable
private fun InstalledSourceCard(
    plugin: InstalledPlugin,
    onClick: () -> Unit,
    onOpenWebView: () -> Unit,
) {
    ElevatedCard(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PluginSourceIcon(iconUrl = plugin.iconUrl, name = plugin.name)

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = plugin.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (plugin.site.isNotBlank()) {
                    Text(
                        text = plugin.site,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SourceBadge(text = plugin.lang)
                    SourceBadge(text = "v${plugin.version}")
                }
            }

            if (plugin.site.isNotBlank()) {
                IconButton(onClick = onOpenWebView) {
                    Icon(
                        imageVector = Icons.Rounded.Public,
                        contentDescription = "Open ${plugin.name} in WebView",
                    )
                }
            }
        }
    }
}

@Composable
private fun GlobalSearchSectionCard(
    section: GlobalSearchSectionUi,
    onBrowseSource: () -> Unit,
    onOpenNovel: (NovelItem) -> Unit,
    onRetry: () -> Unit,
    onVerifyCloudflare: (String) -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PluginSourceIcon(
                    iconUrl = section.plugin.iconUrl,
                    name = section.plugin.name,
                    size = 32.dp,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = section.plugin.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitle = when (val outcome = section.outcome) {
                        GlobalSearchPluginOutcome.Loading -> "Searching..."
                        is GlobalSearchPluginOutcome.Success ->
                            if (outcome.novels.isEmpty()) "No matches" else "${outcome.novels.size} result(s)"
                        is GlobalSearchPluginOutcome.Error ->
                            if (outcome.isCloudflareChallenge) "Cloudflare challenge" else "Search failed"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onBrowseSource) {
                    Text("Browse")
                }
            }

            when (val outcome = section.outcome) {
                GlobalSearchPluginOutcome.Loading -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                        )
                    }
                }

                is GlobalSearchPluginOutcome.Success -> {
                    if (outcome.novels.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(
                                items = outcome.novels,
                                key = { idx, novel -> "${section.plugin.id}:$idx:${novel.path}" },
                            ) { _, novel ->
                                NovelGridCard(
                                    novel = novel,
                                    onClick = { onOpenNovel(novel) },
                                    modifier = Modifier.width(120.dp),
                                )
                            }
                        }
                    }
                }

                is GlobalSearchPluginOutcome.Error -> {
                    Surface(
                        color = if (outcome.isCloudflareChallenge) {
                            MaterialTheme.colorScheme.tertiaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = outcome.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (outcome.isCloudflareChallenge) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                },
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (outcome.isCloudflareChallenge) {
                                    FilledTonalButton(
                                        onClick = { onVerifyCloudflare(outcome.challengeUrl) },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Shield,
                                            contentDescription = "Verify in WebView",
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Verify")
                                    }
                                }
                                OutlinedButton(onClick = onRetry) {
                                    Text("Retry")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}
