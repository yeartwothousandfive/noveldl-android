package com.noveldl.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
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

    private var openQueueTrigger by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)

        setContent {
            val settings by appPreferences.settings.collectAsStateWithLifecycle(
                initialValue = UserSettings(),
            )
            NovelDlTheme(
                themeMode = settings.themeMode,
                dynamicColor = settings.dynamicColor,
            ) {
                NovelDlApp(openQueueTrigger = openQueueTrigger)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_QUEUE, false) == true) {
            intent.removeExtra(EXTRA_OPEN_QUEUE)
            openQueueTrigger++
        }
    }

    companion object {
        const val EXTRA_OPEN_QUEUE = "com.noveldl.app.EXTRA_OPEN_QUEUE"
    }
}
