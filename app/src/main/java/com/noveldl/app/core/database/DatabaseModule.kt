package com.noveldl.app.core.database

import android.content.Context
import androidx.room.Room
import com.noveldl.app.core.database.dao.AvailablePluginDao
import com.noveldl.app.core.database.dao.DownloadChapterDao
import com.noveldl.app.core.database.dao.DownloadJobDao
import com.noveldl.app.core.database.dao.InstalledPluginDao
import com.noveldl.app.core.database.dao.PluginRepositoryDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideNovelDlDatabase(
        @ApplicationContext context: Context,
    ): NovelDlDatabase = Room.databaseBuilder(
        context,
        NovelDlDatabase::class.java,
        NovelDlDatabase.DATABASE_NAME,
    )
        .addMigrations(
            NovelDlDatabase.MIGRATION_1_2,
            NovelDlDatabase.MIGRATION_2_3,
            NovelDlDatabase.MIGRATION_3_4,
            NovelDlDatabase.MIGRATION_4_5,
        )
        .build()

    @Provides
    fun providePluginRepositoryDao(db: NovelDlDatabase): PluginRepositoryDao =
        db.pluginRepositoryDao()

    @Provides
    fun provideAvailablePluginDao(db: NovelDlDatabase): AvailablePluginDao =
        db.availablePluginDao()

    @Provides
    fun provideInstalledPluginDao(db: NovelDlDatabase): InstalledPluginDao =
        db.installedPluginDao()

    @Provides
    fun provideDownloadJobDao(db: NovelDlDatabase): DownloadJobDao =
        db.downloadJobDao()

    @Provides
    fun provideDownloadChapterDao(db: NovelDlDatabase): DownloadChapterDao =
        db.downloadChapterDao()
}
