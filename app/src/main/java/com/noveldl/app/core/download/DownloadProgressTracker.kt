package com.noveldl.app.core.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

enum class PartLaneState {
    ACTIVE,
    COOLDOWN,
    COMPLETED,
    ERROR,
}

data class PartLaneProgress(
    val partIndex: Int,
    val startChapter: Int,
    val endChapter: Int,
    val completed: Int,
    val total: Int,
    val state: PartLaneState = PartLaneState.ACTIVE,
) {
    val fraction: Float
        get() = if (total > 0) (completed.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 1f
}

data class JobLiveProgress(
    val jobId: Long,
    val parallelParts: Int,
    val parts: List<PartLaneProgress>,
    val chaptersPerSecond: Double = 0.0,
    val cooldownActive: Boolean = false,
)

/**
 * In-memory live progress bus exposing per-part segment progress and rolling download speed
 * for active multi-part download jobs without spamming SQLite on every tick.
 */
@Singleton
class DownloadProgressTracker @Inject constructor() {

    private val lock = Any()
    private val completionTimestamps = HashMap<Long, ArrayDeque<Long>>()
    private val _progressByJob = MutableStateFlow<Map<Long, JobLiveProgress>>(emptyMap())
    val progressByJob: StateFlow<Map<Long, JobLiveProgress>> = _progressByJob.asStateFlow()

    fun <T> startJob(jobId: Long, parts: List<PlannedPart<T>>) {
        val initialLanes = parts.map { part ->
            PartLaneProgress(
                partIndex = part.partIndex,
                startChapter = part.startChapterNumber,
                endChapter = part.endChapterNumber,
                completed = 0,
                total = part.items.size,
                state = PartLaneState.ACTIVE,
            )
        }
        synchronized(lock) {
            completionTimestamps[jobId] = ArrayDeque()
            _progressByJob.update { current ->
                current + (
                    jobId to JobLiveProgress(
                        jobId = jobId,
                        parallelParts = parts.size,
                        parts = initialLanes,
                        chaptersPerSecond = 0.0,
                        cooldownActive = false,
                    )
                )
            }
        }
    }

    fun recordChapterFinished(
        jobId: Long,
        partIndex: Int,
        succeeded: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(lock) {
            val current = _progressByJob.value[jobId] ?: return
            val speed = if (succeeded) {
                recordSpeedSample(jobId, nowMs)
            } else {
                computeSpeed(jobId, nowMs)
            }
            val updatedParts = current.parts.map { lane ->
                if (lane.partIndex != partIndex) {
                    lane
                } else {
                    val nextCompleted = (lane.completed + 1).coerceAtMost(lane.total)
                    val nextState = when {
                        nextCompleted >= lane.total -> PartLaneState.COMPLETED
                        !succeeded -> PartLaneState.ERROR
                        current.cooldownActive -> PartLaneState.COOLDOWN
                        else -> PartLaneState.ACTIVE
                    }
                    lane.copy(
                        completed = nextCompleted,
                        state = nextState,
                    )
                }
            }
            _progressByJob.update { map ->
                map + (
                    jobId to current.copy(
                        parts = updatedParts,
                        chaptersPerSecond = speed,
                    )
                )
            }
        }
    }

    fun setCooldown(jobId: Long, active: Boolean) {
        synchronized(lock) {
            val current = _progressByJob.value[jobId] ?: return
            if (current.cooldownActive == active) return
            val updatedParts = current.parts.map { lane ->
                if (lane.state == PartLaneState.COMPLETED) {
                    lane
                } else {
                    lane.copy(
                        state = if (active) PartLaneState.COOLDOWN else PartLaneState.ACTIVE,
                    )
                }
            }
            _progressByJob.update { map ->
                map + (
                    jobId to current.copy(
                        parts = updatedParts,
                        cooldownActive = active,
                    )
                )
            }
        }
    }

    fun clearJob(jobId: Long) {
        synchronized(lock) {
            completionTimestamps.remove(jobId)
            _progressByJob.update { map -> map - jobId }
        }
    }

    private fun recordSpeedSample(jobId: Long, nowMs: Long): Double {
        val timestamps = completionTimestamps.getOrPut(jobId) { ArrayDeque() }
        timestamps.addLast(nowMs)
        return computeSpeed(jobId, nowMs)
    }

    private fun computeSpeed(jobId: Long, nowMs: Long): Double {
        val timestamps = completionTimestamps[jobId] ?: return 0.0
        val cutoff = nowMs - SPEED_WINDOW_MS
        while (timestamps.isNotEmpty() && timestamps.first() < cutoff) {
            timestamps.removeFirst()
        }
        if (timestamps.size < 2) {
            return timestamps.size.toDouble() / (SPEED_WINDOW_MS / 1000.0)
        }
        val spanMs = (nowMs - timestamps.first()).coerceAtLeast(1_000L)
        return timestamps.size.toDouble() / (spanMs / 1000.0)
    }

    companion object {
        private const val SPEED_WINDOW_MS = 15_000L
    }
}
