package com.noveldl.app.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException

class BlockedHostException(host: String) :
    IOException("Blocked URL: private or reserved host '$host' is not permitted.")

/**
 * Validates HTTP(S) destinations against private, loopback, link-local, multicast,
 * IPv6 transition/embedded-IPv4, and other non-routable ranges across plugin fetches,
 * image downloads, repository syncs, Coil, URL matching, and WebView navigation.
 */
object SsrfGuard {
    private const val DNS_LOOKUP_TIMEOUT_MS = 3_000L

    internal val DEFAULT_DNS_RESOLVER: (String) -> Array<InetAddress> =
        { host -> InetAddress.getAllByName(host) }

    fun isBlockedHostName(rawHost: String): Boolean {
        val host = rawHost.trim().trimEnd('.').lowercase()
        if (host.isEmpty()) return true
        return host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
    }

    /**
     * Parses a numeric IP literal (IPv4 including decimal/hex/octal/shorthand forms, or IPv6
     * with or without brackets/zone ID) without performing a DNS lookup, returning `null` for
     * domain names.
     */
    fun parseIpLiteralOrNull(rawHost: String): InetAddress? {
        val cleaned = rawHost.trim().removePrefix("[").removeSuffix("]")
        if (cleaned.isEmpty()) return null
        if (cleaned.contains(':')) {
            val withoutZone = cleaned.substringBefore('%')
            return runCatching { InetAddress.getByName(withoutZone) }.getOrNull()
        }
        return parseIpv4LiteralOrNull(cleaned)
    }

    private fun parseIpv4LiteralOrNull(raw: String): InetAddress? {
        val host = raw.trimEnd('.')
        if (host.isEmpty()) return null
        val parts = host.split('.')
        if (parts.size !in 1..4) return null
        val values = LongArray(parts.size)
        for (i in parts.indices) {
            val v = parseIpv4Part(parts[i]) ?: return null
            if (v < 0L) return null
            values[i] = v
        }
        val lastIdx = values.lastIndex
        for (i in 0 until lastIdx) {
            if (values[i] > 0xFFL) return null
        }
        val lastMax = when (parts.size) {
            1 -> 0xFFFF_FFFFL
            2 -> 0x00FF_FFFFL
            3 -> 0x0000_FFFFL
            else -> 0xFFL
        }
        if (values[lastIdx] > lastMax) return null

        var addr = values[lastIdx]
        for (i in 0 until lastIdx) {
            addr = addr or (values[i] shl (8 * (3 - i)))
        }
        val octets = byteArrayOf(
            ((addr ushr 24) and 0xFFL).toByte(),
            ((addr ushr 16) and 0xFFL).toByte(),
            ((addr ushr 8) and 0xFFL).toByte(),
            (addr and 0xFFL).toByte(),
        )
        return runCatching { InetAddress.getByAddress(octets) }.getOrNull()
    }

    private fun parseIpv4Part(part: String): Long? {
        if (part.isEmpty()) return null
        return when {
            part.startsWith("0x", ignoreCase = true) -> {
                val hex = part.substring(2)
                if (hex.isEmpty()) null else hex.toLongOrNull(16)
            }
            part.length > 1 && part[0] == '0' -> {
                if (part.all { it in '0'..'7' }) part.toLongOrNull(8) else null
            }
            else -> {
                if (part.all { it in '0'..'9' }) part.toLongOrNull(10) else null
            }
        }
    }

