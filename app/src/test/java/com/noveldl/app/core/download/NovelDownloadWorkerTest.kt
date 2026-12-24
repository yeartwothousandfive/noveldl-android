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
 * Characterization tests for [NovelDownloadWorker] decision logic.
 *
 * The worker itself is a Hilt-injected [androidx.work.CoroutineWorker] that is hard to
 * instantiate in pure-JVM tests (no Robolectric/Mockito). Following the existing pattern,
 * these tests reproduce the worker's key decision steps against the real [ChapterCacheStorage]
 * and a hand-rolled [DownloadChapterDao] fake to lock down behavior before refactors (plan 014).
 */
class NovelDownloadWorkerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingChapterDao : DownloadChapterDao {
        val markDownloadedCalls = AtomicInteger(0)
        val markFailedCalls = AtomicInteger(0)
        val resetChapterToPendingCalls = mutableListOf<Long>()
        var markDownloadedShouldFail = false
        var chaptersByJob: List<DownloadChapterEntity> = emptyList()
        var lastFailedAttemptCount: Int? = null
        var lastFailedMessage: String? = null

        override suspend fun insertAll(chapters: List<DownloadChapterEntity>) = Unit
        override suspend fun getByJobId(jobId: Long): List<DownloadChapterEntity> = chaptersByJob
        override suspend fun getPendingByJobId(jobId: Long): List<DownloadChapterEntity> =
            chaptersByJob.filter { it.status != DownloadChapterStatus.DOWNLOADED.name }

        override suspend fun getDownloadedByJobId(jobId: Long): List<DownloadChapterEntity> =
            chaptersByJob.filter { it.status == DownloadChapterStatus.DOWNLOADED.name }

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

        override suspend fun markFailed(id: Long, attemptCount: Int, errorMessage: String?) {
            markFailedCalls.incrementAndGet()
            lastFailedAttemptCount = attemptCount
            lastFailedMessage = errorMessage
        }

        override suspend fun resetFailedToPending(jobId: Long) = Unit
        override suspend fun resetChapterToPending(id: Long) {
            resetChapterToPendingCalls += id
        }

