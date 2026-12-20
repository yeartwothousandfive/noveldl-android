package com.noveldl.app.core.download

/**
 * Contiguous chapter segment assigned to one concurrent download lane.
 */
data class PlannedPart<T>(
    val partIndex: Int,
    val items: List<T>,
    val startChapterNumber: Int,
    val endChapterNumber: Int,
)

/**
 * Splits a list of pending chapters into balanced contiguous segments for VidMate-style
 * multi-part parallel downloading.
 */
object DownloadPartPlanner {

    fun <T> planParts(
        items: List<T>,
        requestedParts: Int,
        chapterNumberSelector: (T) -> Int,
    ): List<PlannedPart<T>> {
        if (items.isEmpty()) return emptyList()
        val effectiveParts = requestedParts.coerceIn(1, items.size)
        val baseSize = items.size / effectiveParts
        val remainder = items.size % effectiveParts

        val parts = ArrayList<PlannedPart<T>>(effectiveParts)
        var cursor = 0
        for (partIndex in 0 until effectiveParts) {
            val partSize = baseSize + if (partIndex < remainder) 1 else 0
            val slice = items.subList(cursor, cursor + partSize)
            cursor += partSize
            parts.add(
                PlannedPart(
                    partIndex = partIndex,
                    items = slice,
                    startChapterNumber = chapterNumberSelector(slice.first()),
                    endChapterNumber = chapterNumberSelector(slice.last()),
                ),
            )
        }
        return parts
    }
}
