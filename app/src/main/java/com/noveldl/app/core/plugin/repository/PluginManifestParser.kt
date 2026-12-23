package com.noveldl.app.core.plugin.repository

import com.noveldl.app.core.plugin.model.PluginManifestItem
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Validates, normalizes, and parses LNReader-compatible `plugins.min.json` repository manifests.
 */
object PluginManifestParser {

    private val GITHUB_BLOB_REGEX =
        Regex("^https?://github\\.com/([^/]+)/([^/]+)/blob/(.+)$", RegexOption.IGNORE_CASE)
    private val GITHUB_RAW_REGEX =
        Regex("^https?://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/.+$", RegexOption.IGNORE_CASE)

    /**
     * Validates that [rawUrl] is an HTTP(S) URL and rewrites GitHub web `blob` URLs
     * into their corresponding `raw.githubusercontent.com` download URLs.
     */
    fun normalizeRepositoryUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        require(trimmed.isNotEmpty()) { "Repository URL cannot be empty." }

        val rewritten = GITHUB_BLOB_REGEX.matchEntire(trimmed)?.let { match ->
            val owner = match.groupValues[1]
            val repo = match.groupValues[2]
            val rest = match.groupValues[3]
            "https://raw.githubusercontent.com/$owner/$repo/$rest"
        } ?: trimmed

        val parsed = rewritten.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid repository URL.")
        require(parsed.scheme == "http" || parsed.scheme == "https") {
            "Repository URL must use http:// or https://."
        }
        return parsed.toString()
    }

    fun deriveRepositoryName(url: String, customName: String? = null): String {
        val explicit = customName?.trim().orEmpty()
        if (explicit.isNotEmpty()) return explicit

        GITHUB_RAW_REGEX.matchEntire(url)?.let { match ->
            return "${match.groupValues[1]}/${match.groupValues[2]}"
        }
        val parsed = url.toHttpUrlOrNull()
        return parsed?.host ?: url
    }

    fun parseManifest(rawJson: String, json: Json): List<PluginManifestItem> {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "Repository manifest is empty." }

        val items = try {
            json.decodeFromString<List<PluginManifestItem>>(trimmed)
        } catch (e: Exception) {
            throw IllegalArgumentException(
                "Invalid plugins.min.json manifest format: ${e.message}",
                e,
            )
        }

        val byId = LinkedHashMap<String, PluginManifestItem>()
        for (item in items) {
            val id = item.id.trim()
            val name = item.name.trim()
            val scriptUrl = item.url.trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val parsedScriptUrl = scriptUrl.toHttpUrlOrNull() ?: continue
            if (parsedScriptUrl.scheme != "http" && parsedScriptUrl.scheme != "https") continue

            val cleaned = item.copy(
                id = id,
                name = name,
                site = item.site.trim(),
                lang = item.lang.trim().ifEmpty { "Unknown" },
                version = item.version.trim().ifEmpty { "0.0.0" },
                url = parsedScriptUrl.toString(),
                iconUrl = item.iconUrl.trim().takeIf { icon ->
                    icon.isEmpty() || icon.toHttpUrlOrNull() != null
                }.orEmpty(),
                signature = item.signature,
            )
            val existing = byId[id]
            if (existing == null || PluginVersionComparator.isNewer(cleaned.version, existing.version)) {
                byId[id] = cleaned
            }
        }
        return byId.values.toList()
    }
}
