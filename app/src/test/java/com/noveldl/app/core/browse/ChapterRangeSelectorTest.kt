package com.noveldl.app.core.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChapterRangeSelectorTest {

    @Test
    fun selectRangeClampsAndHandlesInvertedBounds() {
        assertEquals(setOf(0, 1, 2), ChapterRangeSelector.selectRange(10, 1, 3))
        assertEquals(setOf(2, 3, 4), ChapterRangeSelector.selectRange(10, 5, 3))
        assertEquals(setOf(0, 1, 2, 3, 4), ChapterRangeSelector.selectRange(5, -2, 99))
        assertEquals(emptySet<Int>(), ChapterRangeSelector.selectRange(0, 1, 5))
    }

    @Test
    fun selectFirstAndLastWorkAcrossEdgeCases() {
        assertEquals(setOf(0, 1, 2), ChapterRangeSelector.selectFirst(10, 3))
        assertEquals(setOf(7, 8, 9), ChapterRangeSelector.selectLast(10, 3))
        assertEquals(setOf(0, 1, 2), ChapterRangeSelector.selectLast(3, 50))
        assertEquals(emptySet<Int>(), ChapterRangeSelector.selectFirst(10, 0))
    }

    @Test
    fun parseRangeExpressionSupportsComplexExpressions() {
        val mixed = ChapterRangeSelector.parseRangeExpression("1-3, 5; 9-", totalCount = 10)
        assertTrue(mixed.isSuccess)
        assertEquals(setOf(0, 1, 2, 4, 8, 9), mixed.getOrThrow())

        val openStart = ChapterRangeSelector.parseRangeExpression("-3", totalCount = 10)
        assertEquals(setOf(0, 1, 2), openStart.getOrThrow())

        val reversedAndEnDash = ChapterRangeSelector.parseRangeExpression("6\u20134", totalCount = 10)
        assertEquals(setOf(3, 4, 5), reversedAndEnDash.getOrThrow())

        val allKeyword = ChapterRangeSelector.parseRangeExpression("all", totalCount = 4)
        assertEquals(setOf(0, 1, 2, 3), allKeyword.getOrThrow())
    }

    @Test
    fun parseRangeExpressionRejectsOutOfBoundsAndMalformedInputs() {
        assertTrue(ChapterRangeSelector.parseRangeExpression("", 10).isFailure)
        assertTrue(ChapterRangeSelector.parseRangeExpression("0-5", 10).isFailure)
        assertTrue(ChapterRangeSelector.parseRangeExpression("1-11", 10).isFailure)
        assertTrue(ChapterRangeSelector.parseRangeExpression("1-2-3", 10).isFailure)
        assertTrue(ChapterRangeSelector.parseRangeExpression("abc", 10).isFailure)
        assertTrue(ChapterRangeSelector.parseRangeExpression("-", 10).isFailure)
        assertTrue(ChapterRangeSelector.parseRangeExpression("1-2", 0).isFailure)
    }

    @Test
    fun formatSelectionSummaryProducesReadableDescriptions() {
        assertEquals("No chapters selected", ChapterRangeSelector.formatSelectionSummary(emptySet(), 10))
        assertEquals("All 1 chapter", ChapterRangeSelector.formatSelectionSummary(setOf(0), 1))
        assertEquals("All 10 chapters", ChapterRangeSelector.formatSelectionSummary((0 until 10).toSet(), 10))
        assertEquals("Ch. 4 (1 selected)", ChapterRangeSelector.formatSelectionSummary(setOf(3), 10))
        assertEquals("Ch. 2\u20135 (4 selected)", ChapterRangeSelector.formatSelectionSummary(setOf(1, 2, 3, 4), 10))
        assertEquals("3 of 10 chapters selected", ChapterRangeSelector.formatSelectionSummary(setOf(0, 4, 8), 10))
    }

    @Test
    fun estimateVolumeCountAndSuggestedFileName() {
        assertEquals(0, ChapterRangeSelector.estimateVolumeCount(0, 100))
        assertEquals(1, ChapterRangeSelector.estimateVolumeCount(250, 0))
        assertEquals(3, ChapterRangeSelector.estimateVolumeCount(250, 100))
        assertEquals(2, ChapterRangeSelector.estimateVolumeCount(200, 100))

        assertEquals(
            "Star_Forge.epub",
            ChapterRangeSelector.buildSuggestedFileName("Star: Forge!", (0 until 10).toSet(), 10),
        )
        assertEquals(
            "Star_Forge_Ch1-5.epub",
            ChapterRangeSelector.buildSuggestedFileName("Star Forge", setOf(0, 1, 2, 3, 4), 10),
        )
        assertEquals(
            "Star_Forge_Ch3.epub",
            ChapterRangeSelector.buildSuggestedFileName("Star Forge", setOf(2), 10),
        )
        assertEquals(
            "Star_Forge_3ch.epub",
            ChapterRangeSelector.buildSuggestedFileName("Star Forge", setOf(0, 3, 7), 10),
        )
    }
}
