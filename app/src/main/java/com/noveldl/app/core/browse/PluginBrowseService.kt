package com.noveldl.app.core.browse

import com.noveldl.app.core.common.AppError
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.logging.LogCorrelation
import com.noveldl.app.core.logging.withLogCorrelation
import com.noveldl.app.core.plugin.model.ChapterItem
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.NovelItem
import com.noveldl.app.core.plugin.model.PaginatedNovels
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.model.PopularNovelsOptions
import com.noveldl.app.core.plugin.model.SourceNovel
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.repository.toDomain
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

data class LoadedNovelDetail(
    val plugin: InstalledPlugin,
    val novel: SourceNovel,
    val resolvedUrl: String,
    val hasParsePage: Boolean,
)

sealed interface GlobalSearchPluginOutcome {
    data object Loading : GlobalSearchPluginOutcome

    data class Success(
        val novels: List<NovelItem>,
    ) : GlobalSearchPluginOutcome

    data class Error(
        val message: String,
        val isCloudflareChallenge: Boolean,
        val challengeUrl: String,
        val error: AppError? = null,
    ) : GlobalSearchPluginOutcome
}

data class GlobalSearchPluginUpdate(
    val plugin: InstalledPlugin,
    val outcome: GlobalSearchPluginOutcome,
)

/**
 * Coordinates runtime execution of installed LNReader plugins for browsing, global/per-source
 * search, novel detail parsing, and paginated chapter fetching.
 */
