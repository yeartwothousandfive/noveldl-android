package com.noveldl.app.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "available_plugins",
    primaryKeys = ["repoId", "pluginId"],
    foreignKeys = [
        ForeignKey(
            entity = PluginRepositoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["repoId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["repoId"]),
        Index(value = ["pluginId"]),
    ],
)
data class AvailablePluginEntity(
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
