package com.noveldl.app.ui.novel

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.browse.ChapterRangeSelector
import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.browse.PluginBrowseService
import com.noveldl.app.core.common.AppError
import com.noveldl.app.core.download.DownloadQueueManager
import com.noveldl.app.core.download.EnqueueChapterSelection
import com.noveldl.app.core.download.EnqueueDownloadRequest
import com.noveldl.app.core.plugin.model.ChapterItem
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.SourceNovel
import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class IndexedChapter(
    val index: Int,
    val chapter: ChapterItem,
)

data class NovelDetailUiState(
    val pluginId: String = "",
    val novelPath: String = "",
    val plugin: InstalledPlugin? = null,
    val title: String = "",
    val coverUrl: String? = null,
    val resolvedUrl: String = "",
    val novel: SourceNovel? = null,
    val chapters: List<ChapterItem> = emptyList(),
    val visibleChapters: List<IndexedChapter> = emptyList(),
    val selectedIndices: Set<Int> = emptySet(),
    val selectionSummary: String = "No chapters selected",
    val rangeStartInput: String = "",
    val rangeEndInput: String = "",
    val rangeError: String? = null,
    val chapterFilterQuery: String = "",
    val sortAscending: Boolean = true,
    val isLoading: Boolean = true,
    val isLoadingChapterPages: Boolean = false,
    val loadedChapterPages: Int = 0,
    val totalChapterPages: Int = 0,
    val chapterPagesError: String? = null,
    val isChapterPagesCloudflare: Boolean = false,
    val chapterPagesChallengeUrl: String? = null,
    val errorMessage: String? = null,
    val isCloudflareError: Boolean = false,
    val challengeUrl: String? = null,
    val webViewUrl: String? = null,
    val settings: UserSettings = UserSettings(),
    val estimatedVolumeCount: Int = 0,
    val suggestedFileName: String = "",
    val selectedParallelParts: Int = UserSettings.DEFAULT_PARALLEL_CONNECTIONS,
    val isEnqueueing: Boolean = false,
    val snackbarMessage: String? = null,
    val snackbarShowQueueAction: Boolean = false,
)

internal data class NovelDetailStateInternal(
    val pluginId: String = "",
    val novelPath: String = "",
    val plugin: InstalledPlugin? = null,
    val initialName: String = "",
    val initialCover: String? = null,
    val resolvedUrl: String = "",
    val novel: SourceNovel? = null,
    val chapters: List<ChapterItem> = emptyList(),
    val selectedIndices: Set<Int> = emptySet(),
    val userEditedSelection: Boolean = false,
    val rangeStartInput: String = "",
    val rangeEndInput: String = "",
    val rangeError: String? = null,
    val chapterFilterQuery: String = "",
    val sortAscending: Boolean = true,
    val isLoading: Boolean = true,
    val isLoadingChapterPages: Boolean = false,
    val loadedChapterPages: Int = 0,
    val totalChapterPages: Int = 0,
    val nextPageToLoad: Int = 1,
    val chapterPagesError: String? = null,
    val isChapterPagesCloudflare: Boolean = false,
    val chapterPagesChallengeUrl: String? = null,
    val errorMessage: String? = null,
    val isCloudflareError: Boolean = false,
    val challengeUrl: String? = null,
    val webViewUrl: String? = null,
    val webViewRetryTarget: WebViewRetryTarget = WebViewRetryTarget.NONE,
    val parallelPartsOverride: Int? = null,
    val isEnqueueing: Boolean = false,
    val snackbarMessage: String? = null,
    val snackbarShowQueueAction: Boolean = false,
)

internal enum class WebViewRetryTarget {
    NONE,
    NOVEL_DETAILS,
    CHAPTER_PAGES,
}

private data class DerivedNovelDetailState(
    val state: NovelDetailStateInternal,
    val effectiveTitle: String,
    val effectiveCover: String?,
    val visibleChapters: List<IndexedChapter>,
    val selectionSummary: String,
    val suggestedFileName: String,
)

/**
 * Memoizes expensive chapter filtering/sorting and selection summary/filename derivations
 * keyed on their exact inputs so non-chapter state updates and unrelated settings changes
 * avoid re-scanning thousands of chapters.
 */
internal class ChapterDerivedStateMemoizer {
    private var cachedChapters: List<ChapterItem>? = null
    private var cachedFilter: String? = null
    private var cachedSortAscending: Boolean? = null
    private var cachedVisibleChapters: List<IndexedChapter> = emptyList()

