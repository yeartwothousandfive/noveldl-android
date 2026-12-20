package com.noveldl.app.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AvailablePluginDao {
    @Query(
        "SELECT ap.* FROM available_plugins ap " +
            "INNER JOIN plugin_repositories pr ON pr.id = ap.repoId " +
            "WHERE pr.enabled = 1 " +
            "ORDER BY ap.name COLLATE NOCASE ASC, ap.pluginId ASC",
    )
    fun observeAllFromEnabledRepos(): Flow<List<AvailablePluginEntity>>

    @Query(
        "SELECT ap.* FROM available_plugins ap " +
            "INNER JOIN plugin_repositories pr ON pr.id = ap.repoId " +
            "WHERE pr.enabled = 1 AND ap.pluginId = :pluginId",
    )
    suspend fun getEnabledByPluginId(pluginId: String): List<AvailablePluginEntity>

    @Query("SELECT * FROM available_plugins WHERE repoId = :repoId ORDER BY name COLLATE NOCASE ASC")
    suspend fun getByRepoId(repoId: Long): List<AvailablePluginEntity>

    @Query("DELETE FROM available_plugins WHERE repoId = :repoId")
    suspend fun deleteByRepoId(repoId: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(plugins: List<AvailablePluginEntity>)

    @Transaction
    suspend fun replaceForRepo(repoId: Long, plugins: List<AvailablePluginEntity>) {
        deleteByRepoId(repoId)
        if (plugins.isNotEmpty()) {
            insertAll(plugins)
        }
    }
}
