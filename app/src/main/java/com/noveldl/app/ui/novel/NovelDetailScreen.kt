package com.noveldl.app.ui.novel

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noveldl.app.ui.components.CloudflareErrorCard
import com.noveldl.app.ui.components.NovelCoverThumbnail
import com.noveldl.app.ui.webview.CloudflareWebViewDialog

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NovelDetailScreen(
    onBack: () -> Unit,
    onNavigateToQueue: () -> Unit = {},
    viewModel: NovelDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val keyboardController = LocalSoftwareKeyboardController.current

    var summaryExpanded by rememberSaveable { mutableStateOf(false) }
    var showExpressionDialog by rememberSaveable { mutableStateOf(false) }
    var showDownloadSheet by rememberSaveable { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        viewModel.confirmDownloadSelection()
    }

    LaunchedEffect(state.snackbarMessage, state.snackbarShowQueueAction) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        val actionLabel = if (state.snackbarShowQueueAction) "View Queue" else null
        val result = snackbarHostState.showSnackbar(
            message = msg,
            actionLabel = actionLabel,
            duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        viewModel.clearSnackbar()
        if (result == SnackbarResult.ActionPerformed) {
            onNavigateToQueue()
        }
    }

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
                    Text(
                        text = state.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    if (state.resolvedUrl.isNotBlank() || !state.plugin?.site.isNullOrBlank()) {
                        IconButton(onClick = viewModel::openWebViewForNovel) {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = "Open in WebView",
                            )
                        }
                    }
                    IconButton(
                        onClick = viewModel::loadNovel,
                        enabled = !state.isLoading,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Reload novel",
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (state.chapters.isNotEmpty()) {
                Surface(
                    tonalElevation = 3.dp,
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = state.selectionSummary,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val volumeNote = when {
                                state.selectedIndices.isEmpty() -> "Pick chapters to export"
                                state.estimatedVolumeCount <= 1 -> "1 EPUB 3 file"
                                else -> "${state.estimatedVolumeCount} EPUB 3 volumes (${state.settings.chaptersPerVolume} ch/vol)"
                            }
                            Text(
                                text = volumeNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Button(
                            onClick = { showDownloadSheet = true },
                            enabled = state.selectedIndices.isNotEmpty(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = "Download selected chapters",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Download")
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        when {
            state.isLoading && state.novel == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Fetching novel metadata & chapters...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            state.errorMessage != null && state.novel == null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .padding(16.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    CloudflareErrorCard(
                        message = state.errorMessage.orEmpty(),
                        isCloudflareChallenge = state.isCloudflareError,
                        onVerifyClick = viewModel::openWebViewForNovel,
                        onRetryClick = viewModel::loadNovel,
                    )
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "novel-header") {
                        NovelHeaderSection(
                            state = state,
                            summaryExpanded = summaryExpanded,
                            onToggleSummary = { summaryExpanded = !summaryExpanded },
                        )
                    }

                    if (state.isLoadingChapterPages && state.totalChapterPages > 0) {
                        item(key = "chapter-pages-progress") {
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
                                        Text(
                                            text = "Loading chapter pages (${state.loadedChapterPages}/${state.totalChapterPages})...",
                                            style = MaterialTheme.typography.labelLarge,
                                        )
                                        TextButton(onClick = viewModel::cancelChapterPageLoading) {
                                            Text("Stop")
                                        }
                                    }
                                    LinearProgressIndicator(
                                        progress = {
                                            if (state.totalChapterPages > 0) {
                                                state.loadedChapterPages.toFloat() / state.totalChapterPages.toFloat()
                                            } else {
                                                0f
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }

                    if (state.chapterPagesError != null) {
                        item(key = "chapter-pages-error") {
                            CloudflareErrorCard(
                                message = state.chapterPagesError.orEmpty(),
                                isCloudflareChallenge = state.isChapterPagesCloudflare,
                                onVerifyClick = viewModel::openWebViewForChapterPages,
                                onRetryClick = viewModel::retryRemainingChapterPages,
                            )
                        }
                    }

                    if (state.chapters.isNotEmpty()) {
                        item(key = "range-picker-card") {
                            ChapterRangePickerCard(
                                totalChapters = state.chapters.size,
                                selectionSummary = state.selectionSummary,
                                rangeStart = state.rangeStartInput,
                                rangeEnd = state.rangeEndInput,
                                rangeError = state.rangeError,
                                onRangeStartChange = viewModel::onRangeStartChange,
                                onRangeEndChange = viewModel::onRangeEndChange,
                                onApplyRange = {
                                    keyboardController?.hide()
                                    viewModel.applyNumericRange()
                                },
                                onSelectAll = viewModel::selectAllChapters,
                                onSelectFirst50 = { viewModel.selectFirst(50) },
                                onSelectLast50 = { viewModel.selectLast(50) },
                                onClearSelection = viewModel::clearSelection,
                                onOpenExpressionDialog = { showExpressionDialog = true },
                            )
                        }

                        item(key = "chapter-list-controls") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = state.chapterFilterQuery,
                                    onValueChange = viewModel::onChapterFilterChange,
                                    modifier = Modifier.weight(1f),
                                    placeholder = { Text("Filter ${state.chapters.size} chapters") },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.Search, contentDescription = "Filter chapters")
                                    },
                                    trailingIcon = {
                                        if (state.chapterFilterQuery.isNotEmpty()) {
                                            IconButton(onClick = { viewModel.onChapterFilterChange("") }) {
                                                Icon(
                                                    Icons.Rounded.Clear,
                                                    contentDescription = "Clear chapter filter",
                                                )
                                            }
                                        }
                                    },
                                    singleLine = true,
                                )
                                AssistChip(
                                    onClick = viewModel::toggleSortOrder,
                                    label = {
                                        Text(if (state.sortAscending) "1\u2192N" else "N\u21921")
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.SwapVert,
                                            contentDescription = "Toggle sort order",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    },
                                )
                            }
                        }

                        items(
                            items = state.visibleChapters,
                            key = { "ch-${it.index}-${it.chapter.path}" },
                        ) { indexed ->
                            ChapterRowItem(
                                indexed = indexed,
                                selected = indexed.index in state.selectedIndices,
                                onToggle = { viewModel.toggleChapter(indexed.index) },
                            )
                        }
                    } else if (!state.isLoading && !state.isLoadingChapterPages) {
                        item(key = "no-chapters") {
                            ElevatedCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "No chapters found",
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                    Text(
                                        text = "This source did not return any chapters. If the page requires verification or login, open WebView from the top bar and reload.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExpressionDialog) {
        RangeExpressionDialog(
            totalChapters = state.chapters.size,
            onDismiss = { showExpressionDialog = false },
            onApply = { expr ->
                val error = viewModel.applyRangeExpression(expr)
                if (error == null) {
                    showExpressionDialog = false
                }
                error
            },
        )
    }

    if (showDownloadSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showDownloadSheet = false },
            sheetState = sheetState,
        ) {
            DownloadPreviewSheetContent(
                state = state,
                onSelectParallelParts = viewModel::setDownloadParallelParts,
                onDismiss = { showDownloadSheet = false },
                onConfirm = {
                    showDownloadSheet = false
                    val needsNotificationPermission =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                    if (needsNotificationPermission) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.confirmDownloadSelection()
                    }
                },
            )
        }
    }

    state.webViewUrl?.let { url ->
        CloudflareWebViewDialog(
            initialUrl = url,
            title = state.plugin?.name ?: state.title,
            onDismiss = viewModel::dismissWebView,
            onCookiesApplied = viewModel::onWebViewCookiesApplied,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NovelHeaderSection(
    state: NovelDetailUiState,
    summaryExpanded: Boolean,
    onToggleSummary: () -> Unit,
) {
    val novel = state.novel
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                NovelCoverThumbnail(
                    coverUrl = state.coverUrl,
                    title = state.title,
                    modifier = Modifier
                        .width(104.dp)
                        .aspectRatio(2f / 3f),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = state.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val author = novel?.author?.trim().orEmpty()
                    if (author.isNotBlank()) {
                        Text(
                            text = "By $author",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    val artist = novel?.artist?.trim().orEmpty()
                    if (artist.isNotBlank() && !artist.equals(author, ignoreCase = true)) {
                        Text(
                            text = "Artist: $artist",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.plugin?.name?.takeIf { it.isNotBlank() }?.let { pluginName ->
                            MetaPill(text = pluginName, highlight = true)
                        }
                        novel?.status?.trim()?.takeIf { it.isNotBlank() }?.let { status ->
                            MetaPill(text = status, highlight = false)
                        }
                        if (state.chapters.isNotEmpty()) {
                            MetaPill(text = "${state.chapters.size} chapters", highlight = false)
                        }
                    }
                }
            }

            val genres = novel?.genres
                ?.split(',', ';')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.distinct()
                .orEmpty()
            if (genres.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    genres.take(12).forEach { genre ->
                        MetaPill(text = genre, highlight = false)
                    }
                }
            }

            val summary = novel?.summary?.trim().orEmpty()
            if (summary.isNotBlank()) {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (summaryExpanded) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (summary.length > 180 || summary.count { it == '\n' } >= 3) {
                        TextButton(
                            onClick = onToggleSummary,
                            contentPadding = PaddingValues(0.dp),
                        ) {
                            Text(if (summaryExpanded) "Show less" else "Show more")
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChapterRangePickerCard(
    totalChapters: Int,
    selectionSummary: String,
    rangeStart: String,
    rangeEnd: String,
    rangeError: String?,
    onRangeStartChange: (String) -> Unit,
    onRangeEndChange: (String) -> Unit,
    onApplyRange: () -> Unit,
    onSelectAll: () -> Unit,
    onSelectFirst50: () -> Unit,
    onSelectLast50: () -> Unit,
    onClearSelection: () -> Unit,
    onOpenExpressionDialog: () -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Chapter Range",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = selectionSummary,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AssistChip(
                    onClick = onSelectAll,
                    label = { Text("All ($totalChapters)") },
                )
                if (totalChapters > 50) {
                    AssistChip(
                        onClick = onSelectFirst50,
                        label = { Text("First 50") },
                    )
                    AssistChip(
                        onClick = onSelectLast50,
                        label = { Text("Last 50") },
                    )
                }
                AssistChip(
                    onClick = onOpenExpressionDialog,
                    label = { Text("Custom") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Custom chapter range",
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                AssistChip(
                    onClick = onClearSelection,
                    label = { Text("Clear") },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = rangeStart,
                    onValueChange = onRangeStartChange,
                    modifier = Modifier.weight(1f),
                    label = { Text("From") },
                    placeholder = { Text("1") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next,
                    ),
                )
                OutlinedTextField(
                    value = rangeEnd,
                    onValueChange = onRangeEndChange,
                    modifier = Modifier.weight(1f),
                    label = { Text("To") },
                    placeholder = { Text(totalChapters.toString()) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onApplyRange() }),
                )
                FilledTonalButton(onClick = onApplyRange) {
                    Text("Apply")
                }
            }

            if (!rangeError.isNullOrBlank()) {
                Text(
                    text = rangeError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun ChapterRowItem(
    indexed: IndexedChapter,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        tonalElevation = if (selected) 2.dp else 0.dp,
        color = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = indexed.chapter.name.ifBlank { "Chapter ${indexed.index + 1}" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val metaParts = buildList {
                    add("#${indexed.index + 1}")
                    indexed.chapter.releaseTime?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                Text(
                    text = metaParts.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun RangeExpressionDialog(
    totalChapters: Int,
    onDismiss: () -> Unit,
    onApply: (String) -> String?,
) {
    var expression by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Custom Chapter Range") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Enter single chapters or ranges between 1 and $totalChapters " +
                        "(e.g. 1-50, 75, 100-).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = expression,
                    onValueChange = {
                        expression = it
                        error = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Range expression") },
                    placeholder = { Text("1-50, 75-100") },
                    singleLine = true,
                    isError = error != null,
                )
                if (error != null) {
                    Text(
                        text = error.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val err = onApply(expression)
                    if (err != null) {
                        error = err
                    }
                },
            ) {
                Text("Select")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadPreviewSheetContent(
    state: NovelDetailUiState,
    onSelectParallelParts: (Int) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Prepare EPUB 3 Download",
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = state.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        HorizontalDivider()
        SheetInfoRow(label = "Selection", value = state.selectionSummary)
        SheetInfoRow(label = "Output file", value = state.suggestedFileName)
        SheetInfoRow(
            label = "Volume split",
            value = if (state.settings.chaptersPerVolume == 0) {
                "Single EPUB"
            } else {
                "${state.estimatedVolumeCount} volume(s) (${state.settings.chaptersPerVolume} ch/vol)"
            },
        )
        SheetInfoRow(
            label = "Chapter images",
            value = if (state.settings.includeChapterImages) "Embed inline images" else "Text only",
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SheetInfoRow(
                label = "Download parts",
                value = if (state.selectedParallelParts <= 1) {
                    "1x (Sequential)"
                } else {
                    "${state.selectedParallelParts}x parallel"
                },
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(1, 2, 3, 4, 6).forEach { count ->
                    FilterChip(
                        selected = state.selectedParallelParts == count,
                        onClick = { onSelectParallelParts(count) },
                        label = { Text("${count}x") },
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text("Cancel")
            }
            Button(
                onClick = onConfirm,
                modifier = Modifier.weight(2f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = "Queue EPUB download",
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Queue EPUB")
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun SheetInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MetaPill(
    text: String,
    highlight: Boolean,
) {
    Surface(
        color = if (highlight) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
