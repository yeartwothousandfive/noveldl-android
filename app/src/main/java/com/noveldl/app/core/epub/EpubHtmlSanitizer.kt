package com.noveldl.app.core.epub

import com.noveldl.app.core.browse.NovelUrlMatcher
import org.jsoup.Jsoup
import org.jsoup.nodes.Comment
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import java.nio.charset.StandardCharsets

/**
 * Converts arbitrary plugin-scraped chapter HTML (or plain text) into strict,
 * reader-safe EPUB 3 XHTML 5 body markup with safe attributes, stripped scripts,
 * and optional inline image rewriting.
 */
object EpubHtmlSanitizer {

    private val REMOVED_TAGS = setOf(
        "script",
        "style",
        "noscript",
        "iframe",
        "frame",
        "frameset",
        "object",
        "embed",
        "applet",
        "form",
        "input",
        "button",
        "textarea",
        "select",
        "option",
        "optgroup",
        "audio",
        "video",
        "source",
        "track",
        "canvas",
        "svg",
        "math",
        "link",
        "meta",
        "base",
        "head",
        "title",
        "template",
    )

    private val BLOCK_TAGS = setOf(
        "p",
        "div",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "blockquote",
        "ul",
        "ol",
        "li",
        "table",
        "pre",
        "hr",
        "figure",
        "section",
        "article",
        "img",
    )

    private val ALLOWED_TAGS = setOf(
        "p", "div", "span", "br", "hr",
        "h1", "h2", "h3", "h4", "h5", "h6",
        "strong", "b", "em", "i", "u", "s", "del", "ins", "sup", "sub", "small", "mark", "code", "pre",
        "blockquote", "q", "cite", "abbr", "ruby", "rt", "rp",
        "ul", "ol", "li", "dl", "dt", "dd",
        "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption",
        "a", "img", "figure", "figcaption", "section", "article", "aside", "header", "footer",
    )

    private val SAFE_ATTRIBUTES_BY_TAG: Map<String, Set<String>> = mapOf(
        "a" to setOf("href", "title"),
        "img" to setOf("src", "alt", "title"),
        "th" to setOf("colspan", "rowspan"),
        "td" to setOf("colspan", "rowspan"),
        "ol" to setOf("start"),
        "blockquote" to setOf("cite"),
    )

    private val GLOBAL_SAFE_ATTRIBUTES = setOf("dir", "lang")

    private val LAZY_IMAGE_ATTRS = listOf(
        "data-src",
        "data-original",
        "data-lazy-src",
        "data-actualsrc",
        "data-url",
        "src",
    )

