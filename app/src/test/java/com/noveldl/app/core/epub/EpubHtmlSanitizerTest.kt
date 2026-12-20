package com.noveldl.app.core.epub

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

class EpubHtmlSanitizerTest {

    @Test
    fun stripsScriptsEventHandlersUnsafeHrefsAndNamespacedTags() = runTest {
        val messyHtml = """
            <div class="chapter" onclick="evil()" fb:like="1">
              <!-- comment with -- double dash -->
              <script>alert('xss')</script>
              <style>.chapter { color: black; }</style>
              <p>Hello & welcome<br>Next line with <a href="javascript:alert(1)">bad link</a> and <a href="/ok">good link</a>.</p>
              <o:p>Word paragraph text</o:p>
              <iframe src="https://evil.example/ad"></iframe>
            </div>
        """.trimIndent()

        val result = EpubHtmlSanitizer.sanitizeChapterBody(
            rawHtml = messyHtml,
            baseUrl = "https://example.com/novel/ch-1",
            chapterTitle = "Chapter 1",
        )

        assertFalse(result.xhtmlBody.contains("<script", ignoreCase = true))
        assertFalse(result.xhtmlBody.contains("<style", ignoreCase = true))
        assertFalse(result.xhtmlBody.contains("<iframe", ignoreCase = true))
        assertFalse(result.xhtmlBody.contains("onclick", ignoreCase = true))
        assertFalse(result.xhtmlBody.contains("javascript:", ignoreCase = true))
        assertFalse(result.xhtmlBody.contains("fb:like", ignoreCase = true))
        assertFalse(result.xhtmlBody.contains("o:p", ignoreCase = true))
        assertTrue(result.xhtmlBody.contains("Hello &amp; welcome"))
        assertTrue(result.xhtmlBody.contains("Word paragraph text"))
        assertTrue(result.xhtmlBody.contains("https://example.com/ok"))

        // Verify strict XML well-formedness using standard JDK XML parser.
        parseStrictXml("<root>${result.xhtmlBody}</root>")
    }

    @Test
    fun convertsPlainTextIntoParagraphsAndStripsIllegalXmlChars() = runTest {
        val raw = "First paragraph\u0000\u000Bwith control chars.\n\nSecond paragraph & more <text>."
        val result = EpubHtmlSanitizer.sanitizeChapterBody(
            rawHtml = raw,
            baseUrl = "https://example.com/ch-1",
            chapterTitle = "Chapter 1",
        )

        assertTrue(result.xhtmlBody.contains("<p>First paragraphwith control chars.</p>"))
        assertTrue(result.xhtmlBody.contains("<p>Second paragraph &amp; more &lt;text&gt;.</p>"))
        parseStrictXml("<root>${result.xhtmlBody}</root>")
    }

    @Test
    fun resolvesLazyImagesRewritesEmbeddedHrefsAndDropsUnembeddedImages() = runTest {
        val html = """
            <p>Illustration:</p>
            <img src="data:image/svg+xml;base64,abc" data-src="/assets/pic1.jpg" alt="Scene 1">
            <img src="https://cdn.example.com/missing.png" alt="Broken">
        """.trimIndent()

        val requested = mutableListOf<String>()
        val result = EpubHtmlSanitizer.sanitizeChapterBody(
            rawHtml = html,
            baseUrl = "https://novels.example.com/book/ch-1",
            chapterTitle = "Chapter 1",
            resolveImageHref = { url ->
                requested.add(url)
                if (url.endsWith("pic1.jpg")) "../images/img_0001.jpg" else null
            },
        )

        assertEquals(
            listOf(
                "https://novels.example.com/assets/pic1.jpg",
                "https://cdn.example.com/missing.png",
            ),
            requested,
        )
        assertTrue(result.xhtmlBody.contains("""src="../images/img_0001.jpg""""))
        assertTrue(result.xhtmlBody.contains("""alt="Scene 1""""))
        assertFalse(result.xhtmlBody.contains("missing.png"))
        parseStrictXml("<root>${result.xhtmlBody}</root>")
    }

    @Test
    fun detectsDuplicateLeadingChapterHeading() = runTest {
        val withHeading = EpubHtmlSanitizer.sanitizeChapterBody(
            rawHtml = "<h2>Chapter 1: Awakening</h2><p>Body text</p>",
            baseUrl = "https://example.com",
            chapterTitle = "Chapter 1: Awakening",
        )
        val withoutHeading = EpubHtmlSanitizer.sanitizeChapterBody(
            rawHtml = "<p>Body text only</p>",
            baseUrl = "https://example.com",
            chapterTitle = "Chapter 1: Awakening",
        )

        assertTrue(withHeading.startsWithTitleHeading)
        assertFalse(withoutHeading.startsWithTitleHeading)
    }

    private fun parseStrictXml(xml: String) {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }
}
