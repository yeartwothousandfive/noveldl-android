package com.noveldl.app.ui.settings

import android.test.mock.MockContext
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.ThemeMode
import com.noveldl.app.core.preferences.UserSettings
import com.noveldl.app.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class TestContext : MockContext() {
        override fun getPackageName(): String = "com.noveldl.app.test"
        override fun getApplicationContext(): android.content.Context = this
    }

    private fun createVm(testScope: TestScope): Pair<SettingsViewModel, AppLogger> {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = testScope.backgroundScope,
            produceFile = { tempFolder.newFile("settings-${System.nanoTime()}.preferences_pb") },
        )
        val prefs = AppPreferences(dataStore)
        val logger = AppLogger(TestContext())
        val vm = SettingsViewModel(prefs, logger)
        // Keep WhileSubscribed(5000) state flows active.
        testScope.backgroundScope.launch { vm.settings.collect() }
        testScope.backgroundScope.launch { vm.logSummary.collect() }
        return vm to logger
    }

    @Test
    fun settingsExposeDefaults() = runTest(mainDispatcherRule.dispatcher) {
        val (vm, _) = createVm(this)
        advanceUntilIdle()

        val settings = vm.settings.value
        assertEquals(ThemeMode.SYSTEM, settings.themeMode)
        assertEquals(true, settings.dynamicColor)
        assertEquals(UserSettings.DEFAULT_REQUEST_DELAY_MS, settings.requestDelayMs)
        assertEquals(UserSettings.DEFAULT_PARALLEL_CONNECTIONS, settings.parallelConnections)
        assertEquals(true, settings.includeChapterImages)
        assertEquals(UserSettings.DEFAULT_CHAPTERS_PER_VOLUME, settings.chaptersPerVolume)
    }

    @Test
    fun setThemeModeUpdatesSettings() = runTest(mainDispatcherRule.dispatcher) {
        val (vm, _) = createVm(this)
        advanceUntilIdle()

        vm.setThemeMode(ThemeMode.DARK)
        advanceUntilIdle()

        assertEquals(ThemeMode.DARK, vm.settings.value.themeMode)
    }

    @Test
    fun setRequestDelayMsClampsToBounds() = runTest(mainDispatcherRule.dispatcher) {
        val (vm, _) = createVm(this)
        advanceUntilIdle()

        vm.setRequestDelayMs(99_000L)
        advanceUntilIdle()
        assertEquals(UserSettings.MAX_REQUEST_DELAY_MS, vm.settings.value.requestDelayMs)

        vm.setRequestDelayMs(-5L)
        advanceUntilIdle()
        assertEquals(UserSettings.MIN_REQUEST_DELAY_MS, vm.settings.value.requestDelayMs)
    }

    @Test
    fun setParallelConnectionsClampsToBounds() = runTest(mainDispatcherRule.dispatcher) {
        val (vm, _) = createVm(this)
        advanceUntilIdle()

        vm.setParallelConnections(999)
        advanceUntilIdle()
        assertEquals(UserSettings.MAX_PARALLEL_CONNECTIONS, vm.settings.value.parallelConnections)

        vm.setParallelConnections(0)
        advanceUntilIdle()
        assertEquals(UserSettings.MIN_PARALLEL_CONNECTIONS, vm.settings.value.parallelConnections)
    }

    @Test
    fun logSummaryReflectsLoggerEntries() = runTest(mainDispatcherRule.dispatcher) {
        val (vm, logger) = createVm(this)
        advanceUntilIdle()

        logger.i("Test", "hello")
        logger.w("Test", "warn")
        logger.e("Test", "err")
        advanceUntilIdle()

        val summary = vm.logSummary.value
        assertEquals(3, summary.totalCount)
        assertEquals(1, summary.warnCount)
        assertEquals(1, summary.errorCount)
    }
}