    /**
     * Synchronous host check without DNS resolution (safe for UI/Main thread).
     * Returns `true` if [rawHost] is a blocked hostname or a private/reserved IP literal.
     */
    fun isBlockedHostOrLiteral(rawHost: String): Boolean {
        if (isBlockedHostName(rawHost)) return true
        val literal = parseIpLiteralOrNull(rawHost) ?: return false
        return isPrivateOrReservedAddress(literal)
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

    /**
     * Suspend host check that fails closed (`true`) on blocked hostnames, private/reserved IPs,
     * empty DNS responses, DNS errors, or lookup timeouts.
     */
    suspend fun isHostBlockedForSsrf(
        host: String,
        dnsResolver: (String) -> Array<InetAddress> = DEFAULT_DNS_RESOLVER,
        timeoutMs: Long = DNS_LOOKUP_TIMEOUT_MS,
    ): Boolean {
        if (isBlockedHostName(host)) return true
        parseIpLiteralOrNull(host)?.let { literalAddress ->
            return isPrivateOrReservedAddress(literalAddress)
        }
        val resolved = withTimeoutOrNull(timeoutMs) {
            try {
                runInterruptible(Dispatchers.IO) { dnsResolver(host) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } ?: return true
        if (resolved.isEmpty()) return true
        return resolved.any { isPrivateOrReservedAddress(it) }
    }

    /**
     * Applies SSRF-hardened [Dns], request validation, and per-hop/redirect network validation
     * to [builder].
     */
    fun applyTo(
        builder: OkHttpClient.Builder,
        dnsResolver: (String) -> Array<InetAddress> = DEFAULT_DNS_RESOLVER,
    ): OkHttpClient.Builder = builder
        .dns(SsrfDns(dnsResolver))
        .addInterceptor(SsrfRequestInterceptor(dnsResolver))
        .addNetworkInterceptor(SsrfNetworkInterceptor(dnsResolver))

    /**
     * Returns an SSRF-guarded [OkHttpClient] sharing [client]'s pool/cache/dispatcher, or
     * [client] directly when [allowPrivateNetworkHosts] is `true` (tests only) or when
     * [client] is already guarded with the default resolver.
     */
    fun guardClient(
        client: OkHttpClient,
        allowPrivateNetworkHosts: Boolean = false,
        dnsResolver: (String) -> Array<InetAddress> = DEFAULT_DNS_RESOLVER,
    ): OkHttpClient {
        if (allowPrivateNetworkHosts) return client
        val alreadyGuarded = dnsResolver === DEFAULT_DNS_RESOLVER &&
            (client.dns as? SsrfDns)?.usesDefaultResolver == true &&
            client.interceptors.any { it is SsrfRequestInterceptor } &&
            client.networkInterceptors.any { it is SsrfNetworkInterceptor }
        if (alreadyGuarded) return client
        val builder = client.newBuilder()
        builder.interceptors().removeAll { it is SsrfRequestInterceptor }
        builder.networkInterceptors().removeAll { it is SsrfNetworkInterceptor }
        return applyTo(builder, dnsResolver).build()
    }

    internal fun validateHttpUrl(
        url: HttpUrl,
        dnsResolver: (String) -> Array<InetAddress>,
    ) {
        if (url.scheme != "http" && url.scheme != "https") {
            throw BlockedHostException(url.host.ifBlank { url.scheme })
        }
        validateHost(url.host, dnsResolver)
    }

    internal fun validateHost(
        host: String,
        dnsResolver: (String) -> Array<InetAddress>,
    ) {
        if (isBlockedHostName(host)) {
            throw BlockedHostException(host)
        }
        parseIpLiteralOrNull(host)?.let { literal ->
            if (isPrivateOrReservedAddress(literal)) {
                throw BlockedHostException(host)
            }
            return
        }
        val resolved = try {
            dnsResolver(host)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw UnknownHostException("Unable to resolve host '$host'").apply { initCause(e) }
        }
        if (resolved.isEmpty()) {
            throw UnknownHostException("Unable to resolve host '$host'")
        }
        if (resolved.any { isPrivateOrReservedAddress(it) }) {
            throw BlockedHostException(host)
        }
    }

    private fun isPrivateOrReservedIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        return when {
            b0 == 0 -> true // 0.0.0.0/8 (this network)
            b0 == 10 -> true // 10.0.0.0/8 (RFC 1918)
            b0 == 100 && (b1 and 0xC0) == 64 -> true // 100.64.0.0/10 (CGNAT)
            b0 == 127 -> true // 127.0.0.0/8 (loopback)
            b0 == 169 && b1 == 254 -> true // 169.254.0.0/16 (link-local / cloud metadata)
            b0 == 172 && (b1 and 0xF0) == 16 -> true // 172.16.0.0/12 (RFC 1918)
            b0 == 192 && b1 == 0 && b2 == 0 -> true // 192.0.0.0/24 (IETF protocol assignments)
            b0 == 192 && b1 == 168 -> true // 192.168.0.0/16 (RFC 1918)
            b0 == 198 && (b1 and 0xFE) == 18 -> true // 198.18.0.0/15 (benchmarking)
            (b0 and 0xF0) == 224 -> true // 224.0.0.0/4 (multicast)
            (b0 and 0xF0) == 240 -> true // 240.0.0.0/4 (reserved / broadcast)
            else -> false
        }
    }

    private fun isPrivateOrReservedIpv6(bytes: ByteArray): Boolean {
        if (bytes.size != 16) return true
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        val b4 = bytes[4].toInt() and 0xFF
        val b5 = bytes[5].toInt() and 0xFF
        val b8 = bytes[8].toInt() and 0xFF
        val b9 = bytes[9].toInt() and 0xFF
        val b10 = bytes[10].toInt() and 0xFF
        val b11 = bytes[11].toInt() and 0xFF

        // ::/96 — unspecified (::), loopback (::1), and deprecated IPv4-compatible IPv6
        if (allZero(bytes, 0, 12)) return true
        // ::ffff:0:0/96 — IPv4-mapped IPv6
        if (allZero(bytes, 0, 10) && b10 == 0xFF && b11 == 0xFF) {
            return isPrivateOrReservedIpv4(bytes.copyOfRange(12, 16))
        }
        // ::ffff:0:0:0/96 — IPv4-translated IPv6 (RFC 2765)
        if (allZero(bytes, 0, 8) && b8 == 0xFF && b9 == 0xFF && b10 == 0x00 && b11 == 0x00) {
            return true
        }
        // 64:ff9b::/96 — NAT64 Well-Known Prefix (RFC 6052)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B && allZero(bytes, 4, 12)) {
            return true
        }
        // 64:ff9b:1::/48 — NAT64 Local-Use Prefix (RFC 8215)
        if (b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B && b4 == 0x00 && b5 == 0x01) {
            return true
        }
        // 100::/64 — Discard-Only Address Block (RFC 6666)
        if (b0 == 0x01 && b1 == 0x00 && allZero(bytes, 2, 8)) {
            return true
        }
        // 2001::/32 — Teredo tunneling (RFC 4380)
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00) {
            return true
        }
        // 2002::/16 — 6to4 tunneling (RFC 3056)
        if (b0 == 0x20 && b1 == 0x02) {
            return true
        }
        return when {
            (b0 and 0xFE) == 0xFC -> true // fc00::/7 (unique local)
            b0 == 0xFE && (b1 and 0xC0) == 0x80 -> true // fe80::/10 (link-local)
            b0 == 0xFF -> true // ff00::/8 (multicast)
            else -> false
        }
    }

