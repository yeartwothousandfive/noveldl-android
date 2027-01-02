package com.noveldl.app.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Serializable
data class StoredCookie(
    val name: String,
    val value: String,
    val expiresAt: Long,
    val domain: String,
    val path: String,
    val secure: Boolean,
    val httpOnly: Boolean,
    val hostOnly: Boolean,
) {
    fun toOkHttpCookie(): Cookie? = runCatching {
        Cookie.Builder()
            .name(name)
            .value(value)
            .expiresAt(expiresAt)
            .path(path)
            .apply {
                if (hostOnly) hostOnlyDomain(domain) else domain(domain)
                if (secure) secure()
                if (httpOnly) httpOnly()
            }
            .build()
    }.getOrNull()

    companion object {
        fun from(cookie: Cookie): StoredCookie = StoredCookie(
            name = cookie.name,
            value = cookie.value,
            expiresAt = cookie.expiresAt,
            domain = cookie.domain,
            path = cookie.path,
            secure = cookie.secure,
            httpOnly = cookie.httpOnly,
            hostOnly = cookie.hostOnly,
        )
    }
}

interface CookiePersistence {
    fun load(): List<StoredCookie>
    fun save(cookies: List<StoredCookie>)
}

class InMemoryCookiePersistence : CookiePersistence {
    private var snapshot: List<StoredCookie> = emptyList()

    override fun load(): List<StoredCookie> = snapshot

    override fun save(cookies: List<StoredCookie>) {
        snapshot = cookies
    }
}

/**
 * Thread-safe persistent [CookieJar] shared between OkHttp plugin requests
 * and the in-app WebView Cloudflare verification helper.
 */
