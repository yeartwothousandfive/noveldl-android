package com.noveldl.app.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubVolumePlannerTest {

    private fun sampleChapters(count: Int, startSourceIndex: Int = 1): List<EpubChapterInput> =
        (0 until count).map { idx ->
            EpubChapterInput(
                orderIndex = idx,
                sourceChapterIndex = startSourceIndex + idx,
                title = "Chapter ${startSourceIndex + idx}",
                chapterUrl = "https://example.com/ch/${startSourceIndex + idx}",
            )
        }

    @Test
    fun returnsSingleVolumeWhenSplitDisabledOrWithinLimit() {
        val fullChapters = sampleChapters(50)
        val single = EpubVolumePlanner.planVolumes(
            novelTitle = "Shadow Slave!",
            chapters = fullChapters,
            chaptersPerVolume = 0,
            totalNovelChapters = 50,
        )
        assertEquals(1, single.size)
        assertEquals("Shadow Slave!", single[0].volumeTitle)
        assertEquals("Shadow_Slave.epub", single[0].fileName)
        assertEquals(50, single[0].chapters.size)

        val partial = EpubVolumePlanner.planVolumes(
            novelTitle = "Shadow Slave",
            chapters = sampleChapters(20, startSourceIndex = 11),
            chaptersPerVolume = 100,
            totalNovelChapters = 50,
        )
        assertEquals(1, partial.size)
        assertEquals("Shadow_Slave_Ch11-30.epub", partial[0].fileName)
        assertEquals("Ch. 11\u201330 (20 ch)", partial[0].chapterRangeLabel)
    }

    @Test
    fun splitsIntoMultipleOrderedVolumesWithCleanNames() {
        val chapters = sampleChapters(250)
        val volumes = EpubVolumePlanner.planVolumes(
            novelTitle = "Lord of Mysteries: Book 1",
            chapters = chapters,
            chaptersPerVolume = 100,
            totalNovelChapters = 250,
        )

        assertEquals(3, volumes.size)

        assertEquals(1, volumes[0].volumeIndex)
        assertEquals(3, volumes[0].totalVolumes)
        assertEquals("Lord of Mysteries: Book 1 (Vol. 1)", volumes[0].volumeTitle)
        assertEquals("Lord_of_Mysteries_Book_1_Vol1_Ch1-100.epub", volumes[0].fileName)
        assertEquals(100, volumes[0].chapters.size)

        assertEquals(2, volumes[1].volumeIndex)
        assertEquals("Lord_of_Mysteries_Book_1_Vol2_Ch101-200.epub", volumes[1].fileName)
        assertEquals(100, volumes[1].chapters.size)

        assertEquals(3, volumes[2].volumeIndex)
        assertEquals("Lord_of_Mysteries_Book_1_Vol3_Ch201-250.epub", volumes[2].fileName)
        assertEquals(50, volumes[2].chapters.size)
    }

    @Test
    fun handlesEmptyChapterList() {
        val volumes = EpubVolumePlanner.planVolumes("Empty", emptyList(), chaptersPerVolume = 50)
        assertTrue(volumes.isEmpty())
    }
}
