package com.noveldl.app.core.plugin.runtime

import kotlinx.coroutines.CoroutineDispatcher

/**
 * Runtime-agnostic JavaScript evaluation error raised by a [JsRuntimeHost].
 *
 * Engine implementations (e.g., [QuickJsHost]) wrap engine-specific exceptions into this type
 * so [LnReaderJsRuntime] and [PluginSession] do not depend on a specific JS engine's exception
 * hierarchy.
 */
class JsEvaluationException(
    message: String?,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * Thin abstraction over a sandboxed JavaScript execution engine (currently `quickjs-kt`).
 *
 * Isolates the rest of the plugin runtime from engine-specific APIs so future engine upgrades
 * or replacements only affect the host implementation.
 */
interface JsRuntimeHost : AutoCloseable {
    var memoryLimit: Long
    var maxStackSize: Long
    val isClosed: Boolean

    fun function(name: String, impl: (String) -> String)

    fun asyncFunction(name: String, impl: suspend (String) -> String)

    suspend fun evaluateScript(script: String, filename: String)

    suspend fun evaluateString(script: String, filename: String): String

    override fun close()
}

/**
 * Factory creating isolated [JsRuntimeHost] instances bound to a coroutine dispatcher.
 */
fun interface JsRuntimeHostFactory {
    fun create(jobDispatcher: CoroutineDispatcher): JsRuntimeHost
}
