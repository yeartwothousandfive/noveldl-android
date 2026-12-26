package com.noveldl.app.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.noveldl.app.core.database.entity.DownloadJobEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DownloadJobDao {

    @Query(
        """
        SELECT * FROM download_jobs
        ORDER BY
            CASE status
                WHEN 'RUNNING' THEN 0
                WHEN 'PACKAGING' THEN 1
                WHEN 'QUEUED' THEN 2
                WHEN 'PAUSED' THEN 3
                WHEN 'FAILED' THEN 4
                WHEN 'COMPLETED' THEN 5
                ELSE 6
            END ASC,
            createdAt DESC
        """,
    )
    fun observeAll(): Flow<List<DownloadJobEntity>>

    @Query("SELECT COUNT(*) FROM download_jobs WHERE status IN ('QUEUED', 'RUNNING', 'PACKAGING')")
    fun observeActiveCount(): Flow<Int>

    @Query("SELECT * FROM download_jobs")
    suspend fun getAll(): List<DownloadJobEntity>

    @Query("SELECT * FROM download_jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DownloadJobEntity?

    @Query("SELECT * FROM download_jobs WHERE status = 'QUEUED' ORDER BY createdAt ASC LIMIT 1")
    suspend fun getNextQueuedJob(): DownloadJobEntity?

    @Query("SELECT * FROM download_jobs WHERE status IN (:statuses)")
    suspend fun getByStatuses(statuses: List<String>): List<DownloadJobEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(job: DownloadJobEntity): Long

    @Query(
        """
        UPDATE download_jobs
        SET status = :status,
            errorMessage = :errorMessage,
            isCloudflareBlocked = :isCloudflareBlocked,
            challengeUrl = :challengeUrl,
            updatedAt = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun updateStatus(
        id: Long,
        status: String,
        errorMessage: String?,
        isCloudflareBlocked: Boolean,
        challengeUrl: String?,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE download_jobs
        SET completedChapters = :completedChapters,
            failedChapters = :failedChapters,
            currentChapterTitle = :currentChapterTitle,
            updatedAt = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun updateProgress(
        id: Long,
        completedChapters: Int,
        failedChapters: Int,
        currentChapterTitle: String?,
        updatedAt: Long,
    )

    @Query(
        """
        UPDATE download_jobs
        SET status = 'COMPLETED',
            outputFilesJson = :outputFilesJson,
            completedChapters = :completedChapters,
            failedChapters = :failedChapters,
            currentChapterTitle = NULL,
            errorMessage = :warningMessage,
            isCloudflareBlocked = 0,
            challengeUrl = NULL,
            updatedAt = :completedAt,
            completedAt = :completedAt
        WHERE id = :id
        """,
    )
    suspend fun markCompleted(
        id: Long,
        outputFilesJson: String,
        completedChapters: Int,
        failedChapters: Int,
        warningMessage: String?,
        completedAt: Long,
    )

    @Query(
        """
        UPDATE download_jobs
        SET status = 'QUEUED',
            currentChapterTitle = NULL,
            updatedAt = :updatedAt
        WHERE status IN ('RUNNING', 'PACKAGING')
        """,
    )
    suspend fun resetStaleRunningJobs(updatedAt: Long)

    @Query("UPDATE download_jobs SET workRequestId = :workRequestId, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateWorkRequestId(id: Long, workRequestId: String?, updatedAt: Long)

    @Query(
        """
        UPDATE download_jobs
        SET totalChapters = :totalChapters,
            parallelParts = :parallelParts,
            status = 'QUEUED',
            errorMessage = NULL,
            isCloudflareBlocked = 0,
            challengeUrl = NULL,
            currentChapterTitle = NULL,
            updatedAt = :updatedAt
        WHERE id = :id
        """,
    )
    suspend fun prepareForIncrementalUpdate(
        id: Long,
        totalChapters: Int,
        parallelParts: Int,
        updatedAt: Long,
    )

    @Query("DELETE FROM download_jobs WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM download_jobs WHERE status IN ('COMPLETED', 'CANCELLED')")
    suspend fun deleteCompletedAndCancelled()
}
