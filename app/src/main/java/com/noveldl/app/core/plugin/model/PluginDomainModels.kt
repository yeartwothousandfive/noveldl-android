package com.noveldl.app.core.plugin.model

/**
 * Domain/UI read models for plugins and plugin repositories, decoupling the UI
 * and browse layers from Room entities.
 */
data class InstalledPlugin(
    val id: String,
    val name: String,
    val site: String,
    val lang: String,
    val version: String,
    val iconUrl: String,
    val sourceRepoId: Long? = null,
    val sourceUrl: String? = null,
    val isLocalImport: Boolean = false,
    val installedAt: Long = 0L,
    val updatedAt: Long = 0L,
)

data class AvailablePlugin(
    val repoId: Long,
    val pluginId: String,
    val name: String,
    val site: String,
    val lang: String,
    val version: String,
    val url: String,
    val iconUrl: String,
    val customJs: String? = null,
    val customCss: String? = null,
    val signature: String? = null,
)

data class PluginRepository(
    val id: Long,
    val url: String,
    val name: String,
    val enabled: Boolean = true,
    val pluginCount: Int = 0,
    val lastSyncedAt: Long? = null,
    val lastError: String? = null,
)
