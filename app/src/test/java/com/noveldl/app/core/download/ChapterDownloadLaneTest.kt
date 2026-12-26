package com.noveldl.app.core.download

import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

class ChapterDownloadLaneTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeChapterDao : DownloadChapterDao {
        val downloadedIds = mutableListOf<Long>()
        val failedIds = mutableListOf<Long>()

        override suspend fun insertAll(chapters: List<DownloadChapterEntity>) = Unit
        override suspend fun getByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun getPendingByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun getDownloadedByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun markDownloaded(id: Long, cachedHtmlPath: String, downloadedAt: Long) {
            downloadedIds += id
        }
        override suspend fun markFailed(id: Long, attemptCount: Int, errorMessage: String?) {
            failedIds += id
        }
        override suspend fun resetFailedToPending(jobId: Long) = Unit
        override suspend fun resetChapterToPending(id: Long) = Unit
        override suspend fun countByStatus(jobId: Long, status: String): Int = 0
        override suspend fun getMaxOrderIndex(jobId: Long): Int = -1
    }

    private class FakeJobDao(var job: DownloadJobEntity?) : DownloadJobDao {
        val getByIdCalls = AtomicInteger(0)
        val updateProgressCalls = AtomicInteger(0)
        var lastCompleted: Int = -1

        override fun observeAll(): Flow<List<DownloadJobEntity>> = MutableStateFlow(emptyList())
        override fun observeActiveCount(): Flow<Int> = MutableStateFlow(0)
        override suspend fun getAll(): List<DownloadJobEntity> = listOfNotNull(job)
        override suspend fun getById(id: Long): DownloadJobEntity? {
            getByIdCalls.incrementAndGet()
            return job?.takeIf { it.id == id }
        }
        override suspend fun getNextQueuedJob(): DownloadJobEntity? = null
        override suspend fun getByStatuses(statuses: List<String>): List<DownloadJobEntity> = emptyList()
        override suspend fun insert(job: DownloadJobEntity): Long = job.id
        override suspend fun updateStatus(
            id: Long,
            status: String,
            errorMessage: String?,
            isCloudflareBlocked: Boolean,
            challengeUrl: String?,
            updatedAt: Long,
        ) = Unit
        override suspend fun updateProgress(
            id: Long,
            completedChapters: Int,
            failedChapters: Int,
            currentChapterTitle: String?,
            updatedAt: Long,
        ) {
            updateProgressCalls.incrementAndGet()
            lastCompleted = completedChapters
        }
        override suspend fun markCompleted(
            id: Long,
            outputFilesJson: String,
            completedChapters: Int,
            failedChapters: Int,
            warningMessage: String?,
            completedAt: Long,
        ) = Unit
        override suspend fun resetStaleRunningJobs(updatedAt: Long) = Unit
        override suspend fun updateWorkRequestId(id: Long, workRequestId: String?, updatedAt: Long) = Unit
        override suspend fun prepareForIncrementalUpdate(
            id: Long,
            totalChapters: Int,
            parallelParts: Int,
            updatedAt: Long,
        ) = Unit
        override suspend fun deleteById(id: Long) = Unit
        override suspend fun deleteCompletedAndCancelled() = Unit
    }

    private fun sampleJob(status: DownloadJobStatus = DownloadJobStatus.RUNNING): DownloadJobEntity =
        DownloadJobEntity(
            id = 42L,
            pluginId = "demo",
            pluginName = "Demo",
            pluginSite = "https://example.test",
            novelPath = "/novel/1",
            novelUrl = "https://example.test/novel/1",
            novelTitle = "Star Forge",
            status = status.name,
            totalChapters = 10,
            createdAt = 1L,
            updatedAt = 1L,
        )

    private fun chapter(index: Int): DownloadChapterEntity = DownloadChapterEntity(
        id = index.toLong(),
        jobId = 1L,
        orderIndex = index,
        sourceChapterIndex = index,
        chapterName = "Chapter $index",
        chapterPath = "/ch/$index",
        status = DownloadChapterStatus.PENDING.name,
    )

    @Test
    fun partWorkQueueClaimsOwnPartitionInOrderThenStealsFromLargestTail() = runBlocking {
        val chapters = (1..5).map { chapter(it) }
        val parts = DownloadPartPlanner.planParts(
            items = chapters,
            requestedParts = 2,
            chapterNumberSelector = { it.sourceChapterIndex },
        )
        // Part 0 has [1, 2, 3], Part 1 has [4, 5]
        val queue = PartWorkQueue(parts)

        // Lane 1 drains its own partition in FIFO order (4, then 5)
        val first = queue.claimNextChapter(preferredPartIndex = 1)
        val second = queue.claimNextChapter(preferredPartIndex = 1)
        assertEquals(1, first?.ownerPartIndex)
        assertEquals(4, first?.chapter?.sourceChapterIndex)
        assertEquals(1, second?.ownerPartIndex)
        assertEquals(5, second?.chapter?.sourceChapterIndex)

        // Now lane 1's queue is empty, so it steals from the tail of part 0 (chapter 3)
        val stolen = queue.claimNextChapter(preferredPartIndex = 1)
        assertEquals(0, stolen?.ownerPartIndex)
        assertEquals(3, stolen?.chapter?.sourceChapterIndex)

        // Lane 0 still claims from its head in FIFO order (1, then 2)
        assertEquals(1, queue.claimNextChapter(preferredPartIndex = 0)?.chapter?.sourceChapterIndex)
        assertEquals(2, queue.claimNextChapter(preferredPartIndex = 0)?.chapter?.sourceChapterIndex)
        assertNull(queue.claimNextChapter(preferredPartIndex = 0))
        assertNull(queue.claimNextChapter(preferredPartIndex = 1))
    }

    @Test
    fun rateLimitDetectorMatches429AndRateLimitMessages() {
        assertTrue(ChapterDownloadLane.isRateLimitError(PluginRuntimeException("fail", httpStatus = 429)))
        assertTrue(ChapterDownloadLane.isRateLimitError(PluginRuntimeException("HTTP 429 received")))
        assertTrue(ChapterDownloadLane.isRateLimitError(PluginRuntimeException("Too Many Requests")))
        assertTrue(ChapterDownloadLane.isRateLimitError(PluginRuntimeException("Exceeded rate limit")))
        assertFalse(ChapterDownloadLane.isRateLimitError(PluginRuntimeException("Server error", httpStatus = 500)))
    }

    @Test
    fun chapterStatusBatchWriterBatchesWritesInSingleTransactionAndFlushesOnTimeOrFinish() = runBlocking {
        val dao = FakeChapterDao()
        val txCount = AtomicInteger(0)
        var now = 1_000L
        val writer = ChapterStatusBatchWriter(
            chapterDao = dao,
            runInTransaction = { block ->
                txCount.incrementAndGet()
                block()
            },
            batchSize = 3,
            flushIntervalMs = 500L,
            clockMs = { now },
        )

        writer.recordAndMaybeFlush(ChapterStatusUpdate.Downloaded(1L, "job_1/ch_0.html", now))
        writer.recordAndMaybeFlush(ChapterStatusUpdate.Downloaded(2L, "job_1/ch_1.html", now))
        assertEquals(0, txCount.get())
        assertEquals(2, writer.pendingCount())

        // Third entry reaches batchSize -> flushes all 3 inside 1 transaction.
        writer.recordAndMaybeFlush(ChapterStatusUpdate.Failed(3L, 3, "timeout"))
        assertEquals(1, txCount.get())
        assertEquals(0, writer.pendingCount())
        assertEquals(listOf(1L, 2L), dao.downloadedIds)
        assertEquals(listOf(3L), dao.failedIds)

        // Partial batch flushes after interval elapses.
        now += 600L
        writer.recordAndMaybeFlush(ChapterStatusUpdate.Downloaded(4L, "job_1/ch_3.html", now))
        assertEquals(2, txCount.get())
        assertEquals(listOf(1L, 2L, 4L), dao.downloadedIds)

        // Remaining partial batch flushes cleanly via flushAll().
        now += 50L
        writer.recordAndMaybeFlush(ChapterStatusUpdate.Downloaded(5L, "job_1/ch_4.html", now))
        assertEquals(2, txCount.get())
        writer.flushAll()
        assertEquals(3, txCount.get())
        assertEquals(listOf(1L, 2L, 4L, 5L), dao.downloadedIds)
    }

    @Test
    fun chapterStatusBatchWriterRestoresPendingUpdatesWhenTransactionRollsBack() = runBlocking {
        val dao = FakeChapterDao()
        var shouldFail = true
        val writer = ChapterStatusBatchWriter(
            chapterDao = dao,
            runInTransaction = { block ->
                if (shouldFail) throw IllegalStateException("Simulated SQLite rollback")
                block()
            },
            batchSize = 2,
            flushIntervalMs = 10_000L,
            clockMs = { 1_000L },
        )

        writer.recordAndMaybeFlush(ChapterStatusUpdate.Downloaded(10L, "job_1/ch_10.html", 1_000L))
        val result = runCatching {
            writer.recordAndMaybeFlush(ChapterStatusUpdate.Downloaded(11L, "job_1/ch_11.html", 1_000L))
        }

        assertTrue(result.isFailure)
        assertTrue(dao.downloadedIds.isEmpty())
        assertEquals(2, writer.pendingCount())

        // Once DB recovers, flushAll commits the restored batch without losing any chapter status.
        shouldFail = false
        writer.flushAll()
        assertEquals(0, writer.pendingCount())
        assertEquals(listOf(10L, 11L), dao.downloadedIds)
    }

    @Test
    fun jobStatusPollerCachesStatusWithinIntervalAndRefreshesAfterExpiryOrForce() = runBlocking {
        val jobDao = FakeJobDao(sampleJob(DownloadJobStatus.RUNNING))
        var now = 1_000L
        val poller = JobStatusPoller(
            jobId = 42L,
            jobDao = jobDao,
            pollIntervalMs = 1_000L,
            clockMs = { now },
        )

        repeat(5) {
            assertFalse(poller.isPausedOrCancelled())
            now += 100L
        }
        assertEquals(1, jobDao.getByIdCalls.get())

        // Transition job to PAUSED; cached status stays RUNNING until interval expires unless forced.
        jobDao.job = sampleJob(DownloadJobStatus.PAUSED)
        assertFalse(poller.isPausedOrCancelled())
        assertEquals(1, jobDao.getByIdCalls.get())

        // Force refresh notices PAUSED immediately.
        assertTrue(poller.isPausedOrCancelled(force = true))
        assertEquals(2, jobDao.getByIdCalls.get())

        // Deleting job returns halted after interval expires.
        jobDao.job = null
        now += 1_500L
        assertTrue(poller.isPausedOrCancelled())
        assertEquals(3, jobDao.getByIdCalls.get())
    }

    @Test
    fun downloadProgressReporterCoalescesWritesWithinThrottleInterval() = runBlocking {
        val job = sampleJob(DownloadJobStatus.RUNNING)
        val jobDao = FakeJobDao(job)
        var now = 1_000L
        val reporter = DownloadProgressReporter(
            jobDao = jobDao,
            notificationHelper = DownloadNotificationHelper(TestContext(tempFolder.newFolder("notif"))),
            setForegroundAction = {},
            emitIntervalMs = DownloadProgressReporter.DEFAULT_EMIT_INTERVAL_MS,
            clockMs = { now },
        )

        reporter.emitCrawlProgressThrottled(job, completed = 1, failed = 0, chapterTitle = "Ch 1", partCount = 3)
        now += 100L
        reporter.emitCrawlProgressThrottled(job, completed = 2, failed = 0, chapterTitle = "Ch 2", partCount = 3)
        now += 100L
        reporter.emitCrawlProgressThrottled(job, completed = 3, failed = 0, chapterTitle = "Ch 3", partCount = 3)

        assertEquals(1, jobDao.updateProgressCalls.get())
        assertEquals(1, jobDao.lastCompleted)

        // Advancing past 350 ms permits the next coalesced write.
        now += 200L
        reporter.emitCrawlProgressThrottled(job, completed = 4, failed = 0, chapterTitle = "Ch 4", partCount = 3)
        assertEquals(2, jobDao.updateProgressCalls.get())
        assertEquals(4, jobDao.lastCompleted)
    }
}
