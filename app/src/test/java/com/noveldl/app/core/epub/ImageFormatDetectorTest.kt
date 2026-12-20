package com.noveldl.app.core.epub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ImageFormatDetectorTest {

    @Test
    fun detectsImageFormatsFromMagicBytes() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte())
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val gif = "GIF89a......".toByteArray(Charsets.US_ASCII)
        val webp = "RIFF1234WEBP".toByteArray(Charsets.US_ASCII)

        assertEquals(ImageFormatDetector.JPEG, ImageFormatDetector.detect(jpeg))
        assertEquals(ImageFormatDetector.PNG, ImageFormatDetector.detect(png))
        assertEquals(ImageFormatDetector.GIF, ImageFormatDetector.detect(gif))
        assertEquals(ImageFormatDetector.WEBP, ImageFormatDetector.detect(webp))
    }

    @Test
    fun rejectsHtmlErrorPagesEvenWithImageContentType() {
        val htmlBytes = "<!DOCTYPE html><html><body>403 Forbidden</body></html>".toByteArray()
        assertNull(ImageFormatDetector.detect(htmlBytes, contentTypeHeader = "image/jpeg"))
    }

    @Test
    fun mapsLanguageNamesToBcp47Tags() {
        assertEquals("en", LanguageCodeMapper.toBcp47("English"))
        assertEquals("ja", LanguageCodeMapper.toBcp47("Japanese"))
        assertEquals("zh", LanguageCodeMapper.toBcp47("Chinese"))
        assertEquals("ko", LanguageCodeMapper.toBcp47("Korean"))
        assertEquals("pt-BR", LanguageCodeMapper.toBcp47("pt-BR"))
        assertEquals("en", LanguageCodeMapper.toBcp47("Unknown"))
        assertEquals("en", LanguageCodeMapper.toBcp47(null))
    }
}
