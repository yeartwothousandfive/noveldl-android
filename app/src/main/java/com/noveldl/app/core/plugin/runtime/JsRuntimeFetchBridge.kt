package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.network.ChallengeSignal
import com.noveldl.app.core.network.CloudflareDetector
import com.noveldl.app.core.network.UserAgentProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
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

internal class BlockedHostException(host: String) :
    IOException("Blocked URL: private or reserved host '$host' is not permitted.")

/**
 * Validates plugin fetch destinations against private, loopback, link-local, multicast,
 * and other non-routable IPv4/IPv6 ranges to mitigate SSRF from untrusted plugin scripts.
 */
internal object SsrfGuard {
    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    fun isBlockedHostName(rawHost: String): Boolean {
        val host = rawHost.trim().trimEnd('.').lowercase()
        if (host.isEmpty()) return true
        return host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
    }

    /**
     * Parses a numeric IP literal (IPv4 or IPv6, with or without brackets) without performing
     * a DNS lookup, returning `null` for domain names.
     */
    fun parseIpLiteralOrNull(rawHost: String): InetAddress? {
        val cleaned = rawHost.trim().removePrefix("[").removeSuffix("]")
        val isLiteral = IPV4_LITERAL_REGEX.matches(cleaned) || cleaned.contains(':')
        if (!isLiteral) return null
        return runCatching { InetAddress.getByName(cleaned) }.getOrNull()
    }

    fun isPrivateOrReservedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return true
        }
        val bytes = address.address
        return when (address) {
            is Inet4Address -> isPrivateOrReservedIpv4(bytes)
            is Inet6Address -> isPrivateOrReservedIpv6(bytes)
            else -> true
        }
    }

    private fun isPrivateOrReservedIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            b0 == 0 -> true // 0.0.0.0/8 (this network)
            b0 == 10 -> true // 10.0.0.0/8 (RFC 1918)
            b0 == 100 && (b1 and 0xC0) == 64 -> true // 100.64.0.0/10 (CGNAT)
            b0 == 127 -> true // 127.0.0.0/8 (loopback)
            b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 (link-local / cloud metadata)
            b0 == 172 && (b1 and 0xF0) == 16 -> true // 172.16.0.0/12 (RFC 1918)
            b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 (RFC 1918)
            (b0 and 0xF0) == 224 -> true // 224.0.0.0/4 (multicast)
            (b0 and 0xF0) == 240 -> true // 240.0.0.0/4 (reserved / broadcast)
            else -> false
        }
    }

    private fun isPrivateOrReservedIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return true
        // Unspecified (::)
        if (bytes.all { it == 0.toByte() }) return true
        // Loopback (::1)
        if (bytes.take(15).all { it == 0.toByte() } && bytes[15] == 1.toByte()) return true
        // IPv4-mapped IPv6 (::ffff:0:0/96)
        val isIpv4Mapped = bytes.take(10).all { it == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() &&
            bytes[11] == 0xFF.toByte()
        if (isIpv4Mapped) {
            return isPrivateOrReservedIpv4(bytes.copyOfRange(12, 16))
        }
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return when {
            (b0 and 0xFE) == 0xFC -> true // fc00::/7 (unique local)
            b0 == 0xFE && (b1 and 0xC0) == 0x80 -> true // fe80::/10 (link-local)
            b0 == 0xFF -> true // ff00::/8 (multicast)
            else -> false
        }
    }
}

/**
 * Bridges LNReader plugin `@libs/fetch` (`fetchApi`, `fetchText`) and global `fetch`
 * requests to [OkHttpClient] with scheme validation, SSRF private-IP blocking,
 * charset decoding, and default headers.
 */
internal class JsRuntimeFetchBridge(
    private val okHttpClient: OkHttpClient,
    private val userAgentProvider: UserAgentProvider,
    json: Json,
    private val allowPrivateNetworkHosts: Boolean = false,
    private val dnsResolver: (String) -> Array<InetAddress> = { host -> InetAddress.getAllByName(host) },
) {
    private val bridgeJson = Json(json) { encodeDefaults = true }
    private val lastChallenge = AtomicReference<ChallengeSignal?>(null)
    private val lastHttpError = AtomicReference<HttpErrorSignal?>(null)
    private val effectiveClient: OkHttpClient = if (allowPrivateNetworkHosts) {
        okHttpClient
    } else {
        okHttpClient.newBuilder()
            .dns(
                object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        if (SsrfGuard.isBlockedHostName(hostname)) {
                            throw BlockedHostException(hostname)
                        }
                        val resolved = dnsResolver(hostname)
                        if (resolved.isEmpty()) {
                            throw UnknownHostException("Unable to resolve host '$hostname'")
                        }
                        if (resolved.any { SsrfGuard.isPrivateOrReservedAddress(it) }) {
                            throw BlockedHostException(hostname)
                        }
                        return resolved.toList()
                    }
                },
            )
            .build()
    }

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

        if (!allowPrivateNetworkHosts && isHostBlockedForSsrf(httpUrl.host)) {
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
                val rawBytes = response.body?.bytes() ?: ByteArray(0)
                val charset = resolveCharset(req.encoding, response.body?.contentType()?.charset())
                val bodyText = String(rawBytes, charset)
                val responseHeaders = LinkedHashMap<String, String>()
                for (name in response.headers.names()) {
                    responseHeaders[name.lowercase()] = response.headers.values(name).joinToString(", ")
                }
                val finalUrl = response.request.url.toString()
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
        } catch (e: BlockedHostException) {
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

    private suspend fun isHostBlockedForSsrf(host: String): Boolean {
        if (SsrfGuard.isBlockedHostName(host)) return true
        // Check IP literal strings first so private/reserved literals are blocked without DNS.
        SsrfGuard.parseIpLiteralOrNull(host)?.let { literalAddress ->
            return SsrfGuard.isPrivateOrReservedAddress(literalAddress)
        }
        val resolved = withTimeoutOrNull(DNS_LOOKUP_TIMEOUT_MS) {
            runCatching { dnsResolver(host) }.getOrNull()
        } ?: return false
        return resolved.any { SsrfGuard.isPrivateOrReservedAddress(it) }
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
        private const val DNS_LOOKUP_TIMEOUT_MS = 3_000L
    }
}
