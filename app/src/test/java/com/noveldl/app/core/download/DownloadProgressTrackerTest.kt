package com.noveldl.app.core.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadProgressTrackerTest {

    @Test
    fun tracksPerPartProgressCooldownSpeedAndCleanup() {
        val tracker = DownloadProgressTracker()
        val parts = DownloadPartPlanner.planParts((1..6).toList(), requestedParts = 3) { it }

        tracker.startJob(jobId = 7L, parts = parts)
        val initial = tracker.progressByJob.value[7L]
        assertEquals(3, initial?.parallelParts)
        assertEquals(0, initial?.parts?.get(0)?.completed)
        assertEquals(2, initial?.parts?.get(0)?.total)

        tracker.recordChapterFinished(jobId = 7L, partIndex = 0, succeeded = true, nowMs = 10_000L)
        tracker.recordChapterFinished(jobId = 7L, partIndex = 0, succeeded = true, nowMs = 11_000L)
        tracker.recordChapterFinished(jobId = 7L, partIndex = 1, succeeded = false, nowMs = 11_500L)

        val mid = tracker.progressByJob.value[7L]!!
        assertEquals(PartLaneState.COMPLETED, mid.parts[0].state)
        assertEquals(1.0f, mid.parts[0].fraction, 0.001f)
        assertEquals(PartLaneState.ERROR, mid.parts[1].state)
        assertTrue(mid.chaptersPerSecond > 0.0)

        tracker.setCooldown(jobId = 7L, active = true)
        val cooling = tracker.progressByJob.value[7L]!!
        assertTrue(cooling.cooldownActive)
        assertEquals(PartLaneState.COMPLETED, cooling.parts[0].state)
        assertEquals(PartLaneState.COOLDOWN, cooling.parts[2].state)

        tracker.setCooldown(jobId = 7L, active = false)
        assertFalse(tracker.progressByJob.value[7L]!!.cooldownActive)

        tracker.clearJob(jobId = 7L)
        assertNull(tracker.progressByJob.value[7L])
    }
}
