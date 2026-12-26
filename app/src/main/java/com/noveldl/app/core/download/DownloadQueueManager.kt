package com.noveldl.app.core.download

import android.net.Uri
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
import com.noveldl.app.core.preferences.UserSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Abstraction over [WorkManager] queue scheduling/cancellation so [DownloadQueueManager]
 * can be unit-tested on the JVM without Robolectric.
 */
interface QueueWorkScheduler {
    fun enqueueUniqueQueueWork(): String
    fun cancelWorkById(workRequestId: String)
}

internal class WorkManagerQueueWorkScheduler(
    private val workManager: WorkManager,
) : QueueWorkScheduler {
    override fun enqueueUniqueQueueWork(): String {
        val request = OneTimeWorkRequestBuilder<NovelDownloadWorker>()
            .addTag(DownloadQueueManager.WORKER_TAG)
            .build()
        workManager.enqueueUniqueWork(
            DownloadQueueManager.UNIQUE_QUEUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request,
        )
        return request.id.toString()
    }

    override fun cancelWorkById(workRequestId: String) {
        val uuid = runCatching { UUID.fromString(workRequestId) }.getOrNull() ?: return
        workManager.cancelWorkById(uuid)
    }
}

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
    val parallelParts: Int = UserSettings.DEFAULT_PARALLEL_CONNECTIONS,
)

/**
 * Coordinates the persistent Room download queue, per-chapter disk cache lifecycle,
 * and unique [WorkManager] execution of [NovelDownloadWorker].
 */
