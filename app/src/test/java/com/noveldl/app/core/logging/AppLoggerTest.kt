package com.noveldl.app.core.logging

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AppLoggerTest {

    @Test
    fun redactorMasksBearerTokensCookiesClearanceAndSecretQueryParams() {
        val raw = """Authorization: Bearer supersecret12345 {"token":"abc_xyz","access_token":"tok_999","password":"pw"} Cookie: cf_clearance=secret_cf_val; session=sid
https://cdn.example.com/ch.html?token=tok123&X-Amz-Signature=deadbeef&page=2
cf_clearance=another_secret_token; path=/"""
        val redacted = LogRedactor.redact(raw)

        assertFalse(redacted.contains("supersecret12345"))
        assertFalse(redacted.contains("abc_xyz"))
        assertFalse(redacted.contains("tok_999"))
        assertFalse(redacted.contains("secret_cf_val"))
        assertFalse(redacted.contains("tok123"))
        assertFalse(redacted.contains("deadbeef"))
        assertFalse(redacted.contains("another_secret_token"))
        assertTrue(redacted.contains("Bearer [REDACTED]"))
        assertTrue(redacted.contains("\"token\":\"[REDACTED]\""))
        assertTrue(redacted.contains("\"access_token\":\"[REDACTED]\""))
        assertTrue(redacted.contains("Cookie: [REDACTED]"))
        assertTrue(redacted.contains("cf_clearance=[REDACTED]"))
        assertTrue(redacted.contains("X-Amz-Signature=[REDACTED]"))
        assertTrue(redacted.contains("page=2"))
    }

    @Test
    fun formatHostOnlyStripsPathsAndQueryStrings() {
        assertEquals(
            "https://novels.example.com",
            LogRedactor.formatHostOnly("https://novels.example.com/book/1?token=abc"),
        )
        assertEquals("(none)", LogRedactor.formatHostOnly(""))
        assertEquals("(none)", LogRedactor.formatHostOnly(null))
    }

    @Test
    fun bufferCapsEntriesFormatsReportAndRestoresPersistedLines() {
        val buffer = AppLogBuffer(maxEntries = 3)
        val t0 = Instant.parse("2026-12-20T00:00:00.000Z")

        buffer.append(LogLevel.INFO, "App", "first", timestamp = t0)
        buffer.append(LogLevel.WARN, "HTTP", "second Bearer secret_tok", timestamp = t0.plusSeconds(1))
        buffer.append(
            LogLevel.ERROR,
            "Download",
            "third",
            throwable = IllegalStateException("boom"),
            timestamp = t0.plusSeconds(2),
        )
        buffer.append(LogLevel.DEBUG, "EPUB", "fourth", timestamp = t0.plusSeconds(3))

        val entries = buffer.entries.value
        assertEquals(3, entries.size)
        assertEquals("second Bearer [REDACTED]", entries[0].message)
        assertEquals(LogLevel.ERROR, entries[1].level)
        assertTrue(entries[1].message.contains("IllegalStateException: boom"))
        assertEquals("fourth", entries[2].message)

        val formatted = AppLogBuffer.formatEntries(entries, header = "=== Header ===")
        assertTrue(formatted.startsWith("=== Header ===\n\n"))
        assertTrue(formatted.contains("[W] HTTP: second Bearer [REDACTED]"))
        assertTrue(formatted.contains("[D] EPUB: fourth"))

        val reloaded = AppLogBuffer(maxEntries = 10)
        reloaded.loadPersistedLines(entries.flatMap { it.formatLine().lines() })
        assertEquals(3, reloaded.entries.value.size)
        assertEquals(LogLevel.ERROR, reloaded.entries.value[1].level)
        assertTrue(reloaded.entries.value[1].message.contains("IllegalStateException: boom"))

        reloaded.clear()
        assertTrue(reloaded.entries.value.isEmpty())
    }

    @Test
    fun capturesFullMultiCauseStackTracesWithoutEarlyTruncation() {
        val buffer = AppLogBuffer(maxEntries = 10)
        val rootCause = IllegalArgumentException("root failure detail")
        val wrapped = IllegalStateException("outer failure", rootCause)

        val entry = buffer.append(LogLevel.ERROR, "EPUB", "Packaging failed", throwable = wrapped)
        val lines = entry.message.lines()
        assertTrue("Expected full stack trace (>14 lines), got ${lines.size}", lines.size > 14)
        assertTrue(entry.message.contains("Caused by: java.lang.IllegalArgumentException: root failure detail"))
        assertFalse(entry.message.contains("more lines)"))
        assertFalse("Should not elide frames with '... N more'", entry.message.contains("... ") && entry.message.contains(" more"))
    }

    @Test
    fun defaultMaxEntriesIsFiniteCap() {
        assertEquals(2000, AppLogBuffer.DEFAULT_MAX_ENTRIES)
        assertTrue(AppLogBuffer.DEFAULT_MAX_ENTRIES < AppLogBuffer.UNLIMITED_ENTRIES)
    }

    @Test
    fun cappedBufferDropsOldestEntriesOnceLimitIsReached() {
        val buffer = AppLogBuffer(maxEntries = 2000)
        val t0 = Instant.parse("2026-12-20T00:00:00.000Z")
        val total = 2500
        for (i in 1..total) {
            buffer.append(LogLevel.DEBUG, "HTTP", "entry #$i", timestamp = t0.plusMillis(i.toLong()))
        }

        val entries = buffer.entries.value
        assertEquals(2000, entries.size)
        assertEquals("entry #501", entries.first().message)
        assertEquals("entry #2500", entries.last().message)
    }

    @Test
    fun defaultBufferRecordsFullLogsWithoutCappingAtOneThousandEntries() {
        val buffer = AppLogBuffer()
        val t0 = Instant.parse("2026-12-20T00:00:00.000Z")

        val total = 1500
        for (i in 1..total) {
            buffer.append(LogLevel.DEBUG, "HTTP", "entry #$i", timestamp = t0.plusMillis(i.toLong()))
        }

        val entries = buffer.entries.value
        assertEquals(total, entries.size)
        assertEquals("entry #1", entries.first().message)
        assertEquals("entry #$total", entries.last().message)
    }

    @Test
    fun loadPersistedLinesPreservesEarlyStartupEntriesWithoutOverwriting() {
        val buffer = AppLogBuffer(maxEntries = 5)
        val t0 = Instant.parse("2026-12-20T00:00:00.000Z")
        buffer.append(LogLevel.INFO, "App", "startup entry", timestamp = t0)
        buffer.loadPersistedLines(
            listOf(
                "2026-12-19 23:59:58.000 [I] Download: previous run 1",
                "2026-12-19 23:59:59.000 [W] HTTP: previous run 2",
            ),
        )
        val entries = buffer.entries.value
        assertEquals(3, entries.size)
        assertEquals("previous run 1", entries[0].message)
        assertEquals("previous run 2", entries[1].message)
        assertEquals("startup entry", entries[2].message)
    }
}
