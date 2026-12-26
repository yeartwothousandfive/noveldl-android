package com.noveldl.app.core.download

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.noveldl.app.core.database.NovelDlDatabase
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.model.ChapterItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DownloadQueueIntegrationTest {

    private lateinit var context: Context
    private lateinit var database: NovelDlDatabase
    private lateinit var workManager: WorkManager
    private lateinit var cacheDir: File

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration.Builder()
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        workManager = WorkManager.getInstance(context)
        database = Room.inMemoryDatabaseBuilder(context, NovelDlDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        cacheDir = File(context.cacheDir, "integration_queue_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        cacheDir.deleteRecursively()
    }

    @Test
    fun enqueuePersistsJobAndChaptersInRoomAndSchedulesUniqueWork() = runBlocking {
        val manager = DownloadQueueManager(
            database = database,
            jobDao = database.downloadJobDao(),
            chapterDao = database.downloadChapterDao(),
            chapterCacheStorage = ChapterCacheStorage(cacheDir),
            exportManager = EpubExportManager(context),
            workManager = workManager,
            json = json,
            logger = AppLogger(context),
        )

        val request = EnqueueDownloadRequest(
            pluginId = "test-source",
            pluginName = "Test Source",
            pluginSite = "https://reader.example.com/",
            pluginLanguage = "English",
            novelPath = "/novel/star-chronicle",
            novelUrl = "https://reader.example.com/novel/star-chronicle",
            novelTitle = "Star Chronicle",
            chapters = listOf(
                EnqueueChapterSelection(1, ChapterItem(name = "Chapter 1", path = "/ch/1")),
                EnqueueChapterSelection(2, ChapterItem(name = "Chapter 2", path = "/ch/2")),
            ),
            includeImages = false,
            chaptersPerVolume = 0,
            requestDelayMs = 0L,
            parallelParts = 2,
        )

        val jobId = manager.enqueueDownload(request).getOrThrow()

        val savedJob = database.downloadJobDao().getById(jobId)
        assertNotNull(savedJob)
        assertEquals(DownloadJobStatus.QUEUED, savedJob!!.parsedStatus)
        assertEquals(2, savedJob.totalChapters)
        assertNotNull(savedJob.workRequestId)

        val savedChapters = database.downloadChapterDao().getByJobId(jobId)
        assertEquals(2, savedChapters.size)
        assertTrue(savedChapters.all { it.parsedStatus == DownloadChapterStatus.PENDING })

        val workInfos = workManager
            .getWorkInfosForUniqueWork(DownloadQueueManager.UNIQUE_QUEUE_WORK_NAME)
            .get()
        assertTrue(workInfos.isNotEmpty())
        assertTrue(workInfos.any { it.id.toString() == savedJob.workRequestId })
        assertTrue(
            workInfos.any {
                it.state == WorkInfo.State.ENQUEUED ||
                    it.state == WorkInfo.State.RUNNING ||
                    it.state == WorkInfo.State.SUCCEEDED
            },
        )
    }
}
