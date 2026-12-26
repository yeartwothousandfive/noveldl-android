package com.noveldl.app.core.plugin.repository

import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import com.noveldl.app.core.plugin.model.AvailablePlugin
import com.noveldl.app.core.plugin.model.InstalledPlugin
import com.noveldl.app.core.plugin.model.PluginRepository

internal fun InstalledPluginEntity.toDomain(): InstalledPlugin = InstalledPlugin(
    id = id,
    name = name,
    site = site,
    lang = lang,
    version = version,
    iconUrl = iconUrl,
    sourceRepoId = sourceRepoId,
    sourceUrl = sourceUrl,
    isLocalImport = isLocalImport,
    installedAt = installedAt,
    updatedAt = updatedAt,
)

internal fun AvailablePluginEntity.toDomain(): AvailablePlugin = AvailablePlugin(
    repoId = repoId,
    pluginId = pluginId,
    name = name,
    site = site,
    lang = lang,
    version = version,
    url = url,
    iconUrl = iconUrl,
    customJs = customJs,
    customCss = customCss,
    signature = signature,
)

internal fun PluginRepositoryEntity.toDomain(): PluginRepository = PluginRepository(
    id = id,
    url = url,
    name = name,
    enabled = enabled,
    pluginCount = pluginCount,
    lastSyncedAt = lastSyncedAt,
    lastError = lastError,
)
