package com.noveldl.app.core.plugin

import android.content.Context
import com.noveldl.app.core.plugin.runtime.JsRuntimeHostFactory
import com.noveldl.app.core.plugin.runtime.QuickJsHostFactory
import com.noveldl.app.core.plugin.storage.PluginKeyValueStore
import com.noveldl.app.core.plugin.storage.PluginScriptStorage
import com.noveldl.app.core.plugin.storage.SharedPreferencesPluginKeyValueStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object PluginModule {

    @Provides
    @Singleton
    fun providePluginScriptStorage(
        @ApplicationContext context: Context,
    ): PluginScriptStorage = PluginScriptStorage(context.filesDir)

    @Provides
    @Singleton
    fun providePluginKeyValueStore(
        @ApplicationContext context: Context,
        json: Json,
    ): PluginKeyValueStore = SharedPreferencesPluginKeyValueStore(context, json)

    @Provides
    @Singleton
    fun provideJsRuntimeHostFactory(): JsRuntimeHostFactory = QuickJsHostFactory
}
