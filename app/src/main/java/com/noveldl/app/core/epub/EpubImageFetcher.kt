package com.noveldl.app.core.epub

import com.noveldl.app.core.download.ChapterCacheStorage
import com.noveldl.app.core.network.SsrfGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches cover and inline chapter images via the shared SSRF-guarded [OkHttpClient] (inheriting
 * Cloudflare session cookies & User-Agent), validates format magic bytes, enforces size limits,
 * and caches images per download job on disk.
 */
@Singleton
class EpubImageFetcher(
    okHttpClient: OkHttpClient,
    private val chapterCacheStorage: ChapterCacheStorage,
    allowPrivateNetworkHosts: Boolean = false,
) {
    @Inject
    constructor(
        okHttpClient: OkHttpClient,
        chapterCacheStorage: ChapterCacheStorage,
    ) : this(
        okHttpClient = okHttpClient,
        chapterCacheStorage = chapterCacheStorage,
        allowPrivateNetworkHosts = false,
    )

    private val effectiveClient: OkHttpClient = SsrfGuard.guardClient(
        client = okHttpClient,
        allowPrivateNetworkHosts = allowPrivateNetworkHosts,
    )

    suspend fun fetchImage(
        jobId: Long,
        imageUrl: String,
        refererUrl: String = "",
    ): EpubImageAsset? = withContext(Dispatchers.IO) {
        val parsed = imageUrl.trim().toHttpUrlOrNull() ?: return@withContext null
        if (parsed.scheme != "http" && parsed.scheme != "https") return@withContext null
        val normalizedUrl = parsed.toString()

        // Reuse already-cached image on retries / multi-volume builds.
        chapterCacheStorage.readImage(jobId, normalizedUrl)?.let { return@withContext it }

        val requestBuilder = Request.Builder()
            .url(parsed)
            .get()
            .header("Accept", "image/avif,image/webp,image/png,image/jpeg,image/gif,*/*;q=0.8")

        val referer = refererUrl.trim().toHttpUrlOrNull()
        if (referer != null && (referer.scheme == "http" || referer.scheme == "https")) {
            requestBuilder.header("Referer", referer.toString())
        }

        val asset = runCatching {
            effectiveClient.newCall(requestBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val body = response.body ?: return@use null
                val declaredLen = body.contentLength()
                if (declaredLen > MAX_IMAGE_BYTES) return@use null

                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                body.byteStream().use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        total += read
                        if (total > MAX_IMAGE_BYTES) return@use null
                        out.write(buffer, 0, read)
                    }
                }
                val bytes = out.toByteArray()
                val format = ImageFormatDetector.detect(
                    bytes = bytes,
                    contentTypeHeader = response.header("Content-Type"),
                ) ?: return@use null

                EpubImageAsset(
                    bytes = bytes,
                    mimeType = format.mimeType,
                    extension = format.extension,
                )
            }
        }.getOrNull() ?: return@withContext null

        runCatching {
            chapterCacheStorage.writeImage(jobId, normalizedUrl, asset)
        }
        asset
    }

    companion object {
        const val MAX_IMAGE_BYTES = 10 * 1024 * 1024 // 10 MB per image
    }
}
