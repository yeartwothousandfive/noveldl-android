package com.noveldl.app.core.download

import android.content.Context
import androidx.work.WorkManager
import com.noveldl.app.core.epub.EpubBuilder
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DownloadModule {

    @Provides
    @Singleton
    fun provideChapterCacheStorage(
        @ApplicationContext context: Context,
    ): ChapterCacheStorage = ChapterCacheStorage(context.filesDir)

    @Provides
    @Singleton
    fun provideEpubBuilder(): EpubBuilder = EpubBuilder()

    @Provides
    @Singleton
    fun provideWorkManager(
        @ApplicationContext context: Context,
    ): WorkManager = WorkManager.getInstance(context)
}
