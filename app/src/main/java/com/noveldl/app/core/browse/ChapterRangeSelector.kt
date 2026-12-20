package com.noveldl.app.core.browse

/**
 * Pure chapter range selection & formatting utilities (0-based indices internally,
 * 1-based inclusive numbering for user input/display).
 */
object ChapterRangeSelector {

    fun selectAll(totalCount: Int): Set<Int> {
        if (totalCount <= 0) return emptySet()
        return (0 until totalCount).toSet()
    }

    fun selectRange(totalCount: Int, startOneBased: Int, endOneBased: Int): Set<Int> {
        if (totalCount <= 0) return emptySet()
        val low = minOf(startOneBased, endOneBased).coerceIn(1, totalCount)
        val high = maxOf(startOneBased, endOneBased).coerceIn(1, totalCount)
        return ((low - 1)..(high - 1)).toSet()
    }

    fun selectFirst(totalCount: Int, count: Int): Set<Int> {
        if (totalCount <= 0 || count <= 0) return emptySet()
        return selectRange(totalCount, 1, count.coerceAtMost(totalCount))
    }

    fun selectLast(totalCount: Int, count: Int): Set<Int> {
        if (totalCount <= 0 || count <= 0) return emptySet()
        val start = (totalCount - count + 1).coerceAtLeast(1)
        return selectRange(totalCount, start, totalCount)
    }

    /**
     * Parses range expressions such as:
     * - `"1-50"`
     * - `"1-10, 25, 40-50"`
     * - `"100-"` (chapter 100 to last chapter)
     * - `"-20"` (chapter 1 to 20)
     * - `"all"`
     *
     * Returns 0-based selected chapter indices.
     */
    fun parseRangeExpression(expression: String, totalCount: Int): Result<Set<Int>> = runCatching {
        require(totalCount > 0) { "No chapters available to select." }
        val trimmed = expression.trim()
        require(trimmed.isNotEmpty()) { "Enter a chapter range such as 1-50." }

        if (trimmed.equals("all", ignoreCase = true) || trimmed == "*") {
            return@runCatching selectAll(totalCount)
        }

        val result = LinkedHashSet<Int>()
        val tokens = trimmed.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        require(tokens.isNotEmpty()) { "Enter a chapter range such as 1-50." }

        for (token in tokens) {
            val normalizedToken = token.replace('\u2013', '-').replace('\u2014', '-')
            val dashIndex = normalizedToken.indexOf('-')
            if (dashIndex == -1) {
                val chapterNum = normalizedToken.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid chapter number: '$token'")
                require(chapterNum in 1..totalCount) {
                    "Chapter $chapterNum is out of range (1–$totalCount)."
                }
                result.add(chapterNum - 1)
            } else {
                // Reject multiple dashes in a single token (e.g. "1-2-3").
                require(normalizedToken.indexOf('-', dashIndex + 1) == -1) {
                    "Invalid range: '$token'"
                }
                val startStr = normalizedToken.substring(0, dashIndex).trim()
                val endStr = normalizedToken.substring(dashIndex + 1).trim()
                require(startStr.isNotEmpty() || endStr.isNotEmpty()) {
                    "Invalid range: '$token'"
                }

                val start = if (startStr.isEmpty()) {
                    1
                } else {
                    startStr.toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid start chapter in '$token'")
                }
                val end = if (endStr.isEmpty()) {
                    totalCount
                } else {
                    endStr.toIntOrNull()
                        ?: throw IllegalArgumentException("Invalid end chapter in '$token'")
                }

                require(start in 1..totalCount && end in 1..totalCount) {
                    "Range '$token' is out of bounds (1–$totalCount)."
                }
                val low = minOf(start, end)
                val high = maxOf(start, end)
                for (num in low..high) {
                    result.add(num - 1)
                }
            }
        }
        result
    }

    fun formatSelectionSummary(selectedIndices: Set<Int>, totalCount: Int): String {
        if (totalCount <= 0 || selectedIndices.isEmpty()) {
            return "No chapters selected"
        }
        val valid = selectedIndices.filter { it in 0 until totalCount }.sorted()
        if (valid.isEmpty()) return "No chapters selected"
        if (valid.size == totalCount) {
            return "All $totalCount chapter${if (totalCount == 1) "" else "s"}"
        }
        if (valid.size == 1) {
            return "Ch. ${valid.first() + 1} (1 selected)"
        }
        val isContiguous = valid.last() - valid.first() + 1 == valid.size
        return if (isContiguous) {
            "Ch. ${valid.first() + 1}\u2013${valid.last() + 1} (${valid.size} selected)"
        } else {
            "${valid.size} of $totalCount chapters selected"
        }
    }

    fun estimateVolumeCount(selectedCount: Int, chaptersPerVolume: Int): Int {
        if (selectedCount <= 0) return 0
        if (chaptersPerVolume <= 0) return 1
        return (selectedCount + chaptersPerVolume - 1) / chaptersPerVolume
    }

    fun buildSuggestedFileName(
        novelTitle: String,
        selectedIndices: Set<Int>,
        totalCount: Int,
    ): String {
        val baseTitle = novelTitle
            .trim()
            .replace(Regex("[^a-zA-Z0-9\\s._-]"), "")
            .replace(Regex("\\s+"), "_")
            .take(48)
            .trim('_')
            .ifEmpty { "Novel" }

        val valid = selectedIndices.filter { it in 0 until totalCount }.sorted()
        val suffix = when {
            valid.isEmpty() || valid.size == totalCount -> ""
            valid.size == 1 -> "_Ch${valid.first() + 1}"
            valid.last() - valid.first() + 1 == valid.size ->
                "_Ch${valid.first() + 1}-${valid.last() + 1}"
            else -> "_${valid.size}ch"
        }
        return "$baseTitle$suffix.epub"
    }
}
