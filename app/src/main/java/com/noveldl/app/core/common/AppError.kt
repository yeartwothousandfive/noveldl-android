package com.noveldl.app.core.common

import com.noveldl.app.core.plugin.model.PluginRuntimeException
import java.io.IOException

/**
 * Unified error model exposed across service → UI boundaries so ViewModels and
 * screens handle failures consistently without depending on plugin-runtime exceptions.
 */
sealed class AppError(
    override val message: String,
    override val cause: Throwable? = null,
) : Exception(message, cause) {

    class Cloudflare(
        val challengeUrl: String,
        message: String,
        cause: Throwable? = null,
    ) : AppError(message, cause)

    class Network(
        val httpStatus: Int? = null,
        message: String,
        cause: Throwable? = null,
    ) : AppError(message, cause)

    class Plugin(
        val code: String? = null,
        message: String,
        cause: Throwable? = null,
    ) : AppError(message, cause)

    class Unknown(
        message: String,
        cause: Throwable? = null,
    ) : AppError(message, cause)

    val isCloudflareChallenge: Boolean
        get() = this is Cloudflare

    fun challengeUrlOr(fallback: String): String =
        (this as? Cloudflare)?.challengeUrl?.takeIf { it.isNotBlank() } ?: fallback

    companion object {
        fun fromThrowable(
            error: Throwable,
            fallbackMessage: String = "Unexpected error",
            fallbackChallengeUrl: String = "",
        ): AppError = when (error) {
            is AppError -> error
            is PluginRuntimeException -> when {
                error.isCloudflareChallenge -> Cloudflare(
                    challengeUrl = error.url?.takeIf { it.isNotBlank() } ?: fallbackChallengeUrl,
                    message = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage,
                    cause = error,
                )
                error.httpStatus != null -> Network(
                    httpStatus = error.httpStatus,
                    message = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage,
                    cause = error,
                )
                else -> Plugin(
                    code = error.code,
                    message = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage,
                    cause = error,
                )
            }
            is IOException -> Network(
                httpStatus = null,
                message = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage,
                cause = error,
            )
            else -> Unknown(
                message = error.message?.takeIf { it.isNotBlank() } ?: fallbackMessage,
                cause = error,
            )
        }
    }
}
