package com.noveldl.app.core.epub

import com.noveldl.app.core.epub.EpubHtmlSanitizer.escapeXml
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin standards-compliant **EPUB 3.0** archive builder (with EPUB 2 NCX fallback).
 *
 * Streams chapter XHTML payloads one-by-one via [chapterHtmlProvider] so large novels
 * (thousands of chapters) stay memory-bounded on mobile devices.
 */
class EpubBuilder {

    /**
     * Builds a complete EPUB 3 file at [outputFile] atomically (via temp sibling + rename).
     *
     * @param outputFile Destination `.epub` file.
     * @param metadata Book metadata for `content.opf` and title page.
     * @param chapters Ordered chapters belonging to this volume.
     * @param coverImage Optional cover image payload.
     * @param includeInlineImages Whether inline `<img>` tags should be resolved via [imageFetcher].
     * @param chapterHtmlProvider Supplies raw chapter HTML for each [EpubChapterInput].
     * @param imageFetcher Optional loader for inline chapter images; returning `null` drops the image.
     */
    suspend fun build(
        outputFile: File,
        metadata: EpubMetadata,
        chapters: List<EpubChapterInput>,
        coverImage: EpubImageAsset? = null,
        includeInlineImages: Boolean = true,
        chapterHtmlProvider: suspend (EpubChapterInput) -> String,
        imageFetcher: suspend (imageUrl: String, refererUrl: String) -> EpubImageAsset? = { _, _ -> null },
    ): EpubBuildResult {
        require(chapters.isNotEmpty()) { "Cannot build an EPUB with zero chapters." }

        outputFile.parentFile?.let { parent ->
            if (!parent.exists()) {
                parent.mkdirs()
            }
        }
        val tempFile = File(outputFile.parentFile, "${outputFile.name}.tmp")

        val language = LanguageCodeMapper.toBcp47(metadata.language)
        val bookUuid = buildDeterministicUrnUuid(metadata)
        val modifiedTimestamp = formatUtcTimestamp(metadata.modifiedAtEpochMs)

        val manifestImages = LinkedHashMap<String, ManifestImageItem>()
        val imageUrlToHref = HashMap<String, String>()
        var nextImageCounter = 1

        try {
            FileOutputStream(tempFile).use { fos ->
                BufferedOutputStream(fos, 32 * 1024).use { bos ->
                    ZipOutputStream(bos, StandardCharsets.UTF_8).use { zip ->
                        zip.setLevel(Deflater.DEFAULT_COMPRESSION)

                        // 1. MUST be first entry, STORED uncompressed, exact 20 bytes, no extra field.
                        writeStoredEntry(zip, "mimetype", EPUB_MIMETYPE_BYTES)

                        // 2. META-INF/container.xml
                        writeDeflatedTextEntry(zip, "META-INF/container.xml", buildContainerXml())

                        // 3. OEBPS/styles/stylesheet.css
                        writeDeflatedTextEntry(zip, "OEBPS/styles/stylesheet.css", DEFAULT_STYLESHEET)

                        // 4. Optional cover image & cover page
                        val coverHref: String? = if (coverImage != null) {
                            val href = "images/cover.${coverImage.extension}"
                            writeDeflatedBytesEntry(zip, "OEBPS/$href", coverImage.bytes)
                            writeDeflatedTextEntry(
                                zip,
                                "OEBPS/text/cover.xhtml",
                                buildCoverPageXhtml(metadata.title, "../$href", language),
                            )
                            href
                        } else {
                            null
                        }

                        // 5. Title / metadata page
                        writeDeflatedTextEntry(
                            zip,
                            "OEBPS/text/titlepage.xhtml",
                            buildTitlePageXhtml(metadata, language),
                        )

                        // 6. Stream chapters one-by-one into OEBPS/text/chapter_XXXX.xhtml
                        val chapterEntries = ArrayList<ManifestChapterItem>(chapters.size)
                        chapters.forEachIndexed { index, chapter ->
                            val seq = index + 1
                            val itemId = "ch-${seq.toString().padStart(4, '0')}"
                            val href = "text/chapter_${seq.toString().padStart(4, '0')}.xhtml"
                            val safeTitle = chapter.title.trim().ifEmpty {
                                "Chapter ${chapter.sourceChapterIndex}"
                            }
                            val baseUrl = chapter.chapterUrl.ifBlank { metadata.sourceUrl }

                            val rawHtml = chapterHtmlProvider(chapter)
                            val sanitized = EpubHtmlSanitizer.sanitizeChapterBody(
                                rawHtml = rawHtml,
                                baseUrl = baseUrl,
                                chapterTitle = safeTitle,
                                resolveImageHref = { resolvedUrl ->
                                    if (!includeInlineImages) {
                                        null
                                    } else {
                                        imageUrlToHref[resolvedUrl] ?: run {
                                            val asset = imageFetcher(resolvedUrl, baseUrl)
                                            if (asset == null) {
                                                null
                                            } else {
                                                val imgSeq = nextImageCounter++
                                                val imgId = "img-${imgSeq.toString().padStart(4, '0')}"
                                                val imgFileName = "img_${imgSeq.toString().padStart(4, '0')}.${asset.extension}"
                                                val opfHref = "images/$imgFileName"
                                                val relativeFromText = "../$opfHref"
                                                writeDeflatedBytesEntry(zip, "OEBPS/$opfHref", asset.bytes)
                                                manifestImages[resolvedUrl] = ManifestImageItem(
                                                    id = imgId,
                                                    href = opfHref,
                                                    mediaType = asset.mimeType,
                                                )
                                                imageUrlToHref[resolvedUrl] = relativeFromText
                                                relativeFromText
                                            }
                                        }
                                    }
                                },
                            )

                            val chapterXhtml = buildChapterXhtml(
                                title = safeTitle,
                                language = language,
                                sanitized = sanitized,
                            )
                            writeDeflatedTextEntry(zip, "OEBPS/$href", chapterXhtml)
                            chapterEntries.add(
                                ManifestChapterItem(
                                    id = itemId,
                                    href = href,
                                    title = safeTitle,
                                ),
                            )
                        }

                        // 7. EPUB 3 Navigation document (OEBPS/nav.xhtml)
                        writeDeflatedTextEntry(
                            zip,
                            "OEBPS/nav.xhtml",
                            buildNavXhtml(
                                title = metadata.title,
                                language = language,
                                hasCoverPage = coverHref != null,
                                chapters = chapterEntries,
                            ),
                        )

                        // 8. EPUB 2 compatibility NCX (OEBPS/toc.ncx)
                        writeDeflatedTextEntry(
                            zip,
                            "OEBPS/toc.ncx",
                            buildTocNcx(
                                identifier = bookUuid,
                                title = metadata.title,
                                chapters = chapterEntries,
                            ),
                        )

                        // 9. Package document (OEBPS/content.opf)
                        writeDeflatedTextEntry(
                            zip,
                            "OEBPS/content.opf",
                            buildContentOpf(
                                identifier = bookUuid,
                                metadata = metadata,
                                language = language,
                                modifiedTimestamp = modifiedTimestamp,
                                coverHref = coverHref,
                                coverMimeType = coverImage?.mimeType,
                                chapters = chapterEntries,
                                images = manifestImages.values.toList(),
                            ),
                        )
                    }
                }
            }

            if (outputFile.exists()) {
                outputFile.delete()
            }
            if (!tempFile.renameTo(outputFile)) {
                tempFile.copyTo(outputFile, overwrite = true)
                tempFile.delete()
            }

            return EpubBuildResult(
                chapterCount = chapters.size,
                embeddedImageCount = manifestImages.size,
                hasCover = coverImage != null,
                sizeBytes = outputFile.length(),
            )
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun writeStoredEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun writeDeflatedTextEntry(zip: ZipOutputStream, name: String, text: String) {
        writeDeflatedBytesEntry(zip, name, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeDeflatedBytesEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.DEFLATED
        }
        zip.putNextEntry(entry)
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun buildDeterministicUrnUuid(metadata: EpubMetadata): String {
        val seed = metadata.identifier.ifBlank {
            "${metadata.sourceUrl}|${metadata.title}|vol:${metadata.volumeIndex}"
        }
        val uuid = UUID.nameUUIDFromBytes(seed.toByteArray(StandardCharsets.UTF_8))
        return "urn:uuid:$uuid"
    }

    private fun formatUtcTimestamp(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).truncatedTo(ChronoUnit.SECONDS).toString()

    private fun buildContainerXml(): String = """
        <?xml version="1.0" encoding="UTF-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
    """.trimIndent()

    private fun buildCoverPageXhtml(
        title: String,
        coverRelativeHref: String,
        language: String,
    ): String {
        val escapedTitle = escapeXml(title.ifBlank { "Cover" })
        val escapedHref = escapeXml(coverRelativeHref)
        val escapedLang = escapeXml(language)
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE html>
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$escapedLang" lang="$escapedLang">
            <head>
              <meta charset="UTF-8"/>
              <title>Cover - $escapedTitle</title>
              <link rel="stylesheet" type="text/css" href="../styles/stylesheet.css"/>
            </head>
            <body epub:type="cover" class="cover-body">
              <div class="cover-container">
                <img src="$escapedHref" alt="$escapedTitle" class="cover-image"/>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun buildTitlePageXhtml(
        metadata: EpubMetadata,
        language: String,
    ): String {
        val escapedTitle = escapeXml(metadata.title.ifBlank { "Untitled Novel" })
        val escapedLang = escapeXml(language)
        val author = metadata.author?.trim().orEmpty()
        val artist = metadata.artist?.trim().orEmpty()
        val status = metadata.status?.trim().orEmpty()
        val summary = metadata.summary?.trim().orEmpty()

        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<!DOCTYPE html>""")
        sb.appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$escapedLang" lang="$escapedLang">""")
        sb.appendLine("<head>")
        sb.appendLine("""  <meta charset="UTF-8"/>""")
        sb.appendLine("  <title>$escapedTitle</title>")
        sb.appendLine("""  <link rel="stylesheet" type="text/css" href="../styles/stylesheet.css"/>""")
        sb.appendLine("</head>")
        sb.appendLine("""<body epub:type="titlepage">""")
        sb.appendLine("""  <section class="titlepage">""")
        sb.appendLine("""    <h1 class="book-title">$escapedTitle</h1>""")
        if (author.isNotEmpty()) {
            sb.appendLine("""    <p class="book-author">By ${escapeXml(author)}</p>""")
        }
        if (artist.isNotEmpty() && !artist.equals(author, ignoreCase = true)) {
            sb.appendLine("""    <p class="book-meta">Artist: ${escapeXml(artist)}</p>""")
        }
        if (metadata.chapterRangeLabel.isNotBlank()) {
            sb.appendLine("""    <p class="book-meta">${escapeXml(metadata.chapterRangeLabel)}</p>""")
        }
        if (status.isNotEmpty()) {
            sb.appendLine("""    <p class="book-meta">Status: ${escapeXml(status)}</p>""")
        }
        if (metadata.genres.isNotEmpty()) {
            sb.appendLine("""    <p class="book-meta">Genres: ${escapeXml(metadata.genres.joinToString(", "))}</p>""")
        }
        if (metadata.sourceName.isNotBlank()) {
            sb.appendLine("""    <p class="book-meta">Source: ${escapeXml(metadata.sourceName)}</p>""")
        }
        if (summary.isNotEmpty()) {
            sb.appendLine("""    <hr/>""")
            sb.appendLine("""    <div class="book-summary">""")
            summary.split(Regex("\\r?\\n+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .forEach { para ->
                    sb.appendLine("      <p>${escapeXml(para)}</p>")
                }
            sb.appendLine("    </div>")
        }
        sb.appendLine("  </section>")
        sb.appendLine("</body>")
        sb.append("</html>")
        return sb.toString()
    }

    private fun buildChapterXhtml(
        title: String,
        language: String,
        sanitized: SanitizedChapterBody,
    ): String {
        val escapedTitle = escapeXml(title)
        val escapedLang = escapeXml(language)
        val headingBlock = if (sanitized.startsWithTitleHeading) {
            ""
        } else {
            "    <h1 class=\"chapter-title\">$escapedTitle</h1>\n"
        }
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<!DOCTYPE html>""")
            appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$escapedLang" lang="$escapedLang">""")
            appendLine("<head>")
            appendLine("""  <meta charset="UTF-8"/>""")
            appendLine("  <title>$escapedTitle</title>")
            appendLine("""  <link rel="stylesheet" type="text/css" href="../styles/stylesheet.css"/>""")
            appendLine("</head>")
            appendLine("""<body epub:type="bodymatter chapter">""")
            appendLine("""  <section class="chapter">""")
            if (headingBlock.isNotEmpty()) {
                append(headingBlock)
            }
            appendLine("""    <div class="chapter-content">""")
            appendLine(sanitized.xhtmlBody)
            appendLine("    </div>")
            appendLine("  </section>")
            appendLine("</body>")
            append("</html>")
        }
    }

    private fun buildNavXhtml(
        title: String,
        language: String,
        hasCoverPage: Boolean,
        chapters: List<ManifestChapterItem>,
    ): String {
        val escapedTitle = escapeXml(title.ifBlank { "Table of Contents" })
        val escapedLang = escapeXml(language)
        val firstChapterHref = chapters.firstOrNull()?.href ?: "text/titlepage.xhtml"

        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<!DOCTYPE html>""")
            appendLine("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="$escapedLang" lang="$escapedLang">""")
            appendLine("<head>")
            appendLine("""  <meta charset="UTF-8"/>""")
            appendLine("  <title>Table of Contents - $escapedTitle</title>")
            appendLine("""  <link rel="stylesheet" type="text/css" href="styles/stylesheet.css"/>""")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("""  <nav epub:type="toc" id="toc">""")
            appendLine("    <h1>Table of Contents</h1>")
            appendLine("    <ol>")
            appendLine("""      <li><a href="text/titlepage.xhtml">Title Page</a></li>""")
            for (chapter in chapters) {
                appendLine("""      <li><a href="${escapeXml(chapter.href)}">${escapeXml(chapter.title)}</a></li>""")
            }
            appendLine("    </ol>")
            appendLine("  </nav>")
            appendLine("""  <nav epub:type="landmarks" id="landmarks" hidden="">""")
            appendLine("    <h2>Landmarks</h2>")
            appendLine("    <ol>")
            if (hasCoverPage) {
                appendLine("""      <li><a epub:type="cover" href="text/cover.xhtml">Cover</a></li>""")
            }
            appendLine("""      <li><a epub:type="titlepage" href="text/titlepage.xhtml">Title Page</a></li>""")
            appendLine("""      <li><a epub:type="toc" href="nav.xhtml#toc">Table of Contents</a></li>""")
            appendLine("""      <li><a epub:type="bodymatter" href="${escapeXml(firstChapterHref)}">Start Reading</a></li>""")
            appendLine("    </ol>")
            appendLine("  </nav>")
            appendLine("</body>")
            append("</html>")
        }
    }

