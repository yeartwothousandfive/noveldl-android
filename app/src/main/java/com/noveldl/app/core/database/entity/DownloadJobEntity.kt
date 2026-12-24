package com.noveldl.app.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.noveldl.app.core.preferences.UserSettings
import kotlinx.serialization.Serializable

enum class DownloadJobStatus {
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

    companion object {
        fun fromStored(value: String?): DownloadJobStatus {
            val result = entries.firstOrNull { it.name.equals(value, ignoreCase = true) }
            return when {
                result != null -> result
                value != null -> {
                    android.util.Log.w("NovelDL-DB", "Unknown DownloadJobStatus: $value")
                    throw IllegalStateException("Unknown DownloadJobStatus: $value")
                }
                else -> FAILED
            }
        }
    }
}

@Serializable
data class ExportedEpubRecord(
    val fileName: String,
    val localPath: String,
    val mediaStoreUri: String? = null,
    val chapterRangeLabel: String = "",
    val chapterCount: Int = 0,
    val sizeBytes: Long = 0L,
    val volumeIndex: Int = 1,
    val totalVolumes: Int = 1,
)

@Entity(tableName = "download_jobs")
data class DownloadJobEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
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
    val status: String,
    val totalChapters: Int,
    val completedChapters: Int = 0,
    val failedChapters: Int = 0,
    val currentChapterTitle: String? = null,
    val includeImages: Boolean = true,
    val chaptersPerVolume: Int = 0,
    val requestDelayMs: Long = 600L,
    @ColumnInfo(defaultValue = "3")
    val parallelParts: Int = UserSettings.DEFAULT_PARALLEL_CONNECTIONS,
    val outputFilesJson: String = "[]",
    val errorMessage: String? = null,
    val isCloudflareBlocked: Boolean = false,
    val challengeUrl: String? = null,
    val workRequestId: String? = null,
    val createdAt: Long,
    val updatedAt: Long,
    val completedAt: Long? = null,
) {
    val parsedStatus: DownloadJobStatus
        get() = DownloadJobStatus.fromStored(status)
}
