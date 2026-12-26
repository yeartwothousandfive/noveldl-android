package com.noveldl.app.core.download

import com.noveldl.app.core.browse.NovelUrlMatcher
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.epub.EpubChapterInput
import com.noveldl.app.core.epub.EpubMetadata
import com.noveldl.app.core.epub.EpubVolumePlanner
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/**
 * Builds EPUB 3 volume(s) from cached chapters, publishes exports to MediaStore/Downloads,
 * cleans up superseded local exports, and marks the Room job completed.
 */
internal class EpubPackager(
    private val params: DownloadWorkerParams,
) {
    suspend fun packageAndExport(
        job: DownloadJobEntity,
        downloadedChapters: List<DownloadChapterEntity>,
        failedCount: Int,
        isStopped: () -> Boolean,
        reporter: DownloadProgressReporter,
        onRequeue: suspend (Long) -> Unit,
        onFail: suspend (DownloadJobEntity, String) -> Unit,
    ) {
        val jobId = job.id
        params.jobDao.updateStatus(
            id = jobId,
            status = DownloadJobStatus.PACKAGING.name,
            errorMessage = null,
            isCloudflareBlocked = false,
            challengeUrl = null,
            updatedAt = System.currentTimeMillis(),
        )
        reporter.updateProgressImmediate(
            jobId = jobId,
            completed = downloadedChapters.size,
            failed = failedCount,
            currentChapterTitle = "Building EPUB 3...",
        )
        reporter.setForeground(
            novelTitle = job.novelTitle,
            statusText = "Building EPUB 3...",
            completed = 0,
            total = 0,
            indeterminate = true,
        )

        val chapterByOrderIndex = downloadedChapters.associateBy { it.orderIndex }
        val epubInputs = downloadedChapters.map { ch ->
            EpubChapterInput(
                orderIndex = ch.orderIndex,
                sourceChapterIndex = ch.sourceChapterIndex,
                title = ch.chapterName,
                chapterUrl = NovelUrlMatcher.resolveHttpUrl(ch.chapterPath, job.pluginSite)
                    ?: job.novelUrl,
                releaseTime = ch.releaseTime,
            )
        }

        val volumePlans = EpubVolumePlanner.planVolumes(
            novelTitle = job.novelTitle,
            chapters = epubInputs,
            chaptersPerVolume = job.chaptersPerVolume,
            totalNovelChapters = job.totalChapters,
        )
        if (volumePlans.isEmpty()) {
            onFail(job, "No valid chapters available for EPUB packaging.")
            return
        }

        val coverAsset = job.novelCoverUrl?.takeIf { it.isNotBlank() }?.let { coverUrl ->
            params.imageFetcher.fetchImage(
                jobId = jobId,
                imageUrl = coverUrl,
                refererUrl = job.novelUrl,
            )
        }

        val genres = job.novelGenres
            ?.split(',', ';')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()

        val exportedRecords = ArrayList<ExportedEpubRecord>(volumePlans.size)

        try {
            val nowMs = System.currentTimeMillis()
            for (plan in volumePlans) {
                if (isStopped()) {
                    onRequeue(jobId)
                    return
                }
                val latest = params.jobDao.getById(jobId) ?: return
                if (latest.parsedStatus == DownloadJobStatus.CANCELLED) {
                    return
                }

                val statusLabel = if (plan.totalVolumes > 1) {
                    "Packaging Vol. ${plan.volumeIndex}/${plan.totalVolumes}..."
                } else {
                    "Packaging EPUB 3..."
                }
                reporter.updateProgressImmediate(
                    jobId = jobId,
                    completed = downloadedChapters.size,
                    failed = failedCount,
                    currentChapterTitle = statusLabel,
                )
                reporter.setForeground(
                    novelTitle = job.novelTitle,
                    statusText = statusLabel,
                    completed = plan.volumeIndex - 1,
                    total = plan.totalVolumes,
                    indeterminate = plan.totalVolumes == 1,
                )

                val targetFile = params.exportManager.createExportTargetFile(plan.fileName)
                val metadata = EpubMetadata(
                    identifier = "noveldl:${job.pluginId}:${job.novelPath}:vol${plan.volumeIndex}",
                    title = plan.volumeTitle,
                    seriesTitle = job.novelTitle,
                    volumeIndex = plan.volumeIndex,
                    totalVolumes = plan.totalVolumes,
                    author = job.novelAuthor,
                    artist = job.novelArtist,
                    summary = job.novelSummary,
                    genres = genres,
                    status = job.novelStatus,
                    language = job.novelLanguage,
                    sourceName = job.pluginName,
                    sourceUrl = job.novelUrl,
                    chapterRangeLabel = plan.chapterRangeLabel,
                    modifiedAtEpochMs = nowMs,
                )

                val buildResult = params.epubBuilder.build(
                    outputFile = targetFile,
                    metadata = metadata,
                    chapters = plan.chapters,
                    coverImage = coverAsset,
                    includeInlineImages = job.includeImages,
                    chapterHtmlProvider = { chapterInput ->
                        val entity = chapterByOrderIndex[chapterInput.orderIndex]
                        val relPath = entity?.cachedHtmlPath
                        if (!relPath.isNullOrBlank() && params.chapterCacheStorage.hasChapter(relPath)) {
                            params.chapterCacheStorage.readChapter(relPath)
                        } else {
                            ""
                        }
                    },
                    imageFetcher = { imageUrl, refererUrl ->
                        params.imageFetcher.fetchImage(
                            jobId = jobId,
                            imageUrl = imageUrl,
                            refererUrl = refererUrl,
                        )
                    },
                )

                val mediaStoreUri = params.exportManager.publishToPublicDownloads(
                    localFile = targetFile,
                    displayName = plan.fileName,
                )

                exportedRecords.add(
                    ExportedEpubRecord(
                        fileName = plan.fileName,
                        localPath = targetFile.absolutePath,
                        mediaStoreUri = mediaStoreUri,
                        chapterRangeLabel = plan.chapterRangeLabel,
                        chapterCount = buildResult.chapterCount,
                        sizeBytes = buildResult.sizeBytes,
                        volumeIndex = plan.volumeIndex,
                        totalVolumes = plan.totalVolumes,
                    ),
                )
            }

            val warning = if (failedCount > 0) {
                "Completed with $failedCount skipped chapter(s). Tap Retry Skipped to fetch missing chapters and rebuild."
            } else {
                null
            }

            val previousExports = runCatching {
                params.json.decodeFromString<List<ExportedEpubRecord>>(job.outputFilesJson)
            }.getOrDefault(emptyList())

            params.jobDao.markCompleted(
                id = jobId,
                outputFilesJson = params.json.encodeToString(exportedRecords),
                completedChapters = downloadedChapters.size,
                failedChapters = failedCount,
                warningMessage = warning,
                completedAt = System.currentTimeMillis(),
            )
            params.logger.i(
                "EPUB",
                "Completed job #$jobId '${job.novelTitle}': ${exportedRecords.size} volume(s), " +
                    "${downloadedChapters.size} chapters, $failedCount skipped",
            )
            val newPaths = exportedRecords.mapTo(HashSet()) { it.localPath }
            previousExports
                .filter { it.localPath !in newPaths }
                .forEach { params.exportManager.deleteLocalExport(it) }
            params.notificationHelper.notifyCompleted(
                jobId = jobId,
                novelTitle = job.novelTitle,
                volumeCount = exportedRecords.size,
                chapterCount = downloadedChapters.size,
                skippedCount = failedCount,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            params.logger.e("EPUB", "Job #$jobId packaging failed: ${t.message}", t)
            exportedRecords.forEach { params.exportManager.deleteLocalExport(it) }
            onFail(
                job,
                "EPUB packaging failed: ${t.message ?: "Unexpected error"}",
            )
        }
    }
}
