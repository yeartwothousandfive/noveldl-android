package com.noveldl.app.core.download

import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.DownloadJobStatus
import com.noveldl.app.core.database.entity.ExportedEpubRecord
import com.noveldl.app.core.preferences.UserSettings

/**
 * Domain/UI read models for download queue jobs and exported EPUB outputs,
 * decoupling the UI layer from Room database entities.
 */
enum class DownloadStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    PACKAGING,
    COMPLETED,
    FAILED,
    CANCELLED,
    ;

    val isActive: Boolean
        get() = this == QUEUED || this == RUNNING || this == PACKAGING

    val isTerminal: Boolean
        get() = this == COMPLETED || this == CANCELLED
}

data class ExportedEpub(
    val fileName: String,
    val localPath: String,
    val mediaStoreUri: String? = null,
    val chapterRangeLabel: String = "",
    val chapterCount: Int = 0,
    val sizeBytes: Long = 0L,
    val volumeIndex: Int = 1,
    val totalVolumes: Int = 1,
)

data class DownloadJob(
    val id: Long,
    val pluginId: String,
    val pluginName: String,
    val pluginSite: String,
    val novelPath: String,
    val novelUrl: String,
    val novelTitle: String,
    val novelAuthor: String? = null,
    val novelArtist: String? = null,
    val novelSummary: String? = null,
    val novelGenres: String? = null,
    val novelStatus: String? = null,
    val novelCoverUrl: String? = null,
    val novelLanguage: String = "en",
    val status: DownloadStatus,
    val totalChapters: Int,
    val completedChapters: Int = 0,
    val failedChapters: Int = 0,
    val currentChapterTitle: String? = null,
    val includeImages: Boolean = true,
    val chaptersPerVolume: Int = 0,
    val requestDelayMs: Long = 600L,
    val parallelParts: Int = UserSettings.DEFAULT_PARALLEL_CONNECTIONS,
    val exportedFiles: List<ExportedEpub> = emptyList(),
    val errorMessage: String? = null,
    val isCloudflareBlocked: Boolean = false,
    val challengeUrl: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val completedAt: Long? = null,
)

internal fun DownloadJobStatus.toDomain(): DownloadStatus = when (this) {
    DownloadJobStatus.QUEUED -> DownloadStatus.QUEUED
    DownloadJobStatus.RUNNING -> DownloadStatus.RUNNING
    DownloadJobStatus.PAUSED -> DownloadStatus.PAUSED
    DownloadJobStatus.PACKAGING -> DownloadStatus.PACKAGING
    DownloadJobStatus.COMPLETED -> DownloadStatus.COMPLETED
    DownloadJobStatus.FAILED -> DownloadStatus.FAILED
    DownloadJobStatus.CANCELLED -> DownloadStatus.CANCELLED
}

internal fun ExportedEpubRecord.toDomain(): ExportedEpub = ExportedEpub(
    fileName = fileName,
    localPath = localPath,
    mediaStoreUri = mediaStoreUri,
    chapterRangeLabel = chapterRangeLabel,
    chapterCount = chapterCount,
    sizeBytes = sizeBytes,
    volumeIndex = volumeIndex,
    totalVolumes = totalVolumes,
)

internal fun ExportedEpub.toRecord(): ExportedEpubRecord = ExportedEpubRecord(
    fileName = fileName,
    localPath = localPath,
    mediaStoreUri = mediaStoreUri,
    chapterRangeLabel = chapterRangeLabel,
    chapterCount = chapterCount,
    sizeBytes = sizeBytes,
    volumeIndex = volumeIndex,
    totalVolumes = totalVolumes,
)

internal fun DownloadJobEntity.toDomain(exportedFiles: List<ExportedEpub>): DownloadJob = DownloadJob(
    id = id,
    pluginId = pluginId,
    pluginName = pluginName,
    pluginSite = pluginSite,
    novelPath = novelPath,
    novelUrl = novelUrl,
    novelTitle = novelTitle,
    novelAuthor = novelAuthor,
    novelArtist = novelArtist,
    novelSummary = novelSummary,
    novelGenres = novelGenres,
    novelStatus = novelStatus,
    novelCoverUrl = novelCoverUrl,
    novelLanguage = novelLanguage,
    status = parsedStatus.toDomain(),
    totalChapters = totalChapters,
    completedChapters = completedChapters,
    failedChapters = failedChapters,
    currentChapterTitle = currentChapterTitle,
    includeImages = includeImages,
    chaptersPerVolume = chaptersPerVolume,
    requestDelayMs = requestDelayMs,
    parallelParts = parallelParts,
    exportedFiles = exportedFiles,
    errorMessage = errorMessage,
    isCloudflareBlocked = isCloudflareBlocked,
    challengeUrl = challengeUrl,
    createdAt = createdAt,
    updatedAt = updatedAt,
    completedAt = completedAt,
)
