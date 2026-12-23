package com.noveldl.app.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "installed_plugins")
data class InstalledPluginEntity(
    @PrimaryKey
    val id: String,
    val name: String,
    val site: String,
    val lang: String,
    val version: String,
    val iconUrl: String,
    val scriptPath: String,
    val sourceRepoId: Long? = null,
    val sourceUrl: String? = null,
    val signature: String? = null,
    val isLocalImport: Boolean = false,
    val installedAt: Long,
    val updatedAt: Long,
)
