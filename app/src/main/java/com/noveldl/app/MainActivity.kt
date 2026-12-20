package com.noveldl.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.UserSettings
import com.noveldl.app.ui.navigation.NovelDlApp
import com.noveldl.app.ui.theme.NovelDlTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var appPreferences: AppPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val settings by appPreferences.settings.collectAsStateWithLifecycle(
                initialValue = UserSettings(),
            )
            NovelDlTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
            ) {
                NovelDlApp()
            }
        }
    }
}