@Singleton
class DownloadQueueManager internal constructor(
    private val jobDao: DownloadJobDao,
    private val chapterDao: DownloadChapterDao,
    private val chapterCacheStorage: ChapterCacheStorage,
    private val exportManager: EpubExportManager,
    private val workScheduler: QueueWorkScheduler,
    private val json: Json,
    private val logger: AppLogger,
    private val transactionRunner: suspend (suspend () -> Any?) -> Any?,
) {
    @Inject
    constructor(
        database: NovelDlDatabase,
        jobDao: DownloadJobDao,
        chapterDao: DownloadChapterDao,
        chapterCacheStorage: ChapterCacheStorage,
        exportManager: EpubExportManager,
        workManager: WorkManager,
        json: Json,
        logger: AppLogger,
    ) : this(
        jobDao = jobDao,
        chapterDao = chapterDao,
        chapterCacheStorage = chapterCacheStorage,
        exportManager = exportManager,
        workScheduler = WorkManagerQueueWorkScheduler(workManager),
        json = json,
        logger = logger,
        transactionRunner = { block -> database.withTransaction { block() } },
    )

    @Suppress("UNCHECKED_CAST")
    private suspend fun <T> runInTransaction(block: suspend () -> T): T =
        transactionRunner { block() } as T
    fun observeJobs(): Flow<List<DownloadJob>> = jobDao.observeAll().map { entities ->
        entities.map { entity ->
            entity.toDomain(
                exportedFiles = parseExportedFiles(entity.outputFilesJson).map { it.toDomain() },
            )
        }
    }

    fun observeActiveJobCount(): Flow<Int> = jobDao.observeActiveCount()

    fun resolveShareUri(epub: ExportedEpub): Uri? =
        exportManager.resolveShareUri(epub.toRecord())

    suspend fun copyExportToDocumentUri(epub: ExportedEpub, destinationUri: Uri): Result<Unit> =
        exportManager.copyToDocumentUri(epub.toRecord(), destinationUri)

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
        val jobId = runInTransaction {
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
                    parallelParts = UserSettings.clampParallelConnections(request.parallelParts),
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
            "Enqueued job #$jobId '${request.novelTitle}' (${request.chapters.size} ch, " +
                "${UserSettings.clampParallelConnections(request.parallelParts)}x parts, plugin=${request.pluginId})",
        )
        jobId
    }.onFailure { err ->
        logger.e("Queue", "Failed to enqueue '${request.novelTitle}': ${err.message}", err)
    }

    /**
     * Atomically enqueues multiple novel downloads in a single Room transaction and schedules
     * one shared [NovelDownloadWorker]. Enforces [MAX_ACTIVE_QUEUED_JOBS] to avoid flooding the queue.
     */
    suspend fun enqueueDownloads(
        requests: List<EnqueueDownloadRequest>,
    ): Result<List<Long>> = runCatching {
        require(requests.isNotEmpty()) { "Select at least one novel to download." }
        for (request in requests) {
            require(request.chapters.isNotEmpty()) {
                "Novel '${request.novelTitle.ifBlank { request.novelPath }}' has no chapters selected."
            }
            require(request.pluginId.isNotBlank()) { "Plugin ID is required for all queued novels." }
        }

        val activeCount = jobDao.getByStatuses(
            listOf(
                DownloadJobStatus.QUEUED.name,
                DownloadJobStatus.RUNNING.name,
                DownloadJobStatus.PACKAGING.name,
            ),
        ).size
        require(activeCount + requests.size <= MAX_ACTIVE_QUEUED_JOBS) {
            "Queue limit exceeded: at most $MAX_ACTIVE_QUEUED_JOBS active/queued downloads allowed " +
                "(currently $activeCount, requested ${requests.size})."
        }

        val baseNow = System.currentTimeMillis()
        val insertedJobIds = runInTransaction {
            val ids = ArrayList<Long>(requests.size)
            requests.forEachIndexed { reqIndex, request ->
                val createdAt = baseNow + reqIndex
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
                        parallelParts = UserSettings.clampParallelConnections(request.parallelParts),
                        createdAt = createdAt,
                        updatedAt = createdAt,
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
                ids.add(insertedJobId)
            }
            ids.toList()
        }

        val workId = scheduleQueueWorker()
        val updatedAt = System.currentTimeMillis()
        for (jobId in insertedJobIds) {
            jobDao.updateWorkRequestId(jobId, workId, updatedAt)
        }
        logger.i("Queue", "Bulk enqueued ${insertedJobIds.size} novel job(s): $insertedJobIds")
        insertedJobIds
    }.onFailure { err ->
        logger.e("Queue", "Failed to bulk enqueue ${requests.size} novel(s): ${err.message}", err)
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
        runInTransaction {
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
        // 1. Cancel the specific WorkManager request before mutating cache/DB state so
        // in-flight lanes halt cleanly without cancelling unrelated queued jobs' tags.
        if (existing != null && !existing.parsedStatus.isTerminal && !existing.workRequestId.isNullOrBlank()) {
            workScheduler.cancelWorkById(existing.workRequestId)
        }
        // 2. Tombstone the jobId and wipe chapter cache BEFORE flipping status / deleting DB
        // rows so a racing lane cannot resurrect the job_<id> directory mid-write.
        chapterCacheStorage.markJobDeleted(jobId)
        withContext(Dispatchers.IO) {
            chapterCacheStorage.deleteJobCache(jobId)
        }
        // 3. Flip status to CANCELLED (for any observer/poller) and remove the DB row.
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
        if (deleteLocalExports && existing != null) {
            withContext(Dispatchers.IO) {
                parseExportedFiles(existing.outputFilesJson).forEach { record ->
                    exportManager.deleteLocalExport(record)
                }
            }
        }
        // 4. If cancelling this job's shared queue work request stopped a worker while other
        // jobs remain queued, immediately reschedule the queue worker so they keep progressing.
        if (existing != null && !existing.parsedStatus.isTerminal && jobDao.getNextQueuedJob() != null) {
            scheduleQueueWorker()
        }
    }

    /**
     * Scans `filesDir/exports/` and deletes any `.epub` files no longer referenced by any
     * existing download job in Room. Returns the number of pruned files.
     */
    suspend fun pruneOrphanedExports(): Int {
        val referencedPaths = jobDao.getAll()
            .asSequence()
            .flatMap { job -> parseExportedFiles(job.outputFilesJson).asSequence() }
            .map { it.localPath }
            .filter { it.isNotBlank() }
            .toSet()
        val pruned = withContext(Dispatchers.IO) {
            exportManager.pruneOrphanedExports(referencedPaths)
        }
        if (pruned > 0) {
            logger.i("Queue", "Pruned $pruned orphaned local EPUB export(s)")
        }
        return pruned
    }

    suspend fun appendNewChaptersToJob(
        jobId: Long,
        newChapters: List<EnqueueChapterSelection>,
        parallelParts: Int = UserSettings.DEFAULT_PARALLEL_CONNECTIONS,
    ): Result<Int> = runCatching {
        require(newChapters.isNotEmpty()) { "No new chapters to append." }
        val existingJob = jobDao.getById(jobId)
            ?: throw IllegalStateException("Download job #$jobId no longer exists.")

        val now = System.currentTimeMillis()
        val clampedParts = UserSettings.clampParallelConnections(parallelParts)
        runInTransaction {
            val nextOrderStart = chapterDao.getMaxOrderIndex(jobId) + 1
            val entities = newChapters.mapIndexed { offset, selection ->
                DownloadChapterEntity(
                    jobId = jobId,
                    orderIndex = nextOrderStart + offset,
                    sourceChapterIndex = selection.sourceChapterIndex,
                    chapterName = selection.chapter.name.trim()
                        .ifEmpty { "Chapter ${selection.sourceChapterIndex}" },
                    chapterPath = selection.chapter.path,
                    releaseTime = selection.chapter.releaseTime,
                    chapterNumber = selection.chapter.chapterNumber,
                    status = DownloadChapterStatus.PENDING.name,
                )
            }
            chapterDao.insertAll(entities)
            val updatedTotal = existingJob.totalChapters + entities.size
            jobDao.prepareForIncrementalUpdate(
                id = jobId,
                totalChapters = updatedTotal,
                parallelParts = clampedParts,
                updatedAt = now,
            )
        }
        val workId = scheduleQueueWorker()
        jobDao.updateWorkRequestId(jobId, workId, System.currentTimeMillis())
        logger.i(
            "Queue",
            "Appended ${newChapters.size} new chapter(s) to job #$jobId '${existingJob.novelTitle}' ($clampedParts x parts)",
        )
        newChapters.size
    }.onFailure { err ->
        logger.e("Queue", "Failed to append new chapters to job #$jobId: ${err.message}", err)
    }

    suspend fun clearFinishedJobs() {
        val finished = jobDao.getByStatuses(
            listOf(DownloadJobStatus.COMPLETED.name, DownloadJobStatus.CANCELLED.name),
        )
        jobDao.deleteCompletedAndCancelled()
        withContext(Dispatchers.IO) {
            for (job in finished) {
                chapterCacheStorage.markJobDeleted(job.id)
                chapterCacheStorage.deleteJobCache(job.id)
            }
        }
        pruneOrphanedExports()
    }

    private fun scheduleQueueWorker(): String = workScheduler.enqueueUniqueQueueWork()

    companion object {
        const val UNIQUE_QUEUE_WORK_NAME = "noveldl_download_queue_worker"
        const val WORKER_TAG = "noveldl_download_worker"
        const val MAX_ACTIVE_QUEUED_JOBS = 10
    }
}
