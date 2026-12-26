package com.noveldl.app.core.download

import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class DownloadQueueManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private class RecordingScheduler(
        private val events: MutableList<String>,
    ) : QueueWorkScheduler {
        val cancelledIds = mutableListOf<String>()
        var enqueueCount = 0

        override fun enqueueUniqueQueueWork(): String {
            enqueueCount++
            events.add("enqueue")
            return UUID.randomUUID().toString()
        }

        override fun cancelWorkById(workRequestId: String) {
            cancelledIds.add(workRequestId)
            events.add("cancel:$workRequestId")
        }
    }

    private class InMemoryJobDao(
        private val events: MutableList<String>,
    ) : DownloadJobDao {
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
        ) {
            events.add("status:$id:$status")
            jobs[id]?.let { jobs[id] = it.copy(status = status) }
        }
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
            events.add("deleteRow:$id")
            jobs.remove(id)
        }
        override suspend fun deleteCompletedAndCancelled() {
            jobs.entries.removeAll {
                it.value.status == DownloadJobStatus.COMPLETED.name ||
                    it.value.status == DownloadJobStatus.CANCELLED.name
            }
        }
    }

    private class NoOpChapterDao : DownloadChapterDao {
        override suspend fun insertAll(chapters: List<DownloadChapterEntity>) = Unit
        override suspend fun getByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun getPendingByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun getDownloadedByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun markDownloaded(id: Long, cachedHtmlPath: String, downloadedAt: Long) = Unit
        override suspend fun markFailed(id: Long, attemptCount: Int, errorMessage: String?) = Unit
        override suspend fun resetFailedToPending(jobId: Long) = Unit
        override suspend fun resetChapterToPending(id: Long) = Unit
        override suspend fun countByStatus(jobId: Long, status: String): Int = 0
        override suspend fun getMaxOrderIndex(jobId: Long): Int = -1
    }

    private fun sampleJob(
        id: Long,
        status: DownloadJobStatus,
        workRequestId: String? = null,
        outputFilesJson: String = "[]",
    ): DownloadJobEntity = DownloadJobEntity(
        id = id,
        pluginId = "sample-plugin",
        pluginName = "Sample Source",
        pluginSite = "https://reader.example.com/",
        novelPath = "/novel/$id",
        novelUrl = "https://reader.example.com/novel/$id",
        novelTitle = "Novel #$id",
        novelLanguage = "en",
        status = status.name,
        totalChapters = 2,
        completedChapters = 0,
        failedChapters = 0,
        includeImages = false,
        chaptersPerVolume = 0,
        requestDelayMs = 0L,
        parallelParts = 2,
        workRequestId = workRequestId,
        outputFilesJson = outputFilesJson,
        createdAt = id * 1000L,
        updatedAt = id * 1000L,
    )

    @Test
    fun deleteJobCancelsWorkDeletesCacheBeforeStatusFlipAndBlocksCacheResurrection() = runBlocking {
        val rootDir = tempFolder.newFolder("files")
        val events = mutableListOf<String>()
        val jobDao = InMemoryJobDao(events)
        val scheduler = RecordingScheduler(events)
        val cacheStorage = ChapterCacheStorage(rootDir)
        val exportManager = EpubExportManager(TestContext(rootDir))
        val logger = AppLogger(TestContext(tempFolder.newFolder("logs")))

        val workId = UUID.randomUUID().toString()
        val runningJob = sampleJob(id = 10L, status = DownloadJobStatus.RUNNING, workRequestId = workId)
        val queuedJob = sampleJob(id = 11L, status = DownloadJobStatus.QUEUED)
        jobDao.insert(runningJob)
        jobDao.insert(queuedJob)

        val cachedPath = cacheStorage.writeChapter(10L, 0, "<p>Chapter 1</p>")
        assertTrue(cacheStorage.hasChapter(cachedPath))

        val manager = DownloadQueueManager(
            jobDao = jobDao,
            chapterDao = NoOpChapterDao(),
            chapterCacheStorage = cacheStorage,
            exportManager = exportManager,
            workScheduler = scheduler,
            json = json,
            logger = logger,
            transactionRunner = { block -> block() },
        )

        manager.deleteJob(10L, deleteLocalExports = false)

        // Work cancelled before status flip and DB row deletion; remaining queued job rescheduled.
        assertEquals(listOf(workId), scheduler.cancelledIds)
        assertEquals(1, scheduler.enqueueCount)
        assertEquals(
            listOf("cancel:$workId", "status:10:CANCELLED", "deleteRow:10", "enqueue"),
            events,
        )
        assertFalse(cacheStorage.hasChapter(cachedPath))
        assertTrue(cacheStorage.isJobDeleted(10L))

        // Racing worker write must fail with JobDeletedException and NOT resurrect cache directory.
        try {
            cacheStorage.writeChapter(10L, 1, "<p>Late write</p>")
            fail("Expected JobDeletedException for deleted job")
        } catch (_: JobDeletedException) {
            // Expected
        }
        assertFalse(File(rootDir, "${ChapterCacheStorage.CACHE_ROOT_DIR}/job_10").exists())
    }

    @Test
    fun pruneOrphanedExportsDeletesUnreferencedEpubsOnly() = runBlocking {
        val rootDir = tempFolder.newFolder("export_files")
        val events = mutableListOf<String>()
        val jobDao = InMemoryJobDao(events)
        val scheduler = RecordingScheduler(events)
        val cacheStorage = ChapterCacheStorage(rootDir)
        val exportManager = EpubExportManager(TestContext(rootDir))
        val logger = AppLogger(TestContext(tempFolder.newFolder("export_logs")))

        val keptFile = exportManager.createExportTargetFile("Kept_Novel.epub").apply {
            writeText("kept-epub-bytes")
        }
        val orphanFile = exportManager.createExportTargetFile("Orphan_Novel.epub").apply {
            writeText("orphan-epub-bytes")
        }

        val keptRecord = ExportedEpubRecord(
            fileName = keptFile.name,
            localPath = keptFile.absolutePath,
            chapterRangeLabel = "Ch. 1-10",
            chapterCount = 10,
            sizeBytes = keptFile.length(),
            volumeIndex = 1,
            totalVolumes = 1,
        )
        jobDao.insert(
            sampleJob(
                id = 20L,
                status = DownloadJobStatus.COMPLETED,
                outputFilesJson = json.encodeToString(listOf(keptRecord)),
            ),
        )

        val manager = DownloadQueueManager(
            jobDao = jobDao,
            chapterDao = NoOpChapterDao(),
            chapterCacheStorage = cacheStorage,
            exportManager = exportManager,
            workScheduler = scheduler,
            json = json,
            logger = logger,
            transactionRunner = { block -> block() },
        )

        val pruned = manager.pruneOrphanedExports()
        assertEquals(1, pruned)
        assertTrue(keptFile.exists())
        assertFalse(orphanFile.exists())
    }
}
