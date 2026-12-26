package com.noveldl.app.ui.queue

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAs
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noveldl.app.core.download.DownloadStatus
import com.noveldl.app.core.download.ExportedEpub
import com.noveldl.app.core.download.JobLiveProgress
import com.noveldl.app.core.download.PartLaneState
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.ui.components.NovelCoverThumbnail
import com.noveldl.app.ui.webview.CloudflareWebViewDialog
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    onOpenLogs: () -> Unit = {},
    viewModel: QueueViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var showClearFinishedDialog by rememberSaveable { mutableStateOf(false) }
    var jobPendingDeletion by remember { mutableStateOf<DownloadJobItemUi?>(null) }
    var deleteExportedFilesToo by rememberSaveable { mutableStateOf(false) }
    var recordPendingSaveAs by remember { mutableStateOf<ExportedEpub?>(null) }

    val saveCopyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(EpubExportManager.EPUB_MIME_TYPE),
    ) { targetUri ->
        val record = recordPendingSaveAs
        recordPendingSaveAs = null
        if (targetUri != null && record != null) {
            viewModel.saveCopyToUri(record, targetUri)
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
                title = { Text("Download Queue") },
                actions = {
                    if (state.hasFinishedJobs) {
                        IconButton(onClick = { showClearFinishedDialog = true }) {
                            Icon(
                                imageVector = Icons.Rounded.CleaningServices,
                                contentDescription = "Clear finished downloads",
                            )
                        }
                    }
                    IconButton(onClick = onOpenLogs) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = "App logs",
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        if (state.jobs.isEmpty()) {
            EmptyQueueState(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = state.jobs,
                    key = { it.job.id },
                ) { item ->
                    DownloadJobCard(
                        item = item,
                        onPause = { viewModel.pauseJob(item.job.id) },
                        onResume = { viewModel.resumeJob(item.job.id) },
                        onCancel = { viewModel.cancelJob(item.job.id) },
                        onCheckUpdates = { viewModel.checkForUpdates(item.job) },
                        onRequestDelete = {
                            deleteExportedFilesToo = false
                            jobPendingDeletion = item
                        },
                        onVerifyCloudflare = { viewModel.openWebViewForJob(item.job) },
                        onShareRecord = { record ->
                            val uri = viewModel.resolveShareUri(record)
                            if (uri == null) {
                                viewModel.showSnackbar("EPUB file is no longer available on disk.")
                            } else {
                                EpubShareHelper.shareEpub(
                                    context = context,
                                    uri = uri,
                                    fileName = record.fileName,
                                    title = item.job.novelTitle,
                                ).onFailure { err ->
                                    viewModel.showSnackbar(err.message ?: "Unable to share EPUB.")
                                }
                            }
                        },
                        onOpenRecord = { record ->
                            val uri = viewModel.resolveShareUri(record)
                            if (uri == null) {
                                viewModel.showSnackbar("EPUB file is no longer available on disk.")
                            } else {
                                EpubShareHelper.openEpub(
                                    context = context,
                                    uri = uri,
                                    fileName = record.fileName,
                                ).onFailure { err ->
                                    viewModel.showSnackbar(err.message ?: "Unable to open EPUB.")
                                }
                            }
                        },
                        onSaveAsRecord = { record ->
                            recordPendingSaveAs = record
                            saveCopyLauncher.launch(record.fileName)
                        },
                    )
                }
            }
        }
    }

    state.pendingUpdatePrompt?.let { check ->
        val firstNew = check.newChapters.firstOrNull()?.chapter?.name?.ifBlank {
            "Chapter ${check.newChapters.first().sourceChapterIndex}"
        }.orEmpty()
        val lastNew = check.newChapters.lastOrNull()?.chapter?.name?.ifBlank {
            "Chapter ${check.newChapters.last().sourceChapterIndex}"
        }.orEmpty()
        val rangePreview = if (check.newChapters.size == 1) {
            firstNew
        } else {
            "$firstNew \u2192 $lastNew"
        }

        AlertDialog(
            onDismissRequest = viewModel::dismissUpdatePrompt,
            title = { Text("${check.newChapters.size} New Chapter(s) Available") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = check.job.novelTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = rangePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Append to this download to rebuild the complete EPUB (reusing cached chapters), " +
                            "or export only the newly released chapters as a separate EPUB.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                Button(onClick = viewModel::applyUpdateAppendAndRebuild) {
                    Text("Update Full EPUB")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = viewModel::dismissUpdatePrompt) {
                        Text("Cancel")
                    }
                    FilledTonalButton(onClick = viewModel::applyUpdateAsSeparateEpub) {
                        Text("New Only")
                    }
                }
            },
        )
    }

    if (showClearFinishedDialog) {
        AlertDialog(
            onDismissRequest = { showClearFinishedDialog = false },
            title = { Text("Clear finished downloads?") },
            text = {
                Text(
                    "Removes completed and cancelled jobs from the queue and deletes temporary " +
                        "chapter caches. EPUB files already saved in Downloads/NovelDL/ will remain.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearFinishedDialog = false
                        viewModel.clearFinishedJobs()
                    },
                ) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearFinishedDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    jobPendingDeletion?.let { target ->
        AlertDialog(
            onDismissRequest = { jobPendingDeletion = null },
            title = { Text("Remove download?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Remove \"${target.job.novelTitle}\" and its cached chapters from the queue?",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (target.exportedFiles.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(
                                checked = deleteExportedFilesToo,
                                onCheckedChange = { deleteExportedFilesToo = it },
                            )
                            Text(
                                text = "Also delete app-cached EPUB export(s) (Downloads/NovelDL copies stay)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val id = target.job.id
                        val removeExports = deleteExportedFilesToo
                        jobPendingDeletion = null
                        viewModel.deleteJob(id, deleteLocalExports = removeExports)
                    },
                ) {
                    Text("Remove")
                }
            },
            dismissButton = {
                TextButton(onClick = { jobPendingDeletion = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    state.webViewChallenge?.let { challenge ->
        CloudflareWebViewDialog(
            initialUrl = challenge.url,
            title = challenge.title,
            onDismiss = viewModel::dismissWebView,
            onCookiesApplied = viewModel::onWebViewCookiesApplied,
        )
    }
}

@Composable
private fun EmptyQueueState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.DownloadDone,
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = "No downloads yet",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = "Open any novel from Browse, pick your chapter range, and queue an EPUB 3 export. " +
                "Multi-part progress, pause/resume controls, and ready EPUB files appear here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadJobCard(
    item: DownloadJobItemUi,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onCheckUpdates: () -> Unit,
    onRequestDelete: () -> Unit,
    onVerifyCloudflare: () -> Unit,
    onShareRecord: (ExportedEpub) -> Unit,
    onOpenRecord: (ExportedEpub) -> Unit,
    onSaveAsRecord: (ExportedEpub) -> Unit,
) {
    val job = item.job
    val status = item.status
    val liveProgress = item.liveProgress

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                NovelCoverThumbnail(
                    coverUrl = job.novelCoverUrl,
                    title = job.novelTitle,
                    cornerRadius = 8.dp,
                    modifier = Modifier
                        .width(56.dp)
                        .aspectRatio(2f / 3f),
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = job.novelTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = job.pluginName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusBadge(
                            status = status,
                            isCloudflare = job.isCloudflareBlocked,
                        )
                        if (job.parallelParts > 1 && status.isActive) {
                            MultiPartSpeedBadge(
                                parts = liveProgress?.parallelParts ?: job.parallelParts,
                                chaptersPerSecond = liveProgress?.chaptersPerSecond ?: 0.0,
                            )
                        }
                        val countLabel = buildString {
                            append("${job.completedChapters}/${job.totalChapters} ch")
                            if (job.failedChapters > 0) {
                                append(" · ${job.failedChapters} skipped")
                            }
                        }
                        Text(
                            text = countLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                    }
                }

                if (!status.isActive) {
                    IconButton(
                        onClick = onRequestDelete,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Remove download",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            // Progress bar(s) & current chapter status for active or paused jobs
            if (status == DownloadStatus.RUNNING ||
                status == DownloadStatus.QUEUED ||
                status == DownloadStatus.PACKAGING ||
                status == DownloadStatus.PAUSED
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (status == DownloadStatus.RUNNING &&
                        liveProgress != null &&
                        liveProgress.parts.size > 1
                    ) {
                        MultiPartSegmentedProgress(liveProgress = liveProgress)
                    } else if (status == DownloadStatus.PACKAGING ||
                        (status == DownloadStatus.QUEUED && job.completedChapters == 0)
                    ) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { item.progressFraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    val subtitle = when {
                        status == DownloadStatus.PACKAGING ->
                            job.currentChapterTitle ?: "Packaging EPUB 3..."
                        status == DownloadStatus.QUEUED -> "Waiting in queue..."
                        status == DownloadStatus.PAUSED && job.isCloudflareBlocked ->
                            "Paused — Cloudflare verification needed"
                        status == DownloadStatus.PAUSED -> "Paused (progress cached on disk)"
                        liveProgress?.cooldownActive == true ->
                            "Rate-limit detected — cooling down briefly..."
                        !job.currentChapterTitle.isNullOrBlank() ->
                            "Fetching: ${job.currentChapterTitle}"
                        else -> "Downloading chapters..."
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Error / warning / Cloudflare callout
            if (!job.errorMessage.isNullOrBlank()) {
                val containerColor = when {
                    job.isCloudflareBlocked -> MaterialTheme.colorScheme.tertiaryContainer
                    status == DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.errorContainer
                }
                val contentColor = when {
                    job.isCloudflareBlocked -> MaterialTheme.colorScheme.onTertiaryContainer
                    status == DownloadStatus.COMPLETED -> MaterialTheme.colorScheme.onSecondaryContainer
                    else -> MaterialTheme.colorScheme.onErrorContainer
                }
                Surface(
                    color = containerColor,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (job.isCloudflareBlocked) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = "Cloudflare verification required",
                                tint = contentColor,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Text(
                            text = job.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = contentColor,
                        )
                    }
                }
            }

            // Completed EPUB export file(s)
            if (status == DownloadStatus.COMPLETED && item.exportedFiles.isNotEmpty()) {
                HorizontalDivider()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item.exportedFiles.forEach { record ->
                        ExportedEpubRow(
                            record = record,
                            onShare = { onShareRecord(record) },
                            onOpen = { onOpenRecord(record) },
                            onSaveAs = { onSaveAsRecord(record) },
                        )
                    }
                }
            }

            // Job control actions
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (status) {
                    DownloadStatus.RUNNING,
                    DownloadStatus.QUEUED,
                    -> {
                        FilledTonalButton(onClick = onPause) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause download",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Pause")
                        }
                        OutlinedButton(onClick = onCancel) {
                            Icon(
                                imageVector = Icons.Rounded.Cancel,
                                contentDescription = "Cancel download",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }

                    DownloadStatus.PACKAGING -> {
                        OutlinedButton(onClick = onCancel) {
                            Icon(
                                imageVector = Icons.Rounded.Cancel,
                                contentDescription = "Cancel download",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Cancel")
                        }
                    }

                    DownloadStatus.PAUSED -> {
                        if (job.isCloudflareBlocked) {
                            Button(onClick = onVerifyCloudflare) {
                                Icon(
                                    imageVector = Icons.Rounded.Public,
                                    contentDescription = "Verify in WebView",
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Verify in WebView")
                            }
                        }
                        FilledTonalButton(onClick = onResume) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Resume download",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Resume")
                        }
                        OutlinedButton(onClick = onCancel) {
                            Text("Cancel")
                        }
                    }

                    DownloadStatus.FAILED,
                    DownloadStatus.CANCELLED,
                    -> {
                        Button(onClick = onResume) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = if (status == DownloadStatus.FAILED) "Retry download" else "Resume download",
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (status == DownloadStatus.FAILED) "Retry" else "Resume")
                        }
                    }

                    DownloadStatus.COMPLETED -> {
                        OutlinedButton(
                            onClick = onCheckUpdates,
                            enabled = !item.isCheckingUpdates,
                        ) {
                            if (item.isCheckingUpdates) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Update,
                                    contentDescription = "Check for updates",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (item.isCheckingUpdates) "Checking..." else "Check updates")
                        }
                        if (job.failedChapters > 0) {
                            OutlinedButton(onClick = onResume) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Retry skipped chapters",
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry ${job.failedChapters} skipped")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MultiPartSpeedBadge(
    parts: Int,
    chaptersPerSecond: Double,
) {
    val label = if (chaptersPerSecond >= 0.1) {
        String.format(Locale.US, "%dx · %.1f ch/s", parts, chaptersPerSecond)
    } else {
        "${parts}x parts"
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(6.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = "Parallel download speed",
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun MultiPartSegmentedProgress(liveProgress: JobLiveProgress) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            liveProgress.parts.forEach { lane ->
                val barColor = when (lane.state) {
                    PartLaneState.COMPLETED -> MaterialTheme.colorScheme.primary
                    PartLaneState.COOLDOWN -> MaterialTheme.colorScheme.tertiary
                    PartLaneState.ERROR -> MaterialTheme.colorScheme.error
                    PartLaneState.ACTIVE -> MaterialTheme.colorScheme.primary
                }
                LinearProgressIndicator(
                    progress = { lane.fraction },
                    color = barColor,
                    modifier = Modifier
                        .weight(1f)
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                )
            }
        }
        val summaryLine = liveProgress.parts.joinToString(" · ") { lane ->
            "P${lane.partIndex + 1} ${lane.completed}/${lane.total}"
        }
        Text(
            text = summaryLine,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportedEpubRow(
    record: ExportedEpub,
    onShare: () -> Unit,
    onOpen: () -> Unit,
    onSaveAs: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Exported EPUB ready",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = record.fileName,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = buildList {
                        if (record.totalVolumes > 1) {
                            add("Vol. ${record.volumeIndex}/${record.totalVolumes}")
                        }
                        if (record.chapterRangeLabel.isNotBlank()) {
                            add(record.chapterRangeLabel)
                        }
                        add(EpubShareHelper.formatByteSize(record.sizeBytes))
                        if (!record.mediaStoreUri.isNullOrBlank()) {
                            add("Downloads/NovelDL")
                        }
                    }.joinToString(" · ")
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilledTonalButton(
                    onClick = onShare,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Share EPUB",
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Share")
                }
                OutlinedButton(
                    onClick = onOpen,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "Open EPUB",
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Open")
                }
                TextButton(
                    onClick = onSaveAs,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SaveAs,
                        contentDescription = "Save EPUB copy",
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Save copy")
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(
    status: DownloadStatus,
    isCloudflare: Boolean,
) {
    val (label, container, content) = when {
        status == DownloadStatus.PAUSED && isCloudflare -> Triple(
            "Cloudflare",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        status == DownloadStatus.RUNNING -> Triple(
            "Downloading",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        status == DownloadStatus.PACKAGING -> Triple(
            "Packaging EPUB",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        status == DownloadStatus.QUEUED -> Triple(
            "Queued",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        status == DownloadStatus.PAUSED -> Triple(
            "Paused",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        status == DownloadStatus.COMPLETED -> Triple(
            "Completed",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        status == DownloadStatus.FAILED -> Triple(
            "Failed",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        else -> Triple(
            "Cancelled",
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Surface(
        color = container,
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = content,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}
