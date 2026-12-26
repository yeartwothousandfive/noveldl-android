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
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.model.ChapterItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class JobCancellationIntegrationTest {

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
        cacheDir = File(context.cacheDir, "integration_cancel_${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        database.close()
        cacheDir.deleteRecursively()
    }

    @Test
    fun deleteJobCancelsWorkRemovesRoomRowsAndPreventsCacheResurrection() = runBlocking {
        val cacheStorage = ChapterCacheStorage(cacheDir)
        val manager = DownloadQueueManager(
            database = database,
            jobDao = database.downloadJobDao(),
            chapterDao = database.downloadChapterDao(),
            chapterCacheStorage = cacheStorage,
            exportManager = EpubExportManager(context),
            workManager = workManager,
            json = json,
            logger = AppLogger(context),
        )

        val jobId = manager.enqueueDownload(
            EnqueueDownloadRequest(
                pluginId = "cancel-source",
                pluginName = "Cancel Source",
                pluginSite = "https://reader.example.com/",
                pluginLanguage = "English",
                novelPath = "/novel/ephemeral",
                novelUrl = "https://reader.example.com/novel/ephemeral",
                novelTitle = "Ephemeral Tale",
                chapters = listOf(
                    EnqueueChapterSelection(1, ChapterItem(name = "Ch 1", path = "/ch/1")),
                ),
                includeImages = false,
                chaptersPerVolume = 0,
                requestDelayMs = 0L,
                parallelParts = 1,
            ),
        ).getOrThrow()

        val jobBeforeDelete = database.downloadJobDao().getById(jobId)!!
        val workUuid = UUID.fromString(jobBeforeDelete.workRequestId!!)
        val cachedPath = cacheStorage.writeChapter(jobId, 0, "<p>Cached chapter</p>")
        assertTrue(cacheStorage.hasChapter(cachedPath))

        manager.deleteJob(jobId, deleteLocalExports = true)

        assertNull(database.downloadJobDao().getById(jobId))
        assertTrue(database.downloadChapterDao().getByJobId(jobId).isEmpty())
        assertFalse(cacheStorage.hasChapter(cachedPath))
        assertTrue(cacheStorage.isJobDeleted(jobId))

        val workInfo = workManager.getWorkInfoById(workUuid).get()
        assertEquals(WorkInfo.State.CANCELLED, workInfo?.state)

        try {
            cacheStorage.writeChapter(jobId, 1, "<p>Late racing write</p>")
            fail("Expected JobDeletedException after deleteJob")
        } catch (_: JobDeletedException) {
            // Expected
        }
    }
}
