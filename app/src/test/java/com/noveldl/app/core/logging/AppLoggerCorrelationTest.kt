package com.noveldl.app.core.logging

import com.noveldl.app.testing.TestContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class AppLoggerCorrelationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun formatLineIncludesCorrelationIdOnlyWhenPresentAndRoundTripsPersistedLines() {
        val t0 = Instant.parse("2026-12-27T00:00:00.000Z")
        val buffer = AppLogBuffer(maxEntries = 10)

        val plain = buffer.append(
            level = LogLevel.INFO,
            tag = "App",
            message = "plain message",
            timestamp = t0,
        )
        val correlated = buffer.append(
            level = LogLevel.DEBUG,
            tag = "HTTP",
            message = "GET reader.example.com/book -> 200 (12ms)",
            timestamp = t0.plusSeconds(1),
            correlationId = "browse-1a2b3c4d",
        )

        assertNull(plain.correlationId)
        assertEquals(
            "2026-12-27 00:00:00.000 [I] App: plain message",
            plain.formatLine(),
        )
        assertEquals("browse-1a2b3c4d", correlated.correlationId)
        assertEquals(
            "2026-12-27 00:00:01.000 [D] [corr=browse-1a2b3c4d] HTTP: GET reader.example.com/book -> 200 (12ms)",
            correlated.formatLine(),
        )

        val reloaded = AppLogBuffer(maxEntries = 10)
        reloaded.loadPersistedLines(listOf(plain.formatLine(), correlated.formatLine()))
        assertEquals(2, reloaded.entries.value.size)
        assertNull(reloaded.entries.value[0].correlationId)
        assertEquals("App", reloaded.entries.value[0].tag)
        assertEquals("plain message", reloaded.entries.value[0].message)
        assertEquals("browse-1a2b3c4d", reloaded.entries.value[1].correlationId)
        assertEquals("HTTP", reloaded.entries.value[1].tag)
        assertEquals("GET reader.example.com/book -> 200 (12ms)", reloaded.entries.value[1].message)
    }

    @Test
    fun withLogCorrelationPropagatesAcrossDispatchersAndRestoresState() = runBlocking {
        val logger = AppLogger(TestContext(tempFolder.newFolder("corr_logs")))
        assertNull(LogCorrelation.current())

        withLogCorrelation("job-7-deadbeef") {
            assertEquals("job-7-deadbeef", LogCorrelation.current())
            withContext(Dispatchers.IO) {
                assertEquals("job-7-deadbeef", LogCorrelation.current())
                logger.i("Download", "Chapter fetched")
            }
        }

        assertNull(LogCorrelation.current())
        val entry = logger.entries.value.last()
        assertEquals("job-7-deadbeef", entry.correlationId)
        assertTrue(entry.formatLine().contains("[corr=job-7-deadbeef] Download: Chapter fetched"))
    }
}
