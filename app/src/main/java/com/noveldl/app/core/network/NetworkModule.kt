package com.noveldl.app.core.network

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Provides
    @Singleton
    fun provideCookiePersistence(
        @ApplicationContext context: Context,
        json: Json,
    ): CookiePersistence = SharedPreferencesCookiePersistence(context, json)

    @Provides
    @Singleton
    fun providePersistentCookieJar(
        persistence: CookiePersistence,
    ): PersistentCookieJar = PersistentCookieJar(persistence)

    @Provides
    @Singleton
    fun provideUserAgentProvider(
        provider: PreferencesUserAgentProvider,
    ): UserAgentProvider = provider

    @Provides
    @Singleton
    fun provideOkHttpClient(
        cookieJar: PersistentCookieJar,
        userAgentProvider: UserAgentProvider,
    ): OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .addInterceptor(UserAgentInterceptor(userAgentProvider))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}
