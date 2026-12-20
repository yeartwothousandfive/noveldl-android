package com.noveldl.app.ui.queue

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.download.DownloadProgressTracker
import com.noveldl.app.core.download.DownloadQueueManager
import com.noveldl.app.core.download.EnqueueDownloadRequest
import com.noveldl.app.core.download.IncrementalUpdateCheckResult
import com.noveldl.app.core.download.IncrementalUpdateService
import com.noveldl.app.core.download.JobLiveProgress
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DownloadJobItemUi(
    val entity: DownloadJobEntity,
    val status: DownloadJobStatus,
    val exportedFiles: List<ExportedEpubRecord>,
    val liveProgress: JobLiveProgress? = null,
    val isCheckingUpdates: Boolean = false,
) {
    val progressFraction: Float
        get() = if (entity.totalChapters > 0) {
            ((entity.completedChapters + entity.failedChapters).toFloat() / entity.totalChapters.toFloat())
                .coerceIn(0f, 1f)
        } else {
            0f
        }
}

data class QueueWebViewChallenge(
    val jobId: Long,
    val title: String,
    val url: String,
    val retryMode: QueueWebViewRetryMode = QueueWebViewRetryMode.RESUME_DOWNLOAD,
)

enum class QueueWebViewRetryMode {
    RESUME_DOWNLOAD,
    CHECK_UPDATES,
}

data class QueueUiState(
    val jobs: List<DownloadJobItemUi> = emptyList(),
    val hasFinishedJobs: Boolean = false,
    val pendingUpdatePrompt: IncrementalUpdateCheckResult? = null,
    val webViewChallenge: QueueWebViewChallenge? = null,
    val snackbarMessage: String? = null,
)

private data class QueueTransientState(
    val checkingUpdateJobIds: Set<Long> = emptySet(),
    val pendingUpdatePrompt: IncrementalUpdateCheckResult? = null,
    val webViewChallenge: QueueWebViewChallenge? = null,
    val snackbarMessage: String? = null,
)

