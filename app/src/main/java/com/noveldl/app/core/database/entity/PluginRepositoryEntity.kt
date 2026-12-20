package com.noveldl.app.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "plugin_repositories",
    indices = [Index(value = ["url"], unique = true)],
)
data class PluginRepositoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val url: String,
    val name: String,
    val enabled: Boolean = true,
    val pluginCount: Int = 0,
    val lastSyncedAt: Long? = null,
    val lastError: String? = null,
)
