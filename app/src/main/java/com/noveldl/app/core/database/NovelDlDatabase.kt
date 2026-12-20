package com.noveldl.app.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity

@Database(
    entities = [
        PluginRepositoryEntity::class,
        AvailablePluginEntity::class,
        InstalledPluginEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class NovelDlDatabase : RoomDatabase() {
    abstract fun pluginRepositoryDao(): PluginRepositoryDao
    abstract fun availablePluginDao(): AvailablePluginDao
    abstract fun installedPluginDao(): InstalledPluginDao

    companion object {
        const val DATABASE_NAME = "noveldl.db"
    }
}
