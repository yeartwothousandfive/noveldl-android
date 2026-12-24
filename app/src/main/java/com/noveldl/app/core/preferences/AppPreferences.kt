package com.noveldl.app.core.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.novelDlDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "noveldl_preferences",
)

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
    ;

    companion object {
        fun fromStored(value: String?): ThemeMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: SYSTEM
    }
}

data class UserSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val requestDelayMs: Long = DEFAULT_REQUEST_DELAY_MS,
    val parallelConnections: Int = DEFAULT_PARALLEL_CONNECTIONS,
    val includeChapterImages: Boolean = true,
    val chaptersPerVolume: Int = DEFAULT_CHAPTERS_PER_VOLUME,
    val customUserAgent: String = "",
) {
    val effectiveUserAgent: String
        get() = customUserAgent.trim().ifBlank { DEFAULT_USER_AGENT }

    companion object {
        const val MIN_REQUEST_DELAY_MS = 0L
        const val MAX_REQUEST_DELAY_MS = 10_000L
        const val DEFAULT_REQUEST_DELAY_MS = 600L

        const val MIN_PARALLEL_CONNECTIONS = 1
        const val MAX_PARALLEL_CONNECTIONS = 6
        const val DEFAULT_PARALLEL_CONNECTIONS = 3

        /** 0 means keep all selected chapters in a single EPUB file. */
        const val MIN_CHAPTERS_PER_VOLUME = 0
        const val MAX_CHAPTERS_PER_VOLUME = 5_000
        const val DEFAULT_CHAPTERS_PER_VOLUME = 0

        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun toDesktopUserAgent(userAgent: String): String {
            val trimmed = userAgent.trim()
            if (
                trimmed.isNotEmpty() &&
                !trimmed.contains("Mobile", ignoreCase = true) &&
                !trimmed.contains("Android", ignoreCase = true)
            ) {
                return trimmed
            }
            return DESKTOP_USER_AGENT
        }

        fun clampRequestDelayMs(value: Long): Long =
            value.coerceIn(MIN_REQUEST_DELAY_MS, MAX_REQUEST_DELAY_MS)

        fun clampParallelConnections(value: Int): Int =
            value.coerceIn(MIN_PARALLEL_CONNECTIONS, MAX_PARALLEL_CONNECTIONS)

        fun clampChaptersPerVolume(value: Int): Int =
            value.coerceIn(MIN_CHAPTERS_PER_VOLUME, MAX_CHAPTERS_PER_VOLUME)
    }
}

@Singleton
open class AppPreferences(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.novelDlDataStore)

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val REQUEST_DELAY_MS = longPreferencesKey("request_delay_ms")
        val PARALLEL_CONNECTIONS = intPreferencesKey("parallel_connections")
        val INCLUDE_CHAPTER_IMAGES = booleanPreferencesKey("include_chapter_images")
        val CHAPTERS_PER_VOLUME = intPreferencesKey("chapters_per_volume")
        val CUSTOM_USER_AGENT = stringPreferencesKey("custom_user_agent")
    }

    open val settings: Flow<UserSettings> = dataStore.data.map { prefs ->
        UserSettings(
            themeMode = ThemeMode.fromStored(prefs[Keys.THEME_MODE]),
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: true,
            requestDelayMs = UserSettings.clampRequestDelayMs(
                prefs[Keys.REQUEST_DELAY_MS] ?: UserSettings.DEFAULT_REQUEST_DELAY_MS,
            ),
            parallelConnections = UserSettings.clampParallelConnections(
                prefs[Keys.PARALLEL_CONNECTIONS] ?: UserSettings.DEFAULT_PARALLEL_CONNECTIONS,
            ),
            includeChapterImages = prefs[Keys.INCLUDE_CHAPTER_IMAGES] ?: true,
            chaptersPerVolume = UserSettings.clampChaptersPerVolume(
                prefs[Keys.CHAPTERS_PER_VOLUME] ?: UserSettings.DEFAULT_CHAPTERS_PER_VOLUME,
            ),
            customUserAgent = prefs[Keys.CUSTOM_USER_AGENT].orEmpty(),
        )
    }

    open suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    open suspend fun setDynamicColor(enabled: Boolean) {
        dataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    open suspend fun setRequestDelayMs(delayMs: Long) {
        val clamped = UserSettings.clampRequestDelayMs(delayMs)
        dataStore.edit { it[Keys.REQUEST_DELAY_MS] = clamped }
    }

    open suspend fun setParallelConnections(connections: Int) {
        val clamped = UserSettings.clampParallelConnections(connections)
        dataStore.edit { it[Keys.PARALLEL_CONNECTIONS] = clamped }
    }

    open suspend fun setIncludeChapterImages(enabled: Boolean) {
        dataStore.edit { it[Keys.INCLUDE_CHAPTER_IMAGES] = enabled }
    }

    open suspend fun setChaptersPerVolume(chapters: Int) {
        val clamped = UserSettings.clampChaptersPerVolume(chapters)
        dataStore.edit { it[Keys.CHAPTERS_PER_VOLUME] = clamped }
    }

    open suspend fun setCustomUserAgent(userAgent: String) {
        dataStore.edit { it[Keys.CUSTOM_USER_AGENT] = userAgent.trim() }
    }
}
