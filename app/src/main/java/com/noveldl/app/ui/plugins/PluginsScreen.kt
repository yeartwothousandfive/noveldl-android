package com.noveldl.app.ui.plugins

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.noveldl.app.core.plugin.model.AvailablePlugin
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.PluginRepository
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(
    viewModel: PluginsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var showAddRepoDialog by rememberSaveable { mutableStateOf(false) }
    var pendingUninstall by remember { mutableStateOf<InstalledPlugin?>(null) }
    var pendingDeleteRepo by remember { mutableStateOf<PluginRepository?>(null) }

    val localScriptPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val readResult = readLocalScriptUri(context, uri)
            readResult.onSuccess { (fileName, content) ->
                viewModel.importLocalPlugin(fileName, content)
            }.onFailure { err ->
                viewModel.showErrorMessage(err.message ?: "Unable to read selected file.")
            }
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val message = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        viewModel.clearSnackbar()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Plugins") },
                actions = {
                    IconButton(
                        onClick = {
                            localScriptPicker.launch(
                                arrayOf(
                                    "application/javascript",
                                    "text/javascript",
                                    "text/plain",
                                    "*/*",
                                ),
                            )
                        },
                        enabled = !state.isImportingLocal,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FileOpen,
                            contentDescription = "Import local .js plugin",
                        )
                    }
                    IconButton(
                        onClick = { viewModel.refreshAllRepositories() },
                        enabled = !state.isRefreshingRepos && state.repositories.isNotEmpty(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh repositories",
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    viewModel.clearAddRepoError()
                    showAddRepoDialog = true
                },
                icon = { Icon(Icons.Rounded.Add, contentDescription = "Add repository") },
                text = { Text("Add Repo") },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.isRefreshingRepos || state.isImportingLocal || state.isUpdatingAll) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            PrimaryTabRow(
                selectedTabIndex = state.selectedTab.ordinal,
            ) {
                PluginsTab.entries.forEach { tab ->
                    val count = when (tab) {
                        PluginsTab.INSTALLED -> state.installedPlugins.size
                        PluginsTab.CATALOG -> state.totalCatalogCount
                        PluginsTab.REPOSITORIES -> state.repositories.size
                    }
                    Tab(
                        selected = state.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        text = {
                            Text(
                                text = "${tab.label} ($count)",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            when (state.selectedTab) {
                PluginsTab.INSTALLED -> InstalledPluginsTab(
                    items = state.installedPlugins,
                    updatableCount = state.updatableCount,
                    isUpdatingAll = state.isUpdatingAll,
                    hasCatalog = state.totalCatalogCount > 0,
                    onUpdateAll = { viewModel.updateAllPlugins() },
                    onUpdate = { item -> viewModel.updatePlugin(item.plugin.id, item.plugin.name) },
                    onRequestUninstall = { pendingUninstall = it },
                    onOpenCatalog = { viewModel.selectTab(PluginsTab.CATALOG) },
                    onAddRepo = {
                        viewModel.clearAddRepoError()
                        showAddRepoDialog = true
                    },
                )

                PluginsTab.CATALOG -> CatalogPluginsTab(
                    items = state.catalogPlugins,
                    totalCatalogCount = state.totalCatalogCount,
                    searchQuery = state.searchQuery,
                    selectedLanguage = state.selectedLanguage,
                    languages = state.availableLanguages,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    onLanguageSelected = viewModel::onLanguageSelected,
                    onInstall = viewModel::installPlugin,
                    onAddRepo = {
                        viewModel.clearAddRepoError()
                        showAddRepoDialog = true
                    },
                )

                PluginsTab.REPOSITORIES -> RepositoriesTab(
                    repositories = state.repositories,
                    isRefreshing = state.isRefreshingRepos,
                    onToggleEnabled = viewModel::setRepositoryEnabled,
                    onRefresh = viewModel::refreshRepository,
                    onRequestDelete = { pendingDeleteRepo = it },
                    onAddRepo = {
                        viewModel.clearAddRepoError()
                        showAddRepoDialog = true
                    },
                )
            }
        }
    }

    if (showAddRepoDialog) {
        AddRepositoryDialog(
            isLoading = state.isAddingRepo,
            errorMessage = state.addRepoError,
            onDismiss = {
                if (!state.isAddingRepo) {
                    showAddRepoDialog = false
                    viewModel.clearAddRepoError()
                }
            },
            onConfirm = { url, name ->
                viewModel.addRepository(url, name) {
                    showAddRepoDialog = false
                }
            },
        )
    }

    pendingUninstall?.let { plugin ->
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = { Text("Uninstall plugin?") },
            text = {
                Text(
                    "Remove ${plugin.name} (v${plugin.version}) and its cached plugin storage from this device?",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.uninstallPlugin(plugin.id, plugin.name)
                        pendingUninstall = null
                    },
                ) {
                    Text("Uninstall")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingUninstall = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    pendingDeleteRepo?.let { repo ->
        AlertDialog(
            onDismissRequest = { pendingDeleteRepo = null },
            title = { Text("Remove repository?") },
            text = {
                Text(
                    "Remove \"${repo.name}\" and its catalog listing? Already installed plugins will remain installed.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.removeRepository(repo.id)
                        pendingDeleteRepo = null
                    },
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteRepo = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun InstalledPluginsTab(
    items: List<InstalledPluginUiItem>,
    updatableCount: Int,
    isUpdatingAll: Boolean,
    hasCatalog: Boolean,
    onUpdateAll: () -> Unit,
    onUpdate: (InstalledPluginUiItem) -> Unit,
    onRequestUninstall: (InstalledPlugin) -> Unit,
    onOpenCatalog: () -> Unit,
    onAddRepo: () -> Unit,
) {
    if (items.isEmpty()) {
        EmptyStateBlock(
            title = "No plugins installed",
            subtitle = if (hasCatalog) {
                "Open the Catalog tab to install sources from your imported repositories, or tap the file icon above to import a local .js script."
            } else {
                "NovelDL ships with zero bundled scrapers. Add an external LNReader plugins.min.json repository or import a local .js script."
            },
            primaryLabel = if (hasCatalog) "Browse Catalog" else "Add Repository",
            onPrimaryClick = if (hasCatalog) onOpenCatalog else onAddRepo,
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (updatableCount > 0) {
            item(key = "update-all-banner") {
                ElevatedCard(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$updatableCount update(s) available",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        FilledTonalButton(
                            onClick = onUpdateAll,
                            enabled = !isUpdatingAll,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SystemUpdateAlt,
                                contentDescription = "Update all plugins",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Update All")
                        }
                    }
                }
            }
        }

        items(items, key = { it.plugin.id }) { item ->
            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PluginIcon(iconUrl = item.plugin.iconUrl, name = item.plugin.name)

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = item.plugin.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (item.plugin.site.isNotBlank()) {
                            Text(
                                text = item.plugin.site,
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
                            MetadataBadge(text = "v${item.plugin.version}")
                            MetadataBadge(text = item.plugin.lang)
                            if (item.plugin.isLocalImport) {
                                MetadataBadge(text = "Local")
                            }
                        }
                    }

                    if (item.isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.5.dp,
                        )
                    } else {
                        if (item.hasUpdate) {
                            IconButton(onClick = { onUpdate(item) }) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdateAlt,
                                    contentDescription = "Update ${item.plugin.name} to v${item.availableUpdateVersion}",
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        IconButton(onClick = { onRequestUninstall(item.plugin) }) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Uninstall ${item.plugin.name}",
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogPluginsTab(
    items: List<AvailablePluginUiItem>,
    totalCatalogCount: Int,
    searchQuery: String,
    selectedLanguage: String,
    languages: List<String>,
    onSearchQueryChange: (String) -> Unit,
    onLanguageSelected: (String) -> Unit,
    onInstall: (AvailablePlugin) -> Unit,
    onAddRepo: () -> Unit,
) {
    if (totalCatalogCount == 0) {
        EmptyStateBlock(
            title = "Catalog is empty",
            subtitle = "Add an LNReader-compatible plugins.min.json URL to browse and install plugins.",
            primaryLabel = "Add Repository",
            onPrimaryClick = onAddRepo,
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            placeholder = { Text("Search sources by name, host, or language") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = "Search catalog") },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
        )

        if (languages.size > 1) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(languages, key = { it }) { lang ->
                    FilterChip(
                        selected = lang == selectedLanguage,
                        onClick = { onLanguageSelected(lang) },
                        label = { Text(lang) },
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }

        if (items.isEmpty()) {
            EmptyStateBlock(
                title = "No matching sources",
                subtitle = "Try clearing your search query or switching the language filter.",
                primaryLabel = "Reset Filters",
                onPrimaryClick = {
                    onSearchQueryChange("")
                    onLanguageSelected(PluginsUiState.ALL_LANGUAGES)
                },
            )
            return
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { "${it.plugin.repoId}:${it.plugin.pluginId}" }) { item ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PluginIcon(iconUrl = item.plugin.iconUrl, name = item.plugin.name)

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = item.plugin.name,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = item.plugin.site.ifBlank { item.repositoryName },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                MetadataBadge(text = "v${item.plugin.version}")
                                MetadataBadge(text = item.plugin.lang)
                            }
                        }

                        when {
                            item.isBusy -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.5.dp,
                                )
                            }

                            item.hasUpdate -> {
                                FilledTonalButton(onClick = { onInstall(item.plugin) }) {
                                    Text("Update")
                                }
                            }

                            item.isInstalled -> {
                                AssistChip(
                                    onClick = {},
                                    enabled = false,
                                    label = { Text("Installed") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "Installed",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    },
                                )
                            }

                            else -> {
                                OutlinedButton(onClick = { onInstall(item.plugin) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Download,
                                        contentDescription = "Install plugin",
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Install")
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
private fun RepositoriesTab(
    repositories: List<PluginRepository>,
    isRefreshing: Boolean,
    onToggleEnabled: (Long, Boolean) -> Unit,
    onRefresh: (Long) -> Unit,
    onRequestDelete: (PluginRepository) -> Unit,
    onAddRepo: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "import-only-notice") {
            ElevatedCard(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.elevatedCardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "Import-Only Plugin Architecture",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                    Text(
                        text = "NovelDL does not bundle any scrapers. Add third-party LNReader " +
                            "plugins.min.json URLs or import local .js scripts at runtime.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }

        if (repositories.isEmpty()) {
            item(key = "empty-repos") {
                EmptyStateBlock(
                    title = "No repositories added",
                    subtitle = "Tap Add Repo to import an external LNReader plugin repository.",
                    primaryLabel = "Add Repository",
                    onPrimaryClick = onAddRepo,
                )
            }
        } else {
            items(repositories, key = { it.id }) { repo ->
                ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = repo.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = repo.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Switch(
                                checked = repo.enabled,
                                onCheckedChange = { onToggleEnabled(repo.id, it) },
                            )
                        }

                        if (!repo.lastError.isNullOrBlank()) {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Warning,
                                        contentDescription = "Repository sync error",
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = repo.lastError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            val syncedLabel = repo.lastSyncedAt?.let { ts ->
                                val formatted = DateFormat.getDateTimeInstance(
                                    DateFormat.SHORT,
                                    DateFormat.SHORT,
                                ).format(Date(ts))
                                "${repo.pluginCount} plugins · Synced $formatted"
                            } ?: "${repo.pluginCount} plugins"
                            Text(
                                text = syncedLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Row {
                                IconButton(
                                    onClick = { onRefresh(repo.id) },
                                    enabled = !isRefreshing,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = "Refresh ${repo.name}",
                                    )
                                }
                                IconButton(onClick = { onRequestDelete(repo) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Delete,
                                        contentDescription = "Remove ${repo.name}",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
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
private fun AddRepositoryDialog(
    isLoading: Boolean,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (url: String, customName: String) -> Unit,
) {
    var url by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Plugin Repository") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Paste an LNReader-compatible plugins.min.json URL.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("Repository JSON URL") },
                    placeholder = { Text("https://.../plugins.min.json") },
                    singleLine = true,
                    enabled = !isLoading,
                    isError = !errorMessage.isNullOrBlank(),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name (optional)") },
                    singleLine = true,
                    enabled = !isLoading,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (isLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = "Fetching and validating manifest...",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(url, name) },
                enabled = !isLoading && url.isNotBlank(),
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isLoading) {
                Text("Cancel")
            }
        },
    )
}

@Composable
private fun PluginIcon(iconUrl: String, name: String) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Extension,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        if (iconUrl.isNotBlank()) {
            AsyncImage(
                model = iconUrl,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun MetadataBadge(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun EmptyStateBlock(
    title: String,
    subtitle: String,
    primaryLabel: String,
    onPrimaryClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Extension,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.outline,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 12.dp),
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        FilledTonalButton(onClick = onPrimaryClick) {
            Text(primaryLabel)
        }
    }
}

private suspend fun readLocalScriptUri(
    context: Context,
    uri: Uri,
): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
    runCatching {
        val resolver = context.contentResolver
        var fileName = "local-plugin.js"
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val queried = cursor.getString(idx)
                    if (!queried.isNullOrBlank()) fileName = queried
                }
            }
        }

        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        val input = resolver.openInputStream(uri)
            ?: throw IllegalStateException("Could not open selected file.")
        input.use { stream ->
            while (true) {
                val read = stream.read(buf)
                if (read == -1) break
                total += read
                if (total > PluginScriptStorage.MAX_SCRIPT_BYTES) {
                    throw IllegalArgumentException("Selected script exceeds 5 MB limit.")
                }
                out.write(buf, 0, read)
            }
        }
        fileName to out.toString(Charsets.UTF_8.name())
    }
}
