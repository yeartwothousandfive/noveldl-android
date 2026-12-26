package com.noveldl.app.ui.novel

import com.noveldl.app.core.plugin.model.ChapterItem
import com.noveldl.app.core.plugin.model.SourceNovel
import com.noveldl.app.core.preferences.ThemeMode
import com.noveldl.app.core.preferences.UserSettings
import com.noveldl.app.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NovelDetailViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val sampleChapters = listOf(
        ChapterItem(name = "Chapter 1: Spark", path = "/ch/1", chapterNumber = 1.0),
        ChapterItem(name = "Chapter 2: Ember", path = "/ch/2", chapterNumber = 2.0),
        ChapterItem(name = "Chapter 3: Flame", path = "/ch/3", chapterNumber = 3.0),
    )

    @Test
    fun nonChapterSettingsChangesDoNotRecomputeVisibleChaptersOrSelectionDerivedState() =
        runTest(mainDispatcherRule.dispatcher) {
            val internal = MutableStateFlow(
                NovelDetailStateInternal(
                    pluginId = "demo",
                    novelPath = "/novel/star",
                    novel = SourceNovel(name = "Star Forge", path = "/novel/star", chapters = sampleChapters),
                    chapters = sampleChapters,
                    selectedIndices = setOf(0, 1, 2),
                    isLoading = false,
                ),
            )
            val settings = MutableStateFlow(UserSettings())
            val memoizer = ChapterDerivedStateMemoizer()

            val uiState = buildNovelDetailUiStateFlow(internal, settings, memoizer)
                .stateIn(backgroundScope, SharingStarted.Eagerly, NovelDetailUiState())
            backgroundScope.launch { uiState.collect() }
            advanceUntilIdle()

            assertEquals(1, memoizer.visibleChaptersComputeCount)
            assertEquals(1, memoizer.selectionDerivedComputeCount)
            assertEquals(3, uiState.value.visibleChapters.size)

            // Changing theme, dynamic color, request delay, or chaptersPerVolume must not re-filter chapters.
            settings.value = settings.value.copy(themeMode = ThemeMode.DARK)
            advanceUntilIdle()
            settings.value = settings.value.copy(dynamicColor = false, requestDelayMs = 1_500L)
            advanceUntilIdle()
            settings.value = settings.value.copy(chaptersPerVolume = 2)
            advanceUntilIdle()

            assertEquals(1, memoizer.visibleChaptersComputeCount)
            assertEquals(1, memoizer.selectionDerivedComputeCount)
            assertEquals(ThemeMode.DARK, uiState.value.settings.themeMode)
            assertEquals(2, uiState.value.estimatedVolumeCount)
        }

    @Test
    fun nonChapterInternalStateUpdatesDoNotRecomputeVisibleChapters() =
        runTest(mainDispatcherRule.dispatcher) {
            val internal = MutableStateFlow(
                NovelDetailStateInternal(
                    pluginId = "demo",
                    novelPath = "/novel/star",
                    novel = SourceNovel(name = "Star Forge", path = "/novel/star", chapters = sampleChapters),
                    chapters = sampleChapters,
                    selectedIndices = setOf(0, 1, 2),
                    isLoading = false,
                ),
            )
            val settings = MutableStateFlow(UserSettings())
            val memoizer = ChapterDerivedStateMemoizer()

            val uiState = buildNovelDetailUiStateFlow(internal, settings, memoizer)
                .stateIn(backgroundScope, SharingStarted.Eagerly, NovelDetailUiState())
            backgroundScope.launch { uiState.collect() }
            advanceUntilIdle()

            assertEquals(1, memoizer.visibleChaptersComputeCount)

            // Snackbar, range input, and selection updates reuse cached visibleChapters.
            internal.value = internal.value.copy(snackbarMessage = "Queued")
            advanceUntilIdle()
            internal.value = internal.value.copy(rangeStartInput = "1", rangeEndInput = "2")
            advanceUntilIdle()
            internal.value = internal.value.copy(selectedIndices = setOf(0, 1))
            advanceUntilIdle()

            assertEquals(1, memoizer.visibleChaptersComputeCount)
            assertEquals(2, memoizer.selectionDerivedComputeCount)
        }

    @Test
    fun filterAndSortChangesRecomputeVisibleChaptersAndTrimmedDuplicateSkipsRecompute() =
        runTest(mainDispatcherRule.dispatcher) {
            val internal = MutableStateFlow(
                NovelDetailStateInternal(
                    pluginId = "demo",
                    novelPath = "/novel/star",
                    novel = SourceNovel(name = "Star Forge", path = "/novel/star", chapters = sampleChapters),
                    chapters = sampleChapters,
                    selectedIndices = setOf(0, 1, 2),
                    isLoading = false,
                ),
            )
            val settings = MutableStateFlow(UserSettings())
            val memoizer = ChapterDerivedStateMemoizer()

            val uiState = buildNovelDetailUiStateFlow(internal, settings, memoizer)
                .stateIn(backgroundScope, SharingStarted.Eagerly, NovelDetailUiState())
            backgroundScope.launch { uiState.collect() }
            advanceUntilIdle()
            assertEquals(1, memoizer.visibleChaptersComputeCount)

            // Filter change recomputes.
            internal.value = internal.value.copy(chapterFilterQuery = "ember")
            advanceUntilIdle()
            assertEquals(2, memoizer.visibleChaptersComputeCount)
            assertEquals(listOf(1), uiState.value.visibleChapters.map { it.index })

            // Same trimmed filter must not recompute.
            internal.value = internal.value.copy(chapterFilterQuery = "  ember  ")
            advanceUntilIdle()
            assertEquals(2, memoizer.visibleChaptersComputeCount)

            // Clear filter and toggle descending sort.
            internal.value = internal.value.copy(chapterFilterQuery = "", sortAscending = false)
            advanceUntilIdle()
            assertEquals(3, memoizer.visibleChaptersComputeCount)
            assertEquals(listOf(2, 1, 0), uiState.value.visibleChapters.map { it.index })
        }
}
