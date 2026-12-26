package com.noveldl.app.ui.logs

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.download.DownloadQueueManager
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.logging.LogEntry
import com.noveldl.app.core.logging.LogLevel
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class LogsViewModel @Inject constructor(
    private val appLogger: AppLogger,
    pluginRepositoryManager: PluginRepositoryManager,
    downloadQueueManager: DownloadQueueManager,
) : ViewModel() {

    val entries: StateFlow<List<LogEntry>> = appLogger.entries

    val installedPluginCount: StateFlow<Int> = pluginRepositoryManager.observeInstalledPlugins()
        .map { it.size }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0,
        )

    val activeJobCount: StateFlow<Int> = downloadQueueManager.observeActiveJobCount()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0,
        )

    fun diagnosticHeader(
        installedPluginCount: Int,
        activeJobCount: Int,
        levelFilter: LogLevel?,
        shownEntries: Int,
        totalEntries: Int,
    ): String = appLogger.buildDiagnosticHeader(
        installedPluginCount = installedPluginCount,
        activeJobCount = activeJobCount,
        levelFilter = levelFilter,
        shownEntries = shownEntries,
        totalEntries = totalEntries,
    )

    fun formatReport(
        levelFilter: LogLevel?,
        installedPluginCount: Int,
        activeJobCount: Int,
    ): String = appLogger.formatReport(
        levelFilter = levelFilter,
        installedPluginCount = installedPluginCount,
        activeJobCount = activeJobCount,
    )

    fun suggestedExportFilename(): String = appLogger.suggestedExportFilename()

    fun prepareShareIntent(
        levelFilter: LogLevel?,
        installedPluginCount: Int,
        activeJobCount: Int,
    ): Result<Intent> = runCatching {
        val file = appLogger.writeExportFile(
            levelFilter = levelFilter,
            installedPluginCount = installedPluginCount,
            activeJobCount = activeJobCount,
        )
        appLogger.buildShareIntent(file)
    }

    fun clearLogs() {
        appLogger.clear()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(
    onBack: () -> Unit,
    viewModel: LogsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val allEntries by viewModel.entries.collectAsStateWithLifecycle()
    val installedPluginCount by viewModel.installedPluginCount.collectAsStateWithLifecycle()
    val activeJobCount by viewModel.activeJobCount.collectAsStateWithLifecycle()

    var selectedLevelName by rememberSaveable { mutableStateOf<String?>(null) }
    var wrapLines by rememberSaveable { mutableStateOf(true) }
    var justCopied by remember { mutableStateOf(false) }
    var showClearDialog by rememberSaveable { mutableStateOf(false) }

    val selectedLevel = selectedLevelName?.let { name ->
        LogLevel.entries.firstOrNull { it.name == name }
    }
    val filteredEntries = remember(allEntries, selectedLevel) {
        if (selectedLevel == null) {
            allEntries
        } else {
            allEntries.filter { it.level == selectedLevel }
        }
    }
    val diagnosticHeader = remember(
        installedPluginCount,
        activeJobCount,
        selectedLevel,
        filteredEntries.size,
        allEntries.size,
    ) {
        viewModel.diagnosticHeader(
            installedPluginCount = installedPluginCount,
            activeJobCount = activeJobCount,
            levelFilter = selectedLevel,
            shownEntries = filteredEntries.size,
            totalEntries = allEntries.size,
        )
    }

    val levelCounts = remember(allEntries) { allEntries.groupingBy { it.level }.eachCount() }

    val listState = rememberLazyListState()

    LaunchedEffect(justCopied) {
        if (justCopied) {
            delay(2_000L)
            justCopied = false
        }
    }

    var autoScrollPending by remember(selectedLevelName) { mutableStateOf(true) }

    LaunchedEffect(autoScrollPending, filteredEntries.size) {
        if (autoScrollPending && filteredEntries.isNotEmpty()) {
            // Item 0 is the diagnostic header; entries occupy indices 1..filteredEntries.size.
            listState.scrollToItem(filteredEntries.size)
            autoScrollPending = false
        }
    }

    fun copyLogsToClipboard() {
        scope.launch {
            val report = withContext(Dispatchers.Default) {
                viewModel.formatReport(selectedLevel, installedPluginCount, activeJobCount)
            }
            val copied = runCatching {
                val clipboard = context.getSystemService(ClipboardManager::class.java)
                    ?: return@runCatching false
                clipboard.setPrimaryClip(ClipData.newPlainText("NovelDL Logs", report))
                true
            }.getOrDefault(false)
            if (copied) {
                justCopied = true
                Toast.makeText(context, "Copied logs to clipboard", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(
                    context,
                    "Logs too large for clipboard — use Save .log or Share",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    val saveLogLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    val report = viewModel.formatReport(
                        selectedLevel,
                        installedPluginCount,
                        activeJobCount,
                    )
                    runCatching {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(report.toByteArray(Charsets.UTF_8))
                        } ?: error("Unable to open output file")
                    }
                }
                result.onSuccess {
                    Toast.makeText(context, "Logs saved", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        "Export failed: ${err.localizedMessage ?: "Write error"}",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    fun shareLogs() {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                viewModel.prepareShareIntent(selectedLevel, installedPluginCount, activeJobCount)
            }
            result.onSuccess { intent ->
                runCatching { context.startActivity(intent) }.onFailure {
                    Toast.makeText(context, "No app available to share logs", Toast.LENGTH_SHORT).show()
                }
            }.onFailure { err ->
                Toast.makeText(
                    context,
                    "Share failed: ${err.localizedMessage ?: "Error"}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    if (showClearDialog) {
        AlertDialog(
            onDismissRequest = { showClearDialog = false },
            title = { Text("Clear App Logs?") },
            text = {
                Text("This removes all saved diagnostic log entries from this device.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.clearLogs()
                        showClearDialog = false
                        Toast.makeText(context, "Logs cleared", Toast.LENGTH_SHORT).show()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val colorScheme = MaterialTheme.colorScheme

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("App Logs") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = ::copyLogsToClipboard) {
                        Icon(
                            imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = "Copy logs",
                        )
                    }
                    IconButton(onClick = { saveLogLauncher.launch(viewModel.suggestedExportFilename()) }) {
                        Icon(Icons.Rounded.Download, contentDescription = "Save log file")
                    }
                    IconButton(onClick = ::shareLogs) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share log file")
                    }
                    IconButton(
                        onClick = {
                            if (allEntries.isNotEmpty()) {
                                showClearDialog = true
                            }
                        },
                        enabled = allEntries.isNotEmpty(),
                    ) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear logs")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                item {
                    FilterChip(
                        selected = selectedLevel == null,
                        onClick = { selectedLevelName = null },
                        label = { Text("All (${allEntries.size})") },
                    )
                }
                for (level in listOf(LogLevel.ERROR, LogLevel.WARN, LogLevel.INFO, LogLevel.DEBUG)) {
                    item(key = level.name) {
                        val count = levelCounts[level] ?: 0
                        FilterChip(
                            selected = selectedLevel == level,
                            onClick = { selectedLevelName = level.name },
                            label = { Text("${level.displayLabel} ($count)") },
                        )
                    }
                }
                item {
                    FilterChip(
                        selected = wrapLines,
                        onClick = { wrapLines = !wrapLines },
                        label = { Text("Wrap") },
                    )
                }
            }

            // Monospace selectable codeblock card with header copy action
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "${AppLogger.ACTIVE_LOG_FILENAME} · ${filteredEntries.size} entries",
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = ::copyLogsToClipboard,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = if (justCopied) "Logs copied" else "Copy logs",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (justCopied) "Copied" else "Copy")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        item(key = "diagnostic_header") {
                            val headerModifier = if (wrapLines) {
                                Modifier.fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                            }
                            Box(modifier = headerModifier.padding(bottom = 10.dp)) {
                                SelectionContainer {
                                    Text(
                                        text = diagnosticHeader.trimEnd(),
                                        color = colorScheme.onSurfaceVariant,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 18.sp,
                                        softWrap = wrapLines,
                                    )
                                }
                            }
                        }

                        if (filteredEntries.isEmpty()) {
                            item(key = "empty_logs") {
                                Text(
                                    text = "(no log entries)",
                                    color = colorScheme.onSurfaceVariant,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                )
                            }
                        } else {
                            items(
                                items = filteredEntries,
                                key = { it.id },
                            ) { entry ->
                                val formattedEntry = remember(entry, colorScheme) {
                                    buildLogEntryAnnotatedString(
                                        entry = entry,
                                        timestampColor = colorScheme.onSurfaceVariant,
                                        errorColor = colorScheme.error,
                                        warnColor = colorScheme.tertiary,
                                        infoColor = colorScheme.primary,
                                        debugColor = colorScheme.outline,
                                        messageColor = colorScheme.onSurface,
                                    )
                                }
                                val entryModifier = if (wrapLines) {
                                    Modifier.fillMaxWidth()
                                } else {
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                }
                                Box(modifier = entryModifier) {
                                    SelectionContainer {
                                        Text(
                                            text = formattedEntry,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            lineHeight = 18.sp,
                                            softWrap = wrapLines,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom quick actions: Copy, Save .log, Share
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = ::copyLogsToClipboard,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (justCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = if (justCopied) "Logs copied" else "Copy logs",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (justCopied) "Copied" else "Copy")
                }
                FilledTonalButton(
                    onClick = { saveLogLauncher.launch(viewModel.suggestedExportFilename()) },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "Save logs",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Save .log")
                }
                OutlinedButton(onClick = ::shareLogs) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Share logs",
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            }
        }
    }
}

private fun buildLogEntryAnnotatedString(
    entry: LogEntry,
    timestampColor: Color,
    errorColor: Color,
    warnColor: Color,
    infoColor: Color,
    debugColor: Color,
    messageColor: Color,
): AnnotatedString = buildAnnotatedString {
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> errorColor
        LogLevel.WARN -> warnColor
        LogLevel.INFO -> infoColor
        LogLevel.DEBUG -> debugColor
    }
    withStyle(SpanStyle(color = timestampColor)) {
        append(entry.timestampUtc)
        append(' ')
    }
    withStyle(SpanStyle(color = levelColor, fontWeight = FontWeight.SemiBold)) {
        append("[${entry.level.shortLabel}] ")
        append(entry.tag)
        append(": ")
    }
    withStyle(SpanStyle(color = if (entry.level == LogLevel.ERROR) errorColor else messageColor)) {
        append(entry.message)
    }
}
