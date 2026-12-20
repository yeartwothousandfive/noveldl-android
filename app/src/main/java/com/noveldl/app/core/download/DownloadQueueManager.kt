package com.noveldl.app.core.download

import androidx.room.withTransaction
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.noveldl.app.core.database.NovelDlDatabase
import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.epub.LanguageCodeMapper
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.model.ChapterItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

data class EnqueueChapterSelection(
    val sourceChapterIndex: Int,
    val chapter: ChapterItem,
)

data class EnqueueDownloadRequest(
    val pluginId: String,
    val pluginName: String,
    val pluginSite: String,
    val pluginLanguage: String,
    val novelPath: String,
    val novelUrl: String,
    val novelTitle: String,
    val novelAuthor: String? = null,
    val novelArtist: String? = null,
    val novelSummary: String? = null,
    val novelGenres: String? = null,
    val novelStatus: String? = null,
    val novelCoverUrl: String? = null,
    val chapters: List<EnqueueChapterSelection>,
    val includeImages: Boolean,
    val chaptersPerVolume: Int,
    val requestDelayMs: Long,
)

/**
 * Coordinates the persistent Room download queue, per-chapter disk cache lifecycle,
 * and unique [WorkManager] execution of [NovelDownloadWorker].
 */
@Singleton
class DownloadQueueManager @Inject constructor(
    private val database: NovelDlDatabase,
    private val jobDao: DownloadJobDao,
    private val chapterDao: DownloadChapterDao,
    private val chapterCacheStorage: ChapterCacheStorage,
    private val exportManager: EpubExportManager,
    private val workManager: WorkManager,
    private val json: Json,
    private val logger: AppLogger,
) {
    fun observeJobs(): Flow<List<DownloadJobEntity>> = jobDao.observeAll()

    fun observeActiveJobCount(): Flow<Int> = jobDao.observeActiveCount()

    fun parseExportedFiles(outputFilesJson: String): List<ExportedEpubRecord> {
        if (outputFilesJson.isBlank() || outputFilesJson == "[]") return emptyList()
        return runCatching {
            json.decodeFromString<List<ExportedEpubRecord>>(outputFilesJson)
        }.getOrDefault(emptyList())
    }

    suspend fun enqueueDownload(request: EnqueueDownloadRequest): Result<Long> = runCatching {
        require(request.chapters.isNotEmpty()) { "Select at least one chapter to download." }
        require(request.pluginId.isNotBlank()) { "Plugin ID is required." }

        val now = System.currentTimeMillis()
        val jobId = database.withTransaction {
            val insertedJobId = jobDao.insert(
                DownloadJobEntity(
                    pluginId = request.pluginId,
                    pluginName = request.pluginName.ifBlank { request.pluginId },
                    pluginSite = request.pluginSite,
                    novelPath = request.novelPath,
                    novelUrl = request.novelUrl,
                    novelTitle = request.novelTitle.trim().ifEmpty { "Untitled Novel" },
                    novelAuthor = request.novelAuthor?.trim()?.takeIf { it.isNotEmpty() },
                    novelArtist = request.novelArtist?.trim()?.takeIf { it.isNotEmpty() },
                    novelSummary = request.novelSummary?.trim()?.takeIf { it.isNotEmpty() },
                    novelGenres = request.novelGenres?.trim()?.takeIf { it.isNotEmpty() },
                    novelStatus = request.novelStatus?.trim()?.takeIf { it.isNotEmpty() },
                    novelCoverUrl = request.novelCoverUrl?.trim()?.takeIf { it.isNotEmpty() },
                    novelLanguage = LanguageCodeMapper.toBcp47(request.pluginLanguage),
                    status = DownloadJobStatus.QUEUED.name,
                    totalChapters = request.chapters.size,
                    completedChapters = 0,
                    failedChapters = 0,
                    includeImages = request.includeImages,
                    chaptersPerVolume = request.chaptersPerVolume.coerceAtLeast(0),
                    requestDelayMs = request.requestDelayMs.coerceAtLeast(0L),
                    createdAt = now,
                    updatedAt = now,
                ),
            )

            val chapterEntities = request.chapters.mapIndexed { orderIdx, selection ->
                DownloadChapterEntity(
                    jobId = insertedJobId,
                    orderIndex = orderIdx,
                    sourceChapterIndex = selection.sourceChapterIndex,
                    chapterName = selection.chapter.name.trim()
                        .ifEmpty { "Chapter ${selection.sourceChapterIndex}" },
                    chapterPath = selection.chapter.path,
                    releaseTime = selection.chapter.releaseTime,
                    chapterNumber = selection.chapter.chapterNumber,
                    status = DownloadChapterStatus.PENDING.name,
                )
            }
            chapterDao.insertAll(chapterEntities)
            insertedJobId
        }

        val workId = scheduleQueueWorker()
        jobDao.updateWorkRequestId(jobId, workId, System.currentTimeMillis())
        logger.i(
            "Queue",
            "Enqueued job #$jobId '${request.novelTitle}' (${request.chapters.size} ch, plugin=${request.pluginId})",
        )
        jobId
    }.onFailure { err ->
        logger.e("Queue", "Failed to enqueue '${request.novelTitle}': ${err.message}", err)
    }

    suspend fun pauseJob(jobId: Long) {
        val job = jobDao.getById(jobId) ?: return
        val status = job.parsedStatus
        if (status == DownloadJobStatus.QUEUED || status == DownloadJobStatus.RUNNING) {
            jobDao.updateStatus(
                id = jobId,
                status = DownloadJobStatus.PAUSED.name,
                errorMessage = null,
                isCloudflareBlocked = false,
                challengeUrl = null,
                updatedAt = System.currentTimeMillis(),
            )
            logger.i("Queue", "Paused job #$jobId '${job.novelTitle}'")
        }
    }

    suspend fun resumeJob(jobId: Long) {
        val job = jobDao.getById(jobId) ?: return
        val now = System.currentTimeMillis()
        database.withTransaction {
            chapterDao.resetFailedToPending(jobId)
            val downloadedCount = chapterDao.countByStatus(
                jobId,
                DownloadChapterStatus.DOWNLOADED.name,
            )
            jobDao.updateProgress(
                id = jobId,
                completedChapters = downloadedCount,
                failedChapters = 0,
                currentChapterTitle = null,
                updatedAt = now,
            )
            jobDao.updateStatus(
                id = jobId,
                status = DownloadJobStatus.QUEUED.name,
                errorMessage = null,
                isCloudflareBlocked = false,
                challengeUrl = null,
                updatedAt = now,
            )
        }
        val workId = scheduleQueueWorker()
        jobDao.updateWorkRequestId(job.id, workId, System.currentTimeMillis())
        logger.i("Queue", "Resumed job #${job.id} '${job.novelTitle}'")
    }

    suspend fun cancelJob(jobId: Long) {
        val job = jobDao.getById(jobId) ?: return
        if (!job.parsedStatus.isTerminal) {
            jobDao.updateStatus(
                id = jobId,
                status = DownloadJobStatus.CANCELLED.name,
                errorMessage = "Cancelled by user.",
                isCloudflareBlocked = false,
                challengeUrl = null,
                updatedAt = System.currentTimeMillis(),
            )
            logger.i("Queue", "Cancelled job #$jobId '${job.novelTitle}'")
        }
    }

    suspend fun deleteJob(
        jobId: Long,
        deleteLocalExports: Boolean = false,
    ) {
        val existing = jobDao.getById(jobId)
        if (existing != null && !existing.parsedStatus.isTerminal) {
            jobDao.updateStatus(
                id = jobId,
                status = DownloadJobStatus.CANCELLED.name,
                errorMessage = null,
                isCloudflareBlocked = false,
                challengeUrl = null,
                updatedAt = System.currentTimeMillis(),
            )
        }
        jobDao.deleteById(jobId)
        withContext(Dispatchers.IO) {
            chapterCacheStorage.deleteJobCache(jobId)
            if (deleteLocalExports && existing != null) {
                parseExportedFiles(existing.outputFilesJson).forEach { record ->
                    exportManager.deleteLocalExport(record)
                }
            }
        }
    }

    suspend fun clearFinishedJobs() {
        val finished = jobDao.getByStatuses(
            listOf(DownloadJobStatus.COMPLETED.name, DownloadJobStatus.CANCELLED.name),
        )
        jobDao.deleteCompletedAndCancelled()
        withContext(Dispatchers.IO) {
            for (job in finished) {
                chapterCacheStorage.deleteJobCache(job.id)
            }
        }
    }

    private fun scheduleQueueWorker(): String {
        val request = OneTimeWorkRequestBuilder<NovelDownloadWorker>()
            .addTag(WORKER_TAG)
            .build()
        workManager.enqueueUniqueWork(
            UNIQUE_QUEUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
        return request.id.toString()
    }

    companion object {
        const val UNIQUE_QUEUE_WORK_NAME = "noveldl_download_queue_worker"
        const val WORKER_TAG = "noveldl_download_worker"
    }
}
