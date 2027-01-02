package com.noveldl.app.core.network

import android.content.Context
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.logging.LogCorrelation
import com.noveldl.app.core.logging.LogLevel
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.Cache
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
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
    fun provideCookieCrypto(): CookieCrypto = AndroidKeystoreCookieCrypto()

    @Provides
    @Singleton
    fun provideCookiePersistence(
        @ApplicationContext context: Context,
        json: Json,
        crypto: CookieCrypto,
        appLogger: AppLogger,
    ): CookiePersistence = EncryptedCookiePersistence(
        prefs = context.getSharedPreferences(
            EncryptedCookiePersistence.PREFS_NAME,
            Context.MODE_PRIVATE,
        ),
        json = json,
        crypto = crypto,
        onSaveError = { err ->
            appLogger.w("Cookies", "Failed to persist encrypted cookies: ${err.message}", err)
        },
    )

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

    const val HTTP_CACHE_DIR_NAME = "http_cache"
    const val HTTP_CACHE_MAX_SIZE_BYTES = 50L * 1024L * 1024L // 50 MB

    @Provides
    @Singleton
    fun provideOkHttpClient(
        @ApplicationContext context: Context,
        cookieJar: PersistentCookieJar,
        userAgentProvider: UserAgentProvider,
        appLogger: AppLogger,
    ): OkHttpClient = buildOkHttpClient(
        context = context,
        cookieJar = cookieJar,
        userAgentProvider = userAgentProvider,
        appLogger = appLogger,
        allowPrivateNetworkHosts = false,
    )

    internal fun buildOkHttpClient(
        context: Context,
        cookieJar: PersistentCookieJar,
        userAgentProvider: UserAgentProvider,
        appLogger: AppLogger,
        allowPrivateNetworkHosts: Boolean = false,
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .cache(
                Cache(
                    directory = File(context.cacheDir, HTTP_CACHE_DIR_NAME),
                    maxSize = HTTP_CACHE_MAX_SIZE_BYTES,
                ),
            )
            .dispatcher(
                Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 8
                },
            )
            .cookieJar(cookieJar)
            .addInterceptor(UserAgentInterceptor(userAgentProvider))
            .addInterceptor { chain ->
                val request = chain.request()
                val correlationId = LogCorrelation.current()
                val queryPart = request.url.encodedQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
                val target = "${request.method} ${request.url.scheme}://${request.url.host}${request.url.encodedPath}$queryPart"
                val startedAtMs = System.currentTimeMillis()
                try {
                    val response = chain.proceed(request)
                    val elapsedMs = System.currentTimeMillis() - startedAtMs
                    val level = when {
                        response.code >= 500 -> LogLevel.ERROR
                        response.code >= 400 -> LogLevel.WARN
                        else -> LogLevel.DEBUG
                    }
                    appLogger.log(
                        level = level,
                        tag = "HTTP",
                        message = "$target -> ${response.code} (${elapsedMs}ms)",
                        correlationId = correlationId,
                    )
                    response
                } catch (ioe: IOException) {
                    if (!chain.call().isCanceled()) {
                        val elapsedMs = System.currentTimeMillis() - startedAtMs
                        appLogger.e(
                            tag = "HTTP",
                            message = "$target failed after ${elapsedMs}ms (${ioe.javaClass.simpleName}: ${ioe.message})",
                            correlationId = correlationId,
                        )
                    }
                    throw ioe
                }
            }
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
        if (!allowPrivateNetworkHosts) {
            SsrfGuard.applyTo(builder)
        }
        return builder.build()
    }
}
