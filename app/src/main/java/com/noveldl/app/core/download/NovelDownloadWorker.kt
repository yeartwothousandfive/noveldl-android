package com.noveldl.app.core.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.logging.LogCorrelation
import com.noveldl.app.core.logging.withLogCorrelation
import com.noveldl.app.core.preferences.UserSettings
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * Resilient foreground [CoroutineWorker] that drains queued novel download jobs sequentially,
 * delegating multi-part chapter crawling to [ChapterDownloadLane], progress/foreground
 * reporting to [DownloadProgressReporter], and EPUB 3 volume packaging to [EpubPackager].
 */
@HiltWorker
class NovelDownloadWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val params: DownloadWorkerParams,
) : CoroutineWorker(appContext, workerParams) {

    private val chapterDownloadLane = ChapterDownloadLane(params)
    private val epubPackager = EpubPackager(params)

    override suspend fun doWork(): WorkResult {
        // Recover any job left in RUNNING/PACKAGING if the OS previously killed the app process.
        params.jobDao.resetStaleRunningJobs(System.currentTimeMillis())

        while (!isStopped) {
            val nextJob = params.jobDao.getNextQueuedJob() ?: break
            val correlationId = LogCorrelation.newId("job-${nextJob.id}")
            try {
                withLogCorrelation(correlationId) {
                    processJob(nextJob)
                }
            } catch (e: CancellationException) {
                params.progressTracker.clearJob(nextJob.id)
                requeueIfStillActive(nextJob.id)
                throw e
            } finally {
                params.progressTracker.clearJob(nextJob.id)
            }
        }

        if (isStopped && params.jobDao.getNextQueuedJob() != null) {
            return WorkResult.retry()
        }
        return WorkResult.success()
    }

    private suspend fun processJob(initialJob: DownloadJobEntity) {
        val jobId = initialJob.id
        val clampedParts = UserSettings.clampParallelConnections(initialJob.parallelParts)
        val reporter = DownloadProgressReporter(
            jobDao = params.jobDao,
            notificationHelper = params.notificationHelper,
            setForegroundAction = { info -> setForeground(info) },
        )

        params.logger.i(
            "Download",
            "Starting job #$jobId '${initialJob.novelTitle}' " +
                "(${initialJob.completedChapters}/${initialJob.totalChapters} cached, ${clampedParts}x parts)",
        )
        params.jobDao.updateStatus(
            id = jobId,
            status = DownloadJobStatus.RUNNING.name,
            errorMessage = null,
            isCloudflareBlocked = false,
            challengeUrl = null,
            updatedAt = System.currentTimeMillis(),
        )
        reporter.setForeground(
            novelTitle = initialJob.novelTitle,
            statusText = "Preparing download...",
            completed = initialJob.completedChapters,
            total = initialJob.totalChapters,
            indeterminate = true,
        )

        val scriptResult = params.pluginRepositoryManager.readInstalledPluginScript(initialJob.pluginId)
        val pluginScript = scriptResult.getOrElse { err ->
            failJob(
                job = initialJob,
                message = "Plugin '${initialJob.pluginName}' is unavailable: ${err.message ?: "Not installed."}",
            )
            return
        }

        val plugin = params.pluginRepositoryManager.getInstalledPluginEntity(initialJob.pluginId)
            ?: run {
                failJob(
                    job = initialJob,
                    message = "Plugin '${initialJob.pluginId}' is not installed.",
                )
                return
            }

        // Verify disk cache integrity for chapters previously marked DOWNLOADED.
        val allChapters = params.chapterDao.getByJobId(jobId)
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
                params.chapterCacheStorage.hasChapter(chapter.cachedHtmlPath)
            ) {
                completedCount++
            } else {
                if (status == DownloadChapterStatus.DOWNLOADED) {
                    params.chapterDao.resetChapterToPending(chapter.id)
                }
                pendingChapters.add(chapter)
            }
        }

        reporter.updateProgressImmediate(
            jobId = jobId,
            completed = completedCount,
            failed = failedCount,
            currentChapterTitle = null,
        )

        if (pendingChapters.isNotEmpty()) {
            val crawlOutcome = chapterDownloadLane.crawlPendingChapters(
                job = initialJob,
                pluginScript = pluginScript,
                pluginSignature = plugin.signature,
                pendingChapters = pendingChapters,
                initialCompleted = completedCount,
                requestedParts = clampedParts,
                isStopped = { isStopped },
                reporter = reporter,
            )
            when (crawlOutcome) {
                is CrawlOutcome.Halted -> {
                    handleCrawlHalt(initialJob, crawlOutcome.reason)
                    return
                }
                is CrawlOutcome.Finished -> {
                    completedCount = crawlOutcome.completedCount
                    failedCount = crawlOutcome.failedCount
                }
            }
        }

        // Re-check status and deletion tombstone before starting packaging.
        if (isStopped) {
            requeueIfStillActive(jobId)
            return
        }
        if (params.chapterCacheStorage.isJobDeleted(jobId)) {
            params.chapterCacheStorage.deleteJobCache(jobId)
            return
        }
        val postCrawlJob = params.jobDao.getById(jobId) ?: return
        if (postCrawlJob.parsedStatus == DownloadJobStatus.PAUSED ||
            postCrawlJob.parsedStatus == DownloadJobStatus.CANCELLED
        ) {
            return
        }

        val downloadedChapters = params.chapterDao.getDownloadedByJobId(jobId)
            .filter { params.chapterCacheStorage.hasChapter(it.cachedHtmlPath) }
        if (downloadedChapters.isEmpty()) {
            failJob(initialJob, "No chapters could be downloaded.")
            return
        }

        epubPackager.packageAndExport(
            job = postCrawlJob,
            downloadedChapters = downloadedChapters,
            failedCount = failedCount,
            isStopped = { isStopped },
            reporter = reporter,
            onRequeue = ::requeueIfStillActive,
            onFail = ::failJob,
        )
    }

    private suspend fun handleCrawlHalt(
        job: DownloadJobEntity,
        halt: PoolHaltReason,
    ) {
        when (halt) {
            PoolHaltReason.PausedOrCancelled -> Unit

            PoolHaltReason.WorkerStopped -> {
                requeueIfStillActive(job.id)
            }

            is PoolHaltReason.Cloudflare -> {
                params.logger.w(
                    "Download",
                    "Job #${job.id} paused for Cloudflare at '${halt.chapterName}' (${halt.challengeUrl})",
                )
                params.jobDao.updateStatus(
                    id = job.id,
                    status = DownloadJobStatus.PAUSED.name,
                    errorMessage = "Cloudflare verification required at \"${halt.chapterName}\". " +
                        "Verify in WebView to resume.",
                    isCloudflareBlocked = true,
                    challengeUrl = halt.challengeUrl,
                    updatedAt = System.currentTimeMillis(),
                )
                params.notificationHelper.notifyCloudflarePaused(job.id, job.novelTitle)
            }

            is PoolHaltReason.ConsecutiveFailureLimit -> {
                failJob(
                    job = job,
                    message = "Stopped after ${ChapterDownloadLane.MAX_CONSECUTIVE_FAILURES} consecutive errors. " +
                        "Last error: ${halt.lastReason}. Downloaded chapters are cached—tap Retry to continue.",
                )
            }
        }
    }

    private suspend fun failJob(job: DownloadJobEntity, message: String) {
        params.logger.e("Download", "Job #${job.id} '${job.novelTitle}' failed: $message")
        params.jobDao.updateStatus(
            id = job.id,
            status = DownloadJobStatus.FAILED.name,
            errorMessage = message,
            isCloudflareBlocked = false,
            challengeUrl = null,
            updatedAt = System.currentTimeMillis(),
        )
        params.notificationHelper.notifyFailed(job.id, job.novelTitle, message)
    }

    private suspend fun requeueIfStillActive(jobId: Long) {
        withContext(NonCancellable) {
            val latest = params.jobDao.getById(jobId) ?: return@withContext
            val status = latest.parsedStatus
            if (status == DownloadJobStatus.RUNNING || status == DownloadJobStatus.PACKAGING) {
                params.jobDao.updateStatus(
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
}
