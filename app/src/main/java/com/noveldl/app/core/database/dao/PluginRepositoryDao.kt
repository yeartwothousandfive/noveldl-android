package com.noveldl.app.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.noveldl.app.core.database.entity.PluginRepositoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PluginRepositoryDao {
    @Query("SELECT * FROM plugin_repositories ORDER BY name COLLATE NOCASE ASC, id ASC")
    fun observeAll(): Flow<List<PluginRepositoryEntity>>

    @Query("SELECT * FROM plugin_repositories WHERE enabled = 1 ORDER BY id ASC")
    suspend fun getAllEnabled(): List<PluginRepositoryEntity>

    @Query("SELECT * FROM plugin_repositories WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PluginRepositoryEntity?

    @Query("SELECT * FROM plugin_repositories WHERE url = :url LIMIT 1")
    suspend fun getByUrl(url: String): PluginRepositoryEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(repository: PluginRepositoryEntity): Long

    @Update
    suspend fun update(repository: PluginRepositoryEntity)

    @Query("UPDATE plugin_repositories SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean)

    @Query(
        "UPDATE plugin_repositories " +
            "SET pluginCount = :pluginCount, lastSyncedAt = :syncedAt, lastError = NULL " +
            "WHERE id = :id",
    )
    suspend fun markSynced(id: Long, pluginCount: Int, syncedAt: Long)

    @Query("UPDATE plugin_repositories SET lastError = :error WHERE id = :id")
    suspend fun markError(id: Long, error: String)

    @Query("DELETE FROM plugin_repositories WHERE id = :id")
    suspend fun deleteById(id: Long)
}
