package com.noveldl.app.core.plugin.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PluginScriptStorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun savesReadsAndDeletesPluginScriptsSafely() {
        val storage = PluginScriptStorage(tempFolder.root)
        val saved = storage.saveScript("sample-plugin", "exports.default = { id: 'sample-plugin' };")

        assertTrue(saved.exists())
        assertEquals("exports.default = { id: 'sample-plugin' };", storage.readScript(saved.absolutePath))

        storage.deleteScript("sample-plugin", saved.absolutePath)
        assertFalse(saved.exists())
    }

    @Test
    fun neutralizesPathTraversalInPluginIds() {
        val storage = PluginScriptStorage(tempFolder.root)
        val saved = storage.saveScript("../../outside/evil", "exports.default = {};")
        val pluginsDir = File(tempFolder.root, PluginScriptStorage.PLUGINS_DIR_NAME).canonicalFile

        assertTrue(saved.canonicalPath.startsWith(pluginsDir.path + File.separator))
        assertTrue(saved.exists())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsReadingOutsidePluginsDirectory() {
        val storage = PluginScriptStorage(tempFolder.root)
        val outside = tempFolder.newFile("secret.txt").apply { writeText("nope") }
        storage.readScript(outside.absolutePath)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankScript() {
        val storage = PluginScriptStorage(tempFolder.root)
        storage.saveScript("empty", "   ")
    }
}
