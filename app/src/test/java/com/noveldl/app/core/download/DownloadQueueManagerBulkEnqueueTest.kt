package com.noveldl.app.core.download

import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.model.ChapterItem
import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

class DownloadQueueManagerBulkEnqueueTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private class TrackingScheduler : QueueWorkScheduler {
        var enqueueCount = 0
        val cancelledIds = mutableListOf<String>()

        override fun enqueueUniqueQueueWork(): String {
            enqueueCount++
            return UUID.randomUUID().toString()
        }

        override fun cancelWorkById(workRequestId: String) {
            cancelledIds.add(workRequestId)
        }
    }

    private class FakeJobDao : DownloadJobDao {
        val jobs = linkedMapOf<Long, DownloadJobEntity>()
        private var nextId = 1L

        override fun observeAll(): Flow<List<DownloadJobEntity>> = MutableStateFlow(jobs.values.toList())
        override fun observeActiveCount(): Flow<Int> = MutableStateFlow(jobs.size)
        override suspend fun getAll(): List<DownloadJobEntity> = jobs.values.toList()
        override suspend fun getById(id: Long): DownloadJobEntity? = jobs[id]
        override suspend fun getNextQueuedJob(): DownloadJobEntity? =
            jobs.values.firstOrNull { it.status == DownloadJobStatus.QUEUED.name }
        override suspend fun getByStatuses(statuses: List<String>): List<DownloadJobEntity> =
            jobs.values.filter { it.status in statuses }
        override suspend fun insert(job: DownloadJobEntity): Long {
            val id = if (job.id > 0) job.id else nextId++
            jobs[id] = job.copy(id = id)
            return id
        }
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
        ) = Unit
        override suspend fun markCompleted(
            id: Long,
            outputFilesJson: String,
            completedChapters: Int,
            failedChapters: Int,
            warningMessage: String?,
            completedAt: Long,
        ) = Unit
        override suspend fun resetStaleRunningJobs(updatedAt: Long) = Unit
        override suspend fun updateWorkRequestId(id: Long, workRequestId: String?, updatedAt: Long) {
            jobs[id]?.let { jobs[id] = it.copy(workRequestId = workRequestId) }
        }
        override suspend fun prepareForIncrementalUpdate(
            id: Long,
            totalChapters: Int,
            parallelParts: Int,
            updatedAt: Long,
        ) = Unit
        override suspend fun deleteById(id: Long) {
            jobs.remove(id)
        }
        override suspend fun deleteCompletedAndCancelled() = Unit
    }

    private class FakeChapterDao : DownloadChapterDao {
        val inserted = mutableListOf<DownloadChapterEntity>()
        override suspend fun insertAll(chapters: List<DownloadChapterEntity>) {
            inserted.addAll(chapters)
        }
        override suspend fun getByJobId(jobId: Long): List<DownloadChapterEntity> =
            inserted.filter { it.jobId == jobId }
        override suspend fun getPendingByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun getDownloadedByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun markDownloaded(id: Long, cachedHtmlPath: String, downloadedAt: Long) = Unit
        override suspend fun markFailed(id: Long, attemptCount: Int, errorMessage: String?) = Unit
        override suspend fun resetFailedToPending(jobId: Long) = Unit
        override suspend fun resetChapterToPending(id: Long) = Unit
        override suspend fun countByStatus(jobId: Long, status: String): Int = 0
        override suspend fun getMaxOrderIndex(jobId: Long): Int = -1
    }

    private fun sampleRequest(index: Int, chaptersCount: Int = 2): EnqueueDownloadRequest =
        EnqueueDownloadRequest(
            pluginId = "chronicle-source",
            pluginName = "Chronicle Source",
            pluginSite = "https://chronicle.example.com/",
            pluginLanguage = "English",
            novelPath = "/novel/book-$index",
            novelUrl = "https://chronicle.example.com/novel/book-$index",
            novelTitle = "Book $index",
            chapters = (1..chaptersCount).map { ch ->
                EnqueueChapterSelection(
                    sourceChapterIndex = ch,
                    chapter = ChapterItem(name = "Chapter $ch", path = "/book-$index/ch-$ch"),
                )
            },
            includeImages = false,
            chaptersPerVolume = 0,
            requestDelayMs = 0L,
            parallelParts = 2,
        )

    private fun buildManager(
        jobDao: FakeJobDao,
        chapterDao: FakeChapterDao,
        scheduler: TrackingScheduler,
        onTransaction: () -> Unit = {},
    ): DownloadQueueManager {
        val rootDir = tempFolder.newFolder("bulk_${System.nanoTime()}")
        return DownloadQueueManager(
            jobDao = jobDao,
            chapterDao = chapterDao,
            chapterCacheStorage = ChapterCacheStorage(rootDir),
            exportManager = EpubExportManager(TestContext(rootDir)),
            workScheduler = scheduler,
            json = json,
            logger = AppLogger(TestContext(tempFolder.newFolder("bulk_logs_${System.nanoTime()}"))),
            transactionRunner = { block ->
                onTransaction()
                block()
            },
        )
    }

    @Test
    fun enqueueDownloadsInsertsAllJobsInSingleTransactionAndSchedulesOneWorker() = runBlocking {
        val jobDao = FakeJobDao()
        val chapterDao = FakeChapterDao()
        val scheduler = TrackingScheduler()
        var txCount = 0
        val manager = buildManager(jobDao, chapterDao, scheduler) { txCount++ }

        val requests = listOf(sampleRequest(1, 2), sampleRequest(2, 3), sampleRequest(3, 1))
        val ids = manager.enqueueDownloads(requests).getOrThrow()

        assertEquals(3, ids.size)
        assertEquals(1, txCount)
        assertEquals(1, scheduler.enqueueCount)
        assertEquals(3, jobDao.jobs.size)
        assertEquals(6, chapterDao.inserted.size)
        assertEquals(1, jobDao.jobs.values.map { it.workRequestId }.toSet().size)
    }

    @Test
    fun enqueueDownloadsEnforcesJobCapAndRejectsInvalidBatchAtomically() = runBlocking {
        val jobDao = FakeJobDao()
        val chapterDao = FakeChapterDao()
        val scheduler = TrackingScheduler()
        val manager = buildManager(jobDao, chapterDao, scheduler)

        // Exceeding MAX_ACTIVE_QUEUED_JOBS rejects without inserting anything.
        val tooMany = (1..(DownloadQueueManager.MAX_ACTIVE_QUEUED_JOBS + 1)).map { sampleRequest(it) }
        val capResult = manager.enqueueDownloads(tooMany)
        assertTrue(capResult.isFailure)
        assertTrue(jobDao.jobs.isEmpty())
        assertEquals(0, scheduler.enqueueCount)

        // Invalid second item fails before inserting first item.
        val invalidBatch = listOf(
            sampleRequest(1, chaptersCount = 2),
            sampleRequest(2, chaptersCount = 0),
        )
        val invalidResult = manager.enqueueDownloads(invalidBatch)
        assertTrue(invalidResult.isFailure)
        assertTrue(jobDao.jobs.isEmpty())
        assertTrue(chapterDao.inserted.isEmpty())
        assertEquals(0, scheduler.enqueueCount)
    }
}
