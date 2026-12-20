package com.noveldl.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.logging.LogLevel
import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.ThemeMode
import com.noveldl.app.core.preferences.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LogSummary(
    val totalCount: Int = 0,
    val errorCount: Int = 0,
    val warnCount: Int = 0,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appPreferences: AppPreferences,
    appLogger: AppLogger,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = appPreferences.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings(),
    )

    val logSummary: StateFlow<LogSummary> = appLogger.entries
        .map { entries ->
            LogSummary(
                totalCount = entries.size,
                errorCount = entries.count { it.level == LogLevel.ERROR },
                warnCount = entries.count { it.level == LogLevel.WARN },
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = LogSummary(),
        )

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { appPreferences.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch { appPreferences.setDynamicColor(enabled) }
    }

    fun setRequestDelayMs(delayMs: Long) {
        viewModelScope.launch { appPreferences.setRequestDelayMs(delayMs) }
    }

    fun setParallelConnections(connections: Int) {
        viewModelScope.launch { appPreferences.setParallelConnections(connections) }
    }

    fun setIncludeChapterImages(enabled: Boolean) {
        viewModelScope.launch { appPreferences.setIncludeChapterImages(enabled) }
    }

    fun setChaptersPerVolume(chapters: Int) {
        viewModelScope.launch { appPreferences.setChaptersPerVolume(chapters) }
    }
}
