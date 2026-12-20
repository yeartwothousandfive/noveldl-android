package com.noveldl.app.core.network

import com.noveldl.app.core.preferences.AppPreferences
import com.noveldl.app.core.preferences.UserSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

interface UserAgentProvider {
    fun currentUserAgent(): String
}

class StaticUserAgentProvider(
    private val userAgent: String = UserSettings.DEFAULT_USER_AGENT,
) : UserAgentProvider {
    override fun currentUserAgent(): String = userAgent
}

@Singleton
class PreferencesUserAgentProvider @Inject constructor(
    appPreferences: AppPreferences,
) : UserAgentProvider {
    private val latest = AtomicReference(UserSettings.DEFAULT_USER_AGENT)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        appPreferences.settings
            .onEach { settings -> latest.set(settings.effectiveUserAgent) }
            .launchIn(scope)
    }

    override fun currentUserAgent(): String = latest.get()
}

class UserAgentInterceptor(
    private val userAgentProvider: UserAgentProvider,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header("User-Agent") != null) {
            return chain.proceed(original)
        }
        val updated = original.newBuilder()
            .header("User-Agent", userAgentProvider.currentUserAgent())
            .build()
        return chain.proceed(updated)
    }
}
