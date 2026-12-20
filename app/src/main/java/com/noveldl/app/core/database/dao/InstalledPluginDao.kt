package com.noveldl.app.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface InstalledPluginDao {
    @Query("SELECT * FROM installed_plugins ORDER BY name COLLATE NOCASE ASC, id ASC")
    fun observeAll(): Flow<List<InstalledPluginEntity>>

    @Query("SELECT * FROM installed_plugins ORDER BY name COLLATE NOCASE ASC, id ASC")
    suspend fun getAll(): List<InstalledPluginEntity>

    @Query("SELECT * FROM installed_plugins WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): InstalledPluginEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(plugin: InstalledPluginEntity)

    @Query("UPDATE installed_plugins SET sourceRepoId = NULL WHERE sourceRepoId = :repoId")
    suspend fun clearSourceRepo(repoId: Long)

    @Query("DELETE FROM installed_plugins WHERE id = :id")
    suspend fun deleteById(id: String)
}
