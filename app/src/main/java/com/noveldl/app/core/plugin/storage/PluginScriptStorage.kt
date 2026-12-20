package com.noveldl.app.core.plugin.storage

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Stores downloaded or locally imported plugin JavaScript bundles in
 * app-private storage (`filesDir/plugins/<safeId>.js`) with path-traversal protection
 * and atomic file replacement.
 */
class PluginScriptStorage(
    baseFilesDir: File,
) {
    private val pluginsDir: File = File(baseFilesDir, PLUGINS_DIR_NAME)

    fun saveScript(pluginId: String, scriptCode: String): File {
        require(scriptCode.isNotBlank()) { "Plugin script cannot be empty." }
        require(scriptCode.toByteArray(Charsets.UTF_8).size <= MAX_SCRIPT_BYTES) {
            "Plugin script exceeds maximum allowed size (${MAX_SCRIPT_BYTES / (1024 * 1024)} MB)."
        }

        if (!pluginsDir.exists() && !pluginsDir.mkdirs()) {
            throw IOException("Failed to create plugins directory: ${pluginsDir.absolutePath}")
        }

        val target = resolveSafeFile(pluginId)
        val tempFile = File(pluginsDir, "${target.name}.tmp")
        tempFile.writeText(scriptCode, Charsets.UTF_8)
        if (!tempFile.renameTo(target)) {
            tempFile.copyTo(target, overwrite = true)
            tempFile.delete()
        }
        return target
    }

    fun readScript(scriptPath: String): String {
        val file = File(scriptPath)
        val canonicalRoot = pluginsDir.canonicalFile
        val canonicalTarget = file.canonicalFile
        require(canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)) {
            "Refusing to read plugin script outside plugins directory."
        }
        if (!canonicalTarget.exists()) {
            throw IOException("Plugin script file not found: ${canonicalTarget.name}")
        }
        return canonicalTarget.readText(Charsets.UTF_8)
    }

    fun deleteScript(pluginId: String, scriptPath: String? = null) {
        val target = if (!scriptPath.isNullOrBlank()) {
            val candidate = File(scriptPath).canonicalFile
            val canonicalRoot = pluginsDir.canonicalFile
            if (candidate.path.startsWith(canonicalRoot.path + File.separator)) {
                candidate
            } else {
                resolveSafeFile(pluginId)
            }
        } else {
            resolveSafeFile(pluginId)
        }
        if (target.exists()) {
            target.delete()
        }
    }

    fun resolveSafeFile(pluginId: String): File {
        val safeName = sanitizePluginId(pluginId)
        val target = File(pluginsDir, "$safeName.js")
        val canonicalRoot = pluginsDir.canonicalFile
        val canonicalTarget = target.canonicalFile
        require(canonicalTarget.path.startsWith(canonicalRoot.path + File.separator)) {
            "Invalid plugin identifier: $pluginId"
        }
        return target
    }

    companion object {
        const val PLUGINS_DIR_NAME = "plugins"
        const val MAX_SCRIPT_BYTES = 5 * 1024 * 1024 // 5 MB

        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9._-]")

        fun sanitizePluginId(rawId: String): String {
            val trimmed = rawId.trim()
            require(trimmed.isNotEmpty()) { "Plugin id cannot be blank." }
            val cleaned = SAFE_ID_REGEX.replace(trimmed, "_")
                .trim('.', '_')
                .take(80)
            return if (cleaned.isEmpty() || cleaned != trimmed) {
                val hash = sha256Short(trimmed)
                val prefix = cleaned.ifEmpty { "plugin" }
                "${prefix}_$hash"
            } else {
                cleaned
            }
        }

        private fun sha256Short(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(input.toByteArray(Charsets.UTF_8))
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }
    }
}
