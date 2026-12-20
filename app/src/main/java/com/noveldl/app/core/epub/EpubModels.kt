package com.noveldl.app.core.epub

/**
 * Metadata embedded into the EPUB 3 package document (`OEBPS/content.opf`) and title page.
 */
data class EpubMetadata(
    val identifier: String,
    val title: String,
    val seriesTitle: String? = null,
    val volumeIndex: Int = 1,
    val totalVolumes: Int = 1,
    val author: String? = null,
    val artist: String? = null,
    val summary: String? = null,
    val genres: List<String> = emptyList(),
    val status: String? = null,
    val language: String = "en",
    val sourceName: String = "",
    val sourceUrl: String = "",
    val chapterRangeLabel: String = "",
    val publisher: String = "NovelDL",
    val modifiedAtEpochMs: Long = System.currentTimeMillis(),
)

/**
 * Lightweight descriptor for a single chapter to be streamed into the EPUB builder.
 */
data class EpubChapterInput(
    val orderIndex: Int,
    val sourceChapterIndex: Int,
    val title: String,
    val chapterUrl: String = "",
    val releaseTime: String? = null,
)

/**
 * Binary image payload with detected MIME type and file extension.
 */
data class EpubImageAsset(
    val bytes: ByteArray,
    val mimeType: String,
    val extension: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EpubImageAsset) return false
        return mimeType == other.mimeType &&
            extension == other.extension &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + extension.hashCode()
        return result
    }
}

/**
 * Planned EPUB volume produced by [EpubVolumePlanner].
 */
data class EpubVolumePlan(
    val volumeIndex: Int,
    val totalVolumes: Int,
    val volumeTitle: String,
    val fileName: String,
    val chapterRangeLabel: String,
    val chapters: List<EpubChapterInput>,
)

/**
 * Summary returned after writing an EPUB 3 archive.
 */
data class EpubBuildResult(
    val chapterCount: Int,
    val embeddedImageCount: Int,
    val hasCover: Boolean,
    val sizeBytes: Long,
)

/**
 * Maps human-readable plugin language strings (e.g. "English", "Japanese", "Chinese")
 * or ISO codes into valid BCP-47 language tags required by EPUB 3 `dc:language`.
 */
object LanguageCodeMapper {
    private val KNOWN_NAMES = mapOf(
        "english" to "en",
        "en" to "en",
        "chinese" to "zh",
        "chinese (simplified)" to "zh-CN",
        "chinese (traditional)" to "zh-TW",
        "zh" to "zh",
        "japanese" to "ja",
        "ja" to "ja",
        "jp" to "ja",
        "korean" to "ko",
        "ko" to "ko",
        "kr" to "ko",
        "indonesian" to "id",
        "bahasa indonesia" to "id",
        "id" to "id",
        "spanish" to "es",
        "español" to "es",
        "es" to "es",
        "french" to "fr",
        "français" to "fr",
        "fr" to "fr",
        "german" to "de",
        "deutsch" to "de",
        "de" to "de",
        "portuguese" to "pt",
        "português" to "pt",
        "portuguese (brazil)" to "pt-BR",
        "pt" to "pt",
        "russian" to "ru",
        "русский" to "ru",
        "ru" to "ru",
        "vietnamese" to "vi",
        "tiếng việt" to "vi",
        "vi" to "vi",
        "arabic" to "ar",
        "ar" to "ar",
        "thai" to "th",
        "th" to "th",
        "turkish" to "tr",
        "türkçe" to "tr",
        "tr" to "tr",
        "italian" to "it",
        "italiano" to "it",
        "it" to "it",
        "polish" to "pl",
        "polski" to "pl",
        "pl" to "pl",
        "ukrainian" to "uk",
        "uk" to "uk",
        "filipino" to "fil",
        "tagalog" to "tl",
        "dutch" to "nl",
        "nl" to "nl",
    )

    private val BCP47_PATTERN = Regex("^[a-zA-Z]{2,3}(-[a-zA-Z0-9]{2,8})*$")

    fun toBcp47(rawLanguage: String?): String {
        val cleaned = rawLanguage?.trim().orEmpty()
        if (cleaned.isEmpty()) return "en"
        val lower = cleaned.lowercase()
        KNOWN_NAMES[lower]?.let { return it }
        val primaryToken = lower.substringBefore(',').substringBefore(';').trim()
        KNOWN_NAMES[primaryToken]?.let { return it }
        if (BCP47_PATTERN.matches(cleaned)) {
            return cleaned
        }
        return "en"
    }
}