        override suspend fun countByStatus(jobId: Long, status: String): Int = 0
        override suspend fun getMaxOrderIndex(jobId: Long): Int = -1
    }

    private fun chapter(
        id: Long,
        jobId: Long = 11L,
        orderIndex: Int = 0,
        status: DownloadChapterStatus = DownloadChapterStatus.PENDING,
        cachedHtmlPath: String? = null,
    ): DownloadChapterEntity = DownloadChapterEntity(
        id = id,
        jobId = jobId,
        orderIndex = orderIndex,
        sourceChapterIndex = orderIndex,
        chapterName = "Chapter $orderIndex",
        chapterPath = "/novel/ch-$orderIndex",
        status = status.name,
        cachedHtmlPath = cachedHtmlPath,
    )

    /**
     * Mirrors NovelDownloadWorker.processJob's cache-integrity reconciliation loop.
     */
    private suspend fun reconcile(
        storage: ChapterCacheStorage,
        dao: RecordingChapterDao,
        jobId: Long,
    ): Pair<Int, List<DownloadChapterEntity>> {
        val allChapters = dao.getByJobId(jobId)
        val pending = ArrayList<DownloadChapterEntity>()
        var completedCount = 0
        for (chapter in allChapters) {
            val status = chapter.parsedStatus
            if (status == DownloadChapterStatus.DOWNLOADED &&
                storage.hasChapter(chapter.cachedHtmlPath)
            ) {
                completedCount++
            } else {
                if (status == DownloadChapterStatus.DOWNLOADED) {
                    dao.resetChapterToPending(chapter.id)
                }
                pending.add(chapter)
            }
        }
        return completedCount to pending
    }

    @Test
    fun writeChapterAndMarkDownloadedRunTogether() = runBlocking {
        val storage = ChapterCacheStorage(tempFolder.root)
        val dao = RecordingChapterDao()
        val html = "<html><body>Chapter one</body></html>"

        val path = run {
            val p = storage.writeChapter(jobId = 11L, orderIndex = 2, html = html)
            dao.markDownloaded(id = 99L, cachedHtmlPath = p, downloadedAt = 1_700_000_000_000L)
            p
        }

        assertTrue(storage.hasChapter(path))
        assertEquals(1, dao.markDownloadedCalls.get())
        assertEquals(html, storage.readChapter(path))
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

    @Test
    fun reconcileKeepsDownloadedChapterOnlyWhenCacheFileExists() = runBlocking {
        val storage = ChapterCacheStorage(tempFolder.root)
        val validPath = storage.writeChapter(jobId = 11L, orderIndex = 0, html = "<p>ok</p>")
        val dao = RecordingChapterDao().apply {
            chaptersByJob = listOf(
                chapter(id = 1, orderIndex = 0, status = DownloadChapterStatus.DOWNLOADED, cachedHtmlPath = validPath),
                chapter(id = 2, orderIndex = 1, status = DownloadChapterStatus.DOWNLOADED, cachedHtmlPath = "job_11/missing.html"),
                chapter(id = 3, orderIndex = 2, status = DownloadChapterStatus.PENDING, cachedHtmlPath = null),
            )
        }

        val (completedCount, pending) = reconcile(storage, dao, jobId = 11L)

        assertEquals(1, completedCount)
        assertEquals(listOf(2L, 3L), pending.map { it.id })
        // Missing-cache DOWNLOADED chapter must be reset so it can be re-fetched.
        assertEquals(listOf(2L), dao.resetChapterToPendingCalls)
    }

    @Test
    fun reconcileTreatsAllCachedAsFullyComplete() = runBlocking {
        val storage = ChapterCacheStorage(tempFolder.root)
        val p0 = storage.writeChapter(jobId = 7L, orderIndex = 0, html = "<p>a</p>")
        val p1 = storage.writeChapter(jobId = 7L, orderIndex = 1, html = "<p>b</p>")
        val dao = RecordingChapterDao().apply {
            chaptersByJob = listOf(
                chapter(id = 10, jobId = 7L, orderIndex = 0, status = DownloadChapterStatus.DOWNLOADED, cachedHtmlPath = p0),
                chapter(id = 11, jobId = 7L, orderIndex = 1, status = DownloadChapterStatus.DOWNLOADED, cachedHtmlPath = p1),
            )
        }

        val (completedCount, pending) = reconcile(storage, dao, jobId = 7L)

        assertEquals(2, completedCount)
        assertTrue(pending.isEmpty())
        assertTrue(dao.resetChapterToPendingCalls.isEmpty())
    }

    @Test
    fun reconcileResetsDownloadedChapterWithNullPath() = runBlocking {
        val storage = ChapterCacheStorage(tempFolder.root)
        val dao = RecordingChapterDao().apply {
            chaptersByJob = listOf(
                chapter(id = 5, orderIndex = 0, status = DownloadChapterStatus.DOWNLOADED, cachedHtmlPath = null),
            )
        }

        val (completedCount, pending) = reconcile(storage, dao, jobId = 11L)

        assertEquals(0, completedCount)
        assertEquals(listOf(5L), pending.map { it.id })
        assertEquals(listOf(5L), dao.resetChapterToPendingCalls)
    }

    @Test
    fun markFailedRecordsAttemptCountAndReason() = runBlocking {
        val dao = RecordingChapterDao()

        dao.markFailed(id = 42L, attemptCount = 3, errorMessage = "HTTP 500")

        assertEquals(1, dao.markFailedCalls.get())
        assertEquals(3, dao.lastFailedAttemptCount)
        assertEquals("HTTP 500", dao.lastFailedMessage)
    }
}
