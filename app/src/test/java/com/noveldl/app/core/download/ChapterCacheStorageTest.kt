package com.noveldl.app.core.download

import com.noveldl.app.core.epub.EpubImageAsset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChapterCacheStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesReadsAndDeletesJobChapterAndImageCaches() {
        val storage = ChapterCacheStorage(tempFolder.root)
        val relPath = storage.writeChapter(jobId = 42L, orderIndex = 0, html = "<p>Chapter 1</p>")

        assertTrue(storage.hasChapter(relPath))
        assertEquals("<p>Chapter 1</p>", storage.readChapter(relPath))

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00)
        storage.writeImage(
            jobId = 42L,
            imageKey = "https://example.com/cover.png",
            asset = EpubImageAsset(pngBytes, "image/png", "png"),
        )

        val cachedImage = storage.readImage(42L, "https://example.com/cover.png")
        assertNotNull(cachedImage)
        assertEquals("image/png", cachedImage?.mimeType)
        assertArrayEquals(pngBytes, cachedImage?.bytes)
        assertTrue(storage.calculateJobCacheBytes(42L) > 0L)

        storage.deleteJobCache(42L)
        assertFalse(storage.hasChapter(relPath))
        assertNull(storage.readImage(42L, "https://example.com/cover.png"))
        assertEquals(0L, storage.calculateJobCacheBytes(42L))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsPathTraversalOutsideCacheRoot() {
        val storage = ChapterCacheStorage(tempFolder.root)
        storage.readChapter("../../outside.txt")
    }
}
