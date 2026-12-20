package com.noveldl.app.core.network

/**
 * Metadata captured when an HTTP response looks like a Cloudflare / anti-bot challenge
 * that requires user verification in the in-app WebView.
 */
data class ChallengeSignal(
    val url: String,
    val httpStatus: Int,
    val reason: String,
)

/**
 * Pure heuristic detector for Cloudflare / bot-verification HTTP responses and page titles.
 */
object CloudflareDetector {

    private const val MAX_BODY_SCAN_CHARS = 16_384

    private val CHALLENGE_TITLES = setOf(
        "just a moment...",
        "one moment...",
        "un instant...",
        "attention required! | cloudflare",
        "bot verification",
        "you are being redirected...",
        "redirecting...",
        "ddos-guard",
        "checking your browser",
        "please wait...",
    )

    private val CHALLENGE_BODY_MARKERS = listOf(
        "cf-turnstile",
        "cf_chl_opt",
        "challenge-platform",
        "_cf_chl_tk",
        "cf-browser-verification",
        "enable javascript and cookies to continue",
        "checking if the site connection is secure",
        "ddos-guard",
    )

    private val TITLE_REGEX = Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE)

    fun detectChallenge(
        url: String,
        statusCode: Int,
        headers: Map<String, String>,
        body: String,
    ): ChallengeSignal? {
        val cfMitigated = headers.entries.firstOrNull {
            it.key.equals("cf-mitigated", ignoreCase = true)
        }?.value
        if (cfMitigated != null && cfMitigated.contains("challenge", ignoreCase = true)) {
            return ChallengeSignal(
                url = url,
                httpStatus = statusCode,
                reason = "Cloudflare cf-mitigated challenge header",
            )
        }

        val serverHeader = headers.entries.firstOrNull {
            it.key.equals("server", ignoreCase = true)
        }?.value.orEmpty()
        val isCloudflareServer = serverHeader.contains("cloudflare", ignoreCase = true)

        val snippet = if (body.length > MAX_BODY_SCAN_CHARS) {
            body.substring(0, MAX_BODY_SCAN_CHARS)
        } else {
            body
        }
        val lowerSnippet = snippet.lowercase()
        val title = TITLE_REGEX.find(snippet)?.groupValues?.getOrNull(1)?.trim()

        val hasChallengeTitle = isChallengePageTitle(title)
        val hasChallengeMarker = CHALLENGE_BODY_MARKERS.any { lowerSnippet.contains(it) }

        return when {
            (statusCode == 403 || statusCode == 503) &&
                (isCloudflareServer || hasChallengeTitle || hasChallengeMarker) -> {
                ChallengeSignal(
                    url = url,
                    httpStatus = statusCode,
                    reason = "HTTP $statusCode Cloudflare/bot challenge",
                )
            }

            hasChallengeTitle || hasChallengeMarker -> {
                ChallengeSignal(
                    url = url,
                    httpStatus = if (statusCode == 200) 403 else statusCode,
                    reason = "Challenge markup detected in response",
                )
            }

            else -> null
        }
    }

    fun isChallengePageTitle(title: String?): Boolean {
        val normalized = title?.trim()?.lowercase().orEmpty()
        if (normalized.isEmpty()) return false
        return normalized in CHALLENGE_TITLES ||
            normalized.startsWith("just a moment") ||
            (normalized.contains("attention required") && normalized.contains("cloudflare"))
    }
}
