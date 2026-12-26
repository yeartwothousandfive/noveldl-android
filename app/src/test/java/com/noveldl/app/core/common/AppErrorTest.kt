package com.noveldl.app.core.common

import com.noveldl.app.core.plugin.model.PluginRuntimeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class AppErrorTest {

    @Test
    fun mapsCloudflarePluginRuntimeExceptionToCloudflareError() {
        val runtimeError = PluginRuntimeException(
            message = "Cloudflare challenge encountered",
            code = "CLOUDFLARE_CHALLENGE",
            httpStatus = 403,
            url = "https://example.test/novel/1",
        )

        val mapped = AppError.fromThrowable(runtimeError, fallbackChallengeUrl = "https://example.test")

        assertTrue(mapped is AppError.Cloudflare)
        assertTrue(mapped.isCloudflareChallenge)
        assertEquals("Cloudflare challenge encountered", mapped.message)
        assertEquals("https://example.test/novel/1", mapped.challengeUrlOr("https://fallback.test"))
    }

    @Test
    fun mapsHttpStatusPluginRuntimeExceptionToNetworkError() {
        val runtimeError = PluginRuntimeException(
            message = "HTTP 500",
            httpStatus = 500,
        )

        val mapped = AppError.fromThrowable(runtimeError)

        assertTrue(mapped is AppError.Network)
        assertFalse(mapped.isCloudflareChallenge)
        assertEquals(500, (mapped as AppError.Network).httpStatus)
    }

    @Test
    fun mapsHttp503PluginRuntimeExceptionToCloudflareError() {
        val runtimeError = PluginRuntimeException(
            message = "HTTP 503",
            httpStatus = 503,
            url = "https://example.test/chapter/1",
        )

        val mapped = AppError.fromThrowable(runtimeError)

        assertTrue(mapped is AppError.Cloudflare)
        assertTrue(mapped.isCloudflareChallenge)
        assertEquals("https://example.test/chapter/1", mapped.challengeUrlOr(""))
    }

    @Test
    fun mapsNonHttpPluginRuntimeExceptionToPluginError() {
        val runtimeError = PluginRuntimeException(
            message = "Parse failed",
            code = "PARSE_ERROR",
        )

        val mapped = AppError.fromThrowable(runtimeError)

        assertTrue(mapped is AppError.Plugin)
        assertEquals("PARSE_ERROR", (mapped as AppError.Plugin).code)
    }

    @Test
    fun mapsIoExceptionToNetworkErrorAndPreservesExistingAppError() {
        val ioMapped = AppError.fromThrowable(IOException("timeout"))
        assertTrue(ioMapped is AppError.Network)
        assertEquals("timeout", ioMapped.message)

        val existing = AppError.Cloudflare(
            challengeUrl = "https://example.test/cf",
            message = "Challenge required",
        )
        assertSame(existing, AppError.fromThrowable(existing))
    }
}
