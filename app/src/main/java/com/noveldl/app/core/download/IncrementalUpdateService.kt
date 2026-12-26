package com.noveldl.app.core.download

import com.noveldl.app.core.browse.PluginBrowseService
import com.noveldl.app.core.common.AppError
import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.model.ChapterItem
import com.noveldl.app.core.plugin.model.SourceNovel
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

data class IncrementalUpdateCheckResult(
    val job: DownloadJob,
    val totalRemoteChapters: Int,
    val newChapters: List<EnqueueChapterSelection>,
    val updatedNovel: SourceNovel,
    val resolvedUrl: String,
)

/**
 * Checks a completed download job against its installed source plugin to detect
 * newly published chapters since the last download.
 */
@Singleton
class IncrementalUpdateService @Inject constructor(
    private val browseService: PluginBrowseService,
    private val chapterDao: DownloadChapterDao,
    private val logger: AppLogger,
) {

    suspend fun checkForNewChapters(job: DownloadJob): Result<IncrementalUpdateCheckResult> =
        try {
            logger.i("Updates", "Checking updates for job #${job.id} '${job.novelTitle}' (${job.pluginId})")
            val loaded = browseService.fetchNovelDetails(job.pluginId, job.novelPath).getOrThrow()
            var remoteChapters = deduplicateChapters(emptyList(), loaded.novel.chapters)

            val totalPages = loaded.novel.totalPages ?: 0
            val needsMorePages = loaded.hasParsePage && (
                totalPages > 1 || (remoteChapters.isEmpty() && totalPages >= 1)
            )
            if (needsMorePages) {
                val startPage = if (remoteChapters.isEmpty()) 1 else 2
                if (startPage <= totalPages) {
                    browseService.fetchChapterPages(
                        pluginId = job.pluginId,
                        novelPath = job.novelPath,
                        startPage = startPage,
                        totalPages = totalPages,
                    ) { _, pageChapters ->
                        remoteChapters = deduplicateChapters(remoteChapters, pageChapters)
                    }.getOrThrow()
                }
            }

            val existing = chapterDao.getByJobId(job.id)
            val existingKeys = existing.mapTo(HashSet()) { existingChapterKey(it.chapterPath, it.chapterName, it.chapterNumber) }

            val newChapters = remoteChapters.mapIndexedNotNull { idx, chapter ->
                val key = chapterKey(chapter)
                if (key in existingKeys) {
                    null
                } else {
                    EnqueueChapterSelection(
                        sourceChapterIndex = idx + 1,
                        chapter = chapter,
                    )
                }
            }

            logger.i(
                "Updates",
                "Job #${job.id} '${job.novelTitle}': ${newChapters.size} new chapter(s) found (${remoteChapters.size} total remote)",
            )
            Result.success(
                IncrementalUpdateCheckResult(
                    job = job,
                    totalRemoteChapters = remoteChapters.size,
                    newChapters = newChapters,
                    updatedNovel = loaded.novel,
                    resolvedUrl = loaded.resolvedUrl,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.e("Updates", "Failed checking updates for job #${job.id}: ${t.message}", t)
            Result.failure(
                AppError.fromThrowable(
                    error = t,
                    fallbackMessage = "Update check failed",
                    fallbackChallengeUrl = job.novelUrl.ifBlank { job.pluginSite },
                ),
            )
        }

    companion object {
        internal fun deduplicateChapters(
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

        internal fun chapterKey(chapter: ChapterItem): String =
            existingChapterKey(chapter.path, chapter.name, chapter.chapterNumber)

        internal fun existingChapterKey(
            path: String,
            name: String,
            chapterNumber: Double?,
        ): String = path.trim().ifEmpty { "${name.trim()}#$chapterNumber" }
    }
}
