package com.noveldl.app.core.plugin.runtime

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Coordinates native [QuickJs] creation and teardown across the process to work around a
 * JNI lifecycle bug in `quickjs-kt` `1.0.0-alpha13`: `QuickJs.close()` (`releaseGlobals`)
 * unconditionally clears the process-wide static `JavaVM*` pointer (`clear_java_vm_cache`)
 * and deletes cached global JNI class/method refs (`clear_jni_refs_cache`) without
 * reference counting. Closing one `QuickJs` instance while others remain alive or active
 * causes subsequent native bindings (`__native_fetch`, `__native_dom`, etc.) in surviving
 * instances to fail because `get_jni_env()` observes `vm == NULL`.
 *
 * This coordinator:
 * 1. Defers native `QuickJs.close()` calls while any host is actively executing JNI calls.
 * 2. Serializes draining queued closes against JNI entry so no concurrent call observes
 *    deleted global JNI refs.
 * 3. Re-caches `JavaVM*` immediately after draining closes whenever other hosts remain live
 *    (either via the next host being created, or via a lightweight empty keep-alive sentinel
 *    that is released automatically as soon as the last live host closes).
 */
internal object QuickJsNativeLifecycle {
    private val lock = Any()
    private var liveHostCount = 0
    private var activeOpCount = 0
    private val pendingClose = ArrayDeque<QuickJs>()
    private var vmKeepAliveSentinel: QuickJs? = null

    fun create(jobDispatcher: CoroutineDispatcher): QuickJs = synchronized(lock) {
        if (activeOpCount == 0 && (pendingClose.isNotEmpty() || vmKeepAliveSentinel != null)) {
            closeAllPendingLocked()
        }
        try {
            val quickJs = QuickJs.create(jobDispatcher = jobDispatcher)
            liveHostCount++
            quickJs
        } catch (t: Throwable) {
            ensureVmCachedIfNeededLocked()
            throw t
        }
    }

    fun <T> withSyncJni(block: () -> T): T = synchronized(lock) {
        block()
    }

    suspend fun <T> withActiveEval(
        checkOpen: () -> Unit,
        block: suspend () -> T,
    ): T {
        synchronized(lock) {
            checkOpen()
            activeOpCount++
        }
        return try {
            block()
        } finally {
            exitActiveOp()
        }
    }

    suspend fun <T> withActiveAsyncCallback(block: suspend () -> T): T {
        synchronized(lock) {
            activeOpCount++
        }
        return try {
            block()
        } finally {
            exitActiveOp()
        }
    }

    fun releaseIfOpen(quickJs: QuickJs, markClosed: () -> Boolean) {
        synchronized(lock) {
            if (!markClosed()) return
            liveHostCount = (liveHostCount - 1).coerceAtLeast(0)
            pendingClose.addLast(quickJs)
            if (activeOpCount == 0) {
                drainPendingAndRestoreVmLocked()
            }
        }
    }

    private fun exitActiveOp() {
        synchronized(lock) {
            activeOpCount = (activeOpCount - 1).coerceAtLeast(0)
            if (activeOpCount == 0 && pendingClose.isNotEmpty()) {
                drainPendingAndRestoreVmLocked()
            }
        }
    }

    private fun drainPendingAndRestoreVmLocked() {
        closeAllPendingLocked()
        ensureVmCachedIfNeededLocked()
    }

    private fun closeAllPendingLocked() {
        while (pendingClose.isNotEmpty()) {
            val qjs = pendingClose.removeFirst()
            runCatching {
                if (!qjs.isClosed) {
                    qjs.close()
                }
            }
        }
        vmKeepAliveSentinel?.let { sentinel ->
            vmKeepAliveSentinel = null
            runCatching {
                if (!sentinel.isClosed) {
                    sentinel.close()
                }
            }
        }
    }

    private fun ensureVmCachedIfNeededLocked() {
        if (liveHostCount > 0 && vmKeepAliveSentinel == null) {
            // Creating an empty QuickJs invokes initGlobals() -> cache_java_vm(env),
            // restoring the static JavaVM* pointer for all surviving live hosts.
            vmKeepAliveSentinel = runCatching {
                QuickJs.create(jobDispatcher = Dispatchers.IO)
            }.getOrNull()
        }
    }
}

/**
 * [JsRuntimeHost] backed by `io.github.dokar3:quickjs-kt`.
 *
 * All direct `com.dokar.quickjs.*` usage is isolated to this file so future QuickJS upgrades
 * (e.g., 1.0 stable) or engine swaps require changes here only.
 */
class QuickJsHost internal constructor(
    private val quickJs: QuickJs,
) : JsRuntimeHost {

    @Volatile
    private var closed: Boolean = false

    override var memoryLimit: Long
        get() = QuickJsNativeLifecycle.withSyncJni {
            ensureOpen()
            quickJs.memoryLimit
        }
        set(value) {
            QuickJsNativeLifecycle.withSyncJni {
                ensureOpen()
                quickJs.memoryLimit = value
            }
        }

    override var maxStackSize: Long
        get() = QuickJsNativeLifecycle.withSyncJni {
            ensureOpen()
            quickJs.maxStackSize
        }
        set(value) {
            QuickJsNativeLifecycle.withSyncJni {
                ensureOpen()
                quickJs.maxStackSize = value
            }
        }

    override val isClosed: Boolean
        get() = closed || quickJs.isClosed

    override fun function(name: String, impl: (String) -> String) {
        QuickJsNativeLifecycle.withSyncJni {
            ensureOpen()
            quickJs.function<String, String>(name) { arg -> impl(arg) }
        }
    }

    override fun asyncFunction(name: String, impl: suspend (String) -> String) {
        QuickJsNativeLifecycle.withSyncJni {
            ensureOpen()
            quickJs.asyncFunction<String, String>(name) { arg ->
                QuickJsNativeLifecycle.withActiveAsyncCallback {
                    impl(arg)
                }
            }
        }
    }

    override suspend fun evaluateScript(script: String, filename: String) {
        QuickJsNativeLifecycle.withActiveEval(checkOpen = ::ensureOpen) {
            try {
                quickJs.evaluate<Any?>(script, filename = filename)
            } catch (e: QuickJsException) {
                throw JsEvaluationException(e.message, e)
            }
        }
    }

    override suspend fun evaluateString(script: String, filename: String): String =
        QuickJsNativeLifecycle.withActiveEval(checkOpen = ::ensureOpen) {
            try {
                quickJs.evaluate<String>(script, filename = filename)
            } catch (e: QuickJsException) {
                throw JsEvaluationException(e.message, e)
            }
        }

    override fun close() {
        QuickJsNativeLifecycle.releaseIfOpen(quickJs) {
            if (closed) {
                false
            } else {
                closed = true
                true
            }
        }
    }

    private fun ensureOpen() {
        check(!closed && !quickJs.isClosed) { "QuickJsHost is closed." }
    }
}

object QuickJsHostFactory : JsRuntimeHostFactory {
    override fun create(jobDispatcher: CoroutineDispatcher): JsRuntimeHost =
        QuickJsHost(QuickJsNativeLifecycle.create(jobDispatcher))
}
