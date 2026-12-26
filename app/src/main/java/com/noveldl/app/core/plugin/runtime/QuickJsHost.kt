package com.noveldl.app.core.plugin.runtime

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CoroutineDispatcher

/**
 * [JsRuntimeHost] backed by `io.github.dokar3:quickjs-kt`.
 *
 * All direct `com.dokar.quickjs.*` usage is isolated to this file so future QuickJS upgrades
 * (e.g., 1.0 stable) or engine swaps require changes here only.
 */
class QuickJsHost internal constructor(
    private val quickJs: QuickJs,
) : JsRuntimeHost {

    override var memoryLimit: Long
        get() = quickJs.memoryLimit
        set(value) {
            quickJs.memoryLimit = value
        }

    override var maxStackSize: Long
        get() = quickJs.maxStackSize
        set(value) {
            quickJs.maxStackSize = value
        }

    override val isClosed: Boolean
        get() = quickJs.isClosed

    override fun function(name: String, impl: (String) -> String) {
        quickJs.function<String, String>(name) { arg -> impl(arg) }
    }

    override fun asyncFunction(name: String, impl: suspend (String) -> String) {
        quickJs.asyncFunction<String, String>(name) { arg -> impl(arg) }
    }

    override suspend fun evaluateScript(script: String, filename: String) {
        try {
            quickJs.evaluate<Any?>(script, filename = filename)
        } catch (e: QuickJsException) {
            throw JsEvaluationException(e.message, e)
        }
    }

    override suspend fun evaluateString(script: String, filename: String): String =
        try {
            quickJs.evaluate<String>(script, filename = filename)
        } catch (e: QuickJsException) {
            throw JsEvaluationException(e.message, e)
        }

    override fun close() {
        if (!quickJs.isClosed) {
            quickJs.close()
        }
    }
}

object QuickJsHostFactory : JsRuntimeHostFactory {
    override fun create(jobDispatcher: CoroutineDispatcher): JsRuntimeHost =
        QuickJsHost(QuickJs.create(jobDispatcher = jobDispatcher))
}
