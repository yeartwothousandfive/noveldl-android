package com.noveldl.app.core.epub

data class DetectedImageFormat(
    val mimeType: String,
    val extension: String,
)

/**
 * Identifies EPUB-compatible image formats (JPEG, PNG, GIF, WebP) primarily from magic bytes,
 * falling back to HTTP Content-Type headers when needed.
 */
object ImageFormatDetector {

    val JPEG = DetectedImageFormat(mimeType = "image/jpeg", extension = "jpg")
    val PNG = DetectedImageFormat(mimeType = "image/png", extension = "png")
    val GIF = DetectedImageFormat(mimeType = "image/gif", extension = "gif")
    val WEBP = DetectedImageFormat(mimeType = "image/webp", extension = "webp")

    fun detect(
        bytes: ByteArray,
        contentTypeHeader: String? = null,
    ): DetectedImageFormat? {
        if (bytes.size < 4) return null

        // JPEG: FF D8 FF
        if (
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF
        ) {
            return JPEG
        }

        // PNG: 89 50 4E 47 0D 0A 1A 0A
        if (
            bytes.size >= 8 &&
            (bytes[0].toInt() and 0xFF) == 0x89 &&
            bytes[1].toInt() == 0x50 &&
            bytes[2].toInt() == 0x4E &&
            bytes[3].toInt() == 0x47 &&
            bytes[4].toInt() == 0x0D &&
            bytes[5].toInt() == 0x0A &&
            bytes[6].toInt() == 0x1A &&
            bytes[7].toInt() == 0x0A
        ) {
            return PNG
        }

        // GIF: "GIF87a" or "GIF89a"
        if (
            bytes.size >= 6 &&
            bytes[0].toInt() == 'G'.code &&
            bytes[1].toInt() == 'I'.code &&
            bytes[2].toInt() == 'F'.code &&
            bytes[3].toInt() == '8'.code &&
            (bytes[4].toInt() == '7'.code || bytes[4].toInt() == '9'.code) &&
            bytes[5].toInt() == 'a'.code
        ) {
            return GIF
        }

        // WebP: "RIFF" .... "WEBP"
        if (
            bytes.size >= 12 &&
            bytes[0].toInt() == 'R'.code &&
            bytes[1].toInt() == 'I'.code &&
            bytes[2].toInt() == 'F'.code &&
            bytes[3].toInt() == 'F'.code &&
            bytes[8].toInt() == 'W'.code &&
            bytes[9].toInt() == 'E'.code &&
            bytes[10].toInt() == 'B'.code &&
            bytes[11].toInt() == 'P'.code
        ) {
            return WEBP
        }

        // Reject obvious HTML/text error pages masquerading as images
        val headSnippet = bytes.copyOfRange(0, minOf(bytes.size, 64))
            .toString(Charsets.UTF_8)
            .trimStart()
            .lowercase()
        if (
            headSnippet.startsWith("<!doctype") ||
            headSnippet.startsWith("<html") ||
            headSnippet.startsWith("<svg") ||
            headSnippet.startsWith("<?xml")
        ) {
            return null
        }

        return fromContentType(contentTypeHeader)
    }

    fun fromContentType(contentTypeHeader: String?): DetectedImageFormat? {
        val mime = contentTypeHeader
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            .orEmpty()
        return when (mime) {
            "image/jpeg", "image/jpg", "image/pjpeg" -> JPEG
            "image/png" -> PNG
            "image/gif" -> GIF
            "image/webp" -> WEBP
            else -> null
        }
    }

    fun fromExtension(extension: String): DetectedImageFormat? =
        when (extension.trim().lowercase().removePrefix(".")) {
            "jpg", "jpeg" -> JPEG
            "png" -> PNG
            "gif" -> GIF
            "webp" -> WEBP
            else -> null
        }
}
