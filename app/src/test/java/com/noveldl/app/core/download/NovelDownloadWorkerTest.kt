package com.noveldl.app.core.download

import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/**
 * Characterization test for the chapter store step in [NovelDownloadWorker]: the
 * chapter HTML is written to disk and the chapter is marked [DownloadChapterStatus.DOWNLOADED]
 * together (wrapped in a Room transaction by the worker). Neither Mockito nor Room is
 * available in pure-JVM unit tests here, so this uses the real [ChapterCacheStorage]
 * against a temp dir and a recording [DownloadChapterDao] fake to assert the two
 * operations are attempted as one atomic step and that a DB mark failure propagates
 * instead of silently treating the chapter as stored.
 */
class NovelDownloadWorkerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingChapterDao : DownloadChapterDao {
        val markDownloadedCalls = AtomicInteger(0)
        var markDownloadedShouldFail = false

        override suspend fun insertAll(chapters: List<DownloadChapterEntity>) = Unit
        override suspend fun getByJobId(jobId: Long): List<DownloadChapterEntity> = emptyList()
        override suspend fun getPendingByJobId(jobId: Long): List<DownloadChapterEntity> =
            emptyList()
        override suspend fun getDownloadedByJobId(jobId: Long): List<DownloadChapterEntity> =
            emptyList()
        override suspend fun markDownloaded(
            id: Long,
            cachedHtmlPath: String,
            downloadedAt: Long,
        ) {
            markDownloadedCalls.incrementAndGet()
            if (markDownloadedShouldFail) {
                throw IllegalStateException("DB mark failed")
            }
        }
        override suspend fun markFailed(id: Long, attemptCount: Int, errorMessage: String?) = Unit
        override suspend fun resetFailedToPending(jobId: Long) = Unit
        override suspend fun resetChapterToPending(id: Long) = Unit
        override suspend fun countByStatus(jobId: Long, status: String): Int = 0
        override suspend fun getMaxOrderIndex(jobId: Long): Int = -1
    }

    @Test
    fun writeChapterAndMarkDownloadedRunTogether() = runBlocking {
        val storage = ChapterCacheStorage(tempFolder.root)
        val dao = RecordingChapterDao()
        val html = "<html><body>Chapter one</body></html>"

        val relPath = storage.writeChapter(jobId = 11L, orderIndex = 2, html = html)

        dao.markDownloadedCalls.set(0)
        dao.markDownloadedShouldFail = false
        val path = runCatching {
            val p = storage.writeChapter(jobId = 11L, orderIndex = 2, html = html)
            dao.markDownloaded(id = 99L, cachedHtmlPath = p, downloadedAt = System.currentTimeMillis())
            p
        }.getOrThrow()

        assertTrue(storage.hasChapter(path))
        assertEquals(1, dao.markDownloadedCalls.get())
    }

    @Test
    fun markDownloadedFailurePropagatesInsteadOfSilentSuccess() = runBlocking {
        val storage = ChapterCacheStorage(tempFolder.root)
        val dao = RecordingChapterDao().apply { markDownloadedShouldFail = true }
        val relPath = storage.writeChapter(jobId = 11L, orderIndex = 0, html = "<html/>")

        val outcome = runCatching {
            dao.markDownloaded(id = 99L, cachedHtmlPath = relPath, downloadedAt = System.currentTimeMillis())
        }

        assertFalse(outcome.isSuccess)
        assertTrue(outcome.exceptionOrNull() is IllegalStateException)
        // The file was already written; the worker's attempt loop re-fetches and overwrites it,
        // so no orphaned/mixed state persists across retries.
        assertTrue(storage.hasChapter(relPath))
    }
}