    /**
     * Strips control characters forbidden by XML 1.0 (e.g. NUL, vertical tab, form feed,
     * C0 control bytes outside TAB/LF/CR, and non-characters U+FFFE/U+FFFF).
     */
    fun stripIllegalXmlChars(input: String): String {
        if (input.isEmpty()) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val code = ch.code
            val valid = code == 0x9 ||
                code == 0xA ||
                code == 0xD ||
                (code in 0x20..0xD7FF) ||
                (code in 0xE000..0xFFFD)
            if (valid) {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Escapes text safely for XML elements and attribute values.
     */
    fun escapeXml(input: String): String {
        val clean = stripIllegalXmlChars(input)
        val sb = StringBuilder(clean.length + 16)
        for (ch in clean) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Sanitizes raw chapter HTML into a strict XHTML fragment suitable for placement inside
     * `<body>...</body>` of an EPUB 3 XHTML document.
     *
     * @param rawHtml Raw HTML (or plain text) returned by an LNReader plugin's `parseChapter`.
     * @param baseUrl Base chapter or site URL used to resolve relative image/link URLs.
     * @param chapterTitle Expected chapter heading; if the fragment does not already start with
     *   a matching heading, callers can prepend `<h1>`.
     * @param resolveImageHref Optional callback invoked for each resolved `http(s)` `<img>` URL.
     *   Return a relative EPUB path (e.g. `"../images/img_0001.jpg"`) to keep and rewrite the
     *   image, or `null` to remove the `<img>` element cleanly.
     */
    suspend fun sanitizeChapterBody(
        rawHtml: String,
        baseUrl: String,
        chapterTitle: String = "",
        resolveImageHref: suspend (resolvedImageUrl: String) -> String? = { null },
    ): SanitizedChapterBody {
        val cleanInput = stripIllegalXmlChars(rawHtml).trim()
        if (cleanInput.isEmpty()) {
            return SanitizedChapterBody(
                xhtmlBody = "<p><em>(This chapter has no content.)</em></p>",
                startsWithTitleHeading = false,
            )
        }

        val doc = Jsoup.parseBodyFragment(cleanInput, baseUrl)
        val body = doc.body()

        // If the plugin returned plain text without HTML block tags, wrap lines into <p> blocks.
        val hasBlockElements = body.allElements.any { el ->
            el !== body && el.normalName() in BLOCK_TAGS
        }
        if (!hasBlockElements && body.childrenSize() == 0) {
            val plainText = body.wholeText()
            val paragraphs = plainText
                .split(Regex("\\r?\\n+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            body.empty()
            if (paragraphs.isEmpty()) {
                body.appendElement("p").text(cleanInput)
            } else {
                for (paragraph in paragraphs) {
                    body.appendElement("p").text(paragraph)
                }
            }
        } else {
            sanitizeNodeTree(body, baseUrl, resolveImageHref)
        }

        val startsWithHeading = checkStartsWithTitleHeading(body, chapterTitle)

        doc.outputSettings()
            .syntax(Document.OutputSettings.Syntax.xml)
            .escapeMode(Entities.EscapeMode.xhtml)
            .charset(StandardCharsets.UTF_8)
            .prettyPrint(false)

        val serialized = stripIllegalXmlChars(body.html()).trim()
        val finalBody = serialized.ifEmpty { "<p><em>(Empty chapter)</em></p>" }

        return SanitizedChapterBody(
            xhtmlBody = finalBody,
            startsWithTitleHeading = startsWithHeading,
        )
    }

    private suspend fun sanitizeNodeTree(
        root: Element,
        baseUrl: String,
        resolveImageHref: suspend (String) -> String?,
    ) {
        // Snapshot children before mutating the DOM tree.
        val children = root.childNodes().toList()
        for (node in children) {
            sanitizeNode(node, baseUrl, resolveImageHref)
        }
    }

    private suspend fun sanitizeNode(
        node: Node,
        baseUrl: String,
        resolveImageHref: suspend (String) -> String?,
    ) {
        when (node) {
            is Comment -> node.remove()
            is TextNode -> Unit
            is Element -> {
                val tagName = node.normalName()
                if (tagName in REMOVED_TAGS) {
                    node.remove()
                    return
                }

                // Recurse first so nested children are cleaned before any unwrapping.
                val snapshot = node.childNodes().toList()
                for (child in snapshot) {
                    sanitizeNode(child, baseUrl, resolveImageHref)
                }

                // Unwrap unknown or XML-namespaced tags (e.g. Microsoft Word's `<o:p>`)
                // while keeping their text/children intact.
                if (tagName.contains(':') || tagName !in ALLOWED_TAGS) {
                    node.unwrap()
                    return
                }

                if (tagName == "img") {
                    val imageUrl = extractBestImageUrl(node, baseUrl)
                    val localHref = if (imageUrl != null) resolveImageHref(imageUrl) else null
                    if (localHref.isNullOrBlank()) {
                        node.remove()
                        return
                    }
                    val alt = node.attr("alt").trim()
                    val title = node.attr("title").trim()
                    clearAllAttributes(node)
                    node.attr("src", localHref)
                    node.attr("alt", alt)
                    if (title.isNotEmpty()) {
                        node.attr("title", title)
                    }
                    return
                }

                cleanElementAttributes(node, tagName, baseUrl)
            }
            else -> node.remove()
        }
    }

    private fun extractBestImageUrl(img: Element, baseUrl: String): String? {
        // Prefer lazy-load attributes if `src` is blank or an inline placeholder (`data:image/svg+xml`).
        val rawSrc = img.attr("src").trim()
        val srcIsPlaceholder = rawSrc.isEmpty() ||
            rawSrc.startsWith("data:", ignoreCase = true) ||
            rawSrc.startsWith("blob:", ignoreCase = true)

        val candidates = if (srcIsPlaceholder) {
            LAZY_IMAGE_ATTRS
        } else {
            listOf("src") + LAZY_IMAGE_ATTRS.filter { it != "src" }
        }

        for (attr in candidates) {
            val value = img.attr(attr).trim()
            if (value.isEmpty() || value.startsWith("data:", ignoreCase = true)) continue
            val resolved = NovelUrlMatcher.resolveHttpUrl(value, baseUrl)
            if (resolved != null) return resolved
        }
        return null
    }

    private fun cleanElementAttributes(
        element: Element,
        tagName: String,
        baseUrl: String,
    ) {
        val allowedForTag = SAFE_ATTRIBUTES_BY_TAG[tagName].orEmpty()
        val existingAttrs = element.attributes().asList().toList()
        for (attr in existingAttrs) {
            val key = attr.key.lowercase()
            if (key.contains(':') || (key !in allowedForTag && key !in GLOBAL_SAFE_ATTRIBUTES)) {
                element.removeAttr(attr.key)
                continue
            }
            if (tagName == "a" && key == "href") {
                val safeHref = sanitizeHref(attr.value, baseUrl)
                if (safeHref == null) {
                    element.removeAttr(attr.key)
                } else {
                    element.attr("href", safeHref)
                }
            } else if ((key == "colspan" || key == "rowspan" || key == "start")) {
                val num = attr.value.trim().toIntOrNull()
                if (num == null || num <= 0) {
                    element.removeAttr(attr.key)
                } else {
                    element.attr(key, num.toString())
                }
            }
        }
    }

    private fun clearAllAttributes(element: Element) {
        val keys = element.attributes().asList().map { it.key }
        for (key in keys) {
            element.removeAttr(key)
        }
    }

    private fun sanitizeHref(rawHref: String, baseUrl: String): String? {
        val trimmed = rawHref.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("#")) return trimmed
        if (trimmed.startsWith("mailto:", ignoreCase = true)) return trimmed
        val lower = trimmed.lowercase()
        if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") || lower.startsWith("data:")) {
            return null
        }
        return NovelUrlMatcher.resolveHttpUrl(trimmed, baseUrl)
    }

    private fun checkStartsWithTitleHeading(body: Element, chapterTitle: String): Boolean {
        val normalizedTarget = normalizeHeadingText(chapterTitle)
        if (normalizedTarget.isEmpty()) return false
        val firstElement = body.children().firstOrNull() ?: return false
        if (firstElement.normalName() !in setOf("h1", "h2", "h3")) return false
        val headingText = normalizeHeadingText(firstElement.text())
        return headingText == normalizedTarget ||
            headingText.contains(normalizedTarget) ||
            normalizedTarget.contains(headingText)
    }

    private fun normalizeHeadingText(text: String): String =
        text.trim().lowercase().replace(Regex("\\s+"), " ")
}

data class SanitizedChapterBody(
    val xhtmlBody: String,
    val startsWithTitleHeading: Boolean,
)
