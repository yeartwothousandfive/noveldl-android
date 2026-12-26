package com.noveldl.app.core.plugin.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Entry schema for LNReader-compatible `plugins.min.json` repository manifests.
 */
@Serializable
data class PluginManifestItem(
    val id: String,
    val name: String,
    val site: String,
    val lang: String = "Unknown",
    val version: String = "0.0.0",
    val url: String,
    val iconUrl: String = "",
    @SerialName("customJS")
    val customJs: String? = null,
    @SerialName("customCSS")
    val customCss: String? = null,
    val signature: String? = null,
)

@Serializable
data class PluginMetadata(
    val id: String,
    val name: String,
    val site: String,
    val version: String = "0.0.0",
    val icon: String = "",
    val hasParsePage: Boolean = false,
    val hasFilters: Boolean = false,
)

@Serializable
data class NovelItem(
    val name: String = "",
    val path: String = "",
    val cover: String? = null,
)

@Serializable
data class PaginatedNovels(
    val items: List<NovelItem> = emptyList(),
    val hasMorePages: Boolean = false,
    val pageNo: Int = 1,
    val totalPages: Int? = null,
    val hasExplicitPaginationSignal: Boolean = false,
)

@Serializable
data class ChapterItem(
    val name: String = "",
    val path: String = "",
    val releaseTime: String? = null,
    val chapterNumber: Double? = null,
    val page: String? = null,
)

@Serializable
data class SourceNovel(
    val name: String = "",
    val path: String = "",
    val cover: String? = null,
    val genres: String? = null,
    val summary: String? = null,
    val author: String? = null,
    val artist: String? = null,
    val status: String? = null,
    val rating: Double? = null,
    val ratingCount: Int? = null,
    val totalPages: Int? = null,
    val chapters: List<ChapterItem> = emptyList(),
)

@Serializable
data class SourcePage(
    val chapters: List<ChapterItem> = emptyList(),
)

data class PopularNovelsOptions(
    val showLatestNovels: Boolean = false,
    val filtersJson: String? = null,
)

class PluginRuntimeException(
    message: String,
    val code: String? = null,
    val httpStatus: Int? = null,
    val url: String? = null,
    val jsStack: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    val isCloudflareChallenge: Boolean
        get() = httpStatus == 403 || httpStatus == 503 ||
            code?.contains("Cloudflare", ignoreCase = true) == true ||
            code?.contains("Captcha", ignoreCase = true) == true
}
