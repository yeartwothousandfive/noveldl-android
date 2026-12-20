package com.noveldl.app.core.epub

/**
 * Splits a list of chapters into one or more EPUB volumes according to [chaptersPerVolume],
 * generating clean filenames and volume labels.
 */
object EpubVolumePlanner {

    fun planVolumes(
        novelTitle: String,
        chapters: List<EpubChapterInput>,
        chaptersPerVolume: Int,
        totalNovelChapters: Int = chapters.size,
    ): List<EpubVolumePlan> {
        if (chapters.isEmpty()) return emptyList()

        val baseFileName = sanitizeFileStem(novelTitle)
        val cleanTitle = novelTitle.trim().ifEmpty { "Untitled Novel" }

        if (chaptersPerVolume <= 0 || chapters.size <= chaptersPerVolume) {
            val rangeLabel = formatChapterRangeLabel(chapters)
            val fileSuffix = formatSingleVolumeSuffix(chapters, totalNovelChapters)
            return listOf(
                EpubVolumePlan(
                    volumeIndex = 1,
                    totalVolumes = 1,
                    volumeTitle = cleanTitle,
                    fileName = "$baseFileName$fileSuffix.epub",
                    chapterRangeLabel = rangeLabel,
                    chapters = chapters,
                ),
            )
        }

        val chunks = chapters.chunked(chaptersPerVolume)
        val totalVolumes = chunks.size
        return chunks.mapIndexed { idx, chunk ->
            val volNum = idx + 1
            val rangeLabel = formatChapterRangeLabel(chunk)
            val rangeFilePart = formatVolumeFileRange(chunk)
            EpubVolumePlan(
                volumeIndex = volNum,
                totalVolumes = totalVolumes,
                volumeTitle = "$cleanTitle (Vol. $volNum)",
                fileName = "${baseFileName}_Vol${volNum}$rangeFilePart.epub",
                chapterRangeLabel = rangeLabel,
                chapters = chunk,
            )
        }
    }

    fun sanitizeFileStem(novelTitle: String): String =
        novelTitle
            .trim()
            .replace(Regex("[^a-zA-Z0-9\\s._-]"), "")
            .replace(Regex("\\s+"), "_")
            .take(48)
            .trim('_', '.')
            .ifEmpty { "Novel" }

    private fun formatChapterRangeLabel(chapters: List<EpubChapterInput>): String {
        if (chapters.isEmpty()) return ""
        val first = chapters.first().sourceChapterIndex
        val last = chapters.last().sourceChapterIndex
        return when {
            chapters.size == 1 -> "Ch. $first"
            else -> "Ch. $first\u2013$last (${chapters.size} ch)"
        }
    }

    private fun formatSingleVolumeSuffix(
        chapters: List<EpubChapterInput>,
        totalNovelChapters: Int,
    ): String {
        if (chapters.isEmpty()) return ""
        val first = chapters.first().sourceChapterIndex
        val last = chapters.last().sourceChapterIndex
        val isFullRange = totalNovelChapters > 0 &&
            chapters.size == totalNovelChapters &&
            first == 1 &&
            last == totalNovelChapters
        if (isFullRange) return ""
        return if (chapters.size == 1) {
            "_Ch$first"
        } else {
            "_Ch$first-$last"
        }
    }

    private fun formatVolumeFileRange(chapters: List<EpubChapterInput>): String {
        if (chapters.isEmpty()) return ""
        val first = chapters.first().sourceChapterIndex
        val last = chapters.last().sourceChapterIndex
        return if (chapters.size == 1) {
            "_Ch$first"
        } else {
            "_Ch$first-$last"
        }
    }
}
