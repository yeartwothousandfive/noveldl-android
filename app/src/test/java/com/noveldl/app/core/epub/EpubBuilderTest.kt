package com.noveldl.app.core.epub

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class EpubBuilderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val samplePngBytes = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
    )

    private val sampleJpegBytes = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
    )

    @Test
    fun buildsValidEpub3ArchiveWithUncompressedMimetypeCoverImagesAndWellFormedXml() = runTest {
        val builder = EpubBuilder()
        val outputFile = File(tempFolder.root, "sample.epub")

        val chapters = listOf(
            EpubChapterInput(
                orderIndex = 0,
                sourceChapterIndex = 1,
                title = "Chapter 1: Dawn & Fire",
                chapterUrl = "https://example.com/novel/ch-1",
            ),
            EpubChapterInput(
                orderIndex = 1,
                sourceChapterIndex = 2,
                title = "Chapter 2: The Crossing",
                chapterUrl = "https://example.com/novel/ch-2",
            ),
        )

        val chapterHtml = mapOf(
            0 to """
                <p>First chapter text with &amp; symbols.</p>
                <img src="/img/map.png" alt="World Map">
                <img src="https://example.com/img/map.png" alt="Repeated Map">
                <script>bad()</script>
            """.trimIndent(),
            1 to "Plain text line 1\n\nPlain text line 2",
        )

        var fetchCalls = 0
        val result = builder.build(
            outputFile = outputFile,
            metadata = EpubMetadata(
                identifier = "noveldl:test:dawn-fire:vol1",
                title = "Dawn & Fire (Vol. 1)",
                seriesTitle = "Dawn & Fire",
                volumeIndex = 1,
                totalVolumes = 2,
                author = "A. Writer",
                summary = "A journey across starlight.\n\nSecond line.",
                genres = listOf("Fantasy", "Adventure"),
                status = "Ongoing",
                language = "English",
                sourceName = "Sample Source",
                sourceUrl = "https://example.com/novel",
                chapterRangeLabel = "Ch. 1\u20132 (2 ch)",
                modifiedAtEpochMs = 1_735_000_000_000L,
            ),
            chapters = chapters,
            coverImage = EpubImageAsset(sampleJpegBytes, "image/jpeg", "jpg"),
            includeInlineImages = true,
            chapterHtmlProvider = { chapterHtml[it.orderIndex].orEmpty() },
            imageFetcher = { url, _ ->
                fetchCalls++
                if (url == "https://example.com/img/map.png") {
                    EpubImageAsset(samplePngBytes, "image/png", "png")
                } else {
                    null
                }
            },
        )

        assertTrue(outputFile.isFile)
        assertEquals(2, result.chapterCount)
        assertEquals(1, result.embeddedImageCount)
        assertEquals(1, fetchCalls) // Deduplicated repeated image URL
        assertTrue(result.hasCover)
        assertTrue(result.sizeBytes > 0)

        ZipFile(outputFile).use { zip ->
            val entries = zip.entries().toList()
            assertTrue(entries.isNotEmpty())

            // EPUB 3 requirement: first entry MUST be STORED uncompressed "mimetype".
            val first = entries.first()
            assertEquals("mimetype", first.name)
            assertEquals(ZipEntry.STORED, first.method)
            assertEquals(20L, first.size)
            assertEquals(20L, first.compressedSize)
            assertEquals("application/epub+zip", readText(zip, first))

            // Verify container.xml points to OEBPS/content.opf
            val containerXml = readEntryText(zip, "META-INF/container.xml")
            assertTrue(containerXml.contains("OEBPS/content.opf"))
            parseStrictXml(containerXml)

            // Verify content.opf metadata, manifest, spine, and series collection
            val opfXml = readEntryText(zip, "OEBPS/content.opf")
            assertTrue(opfXml.contains("""version="3.0""""))
            assertTrue(opfXml.contains("<dc:title id=\"title\">Dawn &amp; Fire (Vol. 1)</dc:title>"))
            assertTrue(opfXml.contains("<dc:creator id=\"creator\">A. Writer</dc:creator>"))
            assertTrue(opfXml.contains("<dc:language>en</dc:language>"))
            assertTrue(opfXml.contains("dcterms:modified"))
            assertTrue(opfXml.contains("belongs-to-collection"))
            assertTrue(opfXml.contains("""properties="cover-image""""))
            assertTrue(opfXml.contains("""properties="nav""""))
            assertTrue(opfXml.contains("images/img_0001.png"))
            parseStrictXml(opfXml)

            // Verify nav.xhtml, toc.ncx, cover.xhtml, titlepage.xhtml, and every chapter XHTML
            val xmlEntries = listOf(
                "OEBPS/nav.xhtml",
                "OEBPS/toc.ncx",
                "OEBPS/text/cover.xhtml",
                "OEBPS/text/titlepage.xhtml",
                "OEBPS/text/chapter_0001.xhtml",
                "OEBPS/text/chapter_0002.xhtml",
            )
            for (path in xmlEntries) {
                val content = readEntryText(zip, path)
                parseStrictXml(content)
            }

            val ch1 = readEntryText(zip, "OEBPS/text/chapter_0001.xhtml")
            assertTrue(ch1.contains("""src="../images/img_0001.png""""))
            assertTrue(!ch1.contains("<script"))

            val ch2 = readEntryText(zip, "OEBPS/text/chapter_0002.xhtml")
            assertTrue(ch2.contains("<p>Plain text line 1</p>"))
            assertTrue(ch2.contains("<p>Plain text line 2</p>"))

            assertNotNull(zip.getEntry("OEBPS/images/cover.jpg"))
            assertNotNull(zip.getEntry("OEBPS/images/img_0001.png"))
            assertNotNull(zip.getEntry("OEBPS/styles/stylesheet.css"))
        }
    }

    private fun readEntryText(zip: ZipFile, name: String): String {
        val entry = zip.getEntry(name)
        assertNotNull("Expected ZIP entry $name", entry)
        return readText(zip, entry)
    }

    private fun readText(zip: ZipFile, entry: ZipEntry): String =
        zip.getInputStream(entry).use { it.readBytes().toString(StandardCharsets.UTF_8) }

    private fun parseStrictXml(xml: String) {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }
}