    private fun allZero(bytes: ByteArray, fromInclusive: Int, toExclusive: Int): Boolean {
        for (i in fromInclusive until toExclusive) {
            if (bytes[i] != 0.toByte()) return false
        }
        return true
    }

    private class SsrfDns(
        private val dnsResolver: (String) -> Array<InetAddress>,
    ) : Dns {
        val usesDefaultResolver: Boolean
            get() = dnsResolver === DEFAULT_DNS_RESOLVER

        override fun lookup(hostname: String): List<InetAddress> {
            if (isBlockedHostName(hostname)) {
                throw BlockedHostException(hostname)
            }
            val resolved = try {
                dnsResolver(hostname)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw UnknownHostException("Unable to resolve host '$hostname'").apply { initCause(e) }
            }
            if (resolved.isEmpty()) {
                throw UnknownHostException("Unable to resolve host '$hostname'")
            }
            if (resolved.any { isPrivateOrReservedAddress(it) }) {
                throw BlockedHostException(hostname)
            }
            return resolved.toList()
        }
    }

    /**
     * Pre-connection check blocking direct IP literals, non-HTTP(S) schemes, and proxy-bypassed
     * private targets before OkHttp opens any socket or reads cache.
     */
    private class SsrfRequestInterceptor(
        private val dnsResolver: (String) -> Array<InetAddress>,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            validateHttpUrl(chain.request().url, dnsResolver)
            return chain.proceed(chain.request())
        }
    }

    /**
     * Per-hop network interceptor validating the connected peer IP (closing OkHttp's IP-literal
     * DNS skip and DNS rebinding), proxy targets, and every redirect `Location` before follow-up.
     */
    private class SsrfNetworkInterceptor(
        private val dnsResolver: (String) -> Array<InetAddress>,
    ) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val url = request.url
            if (url.scheme != "http" && url.scheme != "https") {
                throw BlockedHostException(url.host.ifBlank { url.scheme })
            }
            if (isBlockedHostOrLiteral(url.host)) {
                throw BlockedHostException(url.host)
            }

            val connection = chain.connection()
            val proxyType = connection?.route()?.proxy?.type()
            if (proxyType != null && proxyType != Proxy.Type.DIRECT) {
                // System HTTP/SOCKS proxies skip OkHttp's Dns.lookup; validate target host explicitly.
                validateHost(url.host, dnsResolver)
            } else {
                val peerAddress = connection?.socket()?.inetAddress
                    ?: connection?.route()?.socketAddress?.address
                if (peerAddress != null && isPrivateOrReservedAddress(peerAddress)) {
                    throw BlockedHostException(url.host)
                }
            }

            val response = chain.proceed(request)
            if (response.isRedirect) {
                val location = response.header("Location")
                if (!location.isNullOrBlank()) {
                    val redirectUrl = url.resolve(location)
                    if (redirectUrl == null) {
                        response.close()
                        throw BlockedHostException(location)
                    }
                    try {
                        validateHttpUrl(redirectUrl, dnsResolver)
                    } catch (e: IOException) {
                        response.close()
                        throw e
                    }
                }
            }
            return response
        }
    }
}
