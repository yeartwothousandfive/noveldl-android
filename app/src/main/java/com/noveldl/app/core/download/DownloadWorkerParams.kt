package com.noveldl.app.core.download

import com.noveldl.app.core.database.NovelDlDatabase
import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.epub.EpubBuilder
import com.noveldl.app.core.epub.EpubExportManager
import com.noveldl.app.core.epub.EpubImageFetcher
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.plugin.repository.PluginRepositoryManager
import com.noveldl.app.core.plugin.runtime.LnReaderJsRuntime
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parameter object grouping injected dependencies for [NovelDownloadWorker]
 * and its collaborators ([ChapterDownloadLane], [EpubPackager], [DownloadProgressReporter]).
 */
@Singleton
data class DownloadWorkerParams @Inject constructor(
    val jobDao: DownloadJobDao,
    val chapterDao: DownloadChapterDao,
    val pluginRepositoryManager: PluginRepositoryManager,
    val jsRuntime: LnReaderJsRuntime,
    val database: NovelDlDatabase,
    val chapterCacheStorage: ChapterCacheStorage,
    val epubBuilder: EpubBuilder,
    val imageFetcher: EpubImageFetcher,
    val exportManager: EpubExportManager,
    val notificationHelper: DownloadNotificationHelper,
    val progressTracker: DownloadProgressTracker,
    val json: Json,
    val logger: AppLogger,
)
