package com.noveldl.app.core.download

import androidx.room.withTransaction
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.runtime.PluginSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal data class ClaimedChapter(
    val ownerPartIndex: Int,
    val chapter: DownloadChapterEntity,
)

internal sealed interface PoolHaltReason {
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

internal sealed interface CrawlOutcome {
    data class Halted(
        val reason: PoolHaltReason,
        val completedCount: Int,
        val failedCount: Int,
    ) : CrawlOutcome

    data class Finished(
        val completedCount: Int,
        val failedCount: Int,
    ) : CrawlOutcome
}

/**
 * Thread-safe multi-part work queue with work-stealing from the tail of the largest
 * non-empty sibling segment once a lane finishes its own partition.
 */
internal class PartWorkQueue(
    plannedParts: List<DownloadPart<DownloadChapterEntity>>,
) {
    private val queueMutex = Mutex()
    private val partQueues = Array(plannedParts.size) { idx ->
        ArrayDeque<DownloadChapterEntity>(plannedParts[idx].items)
    }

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
}

/**
 * Coordinates multi-part chapter crawling lanes for a single [DownloadJobEntity]:
 * lane claiming, work-stealing, per-lane QuickJS [PluginSession], adaptive 429 cooldown,
 * Cloudflare / failure-limit halts, and atomic cache write + DB mark.
 */
internal class ChapterDownloadLane(
    private val params: DownloadWorkerParams,
) {
    suspend fun crawlPendingChapters(
        job: DownloadJobEntity,
        pluginScript: String,
        pluginSignature: String?,
        pendingChapters: List<DownloadChapterEntity>,
        initialCompleted: Int,
        requestedParts: Int,
        isStopped: () -> Boolean,
        reporter: DownloadProgressReporter,
    ): CrawlOutcome {
        params.chapterCacheStorage.ensureJobDir(job.id)
        val plannedParts = DownloadPartPlanner.planParts(
            items = pendingChapters,
            requestedParts = requestedParts,
            chapterNumberSelector = { it.sourceChapterIndex },
        )
        params.progressTracker.startJob(job.id, plannedParts)

        val workQueue = PartWorkQueue(plannedParts)
        val completedCounter = AtomicInteger(initialCompleted)
        val failedCounter = AtomicInteger(0)
        val consecutiveFailures = AtomicInteger(0)
        val haltSignal = AtomicReference<PoolHaltReason?>(null)
        val globalCooldownUntilMs = AtomicLong(0L)

        try {
            coroutineScope {
                val workers = plannedParts.indices.map { partIndex ->
                    async {
                        runSingleLane(
                            partIndex = partIndex,
                            partCount = plannedParts.size,
                            job = job,
                            pluginScript = pluginScript,
                            pluginSignature = pluginSignature,
                            workQueue = workQueue,
                            completedCounter = completedCounter,
                            failedCounter = failedCounter,
                            consecutiveFailures = consecutiveFailures,
                            haltSignal = haltSignal,
                            globalCooldownUntilMs = globalCooldownUntilMs,
                            isStopped = isStopped,
                            reporter = reporter,
                        )
                    }
                }
                workers.awaitAll()
            }
        } finally {
            params.progressTracker.clearJob(job.id)
        }

        val finalCompleted = completedCounter.get()
        val finalFailed = failedCounter.get()
        reporter.updateProgressImmediate(
            jobId = job.id,
            completed = finalCompleted,
            failed = finalFailed,
            currentChapterTitle = null,
        )

        val halt = haltSignal.get()
        return if (halt == null) {
            CrawlOutcome.Finished(
                completedCount = finalCompleted,
                failedCount = finalFailed,
            )
        } else {
            CrawlOutcome.Halted(
                reason = halt,
                completedCount = finalCompleted,
                failedCount = finalFailed,
            )
        }
    }

    private suspend fun runSingleLane(
        partIndex: Int,
        partCount: Int,
        job: DownloadJobEntity,
        pluginScript: String,
        pluginSignature: String?,
        workQueue: PartWorkQueue,
        completedCounter: AtomicInteger,
        failedCounter: AtomicInteger,
        consecutiveFailures: AtomicInteger,
        haltSignal: AtomicReference<PoolHaltReason?>,
        globalCooldownUntilMs: AtomicLong,
        isStopped: () -> Boolean,
        reporter: DownloadProgressReporter,
    ) {
        // Stagger lane startup so N parallel parts don't burst at the exact same millisecond.
        if (partIndex > 0) {
            delay(LANE_STAGGER_MS * partIndex)
        }
        var session: PluginSession? = null
        try {
            while (haltSignal.get() == null) {
                if (isStopped()) {
                    haltSignal.compareAndSet(null, PoolHaltReason.WorkerStopped)
                    break
                }

                val dbJob = params.jobDao.getById(job.id)
                if (dbJob == null ||
                    dbJob.parsedStatus == DownloadJobStatus.PAUSED ||
                    dbJob.parsedStatus == DownloadJobStatus.CANCELLED
                ) {
                    haltSignal.compareAndSet(null, PoolHaltReason.PausedOrCancelled)
                    break
                }

                waitIfCoolingDown(job.id, haltSignal, globalCooldownUntilMs, isStopped)
                if (haltSignal.get() != null) break

                val claimed = workQueue.claimNextChapter(partIndex) ?: break
                val chapter = claimed.chapter
                reporter.emitCrawlProgressThrottled(
                    job = job,
                    completed = completedCounter.get(),
                    failed = failedCounter.get(),
                    chapterTitle = chapter.chapterName,
                    partCount = partCount,
                )

                var fetchedHtml: String? = null
                var lastError: Throwable? = null
                var attemptsUsed = 0

                for (attempt in 1..MAX_CHAPTER_ATTEMPTS) {
                    attemptsUsed = attempt
                    if (isStopped()) {
                        haltSignal.compareAndSet(null, PoolHaltReason.WorkerStopped)
                        break
                    }
                    if (haltSignal.get() != null) break

                    waitIfCoolingDown(job.id, haltSignal, globalCooldownUntilMs, isStopped)
                    if (haltSignal.get() != null) break

                    try {
                        val activeSession = session ?: params.jsRuntime.openSession(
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
                            params.progressTracker.setCooldown(job.id, true)
                            params.logger.w(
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
                        val refreshed = params.jobDao.getById(job.id)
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
                    // on resume) or marked-without-file.
                    params.database.withTransaction {
                        val cachedPath = params.chapterCacheStorage.writeChapter(
                            jobId = job.id,
                            orderIndex = chapter.orderIndex,
                            html = fetchedHtml,
                        )
                        params.chapterDao.markDownloaded(
                            id = chapter.id,
                            cachedHtmlPath = cachedPath,
                            downloadedAt = System.currentTimeMillis(),
                        )
                    }
                    completedCounter.incrementAndGet()
                    consecutiveFailures.set(0)
                    params.progressTracker.recordChapterFinished(
                        jobId = job.id,
                        partIndex = claimed.ownerPartIndex,
                        succeeded = true,
                    )
                    reporter.emitCrawlProgressThrottled(
                        job = job,
                        completed = completedCounter.get(),
                        failed = failedCounter.get(),
                        chapterTitle = chapter.chapterName,
                        partCount = partCount,
                    )
                } else {
                    val reason = lastError?.message ?: "Failed to fetch chapter."
                    params.logger.w(
                        "Download",
                        "Job #${job.id} part ${partIndex + 1} chapter '${chapter.chapterName}' " +
                            "failed after $attemptsUsed attempt(s): $reason",
                    )
                    params.chapterDao.markFailed(
                        id = chapter.id,
                        attemptCount = chapter.attemptCount + attemptsUsed,
                        errorMessage = reason,
                    )
                    failedCounter.incrementAndGet()
                    params.progressTracker.recordChapterFinished(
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
                    reporter.emitCrawlProgressThrottled(
                        job = job,
                        completed = completedCounter.get(),
                        failed = failedCounter.get(),
                        chapterTitle = chapter.chapterName,
                        partCount = partCount,
                    )
                }

                if (job.requestDelayMs > 0L && haltSignal.get() == null) {
                    delay(job.requestDelayMs)
                }
            }
        } finally {
            runCatching { session?.close() }
        }
    }

    private suspend fun waitIfCoolingDown(
        jobId: Long,
        haltSignal: AtomicReference<PoolHaltReason?>,
        globalCooldownUntilMs: AtomicLong,
        isStopped: () -> Boolean,
    ) {
        while (haltSignal.get() == null && !isStopped()) {
            val remaining = globalCooldownUntilMs.get() - System.currentTimeMillis()
            if (remaining <= 0L) {
                params.progressTracker.setCooldown(jobId, false)
                break
            }
            params.progressTracker.setCooldown(jobId, true)
            delay(remaining.coerceAtMost(COOLDOWN_POLL_STEP_MS))
        }
    }

    companion object {
        const val MAX_CHAPTER_ATTEMPTS = 3
        const val RETRY_BASE_DELAY_MS = 1_200L
        const val MAX_CONSECUTIVE_FAILURES = 5
        const val LANE_STAGGER_MS = 150L
        const val RATE_LIMIT_COOLDOWN_MS = 4_000L
        const val COOLDOWN_POLL_STEP_MS = 250L

        internal fun isRateLimitError(error: PluginRuntimeException): Boolean =
            error.httpStatus == 429 ||
                error.message?.contains("429", ignoreCase = true) == true ||
                error.message?.contains("too many requests", ignoreCase = true) == true ||
                error.message?.contains("rate limit", ignoreCase = true) == true
    }
}
