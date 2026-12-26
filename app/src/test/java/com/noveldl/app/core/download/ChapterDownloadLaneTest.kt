package com.noveldl.app.core.download

import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadChapterStatus
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterDownloadLaneTest {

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
}
