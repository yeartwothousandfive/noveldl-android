package com.noveldl.app.ui.queue

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.download.DownloadQueueManager
import com.noveldl.app.core.epub.EpubExportManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DownloadJobItemUi(
    val entity: DownloadJobEntity,
    val status: DownloadJobStatus,
    val exportedFiles: List<ExportedEpubRecord>,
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
)

data class QueueUiState(
    val jobs: List<DownloadJobItemUi> = emptyList(),
    val hasFinishedJobs: Boolean = false,
    val webViewChallenge: QueueWebViewChallenge? = null,
    val snackbarMessage: String? = null,
)

private data class QueueTransientState(
    val webViewChallenge: QueueWebViewChallenge? = null,
    val snackbarMessage: String? = null,
)

@HiltViewModel
class QueueViewModel @Inject constructor(
    private val queueManager: DownloadQueueManager,
    private val exportManager: EpubExportManager,
) : ViewModel() {

    private val transient = MutableStateFlow(QueueTransientState())

    val uiState: StateFlow<QueueUiState> = combine(
        queueManager.observeJobs(),
        transient,
    ) { jobs, ui ->
        val mapped = jobs.map { entity ->
            DownloadJobItemUi(
                entity = entity,
                status = entity.parsedStatus,
                exportedFiles = queueManager.parseExportedFiles(entity.outputFilesJson),
            )
        }
        QueueUiState(
            jobs = mapped,
            hasFinishedJobs = mapped.any { it.status.isTerminal },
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
                ),
            )
        }
    }

    fun dismissWebView() {
        transient.update { it.copy(webViewChallenge = null) }
    }

    fun onWebViewCookiesApplied() {
        val jobId = transient.value.webViewChallenge?.jobId
        transient.update {
            it.copy(
                webViewChallenge = null,
                snackbarMessage = "Cookies synced. Resuming download...",
            )
        }
        if (jobId != null) {
            viewModelScope.launch {
                queueManager.resumeJob(jobId)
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
