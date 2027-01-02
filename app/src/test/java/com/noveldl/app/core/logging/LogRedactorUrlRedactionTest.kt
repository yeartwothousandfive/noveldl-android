package com.noveldl.app.core.logging

import com.noveldl.app.testing.TestContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogRedactorUrlRedactionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun redactsUrlTokensCredentialsAndJwtWhilePreservingHostAndReadablePath() {
        val jwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"
        val raw = buildString {
            appendLine("Fetching https://reader.example.com/novel/star-forge?token=tok_secret_1&api_key=ak_999&page=3")
            appendLine("Auth url https://user:superpass@reader.example.com/session/sess_abc123/chapter/1")
            appendLine("Signed path https://cdn.example.com/a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6/ch-1.html")
            appendLine("JWT header $jwt")
        }

        val redacted = LogRedactor.redact(raw)

        assertFalse(redacted.contains("tok_secret_1"))
        assertFalse(redacted.contains("ak_999"))
        assertFalse(redacted.contains("superpass"))
        assertFalse(redacted.contains("sess_abc123"))
        assertFalse(redacted.contains("a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6"))
        assertFalse(redacted.contains("SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c"))

        assertTrue(redacted.contains("https://reader.example.com/novel/star-forge"))
        assertTrue(redacted.contains("page=3"))
        assertTrue(redacted.contains("https://[REDACTED]@reader.example.com/session/[REDACTED]/chapter/1"))
        assertTrue(redacted.contains("https://cdn.example.com/[REDACTED]/ch-1.html"))
    }

    @Test
    fun exportStripsPluginJsStacksWhileKeepingJvmErrors() {
        val logger = AppLogger(TestContext(tempFolder.newFolder("logs")))
        logger.e(
            "Browse",
            "Plugin browse error [search]: Failed to fetch https://reader.example.com/search?access_token=secret999\n" +
                "JS stack:\n" +
                "    at searchNovels (plugin.js:42:11)\n" +
                "    at <eval> (noveldl-bootstrap.js:120:5)",
            IllegalStateException("upstream failed"),
        )

        val exportFile = logger.writeExportFile()
        val exported = exportFile.readText()

        assertFalse(exported.contains("secret999"))
        assertFalse(exported.contains("plugin.js:42:11"))
        assertFalse(exported.contains("noveldl-bootstrap.js:120:5"))
        assertTrue(exported.contains("[plugin JS stack redacted]"))
        assertTrue(exported.contains("IllegalStateException: upstream failed"))
        assertTrue(exported.contains("https://reader.example.com/search?access_token=[REDACTED]"))
    }

    @Test
    fun redactsAuthHeadersApiKeyCamelCaseJsonFragmentSecretsAndSessionCookies() {
        val raw = buildString {
            appendLine("Authorization: Basic dXNlcjpwYXNzMTIz")
            appendLine("Authorization: Token tok_header_999")
            appendLine("Authorization: ApiKey ak_header_888")
            appendLine("X-API-Key: xak_secret_777")
            appendLine("""{"apiKey":"ck_1","accessToken":"at_2","refreshToken":"rt_3","clientSecret":"cs_4","title":"Safe"}""")
            appendLine("Redirect https://reader.example.com/cb#access_token=frag_at_5&state=ok")
            appendLine("Cookies inline: __cf_bm=bm_secret; PHPSESSID=php_secret; JSESSIONID=js_secret; connect.sid=s%3Aconn_secret")
        }

        val redacted = LogRedactor.redact(raw)

        for (secret in listOf(
            "dXNlcjpwYXNzMTIz",
            "tok_header_999",
            "ak_header_888",
            "xak_secret_777",
            "ck_1",
            "at_2",
            "rt_3",
            "cs_4",
            "frag_at_5",
            "bm_secret",
            "php_secret",
            "js_secret",
            "conn_secret",
        )) {
            assertFalse("Expected secret '$secret' to be redacted", redacted.contains(secret))
        }
        assertTrue(redacted.contains("Authorization: Basic [REDACTED]"))
        assertTrue(redacted.contains("X-API-Key: [REDACTED]"))
        assertTrue(redacted.contains(""""title":"Safe""""))
        assertTrue(redacted.contains("#access_token=[REDACTED]&state=ok"))
    }
}