    private var cachedTitle: String? = null
    private var cachedSelectedIndices: Set<Int>? = null
    private var cachedChapterCount: Int = -1
    private var cachedSelectionSummary: String = "No chapters selected"
    private var cachedSuggestedFileName: String = ""

    var visibleChaptersComputeCount: Int = 0
        private set

    var selectionDerivedComputeCount: Int = 0
        private set

    @Synchronized
    fun visibleChapters(
        chapters: List<ChapterItem>,
        rawFilterQuery: String,
        sortAscending: Boolean,
    ): List<IndexedChapter> {
        val trimmedFilter = rawFilterQuery.trim()
        val sameChapters = cachedChapters === chapters || cachedChapters == chapters
        if (sameChapters && cachedFilter == trimmedFilter && cachedSortAscending == sortAscending) {
            return cachedVisibleChapters
        }
        visibleChaptersComputeCount++
        val indexed = chapters.mapIndexed { idx, ch -> IndexedChapter(idx, ch) }
        val filtered = if (trimmedFilter.isEmpty()) {
            indexed
        } else {
            indexed.filter { item ->
                item.chapter.name.contains(trimmedFilter, ignoreCase = true) ||
                    (item.index + 1).toString() == trimmedFilter
            }
        }
        val visible = if (sortAscending) filtered else filtered.asReversed()
        cachedChapters = chapters
        cachedFilter = trimmedFilter
        cachedSortAscending = sortAscending
        cachedVisibleChapters = visible
        return visible
    }

    @Synchronized
    fun selectionDerived(
        effectiveTitle: String,
        selectedIndices: Set<Int>,
        chapterCount: Int,
    ): Pair<String, String> {
        val sameSelection = cachedSelectedIndices === selectedIndices ||
            cachedSelectedIndices == selectedIndices
        if (cachedTitle == effectiveTitle && sameSelection && cachedChapterCount == chapterCount) {
            return cachedSelectionSummary to cachedSuggestedFileName
        }
        selectionDerivedComputeCount++
        val summary = ChapterRangeSelector.formatSelectionSummary(selectedIndices, chapterCount)
        val fileName = ChapterRangeSelector.buildSuggestedFileName(
            novelTitle = effectiveTitle,
            selectedIndices = selectedIndices,
            totalCount = chapterCount,
        )
        cachedTitle = effectiveTitle
        cachedSelectedIndices = selectedIndices
        cachedChapterCount = chapterCount
        cachedSelectionSummary = summary
        cachedSuggestedFileName = fileName
        return summary to fileName
    }
}

internal fun buildNovelDetailUiStateFlow(
    internalState: Flow<NovelDetailStateInternal>,
    settingsFlow: Flow<UserSettings>,
    memoizer: ChapterDerivedStateMemoizer = ChapterDerivedStateMemoizer(),
): Flow<NovelDetailUiState> {
    val derivedInternal: Flow<DerivedNovelDetailState> = internalState.map { state ->
        val effectiveTitle = state.novel?.name?.takeIf { it.isNotBlank() }
            ?: state.initialName.ifBlank { "Novel Preview" }
        val effectiveCover = state.novel?.cover?.takeIf { it.isNotBlank() } ?: state.initialCover
        val visible = memoizer.visibleChapters(
            chapters = state.chapters,
            rawFilterQuery = state.chapterFilterQuery,
            sortAscending = state.sortAscending,
        )
        val (selectionSummary, suggestedFileName) = memoizer.selectionDerived(
            effectiveTitle = effectiveTitle,
            selectedIndices = state.selectedIndices,
            chapterCount = state.chapters.size,
        )
        DerivedNovelDetailState(
            state = state,
            effectiveTitle = effectiveTitle,
            effectiveCover = effectiveCover,
            visibleChapters = visible,
            selectionSummary = selectionSummary,
            suggestedFileName = suggestedFileName,
        )
    }

    return combine(derivedInternal, settingsFlow) { derived, settings ->
        val state = derived.state
        NovelDetailUiState(
            pluginId = state.pluginId,
            novelPath = state.novelPath,
            plugin = state.plugin,
            title = derived.effectiveTitle,
            coverUrl = derived.effectiveCover,
            resolvedUrl = state.resolvedUrl,
            novel = state.novel,
            chapters = state.chapters,
            visibleChapters = derived.visibleChapters,
            selectedIndices = state.selectedIndices,
            selectionSummary = derived.selectionSummary,
            rangeStartInput = state.rangeStartInput,
            rangeEndInput = state.rangeEndInput,
            rangeError = state.rangeError,
            chapterFilterQuery = state.chapterFilterQuery,
            sortAscending = state.sortAscending,
            isLoading = state.isLoading,
            isLoadingChapterPages = state.isLoadingChapterPages,
            loadedChapterPages = state.loadedChapterPages,
            totalChapterPages = state.totalChapterPages,
            chapterPagesError = state.chapterPagesError,
            isChapterPagesCloudflare = state.isChapterPagesCloudflare,
            chapterPagesChallengeUrl = state.chapterPagesChallengeUrl,
            errorMessage = state.errorMessage,
            isCloudflareError = state.isCloudflareError,
            challengeUrl = state.challengeUrl,
            webViewUrl = state.webViewUrl,
            settings = settings,
            estimatedVolumeCount = ChapterRangeSelector.estimateVolumeCount(
                selectedCount = state.selectedIndices.size,
                chaptersPerVolume = settings.chaptersPerVolume,
            ),
            suggestedFileName = derived.suggestedFileName,
            selectedParallelParts = state.parallelPartsOverride ?: settings.parallelConnections,
            isEnqueueing = state.isEnqueueing,
            snackbarMessage = state.snackbarMessage,
            snackbarShowQueueAction = state.snackbarShowQueueAction,
        )
    }
}

