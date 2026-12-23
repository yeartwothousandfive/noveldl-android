package com.noveldl.app.core.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import com.noveldl.app.core.database.entity.AvailablePluginEntity
import com.noveldl.app.core.database.entity.DownloadChapterEntity
import com.noveldl.app.core.database.entity.DownloadJobEntity
import com.noveldl.app.core.database.entity.InstalledPluginEntity
import com.noveldl.app.core.database.entity.PluginRepositoryEntity

@Database(
    entities = [
        PluginRepositoryEntity::class,
        AvailablePluginEntity::class,
        InstalledPluginEntity::class,
        DownloadJobEntity::class,
        DownloadChapterEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
abstract class NovelDlDatabase : RoomDatabase() {
    abstract fun pluginRepositoryDao(): PluginRepositoryDao
    abstract fun availablePluginDao(): AvailablePluginDao
    abstract fun installedPluginDao(): InstalledPluginDao
    abstract fun downloadJobDao(): DownloadJobDao
    abstract fun downloadChapterDao(): DownloadChapterDao

    companion object {
        const val DATABASE_NAME = "noveldl.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `download_jobs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `pluginId` TEXT NOT NULL,
                        `pluginName` TEXT NOT NULL,
                        `pluginSite` TEXT NOT NULL,
                        `novelPath` TEXT NOT NULL,
                        `novelUrl` TEXT NOT NULL,
                        `novelTitle` TEXT NOT NULL,
                        `novelAuthor` TEXT,
                        `novelArtist` TEXT,
                        `novelSummary` TEXT,
                        `novelGenres` TEXT,
                        `novelStatus` TEXT,
                        `novelCoverUrl` TEXT,
                        `novelLanguage` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `totalChapters` INTEGER NOT NULL,
                        `completedChapters` INTEGER NOT NULL,
                        `failedChapters` INTEGER NOT NULL,
                        `currentChapterTitle` TEXT,
                        `includeImages` INTEGER NOT NULL,
                        `chaptersPerVolume` INTEGER NOT NULL,
                        `requestDelayMs` INTEGER NOT NULL,
                        `outputFilesJson` TEXT NOT NULL,
                        `errorMessage` TEXT,
                        `isCloudflareBlocked` INTEGER NOT NULL,
                        `challengeUrl` TEXT,
                        `workRequestId` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        `completedAt` INTEGER
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `download_chapters` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `jobId` INTEGER NOT NULL,
                        `orderIndex` INTEGER NOT NULL,
                        `sourceChapterIndex` INTEGER NOT NULL,
                        `chapterName` TEXT NOT NULL,
                        `chapterPath` TEXT NOT NULL,
                        `releaseTime` TEXT,
                        `chapterNumber` REAL,
                        `status` TEXT NOT NULL,
                        `cachedHtmlPath` TEXT,
                        `attemptCount` INTEGER NOT NULL,
                        `errorMessage` TEXT,
                        `downloadedAt` INTEGER,
                        FOREIGN KEY(`jobId`) REFERENCES `download_jobs`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_download_chapters_jobId_orderIndex` " +
                        "ON `download_chapters` (`jobId`, `orderIndex`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_download_chapters_jobId_status` " +
                        "ON `download_chapters` (`jobId`, `status`)",
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `download_jobs` ADD COLUMN `parallelParts` INTEGER NOT NULL DEFAULT 3",
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Publisher-signature columns (plan 003). Nullable so existing rows keep
                // working; unsigned installed plugins cannot be executed until re-installed
                // from a repository that publishes signatures.
                db.execSQL(
                    "ALTER TABLE `available_plugins` ADD COLUMN `signature` TEXT",
                )
                db.execSQL(
                    "ALTER TABLE `installed_plugins` ADD COLUMN `signature` TEXT",
                )
            }
        }
    }
}
