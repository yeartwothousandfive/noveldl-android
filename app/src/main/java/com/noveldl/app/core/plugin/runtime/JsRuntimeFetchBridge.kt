package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.network.BlockedHostException
import com.noveldl.app.core.network.ChallengeSignal
import com.noveldl.app.core.network.CloudflareDetector
import com.noveldl.app.core.network.SsrfGuard
import com.noveldl.app.core.network.UserAgentProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicReference

@Serializable
internal data class NativeFormField(
    val name: String,
    val value: String,
)

@Serializable
internal data class NativeFetchRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val formFields: List<NativeFormField>? = null,
    val encoding: String? = null,
)

@Serializable
internal data class NativeFetchResponse(
    val ok: Boolean,
    val status: Int,
    val statusText: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val bodyText: String = "",
    val error: String? = null,
)

internal data class HttpErrorSignal(
    val url: String,
    val status: Int,
    val statusText: String,
)

/**
 * Bridges LNReader plugin `@libs/fetch` (`fetchApi`, `fetchText`) and global `fetch`
 * requests to [OkHttpClient] with scheme validation, shared [SsrfGuard] private-IP/redirect
 * blocking, streaming response size caps, charset decoding, and default headers.
 */
internal class JsRuntimeFetchBridge(
    okHttpClient: OkHttpClient,
    private val userAgentProvider: UserAgentProvider,
    json: Json,
    private val allowPrivateNetworkHosts: Boolean = false,
    private val dnsResolver: (String) -> Array<InetAddress> = SsrfGuard.DEFAULT_DNS_RESOLVER,
    private val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES,
) {
    private val bridgeJson = Json(json) { encodeDefaults = true }
    private val lastChallenge = AtomicReference<ChallengeSignal?>(null)
    private val lastHttpError = AtomicReference<HttpErrorSignal?>(null)
    private val effectiveClient: OkHttpClient = SsrfGuard.guardClient(
        client = okHttpClient,
        allowPrivateNetworkHosts = allowPrivateNetworkHosts,
        dnsResolver = dnsResolver,
    )

    fun clearLastChallenge() {
        lastChallenge.set(null)
    }

    fun consumeLastChallenge(): ChallengeSignal? = lastChallenge.getAndSet(null)

    fun clearLastHttpError() {
        lastHttpError.set(null)
    }

    fun consumeLastHttpError(): HttpErrorSignal? = lastHttpError.getAndSet(null)

    suspend fun execute(requestJson: String): String = withContext(Dispatchers.IO) {
        val req = try {
            bridgeJson.decodeFromString<NativeFetchRequest>(requestJson)
        } catch (e: Exception) {
            return@withContext bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Invalid Request",
                    url = "",
                    error = "Failed to decode fetch request: ${e.message}",
                ),
            )
        }

        val httpUrl = req.url.trim().toHttpUrlOrNull()
        if (httpUrl == null || (httpUrl.scheme != "http" && httpUrl.scheme != "https")) {
            return@withContext bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Blocked URL",
                    url = req.url,
                    error = "Only http:// and https:// URLs are permitted.",
                ),
            )
        }

        if (!allowPrivateNetworkHosts && SsrfGuard.isHostBlockedForSsrf(httpUrl.host, dnsResolver)) {
            return@withContext bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Blocked URL",
                    url = httpUrl.toString(),
                    error = "Blocked URL",
                ),
            )
        }

        val method = req.method.trim().uppercase().ifEmpty { "GET" }
        val requestBuilder = Request.Builder().url(httpUrl)

        // Omit a forced Cache-Control header by default so OkHttp's HTTP response cache
        // honors origin cache/revalidation headers; plugins can still pass Cache-Control
        // per-request when fresh fetches are required.
        val mergedHeaders = linkedMapOf(
            "Accept" to "*/*",
            "Accept-Language" to "en-US,en;q=0.9",
            "User-Agent" to userAgentProvider.currentUserAgent(),
        )
        // Apply plugin headers case-insensitively so plugin overrides win cleanly.
        for ((key, value) in req.headers) {
            val existingKey = mergedHeaders.keys.firstOrNull { it.equals(key, ignoreCase = true) }
            if (existingKey != null) {
                mergedHeaders.remove(existingKey)
            }
            mergedHeaders[key] = value
        }

        var contentTypeHeader: String? = null
        for ((key, value) in mergedHeaders) {
            if (key.equals("Content-Type", ignoreCase = true)) {
                contentTypeHeader = value
            }
            // OkHttp automatically manages transparent gzip compression when Accept-Encoding is unset.
            if (!key.equals("Accept-Encoding", ignoreCase = true)) {
                requestBuilder.header(key, value)
            }
        }

        val requestBody: RequestBody? = when {
            req.formFields != null -> {
                MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .apply {
                        for (field in req.formFields) {
                            addFormDataPart(field.name, field.value)
                        }
                    }
                    .build()
            }
            req.body != null -> {
                val mediaType = contentTypeHeader?.toMediaTypeOrNull()
                req.body.toRequestBody(mediaType)
            }
            method in METHODS_WITH_BODY -> {
                "".toRequestBody(contentTypeHeader?.toMediaTypeOrNull())
            }
            else -> null
        }

        try {
            requestBuilder.method(method, requestBody)
        } catch (e: IllegalArgumentException) {
            return@withContext bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Invalid Method",
                    url = httpUrl.toString(),
                    error = e.message ?: "Invalid HTTP method $method",
                ),
            )
        }

        try {
            effectiveClient.newCall(requestBuilder.build()).execute().use { response ->
                val finalUrl = response.request.url.toString()
                val body = response.body
                val declaredLength = body?.contentLength() ?: -1L
                if (declaredLength > maxResponseBytes) {
                    return@use responseTooLargeJson(finalUrl)
                }
                val rawBytes = if (body != null) {
                    readCappedBytes(body.byteStream(), maxResponseBytes)
                        ?: return@use responseTooLargeJson(finalUrl)
                } else {
                    ByteArray(0)
                }
                val charset = resolveCharset(req.encoding, body?.contentType()?.charset())
                val bodyText = String(rawBytes, charset)
                val responseHeaders = LinkedHashMap<String, String>()
                for (name in response.headers.names()) {
                    responseHeaders[name.lowercase()] = response.headers.values(name).joinToString(", ")
                }
                if (!response.isSuccessful && response.code >= 400) {
                    lastHttpError.set(
                        HttpErrorSignal(
                            url = finalUrl,
                            status = response.code,
                            statusText = response.message,
                        ),
                    )
                } else if (response.isSuccessful) {
                    lastHttpError.set(null)
                }
                CloudflareDetector.detectChallenge(
                    url = finalUrl,
                    statusCode = response.code,
                    headers = responseHeaders,
                    body = bodyText,
                )?.let { signal ->
                    lastChallenge.set(signal)
                }
                bridgeJson.encodeToString(
                    NativeFetchResponse(
                        ok = response.isSuccessful,
                        status = response.code,
                        statusText = response.message,
                        url = finalUrl,
                        headers = responseHeaders,
                        bodyText = bodyText,
                    ),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: BlockedHostException) {
            bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Blocked URL",
                    url = httpUrl.toString(),
                    error = "Blocked URL",
                ),
            )
        } catch (e: IOException) {
            bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Network Error",
                    url = httpUrl.toString(),
                    error = e.message ?: "Network request failed",
                ),
            )
        } catch (e: Exception) {
            bridgeJson.encodeToString(
                NativeFetchResponse(
                    ok = false,
                    status = 0,
                    statusText = "Network Error",
                    url = httpUrl.toString(),
                    error = e.message ?: "Network request failed",
                ),
            )
        }
    }

    private fun responseTooLargeJson(url: String): String =
        bridgeJson.encodeToString(
            NativeFetchResponse(
                ok = false,
                status = 0,
                statusText = "Response Too Large",
                url = url,
                error = "Response body exceeds maximum allowed size ($maxResponseBytes bytes).",
            ),
        )

    private fun readCappedBytes(input: InputStream, limitBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        var total = 0
        input.use { stream ->
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                total += read
                if (total > limitBytes) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private fun resolveCharset(requestedEncoding: String?, responseCharset: Charset?): Charset {
        if (!requestedEncoding.isNullOrBlank()) {
            val normalized = requestedEncoding.trim()
            runCatching { Charset.forName(normalized) }.getOrNull()?.let { return it }
        }
        return responseCharset ?: Charsets.UTF_8
    }

    companion object {
        private val METHODS_WITH_BODY = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
        const val DEFAULT_MAX_RESPONSE_BYTES = 16 * 1024 * 1024 // 16 MB
    }
}
