package com.noveldl.app.core.download

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.WorkerParameters
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.database.NovelDlDatabase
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
import com.noveldl.app.core.preferences.UserSettings
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Resilient foreground [CoroutineWorker] that drains queued novel download jobs sequentially,
 * splitting each job's pending chapters into up to `N` concurrent download parts
 * (with work-stealing tail finish), caching every chapter on disk, pausing cleanly across all
 * lanes on Cloudflare challenges, applying adaptive 429 cooldowns, and packaging clean EPUB 3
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
    private val database: NovelDlDatabase,
    private val chapterCacheStorage: ChapterCacheStorage,
    private val epubBuilder: EpubBuilder,
    private val imageFetcher: EpubImageFetcher,
    private val exportManager: EpubExportManager,
    private val notificationHelper: DownloadNotificationHelper,
    private val progressTracker: DownloadProgressTracker,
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
                progressTracker.clearJob(nextJob.id)
                requeueIfStillActive(nextJob.id)
                throw e
            } finally {
                progressTracker.clearJob(nextJob.id)
            }
        }

        if (isStopped && jobDao.getNextQueuedJob() != null) {
            return WorkResult.retry()
        }
        return WorkResult.success()
    }

    private suspend fun processJob(initialJob: DownloadJobEntity) {
        val jobId = initialJob.id
        val clampedParts = UserSettings.clampParallelConnections(initialJob.parallelParts)
        logger.i(
            "Download",
            "Starting job #$jobId '${initialJob.novelTitle}' " +
                "(${initialJob.completedChapters}/${initialJob.totalChapters} cached, ${clampedParts}x parts)",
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

        val plugin = pluginRepositoryManager.getInstalledPlugin(initialJob.pluginId)
            ?: run {
                failJob(
                    job = initialJob,
                    message = "Plugin '${initialJob.pluginId}' is not installed.",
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
            val crawlOutcome = crawlPendingChaptersMultiPart(
                job = initialJob,
                pluginScript = pluginScript,
                pluginSignature = plugin.signature,
                pendingChapters = pendingChapters,
                initialCompleted = completedCount,
                requestedParts = clampedParts,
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

    /**
     * Splits [pendingChapters] into up to [requestedParts] balanced contiguous segments and
     * runs one concurrent coroutine lane (with its own QuickJS [PluginSession]) per segment.
     * Lanes work-steal remaining chapters from the largest sibling segment once their own finishes.
     */
    private suspend fun crawlPendingChaptersMultiPart(
        job: DownloadJobEntity,
        pluginScript: String,
        pluginSignature: String? = null,
        pendingChapters: List<DownloadChapterEntity>,
        initialCompleted: Int,
        requestedParts: Int,
    ): CrawlOutcome {
        chapterCacheStorage.ensureJobDir(job.id)
        val plannedParts = DownloadPartPlanner.planParts(
            items = pendingChapters,
            requestedParts = requestedParts,
            chapterNumberSelector = { it.sourceChapterIndex },
        )
        progressTracker.startJob(job.id, plannedParts)

        val queueMutex = Mutex()
        val partQueues = Array(plannedParts.size) { idx ->
            ArrayDeque<DownloadChapterEntity>(plannedParts[idx].items)
        }

        val completedCounter = AtomicInteger(initialCompleted)
        val failedCounter = AtomicInteger(0)
        val consecutiveFailures = AtomicInteger(0)
        val haltSignal = AtomicReference<PoolHaltReason?>(null)
        val globalCooldownUntilMs = AtomicLong(0L)

        val progressMutex = Mutex()
        val lastProgressEmitMs = AtomicLong(0L)

        suspend fun claimNextChapter(preferredPartIndex: Int): ClaimedChapter? =
            queueMutex.withLock {
                val own = partQueues[preferredPartIndex]
                if (own.isNotEmpty()) {
                    return@withLock ClaimedChapter(
                        ownerPartIndex = preferredPartIndex,
                        chapter = own.removeFirst(),
                    )
                }
                // Work-steal from the tail of the largest non-empty sibling segment.
                var donorIndex = -1
                var maxRemaining = 0
                for (i in partQueues.indices) {
                    val sz = partQueues[i].size
                    if (sz > maxRemaining) {
                        maxRemaining = sz
                        donorIndex = i
                    }
                }
                if (donorIndex >= 0 && maxRemaining > 0) {
                    ClaimedChapter(
                        ownerPartIndex = donorIndex,
                        chapter = partQueues[donorIndex].removeLast(),
                    )
                } else {
                    null
                }
            }

        suspend fun emitProgressThrottled(chapterTitle: String, force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastProgressEmitMs.get() < PROGRESS_EMIT_INTERVAL_MS) return
            progressMutex.withLock {
                val refreshedNow = System.currentTimeMillis()
                if (!force && refreshedNow - lastProgressEmitMs.get() < PROGRESS_EMIT_INTERVAL_MS) {
                    return
                }
                lastProgressEmitMs.set(refreshedNow)
                val done = completedCounter.get()
                val failed = failedCounter.get()
                jobDao.updateProgress(
                    id = job.id,
                    completedChapters = done,
                    failedChapters = failed,
                    currentChapterTitle = chapterTitle,
                    updatedAt = refreshedNow,
                )
                val partSuffix = if (plannedParts.size > 1) " (${plannedParts.size} parts)" else ""
                safeSetForeground(
                    novelTitle = job.novelTitle,
                    statusText = "Ch. $done/${job.totalChapters}$partSuffix · $chapterTitle",
                    completed = done,
                    total = job.totalChapters,
                    indeterminate = false,
                )
            }
        }

        suspend fun waitIfCoolingDown() {
            while (haltSignal.get() == null && !isStopped) {
                val remaining = globalCooldownUntilMs.get() - System.currentTimeMillis()
                if (remaining <= 0L) {
                    progressTracker.setCooldown(job.id, false)
                    break
                }
                progressTracker.setCooldown(job.id, true)
                delay(remaining.coerceAtMost(COOLDOWN_POLL_STEP_MS))
            }
        }

        try {
            coroutineScope {
                val workers = plannedParts.indices.map { partIndex ->
                    async {
                        // Stagger lane startup so N parallel parts don't burst at the exact same millisecond.
                        if (partIndex > 0) {
                            delay(LANE_STAGGER_MS * partIndex)
                        }
                        var session: PluginSession? = null
                        try {
                            while (haltSignal.get() == null) {
                                if (isStopped) {
                                    haltSignal.compareAndSet(null, PoolHaltReason.WorkerStopped)
                                    break
                                }

                                val dbJob = jobDao.getById(job.id)
                                if (dbJob == null ||
                                    dbJob.parsedStatus == DownloadJobStatus.PAUSED ||
                                    dbJob.parsedStatus == DownloadJobStatus.CANCELLED
                                ) {
                                    haltSignal.compareAndSet(null, PoolHaltReason.PausedOrCancelled)
                                    break
                                }

                                waitIfCoolingDown()
                                if (haltSignal.get() != null) break

                                val claimed = claimNextChapter(partIndex) ?: break
                                val chapter = claimed.chapter
                                emitProgressThrottled(chapter.chapterName)

                                var fetchedHtml: String? = null
                                var lastError: Throwable? = null
                                var attemptsUsed = 0

                                for (attempt in 1..MAX_CHAPTER_ATTEMPTS) {
                                    attemptsUsed = attempt
                                    if (isStopped) {
                                        haltSignal.compareAndSet(null, PoolHaltReason.WorkerStopped)
                                        break
                                    }
                                    if (haltSignal.get() != null) break

                                    waitIfCoolingDown()
                                    if (haltSignal.get() != null) break

                                    try {
                                        val activeSession = session ?: jsRuntime.openSession(
                                            pluginId = job.pluginId,
                                            scriptCode = pluginScript,
                                            signature = pluginSignature,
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
                                            haltSignal.compareAndSet(
                                                null,
                                                PoolHaltReason.Cloudflare(
                                                    chapterName = chapter.chapterName,
                                                    challengeUrl = cfUrl,
                                                ),
                                            )
                                            break
                                        }
                                        if (isRateLimitError(e)) {
                                            val until = System.currentTimeMillis() + RATE_LIMIT_COOLDOWN_MS
                                            globalCooldownUntilMs.accumulateAndGet(until) { cur, target ->
                                                maxOf(cur, target)
                                            }
                                            progressTracker.setCooldown(job.id, true)
                                            logger.w(
                                                "Download",
                                                "Job #${job.id} part ${partIndex + 1} hit rate limit (${e.httpStatus}); cooling down ${RATE_LIMIT_COOLDOWN_MS}ms",
                                            )
                                        }
                                        lastError = e
                                        runCatching { session?.close() }
                                        session = null
                                    } catch (t: Throwable) {
                                        lastError = t
                                    }

                                    if (attempt < MAX_CHAPTER_ATTEMPTS && haltSignal.get() == null) {
                                        delay(RETRY_BASE_DELAY_MS * attempt)
                                        val refreshed = jobDao.getById(job.id)
                                        if (refreshed == null ||
                                            refreshed.parsedStatus == DownloadJobStatus.PAUSED ||
                                            refreshed.parsedStatus == DownloadJobStatus.CANCELLED
                                        ) {
                                            haltSignal.compareAndSet(null, PoolHaltReason.PausedOrCancelled)
                                            break
                                        }
                                    }
                                }

                                if (haltSignal.get() != null) break

                                if (fetchedHtml != null) {
                                    // Disk write + DB status mark in a single Room transaction so the
                                    // chapter is never left cached-on-disk-but-unmarked (silent re-fetch
                                    // on resume) or marked-without-file. If the DB mark fails, the
                                    // transaction rolls back and the attempt loop re-fetches the chapter.
                                    database.withTransaction {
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
                                    }
                                    completedCounter.incrementAndGet()
                                    consecutiveFailures.set(0)
                                    progressTracker.recordChapterFinished(
                                        jobId = job.id,
                                        partIndex = claimed.ownerPartIndex,
                                        succeeded = true,
                                    )
                                    emitProgressThrottled(chapter.chapterName)
                                } else {
                                    val reason = lastError?.message ?: "Failed to fetch chapter."
                                    logger.w(
                                        "Download",
                                        "Job #${job.id} part ${partIndex + 1} chapter '${chapter.chapterName}' " +
                                            "failed after $attemptsUsed attempt(s): $reason",
                                    )
                                    chapterDao.markFailed(
                                        id = chapter.id,
                                        attemptCount = chapter.attemptCount + attemptsUsed,
                                        errorMessage = reason,
                                    )
                                    failedCounter.incrementAndGet()
                                    progressTracker.recordChapterFinished(
                                        jobId = job.id,
                                        partIndex = claimed.ownerPartIndex,
                                        succeeded = false,
                                    )
                                    val consecutive = consecutiveFailures.incrementAndGet()
                                    if (consecutive >= MAX_CONSECUTIVE_FAILURES) {
                                        haltSignal.compareAndSet(
                                            null,
                                            PoolHaltReason.ConsecutiveFailureLimit(reason),
                                        )
                                        break
                                    }
                                    emitProgressThrottled(chapter.chapterName)
                                }

                                if (job.requestDelayMs > 0L && haltSignal.get() == null) {
                                    delay(job.requestDelayMs)
                                }
                            }
                        } finally {
                            runCatching { session?.close() }
                        }
                    }
                }
                workers.awaitAll()
            }
        } finally {
            progressTracker.clearJob(job.id)
        }

        val finalCompleted = completedCounter.get()
        val finalFailed = failedCounter.get()
        jobDao.updateProgress(
            id = job.id,
            completedChapters = finalCompleted,
            failedChapters = finalFailed,
            currentChapterTitle = null,
            updatedAt = System.currentTimeMillis(),
        )

        return when (val halt = haltSignal.get()) {
            null -> CrawlOutcome.Finished(
                completedCount = finalCompleted,
                failedCount = finalFailed,
            )

            PoolHaltReason.PausedOrCancelled -> CrawlOutcome.Interrupted

            PoolHaltReason.WorkerStopped -> {
                requeueIfStillActive(job.id)
                CrawlOutcome.Interrupted
            }

            is PoolHaltReason.Cloudflare -> {
                logger.w(
                    "Download",
                    "Job #${job.id} paused for Cloudflare at '${halt.chapterName}' (${halt.challengeUrl})",
                )
                jobDao.updateStatus(
                    id = job.id,
                    status = DownloadJobStatus.PAUSED.name,
                    errorMessage = "Cloudflare verification required at \"${halt.chapterName}\". " +
                        "Verify in WebView to resume.",
                    isCloudflareBlocked = true,
                    challengeUrl = halt.challengeUrl,
                    updatedAt = System.currentTimeMillis(),
                )
                notificationHelper.notifyCloudflarePaused(job.id, job.novelTitle)
                CrawlOutcome.Interrupted
            }

            is PoolHaltReason.ConsecutiveFailureLimit -> {
                failJob(
                    job = job,
                    message = "Stopped after $MAX_CONSECUTIVE_FAILURES consecutive errors. " +
                        "Last error: ${halt.lastReason}. Downloaded chapters are cached—tap Retry to continue.",
                )
                CrawlOutcome.Interrupted
            }
        }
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

    private fun isRateLimitError(error: PluginRuntimeException): Boolean =
        error.httpStatus == 429 ||
            error.message?.contains("429", ignoreCase = true) == true ||
            error.message?.contains("too many requests", ignoreCase = true) == true ||
            error.message?.contains("rate limit", ignoreCase = true) == true

    private data class ClaimedChapter(
        val ownerPartIndex: Int,
        val chapter: DownloadChapterEntity,
    )

    private sealed interface PoolHaltReason {
        data object PausedOrCancelled : PoolHaltReason
        data object WorkerStopped : PoolHaltReason
        data class Cloudflare(
            val chapterName: String,
            val challengeUrl: String,
        ) : PoolHaltReason

        data class ConsecutiveFailureLimit(
            val lastReason: String,
        ) : PoolHaltReason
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
        private const val LANE_STAGGER_MS = 150L
        private const val PROGRESS_EMIT_INTERVAL_MS = 350L
        private const val RATE_LIMIT_COOLDOWN_MS = 4_000L
        private const val COOLDOWN_POLL_STEP_MS = 250L
    }
}