class PersistentCookieJar(
    private val persistence: CookiePersistence = InMemoryCookiePersistence(),
    private val clock: () -> Long = System::currentTimeMillis,
) : CookieJar {

    private data class CookieKey(
        val domain: String,
        val path: String,
        val name: String,
    )

    private val lock = Any()
    private val cookies = LinkedHashMap<CookieKey, Cookie>()

    init {
        val now = clock()
        persistence.load()
            .asSequence()
            .filter { it.expiresAt > now }
            .mapNotNull { it.toOkHttpCookie() }
            .forEach { cookie ->
                cookies[cookie.key()] = cookie
            }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        synchronized(lock) {
            val now = clock()
            for (cookie in cookies) {
                val key = cookie.key()
                if (cookie.expiresAt <= now) {
                    this.cookies.remove(key)
                } else {
                    this.cookies[key] = cookie
                }
            }
            persistLocked(now)
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        synchronized(lock) {
            val now = clock()
            // Partition cookies by (approximate) registrable domain so cookies from one
            // source are never attached to another source's requests (no cross-source
            // session/cf_clearance exfiltration).
            val urlPartition = registrableDomain(url.host)
            var removedExpired = false
            val matching = mutableListOf<Cookie>()
            val iterator = cookies.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val cookie = entry.value
                if (cookie.expiresAt <= now) {
                    iterator.remove()
                    removedExpired = true
                } else if (registrableDomain(cookie.domain) == urlPartition && cookie.matches(url)) {
                    matching += cookie
                }
            }
            if (removedExpired) {
                persistLocked(now)
            }
            return matching
        }
    }

    /**
     * Imports a raw `Cookie` header string (e.g. from `android.webkit.CookieManager.getCookie(url)`)
     * for [urlString] into the jar so subsequent OkHttp requests carry those cookies.
     *
     * Imported cookies are bound strictly as host-only cookies to [urlString]'s exact host.
     * Any explicit [cookieDomain] or `Domain=` attribute that does not exactly match the URL host
     * is rejected to prevent parent-domain or cross-host cookie leakage.
     */
    fun importCookieHeader(
        urlString: String,
        rawCookieHeader: String,
        cookieDomain: String? = null,
    ) {
        val url = urlString.toHttpUrlOrNull() ?: return
        if (rawCookieHeader.isBlank()) return
        if (cookieDomain != null) {
            val normalizedDomain = cookieDomain.trim().trimStart('.')
            if (!normalizedDomain.equals(url.host, ignoreCase = true)) {
                return
            }
        }
        val segments = rawCookieHeader.split(';')
        for (segment in segments) {
            val trimmed = segment.trim()
            val eq = trimmed.indexOf('=')
            if (eq <= 0) continue
            val attrName = trimmed.substring(0, eq).trim()
            if (attrName.equals("Domain", ignoreCase = true)) {
                val attrDomain = trimmed.substring(eq + 1).trim().trimStart('.')
                if (!attrDomain.equals(url.host, ignoreCase = true)) {
                    return
                }
            }
        }
        val parsed = segments
            .mapNotNull { segment ->
                val trimmed = segment.trim()
                val eq = trimmed.indexOf('=')
                if (eq <= 0) return@mapNotNull null
                val name = trimmed.substring(0, eq).trim()
                val value = trimmed.substring(eq + 1).trim()
                if (name.isEmpty() || name.lowercase() in RESERVED_COOKIE_ATTRIBUTES) {
                    return@mapNotNull null
                }
                runCatching {
                    Cookie.Builder()
                        .name(name)
                        .value(value)
                        .hostOnlyDomain(url.host)
                        .path("/")
                        .expiresAt(clock() + DEFAULT_WEBVIEW_COOKIE_TTL_MS)
                        .apply { if (url.isHttps) secure() }
                        .build()
                }.getOrNull()
            }
        if (parsed.isNotEmpty()) {
            saveFromResponse(url, parsed)
        }
    }

    /**
     * Returns whether a Cloudflare clearance cookie (`cf_clearance`) is currently stored for [urlString].
     */
    fun hasClearanceCookie(urlString: String): Boolean {
        val url = urlString.toHttpUrlOrNull() ?: return false
        return loadForRequest(url).any { cookie ->
            cookie.name.equals("cf_clearance", ignoreCase = true) && cookie.value.isNotBlank()
        }
    }

    /**
     * Returns a formatted `name=value; ...` Cookie header for [urlString], or empty string if none match.
     */
    fun cookieHeaderForUrl(urlString: String): String {
        val url = urlString.toHttpUrlOrNull() ?: return ""
        return loadForRequest(url).joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun clearForHost(host: String) {
        val normalized = host.lowercase()
        synchronized(lock) {
            val changed = cookies.entries.removeAll { (_, cookie) ->
                cookie.domain.equals(normalized, ignoreCase = true) ||
                    normalized.endsWith(".${cookie.domain.lowercase()}")
            }
            if (changed) {
                persistLocked(clock())
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            cookies.clear()
            persistence.save(emptyList())
        }
    }

    private fun persistLocked(now: Long) {
        val persistable = cookies.values
            .asSequence()
            .filter { it.persistent && it.expiresAt > now }
            .map { StoredCookie.from(it) }
            .toList()
        persistence.save(persistable)
    }

    private fun Cookie.key(): CookieKey = CookieKey(
        domain = domain.lowercase(),
        path = path,
        name = name,
    )

    companion object {
        private const val DEFAULT_WEBVIEW_COOKIE_TTL_MS = 24L * 60L * 60L * 1000L

        /**
         * Approximates the registrable domain (eTLD+1) without a public-suffix list: the last
         * two labels for domain-like hosts, the full host for IP addresses. Used to partition
         * cookies so one source cannot read another source's cookies.
         */
        fun registrableDomain(host: String): String {
            val labels = host.lowercase().split('.').filter { it.isNotEmpty() }
            return if (labels.size >= 2 && labels.any { !it.all { it.isDigit() } }) {
                labels.takeLast(2).joinToString(".")
            } else {
                host.lowercase()
            }
        }
        private val RESERVED_COOKIE_ATTRIBUTES = setOf(
            "domain",
            "path",
            "expires",
            "max-age",
            "samesite",
            "secure",
            "httponly",
            "priority",
            "partitioned",
        )
    }
}
