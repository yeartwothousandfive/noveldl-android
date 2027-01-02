package com.noveldl.app.core.browse

import com.noveldl.app.BuildConfig
import com.noveldl.app.core.network.SsrfGuard
import com.noveldl.app.core.plugin.model.InstalledPlugin
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class MatchedNovelUrl(
    val plugin: InstalledPlugin,
    val novelPath: String,
    val normalizedUrl: String,
    val score: Int,
)

/**
 * Matches user-pasted novel URLs against installed LNReader plugins by host and base path,
 * and resolves relative novel/cover URLs cleanly.
 */
object NovelUrlMatcher {

    private val SCHEME_PREFIX_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*")
    private val BARE_HOST_REGEX = Regex("^[a-zA-Z0-9-]+(\\.[a-zA-Z0-9-]+)+(:\\d+)?(/.*)?$")

    /**
     * Parses and normalizes user-entered URL text. Prepends `https://` when a bare domain/path
     * is provided (e.g. `example.com/novel/foo`), and rejects non-HTTP(S) schemes.
     *
     * Localhost and private/reserved addresses are permitted only when [allowLocalhost] is `true`
     * (enabled by default in debug builds for local testing; blocked in release builds).
     */
    fun normalizeInputUrl(
        rawInput: String,
        allowLocalhost: Boolean = BuildConfig.DEBUG,
    ): HttpUrl? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val candidate = when {
            SCHEME_PREFIX_REGEX.matches(trimmed) -> trimmed
            BARE_HOST_REGEX.matches(trimmed) -> "https://$trimmed"
            else -> return null
        }

        val parsed = candidate.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.host.isBlank()) return null
        val isLocalhost = parsed.host.equals("localhost", ignoreCase = true) ||
            parsed.host.endsWith(".localhost", ignoreCase = true)
        if (isLocalhost) {
            return if (allowLocalhost) parsed else null
        }
        if (!allowLocalhost && SsrfGuard.isBlockedHostOrLiteral(parsed.host)) {
            return null
        }
        if (!parsed.host.contains('.') && SsrfGuard.parseIpLiteralOrNull(parsed.host) == null) {
            return null
        }
        return parsed
    }

    /**
     * Returns all installed plugins matching [rawUrl], ordered from most specific to least specific.
     */
    fun matchInstalledPlugins(
        rawUrl: String,
        installedPlugins: List<InstalledPlugin>,
    ): List<MatchedNovelUrl> {
        val targetUrl = normalizeInputUrl(rawUrl) ?: return emptyList()
        val targetHost = stripWww(targetUrl.host)
        val targetPath = targetUrl.encodedPath.ifEmpty { "/" }

        val matches = mutableListOf<MatchedNovelUrl>()
        for (plugin in installedPlugins) {
            val siteUrl = plugin.site.trim().toHttpUrlOrNull() ?: continue
            val siteHost = stripWww(siteUrl.host)

            val hostScore = when {
                targetUrl.host.equals(siteUrl.host, ignoreCase = true) -> 100
                targetHost.equals(siteHost, ignoreCase = true) -> 90
                targetHost.endsWith(".$siteHost", ignoreCase = true) ||
                    siteHost.endsWith(".$targetHost", ignoreCase = true) -> 60
                else -> 0
            }
            if (hostScore == 0) continue

            val siteBasePath = siteUrl.encodedPath.trimEnd('/')
            val pathScore = when {
                siteBasePath.isEmpty() -> 10
                targetPath.equals(siteBasePath, ignoreCase = true) ||
                    targetPath.startsWith("$siteBasePath/", ignoreCase = true) -> 30 + siteBasePath.length
                else -> -1
            }
            if (pathScore < 0) continue

            val novelPath = extractNovelPath(targetUrl, plugin.site)
            matches += MatchedNovelUrl(
                plugin = plugin,
                novelPath = novelPath,
                normalizedUrl = targetUrl.toString(),
                score = hostScore + pathScore,
            )
        }

        return matches.sortedWith(
            compareByDescending<MatchedNovelUrl> { it.score }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.plugin.name },
        )
    }

    /**
     * Extracts the plugin-relative `novelPath` (preserving query parameters) matching LNReader
     * plugin conventions based on whether [pluginSite] ends with a trailing slash.
     */
    fun extractNovelPath(novelUrl: HttpUrl, pluginSite: String): String {
        val trimmedSite = pluginSite.trim()
        val siteUrl = trimmedSite.toHttpUrlOrNull()
        val siteHasTrailingSlash = trimmedSite.endsWith("/")
        val siteBasePath = siteUrl?.encodedPath?.trimEnd('/').orEmpty()

        val rawPath = novelUrl.encodedPath.ifEmpty { "/" }
        val relativePath = if (
            siteBasePath.isNotEmpty() &&
            rawPath.startsWith(siteBasePath, ignoreCase = true)
        ) {
            rawPath.substring(siteBasePath.length).ifEmpty { "/" }
        } else {
            rawPath
        }

        val normalizedPath = if (siteHasTrailingSlash) {
            relativePath.trimStart('/')
        } else {
            if (relativePath.startsWith("/")) relativePath else "/$relativePath"
        }

        val query = novelUrl.encodedQuery
        return if (!query.isNullOrEmpty()) {
            "$normalizedPath?$query"
        } else {
            normalizedPath
        }
    }

    /**
     * Resolves a possibly-relative cover or page URL against [siteBase].
     * Returns `null` if [rawUrl] is blank or resolves to a non-HTTP(S) scheme.
     */
    fun resolveHttpUrl(rawUrl: String?, siteBase: String): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val direct = trimmed.toHttpUrlOrNull()
        if (direct != null) {
            return if (direct.scheme == "http" || direct.scheme == "https") direct.toString() else null
        }

        val base = siteBase.trim().toHttpUrlOrNull() ?: return null
        val resolved = when {
            trimmed.startsWith("//") -> "${base.scheme}:$trimmed".toHttpUrlOrNull()
            else -> base.resolve(trimmed)
        } ?: return null

        return if (resolved.scheme == "http" || resolved.scheme == "https") {
            resolved.toString()
        } else {
            null
        }
    }

    fun extractDisplayHost(url: String?): String {
        val parsed = url?.trim()?.toHttpUrlOrNull() ?: return url.orEmpty()
        return stripWww(parsed.host)
    }

    private fun stripWww(host: String): String {
        val lower = host.lowercase()
        return if (lower.startsWith("www.") && lower.length > 4) {
            lower.substring(4)
        } else {
            lower
        }
    }
}