@HiltViewModel
class NovelDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val browseService: PluginBrowseService,
    private val downloadQueueManager: DownloadQueueManager,
    appPreferences: AppPreferences,
) : ViewModel() {

    private val pluginId: String = savedStateHandle.get<String>("pluginId").orEmpty()
    private val novelPath: String = savedStateHandle.get<String>("path").orEmpty()
    private val initialName: String = savedStateHandle.get<String>("name").orEmpty()
    private val initialCover: String? = savedStateHandle.get<String>("cover")?.takeIf { it.isNotBlank() }

    private val internal = MutableStateFlow(
        NovelDetailStateInternal(
            pluginId = pluginId,
            novelPath = novelPath,
            initialName = initialName,
            initialCover = initialCover,
        ),
    )

    private var loadJob: Job? = null
    private var pagesJob: Job? = null
    private val derivedStateMemoizer = ChapterDerivedStateMemoizer()

    val uiState: StateFlow<NovelDetailUiState> = buildNovelDetailUiStateFlow(
        internalState = internal,
        settingsFlow = appPreferences.settings,
        memoizer = derivedStateMemoizer,
    ).stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = NovelDetailUiState(
            pluginId = pluginId,
            novelPath = novelPath,
            title = initialName.ifBlank { "Novel Preview" },
            coverUrl = initialCover,
        ),
    )

    init {
        loadNovel()
    }

    fun loadNovel() {
        loadJob?.cancel()
        pagesJob?.cancel()
        loadJob = viewModelScope.launch {
            val plugin = browseService.getInstalledPlugin(pluginId)
            val fallbackUrl = plugin?.site?.let {
                NovelUrlMatcher.resolveHttpUrl(novelPath, it) ?: it
            }.orEmpty()

            internal.update {
                it.copy(
                    plugin = plugin,
                    resolvedUrl = it.resolvedUrl.ifBlank { fallbackUrl },
                    isLoading = true,
                    isLoadingChapterPages = false,
                    errorMessage = null,
                    isCloudflareError = false,
                    challengeUrl = null,
                    chapterPagesError = null,
                    isChapterPagesCloudflare = false,
                )
            }

            if (plugin == null) {
                internal.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Plugin '$pluginId' is no longer installed.",
                    )
                }
                return@launch
            }

            val result = browseService.fetchNovelDetails(pluginId, novelPath)
            result.onSuccess { loaded ->
                val initialChapters = deduplicateChapters(emptyList(), loaded.novel.chapters)
                val totalPages = loaded.novel.totalPages ?: 0
                val needsMorePages = loaded.hasParsePage && (
                    (totalPages > 1) ||
                        (initialChapters.isEmpty() && totalPages >= 1)
                    )
                val startPage = if (initialChapters.isEmpty()) 1 else 2
                val initialSelected = ChapterRangeSelector.selectAll(initialChapters.size)

                internal.update {
                    it.copy(
                        plugin = loaded.plugin,
                        novel = loaded.novel,
                        resolvedUrl = loaded.resolvedUrl,
                        chapters = initialChapters,
                        selectedIndices = initialSelected,
                        userEditedSelection = false,
                        rangeStartInput = if (initialChapters.isNotEmpty()) "1" else "",
                        rangeEndInput = if (initialChapters.isNotEmpty()) initialChapters.size.toString() else "",
                        rangeError = null,
                        isLoading = false,
                        loadedChapterPages = if (initialChapters.isNotEmpty() && totalPages > 1) 1 else 0,
                        totalChapterPages = if (needsMorePages) totalPages else 0,
                        nextPageToLoad = startPage,
                        errorMessage = null,
                        isCloudflareError = false,
                    )
                }

                if (needsMorePages && startPage <= totalPages) {
                    loadRemainingChapterPages(startPage, totalPages)
                }
            }.onFailure { err ->
                val appError = AppError.fromThrowable(
                    error = err,
                    fallbackMessage = "Failed to load novel details.",
                    fallbackChallengeUrl = fallbackUrl,
                )
                val isCf = appError.isCloudflareChallenge
                internal.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = appError.message,
                        isCloudflareError = isCf,
                        challengeUrl = if (isCf) appError.challengeUrlOr(fallbackUrl) else null,
                    )
                }
            }
        }
    }

    fun retryRemainingChapterPages() {
        val state = internal.value
        if (state.totalChapterPages <= 0 || state.nextPageToLoad > state.totalChapterPages) return
        loadRemainingChapterPages(state.nextPageToLoad, state.totalChapterPages)
    }

    fun cancelChapterPageLoading() {
        pagesJob?.cancel()
        internal.update { it.copy(isLoadingChapterPages = false) }
    }

    private fun loadRemainingChapterPages(startPage: Int, totalPages: Int) {
        pagesJob?.cancel()
        pagesJob = viewModelScope.launch {
            internal.update {
                it.copy(
                    isLoadingChapterPages = true,
                    chapterPagesError = null,
                    isChapterPagesCloudflare = false,
                    chapterPagesChallengeUrl = null,
                )
            }

            val result = browseService.fetchChapterPages(
                pluginId = pluginId,
                novelPath = novelPath,
                startPage = startPage,
                totalPages = totalPages,
            ) { page, pageChapters ->
                internal.update { current ->
                    val merged = deduplicateChapters(current.chapters, pageChapters)
                    val updatedSelection = if (current.userEditedSelection) {
                        current.selectedIndices
                    } else {
                        ChapterRangeSelector.selectAll(merged.size)
                    }
                    current.copy(
                        chapters = merged,
                        selectedIndices = updatedSelection,
                        rangeStartInput = if (!current.userEditedSelection && merged.isNotEmpty()) "1" else current.rangeStartInput,
                        rangeEndInput = if (!current.userEditedSelection && merged.isNotEmpty()) merged.size.toString() else current.rangeEndInput,
                        loadedChapterPages = page,
                        nextPageToLoad = page + 1,
                    )
                }
            }

            result.onSuccess {
                internal.update { it.copy(isLoadingChapterPages = false) }
            }.onFailure { err ->
                val appError = AppError.fromThrowable(
                    error = err,
                    fallbackMessage = "Failed while loading chapter pages.",
                    fallbackChallengeUrl = internal.value.resolvedUrl,
                )
                val isCf = appError.isCloudflareChallenge
                internal.update {
                    it.copy(
                        isLoadingChapterPages = false,
                        chapterPagesError = appError.message,
                        isChapterPagesCloudflare = isCf,
                        chapterPagesChallengeUrl = if (isCf) appError.challengeUrlOr(internal.value.resolvedUrl) else null,
                    )
                }
            }
        }
    }

    fun toggleChapter(index: Int) {
        internal.update { state ->
            if (index !in state.chapters.indices) return@update state
            val updated = if (index in state.selectedIndices) {
                state.selectedIndices - index
            } else {
                state.selectedIndices + index
            }
            state.copy(
                selectedIndices = updated,
                userEditedSelection = true,
                rangeError = null,
            )
        }
    }

    fun selectAllChapters() {
        internal.update { state ->
            val total = state.chapters.size
            state.copy(
                selectedIndices = ChapterRangeSelector.selectAll(total),
                userEditedSelection = true,
                rangeStartInput = if (total > 0) "1" else "",
                rangeEndInput = if (total > 0) total.toString() else "",
                rangeError = null,
            )
        }
    }

    fun clearSelection() {
        internal.update {
            it.copy(
                selectedIndices = emptySet(),
                userEditedSelection = true,
                rangeError = null,
            )
        }
    }

    fun selectFirst(count: Int) {
        internal.update { state ->
            val total = state.chapters.size
            val end = count.coerceAtMost(total)
            state.copy(
                selectedIndices = ChapterRangeSelector.selectFirst(total, count),
                userEditedSelection = true,
                rangeStartInput = if (total > 0) "1" else "",
                rangeEndInput = if (total > 0) end.toString() else "",
                rangeError = null,
            )
        }
    }

    fun selectLast(count: Int) {
        internal.update { state ->
            val total = state.chapters.size
            val start = (total - count + 1).coerceAtLeast(1)
            state.copy(
                selectedIndices = ChapterRangeSelector.selectLast(total, count),
                userEditedSelection = true,
                rangeStartInput = if (total > 0) start.toString() else "",
                rangeEndInput = if (total > 0) total.toString() else "",
                rangeError = null,
            )
        }
    }

    fun onRangeStartChange(value: String) {
        val digitsOnly = value.filter { it.isDigit() }
        internal.update { it.copy(rangeStartInput = digitsOnly, rangeError = null) }
    }

    fun onRangeEndChange(value: String) {
        val digitsOnly = value.filter { it.isDigit() }
        internal.update { it.copy(rangeEndInput = digitsOnly, rangeError = null) }
    }

    fun applyNumericRange() {
        val state = internal.value
        val total = state.chapters.size
        if (total <= 0) return

        val start = state.rangeStartInput.toIntOrNull()
        val end = state.rangeEndInput.toIntOrNull()
        if (start == null || end == null) {
            internal.update { it.copy(rangeError = "Enter both start and end chapter numbers.") }
            return
        }
        if (start !in 1..total || end !in 1..total) {
            internal.update { it.copy(rangeError = "Chapter numbers must be between 1 and $total.") }
            return
        }
        val low = minOf(start, end)
        val high = maxOf(start, end)
        internal.update {
            it.copy(
                selectedIndices = ChapterRangeSelector.selectRange(total, low, high),
                userEditedSelection = true,
                rangeStartInput = low.toString(),
                rangeEndInput = high.toString(),
                rangeError = null,
            )
        }
    }

    fun applyRangeExpression(expression: String): String? {
        val total = internal.value.chapters.size
        val result = ChapterRangeSelector.parseRangeExpression(expression, total)
        return result.fold(
            onSuccess = { selected ->
                val sorted = selected.sorted()
                internal.update {
                    it.copy(
                        selectedIndices = selected,
                        userEditedSelection = true,
                        rangeStartInput = sorted.firstOrNull()?.plus(1)?.toString().orEmpty(),
                        rangeEndInput = sorted.lastOrNull()?.plus(1)?.toString().orEmpty(),
                        rangeError = null,
                    )
                }
                null
            },
            onFailure = { err -> err.message ?: "Invalid chapter range." },
        )
    }

    fun onChapterFilterChange(query: String) {
        internal.update { it.copy(chapterFilterQuery = query) }
    }

    fun toggleSortOrder() {
        internal.update { it.copy(sortAscending = !it.sortAscending) }
    }

    fun openWebViewForNovel() {
        val candidate = internal.value.challengeUrl
            ?: internal.value.resolvedUrl.takeIf { it.isNotBlank() }
            ?: internal.value.plugin?.site
            ?: return
        openWebViewInternal(candidate, WebViewRetryTarget.NOVEL_DETAILS)
    }

    fun openWebViewForChapterPages() {
        val candidate = internal.value.chapterPagesChallengeUrl
            ?: internal.value.resolvedUrl.takeIf { it.isNotBlank() }
            ?: internal.value.plugin?.site
            ?: return
        openWebViewInternal(candidate, WebViewRetryTarget.CHAPTER_PAGES)
    }

    private fun openWebViewInternal(rawUrl: String, target: WebViewRetryTarget) {
        val safeUrl = NovelUrlMatcher.normalizeInputUrl(rawUrl)?.toString()
        if (safeUrl == null) {
            internal.update { it.copy(snackbarMessage = "No valid URL available for WebView.") }
            return
        }
        internal.update {
            it.copy(
                webViewUrl = safeUrl,
                webViewRetryTarget = target,
            )
        }
    }

    fun dismissWebView() {
        internal.update { it.copy(webViewUrl = null, webViewRetryTarget = WebViewRetryTarget.NONE) }
    }

    fun onWebViewCookiesApplied() {
        val target = internal.value.webViewRetryTarget
        internal.update {
            it.copy(
                webViewUrl = null,
                webViewRetryTarget = WebViewRetryTarget.NONE,
                snackbarMessage = "Cookies synced from WebView.",
            )
        }
        when (target) {
            WebViewRetryTarget.NOVEL_DETAILS -> {
                if (internal.value.errorMessage != null || internal.value.novel == null) {
                    loadNovel()
                }
            }
            WebViewRetryTarget.CHAPTER_PAGES -> retryRemainingChapterPages()
            WebViewRetryTarget.NONE -> Unit
        }
    }

    fun setDownloadParallelParts(parts: Int) {
        val clamped = UserSettings.clampParallelConnections(parts)
        internal.update { it.copy(parallelPartsOverride = clamped) }
    }

    fun confirmDownloadSelection() {
        val state = uiState.value
        if (state.selectedIndices.isEmpty() || state.isEnqueueing) return
        val plugin = state.plugin ?: run {
            internal.update {
                it.copy(
                    snackbarMessage = "Plugin is no longer installed.",
                    snackbarShowQueueAction = false,
                )
            }
            return
        }

        val sortedIndices = state.selectedIndices
            .filter { it in state.chapters.indices }
            .sorted()
        if (sortedIndices.isEmpty()) return

        val selectedChapters = sortedIndices.map { idx ->
            EnqueueChapterSelection(
                sourceChapterIndex = idx + 1,
                chapter = state.chapters[idx],
            )
        }
        val novel = state.novel
        val request = EnqueueDownloadRequest(
            pluginId = plugin.id,
            pluginName = plugin.name,
            pluginSite = plugin.site,
            pluginLanguage = plugin.lang,
            novelPath = state.novelPath,
            novelUrl = state.resolvedUrl.ifBlank { plugin.site },
            novelTitle = state.title,
            novelAuthor = novel?.author,
            novelArtist = novel?.artist,
            novelSummary = novel?.summary,
            novelGenres = novel?.genres,
            novelStatus = novel?.status,
            novelCoverUrl = state.coverUrl,
            chapters = selectedChapters,
            includeImages = state.settings.includeChapterImages,
            chaptersPerVolume = state.settings.chaptersPerVolume,
            requestDelayMs = state.settings.requestDelayMs,
            parallelParts = state.selectedParallelParts,
        )

        viewModelScope.launch {
            internal.update { it.copy(isEnqueueing = true) }
            val result = downloadQueueManager.enqueueDownload(request)
            result.onSuccess {
                internal.update {
                    it.copy(
                        isEnqueueing = false,
                        snackbarMessage = "Queued ${selectedChapters.size} chapter(s) for EPUB 3 export.",
                        snackbarShowQueueAction = true,
                    )
                }
            }.onFailure { err ->
                internal.update {
                    it.copy(
                        isEnqueueing = false,
                        snackbarMessage = "Failed to queue download: ${err.message ?: "Unknown error"}",
                        snackbarShowQueueAction = false,
                    )
                }
            }
        }
    }

    fun clearSnackbar() {
        internal.update { it.copy(snackbarMessage = null, snackbarShowQueueAction = false) }
    }

    private fun deduplicateChapters(
        existing: List<ChapterItem>,
        incoming: List<ChapterItem>,
    ): List<ChapterItem> {
        if (incoming.isEmpty()) return existing
        val seen = existing.mapTo(HashSet()) { chapterKey(it) }
        val result = ArrayList<ChapterItem>(existing.size + incoming.size)
        result.addAll(existing)
        for (chapter in incoming) {
            if (seen.add(chapterKey(chapter))) {
                result.add(chapter)
            }
        }
        return result
    }

    private fun chapterKey(chapter: ChapterItem): String =
        chapter.path.trim().ifEmpty { "${chapter.name.trim()}#${chapter.chapterNumber}" }
}
