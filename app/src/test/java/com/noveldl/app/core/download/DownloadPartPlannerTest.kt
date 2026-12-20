package com.noveldl.app.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadPartPlannerTest {

    @Test
    fun splitsUnevenChapterListsIntoBalancedContiguousParts() {
        val chapters = (1..10).toList()
        val parts = DownloadPartPlanner.planParts(
            items = chapters,
            requestedParts = 3,
            chapterNumberSelector = { it },
        )

        assertEquals(3, parts.size)
        assertEquals(listOf(1, 2, 3, 4), parts[0].items)
        assertEquals(1, parts[0].startChapterNumber)
        assertEquals(4, parts[0].endChapterNumber)

        assertEquals(listOf(5, 6, 7), parts[1].items)
        assertEquals(5, parts[1].startChapterNumber)
        assertEquals(7, parts[1].endChapterNumber)

        assertEquals(listOf(8, 9, 10), parts[2].items)
        assertEquals(8, parts[2].startChapterNumber)
        assertEquals(10, parts[2].endChapterNumber)
    }

    @Test
    fun clampsPartCountWhenFewerChaptersThanRequestedParts() {
        val parts = DownloadPartPlanner.planParts(
            items = listOf(10, 11),
            requestedParts = 6,
            chapterNumberSelector = { it },
        )

        assertEquals(2, parts.size)
        assertEquals(listOf(10), parts[0].items)
        assertEquals(listOf(11), parts[1].items)
    }

    @Test
    fun handlesSinglePartAndEmptyInput() {
        assertTrue(DownloadPartPlanner.planParts(emptyList<Int>(), 4) { it }.isEmpty())

        val single = DownloadPartPlanner.planParts(listOf(1, 2, 3), 0) { it }
        assertEquals(1, single.size)
        assertEquals(listOf(1, 2, 3), single[0].items)
    }
}
