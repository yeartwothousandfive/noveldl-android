package com.noveldl.app.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.noveldl.app.core.database.entity.DownloadChapterEntity

@Dao
interface DownloadChapterDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(chapters: List<DownloadChapterEntity>)

    @Query("SELECT * FROM download_chapters WHERE jobId = :jobId ORDER BY orderIndex ASC")
    suspend fun getByJobId(jobId: Long): List<DownloadChapterEntity>

    @Query(
        """
        SELECT * FROM download_chapters
        WHERE jobId = :jobId AND status != 'DOWNLOADED'
        ORDER BY orderIndex ASC
        """,
    )
    suspend fun getPendingByJobId(jobId: Long): List<DownloadChapterEntity>

    @Query(
        """
        SELECT * FROM download_chapters
        WHERE jobId = :jobId AND status = 'DOWNLOADED'
        ORDER BY orderIndex ASC
        """,
    )
    suspend fun getDownloadedByJobId(jobId: Long): List<DownloadChapterEntity>

    @Query(
        """
        UPDATE download_chapters
        SET status = 'DOWNLOADED',
            cachedHtmlPath = :cachedHtmlPath,
            errorMessage = NULL,
            downloadedAt = :downloadedAt
        WHERE id = :id
        """,
    )
    suspend fun markDownloaded(
        id: Long,
        cachedHtmlPath: String,
        downloadedAt: Long,
    )

    @Query(
        """
        UPDATE download_chapters
        SET status = 'FAILED',
            attemptCount = :attemptCount,
            errorMessage = :errorMessage
        WHERE id = :id
        """,
    )
    suspend fun markFailed(
        id: Long,
        attemptCount: Int,
        errorMessage: String?,
    )

    @Query(
        """
        UPDATE download_chapters
        SET status = 'PENDING',
            errorMessage = NULL
        WHERE jobId = :jobId AND status = 'FAILED'
        """,
    )
    suspend fun resetFailedToPending(jobId: Long)

    @Query(
        """
        UPDATE download_chapters
        SET status = 'PENDING',
            cachedHtmlPath = NULL,
            errorMessage = NULL
        WHERE id = :id
        """,
    )
    suspend fun resetChapterToPending(id: Long)

    @Query("SELECT COUNT(*) FROM download_chapters WHERE jobId = :jobId AND status = :status")
    suspend fun countByStatus(jobId: Long, status: String): Int

    @Query("SELECT COALESCE(MAX(orderIndex), -1) FROM download_chapters WHERE jobId = :jobId")
    suspend fun getMaxOrderIndex(jobId: Long): Int
}