@HiltViewModel
class QueueViewModel @Inject constructor(
    private val queueManager: DownloadQueueManager,
    private val progressTracker: DownloadProgressTracker,
    private val incrementalUpdateService: IncrementalUpdateService,
    private val exportManager: EpubExportManager,
    private val appPreferences: AppPreferences,
) : ViewModel() {

    private val transient = MutableStateFlow(QueueTransientState())

    val uiState: StateFlow<QueueUiState> = combine(
        queueManager.observeJobs(),
        progressTracker.progressByJob,
        transient,
    ) { jobs, liveMap, ui ->
        val mapped = jobs.map { entity ->
            DownloadJobItemUi(
                entity = entity,
                status = entity.parsedStatus,
                exportedFiles = queueManager.parseExportedFiles(entity.outputFilesJson),
                liveProgress = liveMap[entity.id],
                isCheckingUpdates = entity.id in ui.checkingUpdateJobIds,
            )
        }
        QueueUiState(
            jobs = mapped,
            hasFinishedJobs = mapped.any { it.status.isTerminal },
            pendingUpdatePrompt = ui.pendingUpdatePrompt,
            webViewChallenge = ui.webViewChallenge,
            snackbarMessage = ui.snackbarMessage,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = QueueUiState(),
    )

    fun pauseJob(jobId: Long) {
        viewModelScope.launch {
            queueManager.pauseJob(jobId)
        }
    }

    fun resumeJob(jobId: Long) {
        viewModelScope.launch {
            queueManager.resumeJob(jobId)
            showSnackbar("Resumed download.")
        }
    }

    fun cancelJob(jobId: Long) {
        viewModelScope.launch {
            queueManager.cancelJob(jobId)
            showSnackbar("Download cancelled.")
        }
    }

    fun deleteJob(jobId: Long, deleteLocalExports: Boolean) {
        viewModelScope.launch {
            queueManager.deleteJob(jobId, deleteLocalExports = deleteLocalExports)
            showSnackbar("Removed from queue.")
        }
    }

    fun clearFinishedJobs() {
        viewModelScope.launch {
            queueManager.clearFinishedJobs()
            showSnackbar("Cleared finished downloads.")
        }
    }

    fun checkForUpdates(job: DownloadJobEntity) {
        if (job.id in transient.value.checkingUpdateJobIds) return
        viewModelScope.launch {
            transient.update { it.copy(checkingUpdateJobIds = it.checkingUpdateJobIds + job.id) }
            val result = incrementalUpdateService.checkForNewChapters(job)
            transient.update { it.copy(checkingUpdateJobIds = it.checkingUpdateJobIds - job.id) }

            result.onSuccess { check ->
                if (check.newChapters.isEmpty()) {
                    showSnackbar("Already up to date (${check.totalRemoteChapters} chapters).")
                } else {
                    transient.update { it.copy(pendingUpdatePrompt = check) }
                }
            }.onFailure { err ->
                val runtimeErr = err as? PluginRuntimeException
                if (runtimeErr?.isCloudflareChallenge == true) {
                    val cfUrl = runtimeErr.url?.takeIf { it.isNotBlank() }
                        ?: job.novelUrl.takeIf { it.isNotBlank() }
                        ?: job.pluginSite
                    val safeUrl = NovelUrlMatcher.normalizeInputUrl(cfUrl)?.toString()
                    if (safeUrl != null) {
                        transient.update {
                            it.copy(
                                webViewChallenge = QueueWebViewChallenge(
                                    jobId = job.id,
                                    title = job.pluginName.ifBlank { job.novelTitle },
                                    url = safeUrl,
                                    retryMode = QueueWebViewRetryMode.CHECK_UPDATES,
                                ),
                            )
                        }
                        return@onFailure
                    }
                }
                showSnackbar("Update check failed: ${err.message ?: "Unknown error"}")
            }
        }
    }

    fun dismissUpdatePrompt() {
        transient.update { it.copy(pendingUpdatePrompt = null) }
    }

    fun applyUpdateAppendAndRebuild() {
        val check = transient.value.pendingUpdatePrompt ?: return
        transient.update { it.copy(pendingUpdatePrompt = null) }
        viewModelScope.launch {
            val settings = runCatching { appPreferences.settings.first() }.getOrDefault(UserSettings())
            queueManager.appendNewChaptersToJob(
                jobId = check.job.id,
                newChapters = check.newChapters,
                parallelParts = settings.parallelConnections,
            ).onSuccess { count ->
                showSnackbar("Queued $count new chapter(s) to update EPUB.")
            }.onFailure { err ->
                showSnackbar("Failed to queue update: ${err.message ?: "Unknown error"}")
            }
        }
    }

    fun applyUpdateAsSeparateEpub() {
        val check = transient.value.pendingUpdatePrompt ?: return
        transient.update { it.copy(pendingUpdatePrompt = null) }
        viewModelScope.launch {
            val settings = runCatching { appPreferences.settings.first() }.getOrDefault(UserSettings())
            val job = check.job
            val novel = check.updatedNovel
            val request = EnqueueDownloadRequest(
                pluginId = job.pluginId,
                pluginName = job.pluginName,
                pluginSite = job.pluginSite,
                pluginLanguage = job.novelLanguage,
                novelPath = job.novelPath,
                novelUrl = check.resolvedUrl.ifBlank { job.novelUrl },
                novelTitle = novel.name.takeIf { it.isNotBlank() } ?: job.novelTitle,
                novelAuthor = novel.author ?: job.novelAuthor,
                novelArtist = novel.artist ?: job.novelArtist,
                novelSummary = novel.summary ?: job.novelSummary,
                novelGenres = novel.genres ?: job.novelGenres,
                novelStatus = novel.status ?: job.novelStatus,
                novelCoverUrl = novel.cover ?: job.novelCoverUrl,
                chapters = check.newChapters,
                includeImages = settings.includeChapterImages,
                chaptersPerVolume = settings.chaptersPerVolume,
                requestDelayMs = settings.requestDelayMs,
                parallelParts = settings.parallelConnections,
            )
            queueManager.enqueueDownload(request).onSuccess {
                showSnackbar("Queued ${check.newChapters.size} new chapter(s) as a separate EPUB.")
            }.onFailure { err ->
                showSnackbar("Failed to queue new chapters: ${err.message ?: "Unknown error"}")
            }
        }
    }

    fun openWebViewForJob(job: DownloadJobEntity) {
        val rawCandidate = job.challengeUrl?.takeIf { it.isNotBlank() }
            ?: job.novelUrl.takeIf { it.isNotBlank() }
            ?: job.pluginSite
        val safeUrl = NovelUrlMatcher.normalizeInputUrl(rawCandidate)?.toString()
        if (safeUrl == null) {
            showSnackbar("No valid verification URL available.")
            return
        }
        transient.update {
            it.copy(
                webViewChallenge = QueueWebViewChallenge(
                    jobId = job.id,
                    title = job.pluginName.ifBlank { job.novelTitle },
                    url = safeUrl,
                    retryMode = QueueWebViewRetryMode.RESUME_DOWNLOAD,
                ),
            )
        }
    }

    fun dismissWebView() {
        transient.update { it.copy(webViewChallenge = null) }
    }

    fun onWebViewCookiesApplied() {
        val challenge = transient.value.webViewChallenge
        transient.update {
            it.copy(
                webViewChallenge = null,
                snackbarMessage = if (challenge?.retryMode == QueueWebViewRetryMode.CHECK_UPDATES) {
                    "Cookies synced. Rechecking for new chapters..."
                } else {
                    "Cookies synced. Resuming download..."
                },
            )
        }
        if (challenge != null) {
            when (challenge.retryMode) {
                QueueWebViewRetryMode.RESUME_DOWNLOAD -> {
                    viewModelScope.launch { queueManager.resumeJob(challenge.jobId) }
                }
                QueueWebViewRetryMode.CHECK_UPDATES -> {
                    val target = uiState.value.jobs.firstOrNull { it.entity.id == challenge.jobId }?.entity
                    if (target != null) {
                        checkForUpdates(target)
                    }
                }
            }
        }
    }

    fun resolveShareUri(record: ExportedEpubRecord): Uri? =
        exportManager.resolveShareUri(record)

    fun saveCopyToUri(record: ExportedEpubRecord, destinationUri: Uri) {
        viewModelScope.launch {
            val result = exportManager.copyToDocumentUri(record, destinationUri)
            result.onSuccess {
                showSnackbar("Saved ${record.fileName}.")
            }.onFailure { err ->
                showSnackbar("Failed to save copy: ${err.message ?: "Unknown error"}")
            }
        }
    }

    fun showSnackbar(message: String) {
        transient.update { it.copy(snackbarMessage = message) }
    }

    fun clearSnackbar() {
        transient.update { it.copy(snackbarMessage = null) }
    }
}
