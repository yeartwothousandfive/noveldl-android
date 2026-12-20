package com.noveldl.app.core.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.epub.EpubBuilder
import com.noveldl.app.core.epub.EpubChapterInput
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.epub.EpubImageFetcher
import com.noveldl.app.core.epub.EpubMetadata
import com.noveldl.app.core.epub.EpubVolumePlanner
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import com.noveldl.app.core.plugin.runtime.PluginSession
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException

/**
 * Resilient foreground [CoroutineWorker] that drains queued novel download jobs sequentially,
 * reusing a single QuickJS session per job, caching every fetched chapter on disk, pausing
 * gracefully on Cloudflare challenges for WebView cookie recovery, and packaging clean EPUB 3
 * volume(s) exported to `filesDir/exports/` and `Downloads/NovelDL/`.
 */
@HiltWorker
class NovelDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val jobDao: DownloadJobDao,
    private val chapterDao: DownloadChapterDao,
    private val pluginRepositoryManager: PluginRepositoryManager,
    private val jsRuntime: LnReaderJsRuntime,
    private val chapterCacheStorage: ChapterCacheStorage,
    private val epubBuilder: EpubBuilder,
    private val imageFetcher: EpubImageFetcher,
    private val exportManager: EpubExportManager,
    private val notificationHelper: DownloadNotificationHelper,
    private val json: Json,
    private val logger: AppLogger,
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): WorkResult {
        // Recover any job left in RUNNING/PACKAGING if the OS previously killed the app process.
        jobDao.resetStaleRunningJobs(System.currentTimeMillis())

        while (!isStopped) {
            val nextJob = jobDao.getNextQueuedJob() ?: break
            try {
                processJob(nextJob)
            } catch (e: CancellationException) {
                requeueIfStillActive(nextJob.id)
                throw e
            }
        }

        if (isStopped && jobDao.getNextQueuedJob() != null) {
            return WorkResult.retry()
        }
        return WorkResult.success()
    }

    private suspend fun processJob(initialJob: DownloadJobEntity) {
        val jobId = initialJob.id
        logger.i(
            "Download",
            "Starting job #$jobId '${initialJob.novelTitle}' (${initialJob.completedChapters}/${initialJob.totalChapters} cached)",
        )
        jobDao.updateStatus(
            id = jobId,
            status = DownloadJobStatus.RUNNING.name,
            errorMessage = null,
            isCloudflareBlocked = false,
            challengeUrl = null,
            updatedAt = System.currentTimeMillis(),
        )
        safeSetForeground(
            novelTitle = initialJob.novelTitle,
            statusText = "Preparing download...",
            completed = initialJob.completedChapters,
            total = initialJob.totalChapters,
            indeterminate = true,
        )

        val scriptResult = pluginRepositoryManager.readInstalledPluginScript(initialJob.pluginId)
        val pluginScript = scriptResult.getOrElse { err ->
            failJob(
                job = initialJob,
                message = "Plugin '${initialJob.pluginName}' is unavailable: ${err.message ?: "Not installed."}",
            )
            return
        }

        // Verify disk cache integrity for chapters previously marked DOWNLOADED.
        val allChapters = chapterDao.getByJobId(jobId)
        if (allChapters.isEmpty()) {
            failJob(initialJob, "Download job contains no chapters.")
            return
        }

        val pendingChapters = ArrayList<DownloadChapterEntity>()
        var completedCount = 0
        var failedCount = 0

        for (chapter in allChapters) {
            val status = chapter.parsedStatus
            if (status == DownloadChapterStatus.DOWNLOADED &&
                chapterCacheStorage.hasChapter(chapter.cachedHtmlPath)
            ) {
                completedCount++
            } else {
                if (status == DownloadChapterStatus.DOWNLOADED) {
                    chapterDao.resetChapterToPending(chapter.id)
                }
                pendingChapters.add(chapter)
            }
        }

        jobDao.updateProgress(
            id = jobId,
            completedChapters = completedCount,
            failedChapters = failedCount,
            currentChapterTitle = null,
            updatedAt = System.currentTimeMillis(),
        )

        if (pendingChapters.isNotEmpty()) {
            val crawlOutcome = crawlPendingChapters(
                job = initialJob,
                pluginScript = pluginScript,
                pendingChapters = pendingChapters,
                initialCompleted = completedCount,
            )
            when (crawlOutcome) {
                CrawlOutcome.Interrupted -> return
                is CrawlOutcome.Finished -> {
                    completedCount = crawlOutcome.completedCount
                    failedCount = crawlOutcome.failedCount
                }
            }
        }

        // Re-check status before starting packaging.
        if (isStopped) {
            requeueIfStillActive(jobId)
            return
        }
        val postCrawlJob = jobDao.getById(jobId) ?: return
        if (postCrawlJob.parsedStatus == DownloadJobStatus.PAUSED ||
            postCrawlJob.parsedStatus == DownloadJobStatus.CANCELLED
        ) {
            return
        }

        val downloadedChapters = chapterDao.getDownloadedByJobId(jobId)
            .filter { chapterCacheStorage.hasChapter(it.cachedHtmlPath) }
        if (downloadedChapters.isEmpty()) {
            failJob(initialJob, "No chapters could be downloaded.")
            return
        }

        packageAndExport(
            job = postCrawlJob,
            downloadedChapters = downloadedChapters,
            failedCount = failedCount,
        )
    }

    private suspend fun crawlPendingChapters(
        job: DownloadJobEntity,
        pluginScript: String,
        pendingChapters: List<DownloadChapterEntity>,
        initialCompleted: Int,
    ): CrawlOutcome {
        var completedCount = initialCompleted
        var failedCount = 0
        var consecutiveFailures = 0
        var session: PluginSession? = null

        try {
            for ((index, chapter) in pendingChapters.withIndex()) {
                if (isStopped) {
                    requeueIfStillActive(job.id)
                    return CrawlOutcome.Interrupted
                }

                val currentJob = jobDao.getById(job.id) ?: return CrawlOutcome.Interrupted
                val currentStatus = currentJob.parsedStatus
                if (currentStatus == DownloadJobStatus.PAUSED ||
                    currentStatus == DownloadJobStatus.CANCELLED
                ) {
                    return CrawlOutcome.Interrupted
                }

                jobDao.updateProgress(
                    id = job.id,
                    completedChapters = completedCount,
                    failedChapters = failedCount,
                    currentChapterTitle = chapter.chapterName,
                    updatedAt = System.currentTimeMillis(),
                )
                safeSetForeground(
                    novelTitle = job.novelTitle,
                    statusText = "Ch. ${completedCount + 1}/${job.totalChapters}: ${chapter.chapterName}",
                    completed = completedCount,
                    total = job.totalChapters,
                    indeterminate = false,
                )

                var fetchedHtml: String? = null
                var lastError: Throwable? = null
                var attemptsUsed = 0

                for (attempt in 1..MAX_CHAPTER_ATTEMPTS) {
                    attemptsUsed = attempt
                    if (isStopped) {
                        requeueIfStillActive(job.id)
                        return CrawlOutcome.Interrupted
                    }

                    try {
                        val activeSession = session ?: jsRuntime.openSession(
                            pluginId = job.pluginId,
                            scriptCode = pluginScript,
                        ).also { session = it }

                        val rawHtml = activeSession.parseChapter(chapter.chapterPath)
                        if (rawHtml.isBlank()) {
                            throw IOException("Plugin returned empty chapter content.")
                        }
                        fetchedHtml = rawHtml
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: PluginRuntimeException) {
                        if (e.isCloudflareChallenge) {
                            val cfUrl = e.url?.takeIf { it.isNotBlank() }
                                ?: NovelUrlMatcher.resolveHttpUrl(chapter.chapterPath, job.pluginSite)
                                ?: job.novelUrl
                            logger.w(
                                "Download",
                                "Job #${job.id} paused for Cloudflare at '${chapter.chapterName}' ($cfUrl)",
                            )
                            jobDao.updateStatus(
                                id = job.id,
                                status = DownloadJobStatus.PAUSED.name,
                                errorMessage = "Cloudflare verification required at \"${chapter.chapterName}\". " +
                                    "Verify in WebView to resume.",
                                isCloudflareBlocked = true,
                                challengeUrl = cfUrl,
                                updatedAt = System.currentTimeMillis(),
                            )
                            notificationHelper.notifyCloudflarePaused(job.id, job.novelTitle)
                            return CrawlOutcome.Interrupted
                        }
                        lastError = e
                        // Reset JS session on runtime errors in case isolate state degraded.
                        runCatching { session?.close() }
                        session = null
                    } catch (t: Throwable) {
                        lastError = t
                    }

                    if (attempt < MAX_CHAPTER_ATTEMPTS) {
                        delay(RETRY_BASE_DELAY_MS * attempt)
                        val refreshed = jobDao.getById(job.id)
                        if (refreshed == null ||
                            refreshed.parsedStatus == DownloadJobStatus.PAUSED ||
                            refreshed.parsedStatus == DownloadJobStatus.CANCELLED
                        ) {
                            return CrawlOutcome.Interrupted
                        }
                    }
                }

                if (fetchedHtml != null) {
                    val cachedPath = chapterCacheStorage.writeChapter(
                        jobId = job.id,
                        orderIndex = chapter.orderIndex,
                        html = fetchedHtml,
                    )
                    chapterDao.markDownloaded(
                        id = chapter.id,
                        cachedHtmlPath = cachedPath,
                        downloadedAt = System.currentTimeMillis(),
                    )
                    completedCount++
                    consecutiveFailures = 0
                } else {
                    val reason = lastError?.message ?: "Failed to fetch chapter."
                    logger.w(
                        "Download",
                        "Job #${job.id} chapter '${chapter.chapterName}' failed after $attemptsUsed attempt(s): $reason",
                    )
                    chapterDao.markFailed(
                        id = chapter.id,
                        attemptCount = chapter.attemptCount + attemptsUsed,
                        errorMessage = reason,
                    )
                    failedCount++
                    consecutiveFailures++

                    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                        jobDao.updateProgress(
                            id = job.id,
                            completedChapters = completedCount,
                            failedChapters = failedCount,
                            currentChapterTitle = null,
                            updatedAt = System.currentTimeMillis(),
                        )
                        failJob(
                            job = job,
                            message = "Stopped after $MAX_CONSECUTIVE_FAILURES consecutive errors. " +
                                "Last error: $reason. Downloaded chapters are cached—tap Retry to continue.",
                        )
                        return CrawlOutcome.Interrupted
                    }
                }

                jobDao.updateProgress(
                    id = job.id,
                    completedChapters = completedCount,
                    failedChapters = failedCount,
                    currentChapterTitle = chapter.chapterName,
                    updatedAt = System.currentTimeMillis(),
                )

                val isLast = index == pendingChapters.lastIndex
                if (!isLast && job.requestDelayMs > 0L) {
                    delay(job.requestDelayMs)
                }
            }
        } finally {
            runCatching { session?.close() }
        }

        return CrawlOutcome.Finished(
            completedCount = completedCount,
            failedCount = failedCount,
        )
    }

    private suspend fun packageAndExport(
        job: DownloadJobEntity,
        downloadedChapters: List<DownloadChapterEntity>,
        failedCount: Int,
    ) {
        val jobId = job.id
        jobDao.updateStatus(
            id = jobId,
            status = DownloadJobStatus.PACKAGING.name,
            errorMessage = null,
            isCloudflareBlocked = false,
            challengeUrl = null,
            updatedAt = System.currentTimeMillis(),
        )
        jobDao.updateProgress(
            id = jobId,
            completedChapters = downloadedChapters.size,
            failedChapters = failedCount,
            currentChapterTitle = "Building EPUB 3...",
            updatedAt = System.currentTimeMillis(),
        )
        safeSetForeground(
            novelTitle = job.novelTitle,
            statusText = "Building EPUB 3...",
            completed = 0,
            total = 0,
            indeterminate = true,
        )

        val chapterByOrderIndex = downloadedChapters.associateBy { it.orderIndex }
        val epubInputs = downloadedChapters.map { ch ->
            EpubChapterInput(
                orderIndex = ch.orderIndex,
                sourceChapterIndex = ch.sourceChapterIndex,
                title = ch.chapterName,
                chapterUrl = NovelUrlMatcher.resolveHttpUrl(ch.chapterPath, job.pluginSite)
                    ?: job.novelUrl,
                releaseTime = ch.releaseTime,
            )
        }

        val volumePlans = EpubVolumePlanner.planVolumes(
            novelTitle = job.novelTitle,
            chapters = epubInputs,
            chaptersPerVolume = job.chaptersPerVolume,
            totalNovelChapters = job.totalChapters,
        )
        if (volumePlans.isEmpty()) {
            failJob(job, "No valid chapters available for EPUB packaging.")
            return
        }

        val coverAsset = job.novelCoverUrl?.takeIf { it.isNotBlank() }?.let { coverUrl ->
            imageFetcher.fetchImage(
                jobId = jobId,
                imageUrl = coverUrl,
                refererUrl = job.novelUrl,
            )
        }

        val genres = job.novelGenres
            ?.split(',', ';')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()

        val exportedRecords = ArrayList<ExportedEpubRecord>(volumePlans.size)

        try {
            val nowMs = System.currentTimeMillis()
            for (plan in volumePlans) {
                if (isStopped) {
                    requeueIfStillActive(jobId)
                    return
                }
                val latest = jobDao.getById(jobId) ?: return
                if (latest.parsedStatus == DownloadJobStatus.CANCELLED) {
                    return
                }

                val statusLabel = if (plan.totalVolumes > 1) {
                    "Packaging Vol. ${plan.volumeIndex}/${plan.totalVolumes}..."
                } else {
                    "Packaging EPUB 3..."
                }
                jobDao.updateProgress(
                    id = jobId,
                    completedChapters = downloadedChapters.size,
                    failedChapters = failedCount,
                    currentChapterTitle = statusLabel,
                    updatedAt = System.currentTimeMillis(),
                )
                safeSetForeground(
                    novelTitle = job.novelTitle,
                    statusText = statusLabel,
                    completed = plan.volumeIndex - 1,
                    total = plan.totalVolumes,
                    indeterminate = plan.totalVolumes == 1,
                )

                val targetFile = exportManager.createExportTargetFile(plan.fileName)
                val metadata = EpubMetadata(
                    identifier = "noveldl:${job.pluginId}:${job.novelPath}:vol${plan.volumeIndex}",
                    title = plan.volumeTitle,
                    seriesTitle = job.novelTitle,
                    volumeIndex = plan.volumeIndex,
                    totalVolumes = plan.totalVolumes,
                    author = job.novelAuthor,
                    artist = job.novelArtist,
                    summary = job.novelSummary,
                    genres = genres,
                    status = job.novelStatus,
                    language = job.novelLanguage,
                    sourceName = job.pluginName,
                    sourceUrl = job.novelUrl,
                    chapterRangeLabel = plan.chapterRangeLabel,
                    modifiedAtEpochMs = nowMs,
                )

                val buildResult = epubBuilder.build(
                    outputFile = targetFile,
                    metadata = metadata,
                    chapters = plan.chapters,
                    coverImage = coverAsset,
                    includeInlineImages = job.includeImages,
                    chapterHtmlProvider = { chapterInput ->
                        val entity = chapterByOrderIndex[chapterInput.orderIndex]
                        val relPath = entity?.cachedHtmlPath
                        if (!relPath.isNullOrBlank() && chapterCacheStorage.hasChapter(relPath)) {
                            chapterCacheStorage.readChapter(relPath)
                        } else {
                            ""
                        }
                    },
                    imageFetcher = { imageUrl, refererUrl ->
                        imageFetcher.fetchImage(
                            jobId = jobId,
                            imageUrl = imageUrl,
                            refererUrl = refererUrl,
                        )
                    },
                )

                val mediaStoreUri = exportManager.publishToPublicDownloads(
                    localFile = targetFile,
                    displayName = plan.fileName,
                )

                exportedRecords.add(
                    ExportedEpubRecord(
                        fileName = plan.fileName,
                        localPath = targetFile.absolutePath,
                        mediaStoreUri = mediaStoreUri,
                        chapterRangeLabel = plan.chapterRangeLabel,
                        chapterCount = buildResult.chapterCount,
                        sizeBytes = buildResult.sizeBytes,
                        volumeIndex = plan.volumeIndex,
                        totalVolumes = plan.totalVolumes,
                    ),
                )
            }

            val warning = if (failedCount > 0) {
                "Completed with $failedCount skipped chapter(s). Tap Retry Skipped to fetch missing chapters and rebuild."
            } else {
                null
            }

            val previousExports = runCatching {
                json.decodeFromString<List<ExportedEpubRecord>>(job.outputFilesJson)
            }.getOrDefault(emptyList())

            jobDao.markCompleted(
                id = jobId,
                outputFilesJson = json.encodeToString(exportedRecords),
                completedChapters = downloadedChapters.size,
                failedChapters = failedCount,
                warningMessage = warning,
                completedAt = System.currentTimeMillis(),
            )
            logger.i(
                "EPUB",
                "Completed job #$jobId '${job.novelTitle}': ${exportedRecords.size} volume(s), " +
                    "${downloadedChapters.size} chapters, $failedCount skipped",
            )
            // Clean up superseded local export files from an earlier partial build (if any).
            val newPaths = exportedRecords.mapTo(HashSet()) { it.localPath }
            previousExports
                .filter { it.localPath !in newPaths }
                .forEach { exportManager.deleteLocalExport(it) }
            notificationHelper.notifyCompleted(
                jobId = jobId,
                novelTitle = job.novelTitle,
                volumeCount = exportedRecords.size,
                chapterCount = downloadedChapters.size,
                skippedCount = failedCount,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.e("EPUB", "Job #$jobId packaging failed: ${t.message}", t)
            // Clean up any partial files from this packaging attempt.
            exportedRecords.forEach { exportManager.deleteLocalExport(it) }
            failJob(
                job = job,
                message = "EPUB packaging failed: ${t.message ?: "Unexpected error"}",
            )
        }
    }

    private suspend fun failJob(job: DownloadJobEntity, message: String) {
        logger.e("Download", "Job #${job.id} '${job.novelTitle}' failed: $message")
        jobDao.updateStatus(
            id = job.id,
            status = DownloadJobStatus.FAILED.name,
            errorMessage = message,
            isCloudflareBlocked = false,
            challengeUrl = null,
            updatedAt = System.currentTimeMillis(),
        )
        notificationHelper.notifyFailed(job.id, job.novelTitle, message)
    }

    private suspend fun requeueIfStillActive(jobId: Long) {
        withContext(NonCancellable) {
            val latest = jobDao.getById(jobId) ?: return@withContext
            val status = latest.parsedStatus
            if (status == DownloadJobStatus.RUNNING || status == DownloadJobStatus.PACKAGING) {
                jobDao.updateStatus(
                    id = jobId,
                    status = DownloadJobStatus.QUEUED.name,
                    errorMessage = null,
                    isCloudflareBlocked = false,
                    challengeUrl = null,
                    updatedAt = System.currentTimeMillis(),
                )
            }
        }
    }

    private suspend fun safeSetForeground(
        novelTitle: String,
        statusText: String,
        completed: Int,
        total: Int,
        indeterminate: Boolean,
    ) {
        runCatching {
            setForeground(
                notificationHelper.createForegroundInfo(
                    novelTitle = novelTitle,
                    statusText = statusText,
                    completed = completed,
                    total = total,
                    indeterminate = indeterminate,
                ),
            )
        }
    }

    private sealed interface CrawlOutcome {
        data object Interrupted : CrawlOutcome
        data class Finished(
            val completedCount: Int,
            val failedCount: Int,
        ) : CrawlOutcome
    }

    companion object {
        private const val MAX_CHAPTER_ATTEMPTS = 3
        private const val RETRY_BASE_DELAY_MS = 1_200L
        private const val MAX_CONSECUTIVE_FAILURES = 5
    }
}