@Singleton
open class PluginBrowseService @Inject constructor(
    private val installedPluginDao: InstalledPluginDao,
    private val repositoryManager: PluginRepositoryManager,
    private val jsRuntime: LnReaderJsRuntime,
    private val logger: AppLogger,
) {
    open fun observeInstalledPlugins(): Flow<List<InstalledPlugin>> =
        installedPluginDao.observeAll().map { list -> list.map { it.toDomain() } }

    open suspend fun getInstalledPlugin(pluginId: String): InstalledPlugin? =
        installedPluginDao.getById(pluginId)?.toDomain()

    open suspend fun fetchPluginFilters(
        pluginId: String,
    ): Result<List<PluginFilterDefinition>> = runSuspendCatching("getFilters($pluginId)") {
        val plugin = installedPluginDao.getById(pluginId)
            ?: throw IllegalStateException("Plugin '$pluginId' is not installed.")
        val script = repositoryManager.readInstalledPluginScript(pluginId).getOrThrow()
        jsRuntime.getPluginFilters(pluginId = pluginId, scriptCode = script, signature = plugin.signature)
    }

    open suspend fun fetchPopularNovels(
        pluginId: String,
        pageNo: Int,
        showLatest: Boolean,
        filtersJson: String? = null,
    ): Result<PaginatedNovels> = fetchPopularNovelsInternal(
        pluginId = pluginId,
        pageNo = pageNo,
        showLatest = showLatest,
        filtersJson = filtersJson,
        onFiltersLoaded = null,
    )

    /**
     * Loads plugin filter definitions and fetches popular/latest novels inside a single
     * cached QuickJS session so initial screen startup does not spawn concurrent VMs. Invokes
     * [onFiltersLoaded] before the catalog network request so filters stay available even
     * if the catalog fetch fails.
     */
    open suspend fun fetchPopularNovelsWithFilters(
        pluginId: String,
        pageNo: Int,
        showLatest: Boolean,
        filtersJson: String? = null,
        onFiltersLoaded: (List<PluginFilterDefinition>) -> Unit,
    ): Result<PaginatedNovels> = fetchPopularNovelsInternal(
        pluginId = pluginId,
        pageNo = pageNo,
        showLatest = showLatest,
        filtersJson = filtersJson,
        onFiltersLoaded = onFiltersLoaded,
    )

    private suspend fun fetchPopularNovelsInternal(
        pluginId: String,
        pageNo: Int,
        showLatest: Boolean,
        filtersJson: String?,
        onFiltersLoaded: ((List<PluginFilterDefinition>) -> Unit)?,
    ): Result<PaginatedNovels> = runSuspendCatching("popularNovels($pluginId, p=$pageNo)") {
        val plugin = installedPluginDao.getById(pluginId)
            ?: throw IllegalStateException("Plugin '$pluginId' is not installed.")
        val script = repositoryManager.readInstalledPluginScript(pluginId).getOrThrow()
        jsRuntime.withCachedSession(pluginId, script, signature = plugin.signature) { session ->
            if (onFiltersLoaded != null) {
                runCatching { session.getFilters() }.getOrNull()?.let(onFiltersLoaded)
            }
            val raw = session.popularNovelsPage(
                pageNo = pageNo,
                options = PopularNovelsOptions(
                    showLatestNovels = showLatest,
                    filtersJson = filtersJson,
                ),
            )
            raw.copy(items = raw.items.map { normalizeNovelItem(it, plugin.site) })
        }
    }

    open suspend fun searchNovels(
        pluginId: String,
        query: String,
        pageNo: Int,
    ): Result<PaginatedNovels> = runSuspendCatching("searchNovels($pluginId, p=$pageNo)") {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return@runSuspendCatching PaginatedNovels(
                items = emptyList(),
                hasMorePages = false,
                pageNo = pageNo,
                hasExplicitPaginationSignal = true,
            )
        }
        val plugin = installedPluginDao.getById(pluginId)
            ?: throw IllegalStateException("Plugin '$pluginId' is not installed.")
        val script = repositoryManager.readInstalledPluginScript(pluginId).getOrThrow()
        jsRuntime.withCachedSession(pluginId, script, signature = plugin.signature) { session ->
            val raw = session.searchNovelsPage(
                searchTerm = trimmed,
                pageNo = pageNo,
            )
            raw.copy(items = raw.items.map { normalizeNovelItem(it, plugin.site) })
        }
    }

    /**
     * Searches across all [plugins] concurrently with bounded parallelism, streaming updates
     * as each source starts and completes.
     */
    open fun searchAcrossPlugins(
        plugins: List<InstalledPlugin>,
        query: String,
    ): Flow<GlobalSearchPluginUpdate> = channelFlow {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || plugins.isEmpty()) return@channelFlow

        val semaphore = Semaphore(MAX_CONCURRENT_SEARCHES)
        coroutineScope {
            plugins.map { plugin ->
                async {
                    send(GlobalSearchPluginUpdate(plugin, GlobalSearchPluginOutcome.Loading))
                    val outcome = semaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        try {
                            val novels = searchNovels(plugin.id, trimmed, pageNo = 1).getOrThrow().items
                            GlobalSearchPluginOutcome.Success(novels)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            val appError = AppError.fromThrowable(
                                error = e,
                                fallbackMessage = "Search failed",
                                fallbackChallengeUrl = plugin.site,
                            )
                            GlobalSearchPluginOutcome.Error(
                                message = appError.message,
                                isCloudflareChallenge = appError.isCloudflareChallenge,
                                challengeUrl = appError.challengeUrlOr(plugin.site),
                                error = appError,
                            )
                        }
                    }
                    send(GlobalSearchPluginUpdate(plugin, outcome))
                }
            }.awaitAll()
        }
    }

    open suspend fun fetchNovelDetails(
        pluginId: String,
        novelPath: String,
    ): Result<LoadedNovelDetail> = runSuspendCatching("parseNovel($pluginId)") {
        val plugin = installedPluginDao.getById(pluginId)
            ?: throw IllegalStateException("Plugin '$pluginId' is not installed.")
        val script = repositoryManager.readInstalledPluginScript(pluginId).getOrThrow()

        jsRuntime.withCachedSession(pluginId, script, signature = plugin.signature) { session ->
            val rawNovel = session.parseNovel(novelPath)
            val resolvedUrl = runCatching {
                session.resolveUrl(novelPath, isNovel = true)
            }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: NovelUrlMatcher.resolveHttpUrl(novelPath, plugin.site)
                ?: plugin.site

            val normalizedNovel = rawNovel.copy(
                path = rawNovel.path.ifBlank { novelPath },
                cover = NovelUrlMatcher.resolveHttpUrl(rawNovel.cover, plugin.site) ?: rawNovel.cover,
            )

            LoadedNovelDetail(
                plugin = plugin.toDomain(),
                novel = normalizedNovel,
                resolvedUrl = resolvedUrl,
                hasParsePage = session.metadata.hasParsePage,
            )
        }
    }

    /**
     * Fetches paginated chapters (`startPage..totalPages`) reusing the plugin's cached QuickJS
     * session, invoking [onPageLoaded] after each page so UI progress updates incrementally.
     */
    open suspend fun fetchChapterPages(
        pluginId: String,
        novelPath: String,
        startPage: Int,
        totalPages: Int,
        onPageLoaded: suspend (page: Int, chapters: List<ChapterItem>) -> Unit,
    ): Result<Unit> = runSuspendCatching("parsePage($pluginId)") {
        if (startPage > totalPages) return@runSuspendCatching
        val plugin = installedPluginDao.getById(pluginId)
            ?: throw IllegalStateException("Plugin '$pluginId' is not installed.")
        val script = repositoryManager.readInstalledPluginScript(pluginId).getOrThrow()
        jsRuntime.withCachedSession(pluginId, script, signature = plugin.signature) { session ->
            for (page in startPage..totalPages) {
                currentCoroutineContext().ensureActive()
                val sourcePage = session.parsePage(novelPath, page.toString())
                onPageLoaded(page, sourcePage.chapters)
            }
        }
    }

    private suspend fun <T> runSuspendCatching(
        operation: String,
        block: suspend () -> T,
    ): Result<T> = withLogCorrelation(LogCorrelation.current() ?: LogCorrelation.newId("browse")) {
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val runtimeErr = e as? PluginRuntimeException
            if (runtimeErr?.isCloudflareChallenge == true) {
                logger.w("Browse", "Cloudflare challenge [$operation]: ${runtimeErr.message}")
            } else {
                val jsStackSuffix = runtimeErr?.jsStack
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "\nJS stack:\n$it" }
                    .orEmpty()
                logger.e("Browse", "Plugin browse error [$operation]: ${e.message}$jsStackSuffix", e)
            }
            Result.failure(AppError.fromThrowable(e))
        }
    }

    private fun normalizeNovelItem(item: NovelItem, site: String): NovelItem =
        item.copy(
            name = item.name.trim(),
            cover = NovelUrlMatcher.resolveHttpUrl(item.cover, site) ?: item.cover,
        )

    companion object {
        private const val MAX_CONCURRENT_SEARCHES = 3
    }
}
