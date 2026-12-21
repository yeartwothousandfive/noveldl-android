package com.noveldl.app.core.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class AppPreferencesValidationTest {

    @Test
    fun themeMode_parsesCaseInsensitivelyAndFallsBackToSystem() {
        assertEquals(ThemeMode.DARK, ThemeMode.fromStored("dark"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStored("LIGHT"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStored("unknown"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStored(null))
    }

    @Test
    fun requestDelay_clampsToSafeBounds() {
        assertEquals(0L, UserSettings.clampRequestDelayMs(-500L))
        assertEquals(600L, UserSettings.clampRequestDelayMs(600L))
        assertEquals(
            UserSettings.MAX_REQUEST_DELAY_MS,
            UserSettings.clampRequestDelayMs(999_999L),
        )
    }

    @Test
    fun chaptersPerVolume_clampsToSafeBounds() {
        assertEquals(0, UserSettings.clampChaptersPerVolume(-10))
        assertEquals(250, UserSettings.clampChaptersPerVolume(250))
        assertEquals(
            UserSettings.MAX_CHAPTERS_PER_VOLUME,
            UserSettings.clampChaptersPerVolume(99_999),
        )
    }

    @Test
    fun parallelConnections_clampsToSafeBounds() {
        assertEquals(UserSettings.MIN_PARALLEL_CONNECTIONS, UserSettings.clampParallelConnections(0))
        assertEquals(UserSettings.MIN_PARALLEL_CONNECTIONS, UserSettings.clampParallelConnections(-4))
        assertEquals(3, UserSettings.clampParallelConnections(3))
        assertEquals(UserSettings.MAX_PARALLEL_CONNECTIONS, UserSettings.clampParallelConnections(32))
    }

    @Test
    fun effectiveUserAgent_usesDefaultWhenCustomBlank() {
        val defaults = UserSettings(customUserAgent = "   ")
        assertEquals(UserSettings.DEFAULT_USER_AGENT, defaults.effectiveUserAgent)

        val custom = UserSettings(customUserAgent = "  CustomAgent/1.0  ")
        assertEquals("CustomAgent/1.0", custom.effectiveUserAgent)
    }

    @Test
    fun toDesktopUserAgent_convertsMobileAndPreservesDesktopAgents() {
        assertEquals(
            UserSettings.DESKTOP_USER_AGENT,
            UserSettings.toDesktopUserAgent(UserSettings.DEFAULT_USER_AGENT),
        )
        assertEquals(
            UserSettings.DESKTOP_USER_AGENT,
            UserSettings.toDesktopUserAgent("   "),
        )
        val customDesktop = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
        assertEquals(customDesktop, UserSettings.toDesktopUserAgent(customDesktop))
    }
}