    private fun buildTocNcx(
        identifier: String,
        title: String,
        chapters: List<ManifestChapterItem>,
    ): String {
        val escapedId = escapeXml(identifier)
        val escapedTitle = escapeXml(title.ifBlank { "Untitled Novel" })
        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">""")
            appendLine("  <head>")
            appendLine("""    <meta name="dtb:uid" content="$escapedId"/>""")
            appendLine("""    <meta name="dtb:depth" content="1"/>""")
            appendLine("""    <meta name="dtb:totalPageCount" content="0"/>""")
            appendLine("""    <meta name="dtb:maxPageNumber" content="0"/>""")
            appendLine("  </head>")
            appendLine("  <docTitle>")
            appendLine("    <text>$escapedTitle</text>")
            appendLine("  </docTitle>")
            appendLine("  <navMap>")
            appendLine("""    <navPoint id="navPoint-titlepage" playOrder="1">""")
            appendLine("      <navLabel><text>Title Page</text></navLabel>")
            appendLine("""      <content src="text/titlepage.xhtml"/>""")
            appendLine("    </navPoint>")
            chapters.forEachIndexed { idx, chapter ->
                val playOrder = idx + 2
                appendLine("""    <navPoint id="navPoint-${idx + 1}" playOrder="$playOrder">""")
                appendLine("      <navLabel><text>${escapeXml(chapter.title)}</text></navLabel>")
                appendLine("""      <content src="${escapeXml(chapter.href)}"/>""")
                appendLine("    </navPoint>")
            }
            appendLine("  </navMap>")
            append("</ncx>")
        }
    }

    private fun buildContentOpf(
        identifier: String,
        metadata: EpubMetadata,
        language: String,
        modifiedTimestamp: String,
        coverHref: String?,
        coverMimeType: String?,
        chapters: List<ManifestChapterItem>,
        images: List<ManifestImageItem>,
    ): String {
        val escapedTitle = escapeXml(metadata.title.ifBlank { "Untitled Novel" })
        val escapedAuthor = escapeXml(metadata.author?.trim().orEmpty().ifEmpty { "Unknown Author" })
        val escapedLang = escapeXml(language)

        return buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
            appendLine("""<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id" xml:lang="$escapedLang">""")
            appendLine("""  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""")
            appendLine("""    <dc:identifier id="book-id">${escapeXml(identifier)}</dc:identifier>""")
            appendLine("""    <dc:title id="title">$escapedTitle</dc:title>""")
            appendLine("""    <dc:creator id="creator">$escapedAuthor</dc:creator>""")
            appendLine("""    <dc:language>$escapedLang</dc:language>""")
            appendLine("""    <dc:publisher>${escapeXml(metadata.publisher)}</dc:publisher>""")
            if (!metadata.summary.isNullOrBlank()) {
                appendLine("""    <dc:description>${escapeXml(metadata.summary.trim())}</dc:description>""")
            }
            for (genre in metadata.genres) {
                val trimmed = genre.trim()
                if (trimmed.isNotEmpty()) {
                    appendLine("""    <dc:subject>${escapeXml(trimmed)}</dc:subject>""")
                }
            }
            if (metadata.sourceUrl.isNotBlank()) {
                appendLine("""    <dc:source>${escapeXml(metadata.sourceUrl)}</dc:source>""")
            }
            appendLine("""    <meta property="dcterms:modified">$modifiedTimestamp</meta>""")
            if (metadata.totalVolumes > 1) {
                val seriesName = metadata.seriesTitle?.takeIf { it.isNotBlank() } ?: metadata.title
                appendLine("""    <meta property="belongs-to-collection" id="series">${escapeXml(seriesName)}</meta>""")
                appendLine("""    <meta refines="#series" property="collection-type">series</meta>""")
                appendLine("""    <meta refines="#series" property="group-position">${metadata.volumeIndex}</meta>""")
            }
            if (coverHref != null) {
                appendLine("""    <meta name="cover" content="cover-image"/>""")
            }
            appendLine("  </metadata>")

            appendLine("  <manifest>")
            appendLine("""    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>""")
            appendLine("""    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""")
            appendLine("""    <item id="stylesheet" href="styles/stylesheet.css" media-type="text/css"/>""")
            if (coverHref != null && coverMimeType != null) {
                appendLine("""    <item id="cover-image" href="${escapeXml(coverHref)}" media-type="${escapeXml(coverMimeType)}" properties="cover-image"/>""")
                appendLine("""    <item id="cover-page" href="text/cover.xhtml" media-type="application/xhtml+xml"/>""")
            }
            appendLine("""    <item id="titlepage" href="text/titlepage.xhtml" media-type="application/xhtml+xml"/>""")
            for (chapter in chapters) {
                appendLine("""    <item id="${chapter.id}" href="${escapeXml(chapter.href)}" media-type="application/xhtml+xml"/>""")
            }
            for (img in images) {
                appendLine("""    <item id="${img.id}" href="${escapeXml(img.href)}" media-type="${escapeXml(img.mediaType)}"/>""")
            }
            appendLine("  </manifest>")

            appendLine("""  <spine toc="ncx">""")
            if (coverHref != null) {
                appendLine("""    <itemref idref="cover-page"/>""")
            }
            appendLine("""    <itemref idref="titlepage"/>""")
            for (chapter in chapters) {
                appendLine("""    <itemref idref="${chapter.id}"/>""")
            }
            appendLine("  </spine>")
            append("</package>")
        }
    }

    private data class ManifestChapterItem(
        val id: String,
        val href: String,
        val title: String,
    )

    private data class ManifestImageItem(
        val id: String,
        val href: String,
        val mediaType: String,
    )

    companion object {
        private val EPUB_MIMETYPE_BYTES = "application/epub+zip".toByteArray(StandardCharsets.US_ASCII)

        private val DEFAULT_STYLESHEET = """
            body {
              line-height: 1.6;
              margin: 1em;
            }
            h1, h2, h3 {
              line-height: 1.3;
              margin-top: 1.2em;
              margin-bottom: 0.8em;
              page-break-after: avoid;
            }
            p {
              margin-top: 0;
              margin-bottom: 0.75em;
              text-indent: 0;
            }
            hr {
              border: 0;
              border-top: 1px solid currentColor;
              opacity: 0.35;
              margin: 1.5em auto;
              width: 40%;
            }
            blockquote {
              margin: 1em 1.5em;
              padding-left: 0.8em;
              border-left: 2px solid currentColor;
            }
            img {
              max-width: 100%;
              height: auto;
              display: block;
              margin: 0.8em auto;
            }
            .cover-body {
              margin: 0;
              padding: 0;
              text-align: center;
            }
            .cover-container {
              text-align: center;
              padding: 0;
              margin: 0;
            }
            .cover-image {
              max-width: 100%;
              max-height: 100vh;
              margin: 0 auto;
            }
            .titlepage {
              margin-top: 2em;
            }
            .book-title {
              text-align: center;
              margin-bottom: 0.4em;
            }
            .book-author {
              text-align: center;
              font-style: italic;
              margin-bottom: 1em;
            }
            .book-meta {
              text-align: center;
              font-size: 0.9em;
              opacity: 0.8;
              margin-bottom: 0.35em;
            }
            .book-summary {
              margin-top: 1em;
            }
            .chapter-title {
              margin-bottom: 1em;
            }
            table {
              border-collapse: collapse;
              max-width: 100%;
              margin: 1em 0;
            }
            th, td {
              border: 1px solid currentColor;
              padding: 0.35em 0.5em;
            }
        """.trimIndent()
    }
}
