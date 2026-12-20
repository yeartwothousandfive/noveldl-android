package com.noveldl.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.ThemeMode
import com.noveldl.app.core.preferences.UserSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val appPreferences: AppPreferences,
) : ViewModel() {

    val settings: StateFlow<UserSettings> = appPreferences.settings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = UserSettings(),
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

    fun setIncludeChapterImages(enabled: Boolean) {
        viewModelScope.launch { appPreferences.setIncludeChapterImages(enabled) }
    }

    fun setChaptersPerVolume(chapters: Int) {
        viewModelScope.launch { appPreferences.setChaptersPerVolume(chapters) }
    }
}
