package com.noveldl.app.core.download

import androidx.work.ForegroundInfo
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.entity.DownloadJobEntity
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Handles throttled Room progress persistence and best-effort WorkManager
 * foreground notification updates for an active download job.
 */
internal class DownloadProgressReporter(
    private val jobDao: DownloadJobDao,
    private val notificationHelper: DownloadNotificationHelper,
    private val setForegroundAction: suspend (ForegroundInfo) -> Unit,
    private val emitIntervalMs: Long = DEFAULT_EMIT_INTERVAL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val progressMutex = Mutex()
    private val lastProgressEmitMs = AtomicLong(0L)

    suspend fun setForeground(
        novelTitle: String,
        statusText: String,
        completed: Int,
        total: Int,
        indeterminate: Boolean,
    ) {
        runCatching {
            setForegroundAction(
                notificationHelper.createForegroundInfo(
                    novelTitle = novelTitle,
                    statusText = statusText,
                    completed = completed,
                    total = total,
                    indeterminate = indeterminate,
                ),
            )
        }
    }

    suspend fun emitCrawlProgressThrottled(
        job: DownloadJobEntity,
        completed: Int,
        failed: Int,
        chapterTitle: String,
        partCount: Int,
        force: Boolean = false,
    ) {
        val now = clockMs()
        if (!force && now - lastProgressEmitMs.get() < emitIntervalMs) return
        progressMutex.withLock {
            val refreshedNow = clockMs()
            if (!force && refreshedNow - lastProgressEmitMs.get() < emitIntervalMs) {
                return
            }
            lastProgressEmitMs.set(refreshedNow)
            jobDao.updateProgress(
                id = job.id,
                completedChapters = completed,
                failedChapters = failed,
                currentChapterTitle = chapterTitle,
                updatedAt = refreshedNow,
            )
            val partSuffix = if (partCount > 1) " ($partCount parts)" else ""
            setForeground(
                novelTitle = job.novelTitle,
                statusText = "Ch. $completed/${job.totalChapters}$partSuffix · $chapterTitle",
                completed = completed,
                total = job.totalChapters,
                indeterminate = false,
            )
        }
    }

    suspend fun updateProgressImmediate(
        jobId: Long,
        completed: Int,
        failed: Int,
        currentChapterTitle: String?,
    ) {
        jobDao.updateProgress(
            id = jobId,
            completedChapters = completed,
            failedChapters = failed,
            currentChapterTitle = currentChapterTitle,
            updatedAt = clockMs(),
        )
    }

    companion object {
        const val DEFAULT_EMIT_INTERVAL_MS = 350L
    }
}
