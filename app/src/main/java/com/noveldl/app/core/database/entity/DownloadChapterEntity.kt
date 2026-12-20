package com.noveldl.app.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class DownloadChapterStatus {
    PENDING,
    DOWNLOADED,
    FAILED,
    ;

    companion object {
        fun fromStored(value: String?): DownloadChapterStatus =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: PENDING
    }
}

@Entity(
    tableName = "download_chapters",
    foreignKeys = [
        ForeignKey(
            entity = DownloadJobEntity::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(
            value = ["jobId", "orderIndex"],
            unique = true,
            name = "index_download_chapters_jobId_orderIndex",
        ),
        Index(
            value = ["jobId", "status"],
            name = "index_download_chapters_jobId_status",
        ),
    ],
)
data class DownloadChapterEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val jobId: Long,
    val orderIndex: Int,
    val sourceChapterIndex: Int,
    val chapterName: String,
    val chapterPath: String,
    val releaseTime: String? = null,
    val chapterNumber: Double? = null,
    val status: String = DownloadChapterStatus.PENDING.name,
    val cachedHtmlPath: String? = null,
    val attemptCount: Int = 0,
    val errorMessage: String? = null,
    val downloadedAt: Long? = null,
) {
    val parsedStatus: DownloadChapterStatus
        get() = DownloadChapterStatus.fromStored(status)
}
