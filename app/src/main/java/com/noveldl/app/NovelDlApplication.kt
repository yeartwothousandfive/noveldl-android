package com.noveldl.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.EventListener
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import com.noveldl.app.core.download.DownloadQueueManager
import com.noveldl.app.core.logging.AppLogger
import com.noveldl.app.core.logging.LogRedactor
import com.noveldl.app.core.network.SsrfGuard
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject

@HiltAndroidApp
class NovelDlApplication : Application(), Configuration.Provider, SingletonImageLoader.Factory {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var okHttpClient: OkHttpClient

    @Inject
    lateinit var appLogger: AppLogger

    @Inject
    lateinit var downloadQueueManager: DownloadQueueManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { SsrfGuard.guardClient(okHttpClient) }))
            }
            .eventListener(
                object : EventListener() {
                    override fun onError(request: ImageRequest, result: ErrorResult) {
                        val target = LogRedactor.sanitizeUrl(request.data.toString())
                        val err = result.throwable
                        val summary = err.message?.takeIf { it.isNotBlank() }
                            ?: err.javaClass.simpleName
                        appLogger.w("Covers", "Image load failed ($target): $summary")
                    }
                },
            )
            .build()

    override fun onCreate() {
        super.onCreate()
        appLogger.installCrashHandler()
        appLogger.i(
            "App",
            "Started NovelDL v${BuildConfig.VERSION_NAME} (API ${Build.VERSION.SDK_INT}, ${Build.MANUFACTURER} ${Build.MODEL})",
        )
        createDownloadNotificationChannel()
        appScope.launch {
            runCatching { downloadQueueManager.pruneOrphanedExports() }
        }
    }

    private fun createDownloadNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            DOWNLOAD_CHANNEL_ID,
            getString(R.string.channel_downloads_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.channel_downloads_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "noveldl_downloads"
    }
}
