package com.noveldl.app.core.plugin.runtime

import android.content.Context
import com.noveldl.app.core.network.UserAgentProvider
import com.noveldl.app.core.plugin.model.NovelItem
import com.noveldl.app.core.plugin.model.PaginatedNovels
import com.noveldl.app.core.plugin.model.PluginFilterCodec
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.model.PluginMetadata
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.model.PopularNovelsOptions
import com.noveldl.app.core.plugin.model.SourceNovel
import com.noveldl.app.core.plugin.model.SourcePage
import com.noveldl.app.core.plugin.security.PluginSignatureVerifier
import com.noveldl.app.core.plugin.storage.PluginKeyValueStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class NativeStorageRequest(
    val op: String,
    val namespace: String = "storage",
    val key: String = "",
    val valueJson: String = "",
    val expiresAtMs: Long? = null,
)

@Serializable
private data class JsEnvelope(
    val __ok: Boolean = false,
    val __error: Boolean = false,
    val data: JsonElement? = null,
    val message: String? = null,
    val stack: String? = null,
    val code: String? = null,
    val status: Int? = null,
    val url: String? = null,
)

@Serializable
private data class RawCatalogPage(
    val items: List<NovelItem> = emptyList(),
    val hasMorePages: Boolean? = null,
    val totalPages: Int? = null,
)

private class CachedSessionEntry(
    val scriptCode: String,
    val signature: String?,
    val allowUnsigned: Boolean,
    val session: PluginSession,
    var activeUsers: Int = 0,
    var evicted: Boolean = false,
)

/**
 * Sandboxed LNReader JavaScript plugin execution runtime backed by [JsRuntimeHost]
 * with Jsoup-backed `cheerio`/`htmlparser2` DOM shims and OkHttp-backed `@libs/fetch`.
 */
@Singleton
class LnReaderJsRuntime(
    private val okHttpClient: OkHttpClient,
    private val userAgentProvider: UserAgentProvider,
    private val keyValueStore: PluginKeyValueStore,
    private val json: Json,
    private val pluginSignatureVerifier: PluginSignatureVerifier,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val context: Context? = null,
    private val hostFactory: JsRuntimeHostFactory = QuickJsHostFactory,
    private val maxCachedSessions: Int = DEFAULT_MAX_CACHED_SESSIONS,
    private val allowPrivateNetworkHosts: Boolean = false,
) {
    private val sessionCacheMutex = Mutex()
    private val sessionCache = LinkedHashMap<String, CachedSessionEntry>(16, 0.75f, true)

    @Inject
    constructor(
        @ApplicationContext context: Context,
        okHttpClient: OkHttpClient,
        userAgentProvider: UserAgentProvider,
        keyValueStore: PluginKeyValueStore,
        json: Json,
        pluginSignatureVerifier: PluginSignatureVerifier,
        hostFactory: JsRuntimeHostFactory,
    ) : this(
        okHttpClient = okHttpClient,
        userAgentProvider = userAgentProvider,
        keyValueStore = keyValueStore,
        json = json,
        pluginSignatureVerifier = pluginSignatureVerifier,
        dispatcher = Dispatchers.IO,
        context = context,
        hostFactory = hostFactory,
        maxCachedSessions = DEFAULT_MAX_CACHED_SESSIONS,
        allowPrivateNetworkHosts = false,
    )

    /**
     * Opens a reusable sandboxed QuickJS session with [scriptCode] already loaded.
     * Callers should close the session via `use { ... }` when done (ideal for batch chapter fetches).
     *
     * Unless [allowUnsigned] is true (explicit local plugin imports only), [scriptCode] must be
     * accompanied by a valid [signature] verified against the embedded publisher key before the
     * script is evaluated. Unsigned or tampered scripts are rejected before any QuickJS work.
     */
    suspend fun openSession(
        pluginId: String,
        scriptCode: String,
        signature: String? = null,
        allowUnsigned: Boolean = false,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): PluginSession = withContext(dispatcher) {
        withTimeout(timeoutMs) {
            // --- Signature verification gate ---
            // Reject unsigned/tampered scripts before any QuickJS session is created and
            // therefore before __loadPlugin is evaluated.
            if (!allowUnsigned) {
                if (signature.isNullOrBlank()) {
                    throw PluginRuntimeException(PluginSignatureVerifier.REJECTION_MESSAGE)
                }
                if (!pluginSignatureVerifier.verify(scriptCode, signature!!)) {
                    throw PluginRuntimeException(PluginSignatureVerifier.REJECTION_MESSAGE)
                }
            }

            val jsHost = hostFactory.create(jobDispatcher = dispatcher)
            var domBridgeForCleanup: JsoupDomBridge? = null
            try {
                jsHost.memoryLimit = MEMORY_LIMIT_BYTES
                jsHost.maxStackSize = MAX_STACK_SIZE_BYTES

                val domBridge = JsoupDomBridge(json)
                domBridgeForCleanup = domBridge
                val fetchBridge = JsRuntimeFetchBridge(
                    okHttpClient = okHttpClient,
                    userAgentProvider = userAgentProvider,
                    json = json,
                    allowPrivateNetworkHosts = allowPrivateNetworkHosts,
                )

                jsHost.function("__native_dom") { reqJson ->
                    domBridge.handle(reqJson)
                }
                jsHost.function("__native_unescape") { raw ->
                    domBridge.unescapeEntities(raw)
                }
                jsHost.function("__native_storage") { reqJson ->
                    handleStorageOp(pluginId, reqJson)
                }
                jsHost.asyncFunction("__native_fetch") { reqJson ->
                    fetchBridge.execute(reqJson)
                }

                jsHost.evaluateScript(
                    script = LnReaderJsBootstrap.loadScript(context),
                    filename = "noveldl-bootstrap.js",
                )

                val escapedScript = json.encodeToString(scriptCode)
                val metadataJson = jsHost.evaluateString(
                    script = "__loadPlugin($escapedScript)",
                    filename = "$pluginId.js",
                )
                val metadata = json.decodeFromString<PluginMetadata>(metadataJson)
                PluginSession(
                    metadata = metadata,
                    jsHost = jsHost,
                    domBridge = domBridge,
                    fetchBridge = fetchBridge,
                    json = json,
                    dispatcher = dispatcher,
                )
            } catch (e: Throwable) {
                domBridgeForCleanup?.clear()
                runCatching {
                    if (!jsHost.isClosed) {
                        jsHost.close()
                    }
                }
                if (e is PluginRuntimeException) throw e
                throw PluginRuntimeException(
                    message = "Failed to initialize plugin '$pluginId': ${e.message}",
                    cause = e,
                )
            }
        }
    }

    /**
     * Executes [block] against a warm, LRU-cached [PluginSession] for [pluginId], creating
     * one on cache miss or script/signature change. Concurrent callers on the same plugin
     * share the warm VM safely via [PluginSession]'s internal mutex; evicted or invalidated
     * sessions are closed once all in-flight callers finish.
     */
    suspend fun <T> withCachedSession(
        pluginId: String,
        scriptCode: String,
        signature: String? = null,
        allowUnsigned: Boolean = false,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        block: suspend (PluginSession) -> T,
    ): T {
        if (!allowUnsigned && signature.isNullOrBlank()) {
            throw PluginRuntimeException(PluginSignatureVerifier.REJECTION_MESSAGE)
        }
        if (maxCachedSessions <= 0) {
            return openSession(
                pluginId = pluginId,
                scriptCode = scriptCode,
                signature = signature,
                allowUnsigned = allowUnsigned,
                timeoutMs = timeoutMs,
            ).use { block(it) }
        }

        val entry = acquireCachedSession(
            pluginId = pluginId,
            scriptCode = scriptCode,
            signature = signature,
            allowUnsigned = allowUnsigned,
            timeoutMs = timeoutMs,
        )
        return try {
            block(entry.session)
        } finally {
            releaseCachedSession(pluginId, entry)
        }
    }

    /**
     * Evicts and closes any cached warm session for [pluginId]. If a call is currently
     * executing on the session, it will be closed as soon as that call completes.
     */
    suspend fun invalidateSession(pluginId: String) {
        val toClose = sessionCacheMutex.withLock {
            val removed = sessionCache.remove(pluginId) ?: return@withLock null
            removed.evicted = true
            if (removed.activeUsers == 0) removed.session else null
        }
        toClose?.let { runCatching { it.close() } }
    }

    /**
     * Evicts and closes all cached warm sessions.
     */
    suspend fun closeCachedSessions() {
        val toClose = sessionCacheMutex.withLock {
            val entries = sessionCache.values.toList()
            sessionCache.clear()
            entries.mapNotNull { entry ->
                entry.evicted = true
                if (entry.activeUsers == 0) entry.session else null
            }
        }
        for (session in toClose) {
            runCatching { session.close() }
        }
    }

    internal suspend fun cachedSessionCount(): Int = sessionCacheMutex.withLock { sessionCache.size }

    private suspend fun acquireCachedSession(
        pluginId: String,
        scriptCode: String,
        signature: String?,
        allowUnsigned: Boolean,
        timeoutMs: Long,
    ): CachedSessionEntry {
        val toCloseOnReplace = mutableListOf<PluginSession>()
        val existingHit = sessionCacheMutex.withLock {
            val current = sessionCache[pluginId]
            if (current != null &&
                !current.session.isClosed &&
                current.scriptCode == scriptCode &&
                current.signature == signature &&
                (!current.allowUnsigned || allowUnsigned)
            ) {
                current.activeUsers++
                return@withLock current
            }
            if (current != null) {
                sessionCache.remove(pluginId)
                current.evicted = true
                if (current.activeUsers == 0) {
                    toCloseOnReplace += current.session
                }
            }
            null
        }
        for (session in toCloseOnReplace) {
            runCatching { session.close() }
        }
        if (existingHit != null) return existingHit

        val createdSession = openSession(
            pluginId = pluginId,
            scriptCode = scriptCode,
            signature = signature,
            allowUnsigned = allowUnsigned,
            timeoutMs = timeoutMs,
        )
        val toCloseAfterInsert = mutableListOf<PluginSession>()
        val leased = sessionCacheMutex.withLock {
            val raced = sessionCache[pluginId]
            if (raced != null &&
                !raced.session.isClosed &&
                raced.scriptCode == scriptCode &&
                raced.signature == signature &&
                (!raced.allowUnsigned || allowUnsigned)
            ) {
                raced.activeUsers++
                toCloseAfterInsert += createdSession
                return@withLock raced
            }
            if (raced != null) {
                raced.evicted = true
                if (raced.activeUsers == 0) {
                    toCloseAfterInsert += raced.session
                }
            }
            val newEntry = CachedSessionEntry(
                scriptCode = scriptCode,
                signature = signature,
                allowUnsigned = allowUnsigned,
                session = createdSession,
                activeUsers = 1,
            )
            sessionCache[pluginId] = newEntry

            while (sessionCache.size > maxCachedSessions) {
                val eldestKey = sessionCache.keys.firstOrNull { it != pluginId } ?: break
                val eldest = sessionCache.remove(eldestKey) ?: break
                eldest.evicted = true
                if (eldest.activeUsers == 0) {
                    toCloseAfterInsert += eldest.session
                }
            }
            newEntry
        }
        for (session in toCloseAfterInsert) {
            runCatching { session.close() }
        }
        return leased
    }

    private suspend fun releaseCachedSession(
        pluginId: String,
        entry: CachedSessionEntry,
    ) {
        val toClose = withContext(NonCancellable) {
            sessionCacheMutex.withLock {
                entry.activeUsers = (entry.activeUsers - 1).coerceAtLeast(0)
                if (entry.session.isClosed && sessionCache[pluginId] === entry) {
                    sessionCache.remove(pluginId)
                    entry.evicted = true
                }
                if ((entry.evicted || entry.session.isClosed) && entry.activeUsers == 0) {
                    entry.session
                } else {
                    null
                }
            }
        }
        toClose?.let { runCatching { it.close() } }
    }

    suspend fun inspectPlugin(
        pluginId: String,
        scriptCode: String,
        signature: String? = null,
        allowUnsigned: Boolean = false,
    ): PluginMetadata = openSession(
        pluginId,
        scriptCode,
        signature = signature,
        allowUnsigned = allowUnsigned,
        timeoutMs = INSPECT_TIMEOUT_MS,
    ).use {
        it.metadata
    }

    suspend fun getPluginFilters(
        pluginId: String,
        scriptCode: String,
        signature: String? = null,
    ): List<PluginFilterDefinition> = withCachedSession(
        pluginId = pluginId,
        scriptCode = scriptCode,
        signature = signature,
        timeoutMs = INSPECT_TIMEOUT_MS,
    ) {
        it.getFilters()
    }

    suspend fun popularNovels(
        pluginId: String,
        scriptCode: String,
        pageNo: Int = 1,
        options: PopularNovelsOptions = PopularNovelsOptions(),
        signature: String? = null,
    ): List<NovelItem> = withCachedSession(pluginId, scriptCode, signature = signature) { session ->
        session.popularNovels(pageNo, options)
    }

    suspend fun searchNovels(
        pluginId: String,
        scriptCode: String,
        searchTerm: String,
        pageNo: Int = 1,
        signature: String? = null,
    ): List<NovelItem> = withCachedSession(pluginId, scriptCode, signature = signature) { session ->
        session.searchNovels(searchTerm, pageNo)
    }

    suspend fun parseNovel(
        pluginId: String,
        scriptCode: String,
        novelPath: String,
        signature: String? = null,
    ): SourceNovel = withCachedSession(pluginId, scriptCode, signature = signature) { session ->
        session.parseNovel(novelPath)
    }

    suspend fun parsePage(
        pluginId: String,
        scriptCode: String,
        novelPath: String,
        page: String,
        signature: String? = null,
    ): SourcePage = withCachedSession(pluginId, scriptCode, signature = signature) { session ->
        session.parsePage(novelPath, page)
    }

    suspend fun parseChapter(
        pluginId: String,
        scriptCode: String,
        chapterPath: String,
        signature: String? = null,
    ): String = withCachedSession(pluginId, scriptCode, signature = signature) { session ->
        session.parseChapter(chapterPath)
    }

    suspend fun resolveUrl(
        pluginId: String,
        scriptCode: String,
        path: String,
        isNovel: Boolean = true,
        signature: String? = null,
    ): String = withCachedSession(
        pluginId = pluginId,
        scriptCode = scriptCode,
        signature = signature,
        timeoutMs = INSPECT_TIMEOUT_MS,
    ) { session ->
        session.resolveUrl(path, isNovel)
    }

    private fun handleStorageOp(pluginId: String, requestJson: String): String {
        val req = json.decodeFromString<NativeStorageRequest>(requestJson)
        return when (req.op) {
            "get" -> keyValueStore.get(pluginId, req.namespace, req.key).orEmpty()
            "set" -> {
                keyValueStore.set(pluginId, req.namespace, req.key, req.valueJson, req.expiresAtMs)
                ""
            }
            "delete" -> {
                keyValueStore.delete(pluginId, req.namespace, req.key)
                ""
            }
            "clear" -> {
                keyValueStore.clearNamespace(pluginId, req.namespace)
                ""
            }
            "keys" -> json.encodeToString(keyValueStore.getAllKeys(pluginId, req.namespace))
            else -> ""
        }
    }

    companion object {
        const val MEMORY_LIMIT_BYTES = 64L * 1024L * 1024L // 64 MB
        const val MAX_STACK_SIZE_BYTES = 1024L * 1024L // 1 MB
        const val DEFAULT_TIMEOUT_MS = 45_000L
        const val INSPECT_TIMEOUT_MS = 10_000L
        const val DEFAULT_MAX_CACHED_SESSIONS = 4
    }
}

class PluginSession internal constructor(
    val metadata: PluginMetadata,
    private val jsHost: JsRuntimeHost,
    private val domBridge: JsoupDomBridge,
    private val fetchBridge: JsRuntimeFetchBridge,
    private val json: Json,
    private val dispatcher: CoroutineDispatcher,
) : AutoCloseable {
    private val mutex = Mutex()

    internal val isClosed: Boolean
        get() = jsHost.isClosed

    suspend fun popularNovels(
        pageNo: Int = 1,
        options: PopularNovelsOptions = PopularNovelsOptions(),
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): List<NovelItem> = invokeEnvelope(
        expression = "await __invokePopular($pageNo, ${options.showLatestNovels}, ${encodeNullable(options.filtersJson)})",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.isEmpty() },
    )

    suspend fun popularNovelsPage(
        pageNo: Int = 1,
        options: PopularNovelsOptions = PopularNovelsOptions(),
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): PaginatedNovels = invokeEnvelope<RawCatalogPage>(
        expression = "await __invokePopularPage($pageNo, ${options.showLatestNovels}, ${encodeNullable(options.filtersJson)})",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.items.isEmpty() },
    ).toPaginatedNovels(pageNo)

    suspend fun searchNovels(
        searchTerm: String,
        pageNo: Int = 1,
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): List<NovelItem> = invokeEnvelope(
        expression = "await __invokeSearch(${json.encodeToString(searchTerm)}, $pageNo)",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.isEmpty() },
    )

    suspend fun searchNovelsPage(
        searchTerm: String,
        pageNo: Int = 1,
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): PaginatedNovels = invokeEnvelope<RawCatalogPage>(
        expression = "await __invokeSearchPage(${json.encodeToString(searchTerm)}, $pageNo)",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.items.isEmpty() },
    ).toPaginatedNovels(pageNo)

    private fun RawCatalogPage.toPaginatedNovels(pageNo: Int): PaginatedNovels {
        val explicitSignal = hasMorePages != null || totalPages != null
        val hasMore = when {
            hasMorePages != null -> hasMorePages
            totalPages != null -> pageNo < totalPages
            else -> items.isNotEmpty()
        }
        return PaginatedNovels(
            items = items,
            hasMorePages = hasMore,
            pageNo = pageNo,
            totalPages = totalPages,
            hasExplicitPaginationSignal = explicitSignal,
        )
    }

    suspend fun parseNovel(
        novelPath: String,
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): SourceNovel = invokeEnvelope(
        expression = "await __invokeParseNovel(${json.encodeToString(novelPath)})",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.name.isBlank() && it.chapters.isEmpty() },
    )

    suspend fun parsePage(
        novelPath: String,
        page: String,
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): SourcePage = invokeEnvelope(
        expression = "await __invokeParsePage(${json.encodeToString(novelPath)}, ${json.encodeToString(page)})",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.chapters.isEmpty() },
    )

    suspend fun parseChapter(
        chapterPath: String,
        timeoutMs: Long = LnReaderJsRuntime.DEFAULT_TIMEOUT_MS,
    ): String = invokeEnvelope(
        expression = "await __invokeParseChapter(${json.encodeToString(chapterPath)})",
        timeoutMs = timeoutMs,
        isEmptyResult = { it.isBlank() },
    )

    suspend fun resolveUrl(
        path: String,
        isNovel: Boolean = true,
        timeoutMs: Long = LnReaderJsRuntime.INSPECT_TIMEOUT_MS,
    ): String = invokeEnvelope(
        expression = "__invokeResolveUrl(${json.encodeToString(path)}, $isNovel)",
        timeoutMs = timeoutMs,
    )

    suspend fun getFilters(
        timeoutMs: Long = LnReaderJsRuntime.INSPECT_TIMEOUT_MS,
    ): List<PluginFilterDefinition> {
        if (!metadata.hasFilters) return emptyList()
        val rawFilters = invokeEnvelope<JsonObject>(
            expression = "__getFilters()",
            timeoutMs = timeoutMs,
        )
        return PluginFilterCodec.parseDefinitions(rawFilters)
    }

    private suspend inline fun <reified T> invokeEnvelope(
        expression: String,
        timeoutMs: Long,
        noinline isEmptyResult: ((T) -> Boolean)? = null,
    ): T = mutex.withLock {
        withContext(dispatcher) {
            withTimeout(timeoutMs) {
                fetchBridge.clearLastChallenge()
                fetchBridge.clearLastHttpError()
                try {
                    val raw = jsHost.evaluateString(expression, filename = "${metadata.id}-call.js")
                    val envelope = json.decodeFromString<JsEnvelope>(raw)
                    if (envelope.__error || !envelope.__ok) {
                        val challenge = fetchBridge.consumeLastChallenge()
                        val httpError = fetchBridge.consumeLastHttpError()
                        val initial = PluginRuntimeException(
                            message = normalizeErrorMessage(envelope.message),
                            code = envelope.code,
                            httpStatus = envelope.status,
                            url = envelope.url ?: challenge?.url ?: httpError?.url,
                            jsStack = envelope.stack,
                        )
                        if (!initial.isCloudflareChallenge && challenge != null) {
                            throw PluginRuntimeException(
                                message = "Cloudflare verification required (${challenge.reason}).",
                                code = "Cloudflare",
                                httpStatus = challenge.httpStatus,
                                url = challenge.url,
                                cause = initial,
                            )
                        }
                        if (httpError != null && initial.httpStatus == null) {
                            throw PluginRuntimeException(
                                message = appendHttpStatusHint(initial.message.orEmpty(), httpError),
                                code = initial.code,
                                httpStatus = httpError.status,
                                url = initial.url ?: httpError.url,
                                jsStack = initial.jsStack,
                            )
                        }
                        throw initial
                    }
                    val data = envelope.data
                        ?: throw PluginRuntimeException("Plugin returned empty payload.")
                    val decoded = json.decodeFromJsonElement<T>(data)
                    val challenge = fetchBridge.consumeLastChallenge()
                    if (challenge != null && isEmptyResult?.invoke(decoded) == true) {
                        throw PluginRuntimeException(
                            message = "Cloudflare verification required (${challenge.reason}).",
                            code = "Cloudflare",
                            httpStatus = challenge.httpStatus,
                            url = challenge.url,
                        )
                    }
                    decoded
                } catch (e: PluginRuntimeException) {
                    throw e
                } catch (e: JsEvaluationException) {
                    val challenge = fetchBridge.consumeLastChallenge()
                    val httpError = fetchBridge.consumeLastHttpError()
                    if (challenge != null) {
                        throw PluginRuntimeException(
                            message = "Cloudflare verification required (${challenge.reason}).",
                            code = "Cloudflare",
                            httpStatus = challenge.httpStatus,
                            url = challenge.url,
                            cause = e,
                        )
                    }
                    val (summaryMessage, extractedJsStack) = splitJsErrorMessage(e.message)
                    throw PluginRuntimeException(
                        message = if (httpError != null) {
                            appendHttpStatusHint(summaryMessage, httpError)
                        } else {
                            summaryMessage
                        },
                        httpStatus = httpError?.status,
                        url = httpError?.url,
                        jsStack = extractedJsStack,
                        cause = e,
                    )
                } finally {
                    fetchBridge.clearLastChallenge()
                    fetchBridge.clearLastHttpError()
                    // Release DOM documents parsed during this call to keep heap usage bounded.
                    domBridge.clear()
                }
            }
        }
    }

    private fun appendHttpStatusHint(message: String, httpError: HttpErrorSignal): String {
        val statusCodeStr = httpError.status.toString()
        val trimmed = message.trim()
        if (trimmed.contains(statusCodeStr)) return trimmed
        val statusLabel = buildString {
            append("HTTP ")
            append(httpError.status)
            if (httpError.statusText.isNotBlank()) {
                append(' ')
                append(httpError.statusText.trim())
            }
        }
        return if (trimmed.isEmpty()) statusLabel else "$trimmed ($statusLabel)"
    }

    private fun encodeNullable(value: String?): String =
        if (value == null) "null" else json.encodeToString(value)

    private fun normalizeErrorMessage(
        raw: String?,
        fallback: String = "Plugin execution failed",
    ): String = raw
        ?.trim()
        ?.takeUnless { it.isEmpty() || it == "null" || it == "undefined" }
        ?: fallback

    private fun splitJsErrorMessage(raw: String?): Pair<String, String?> {
        val normalized = raw?.trim().orEmpty()
        if (normalized.isEmpty()) return "Plugin execution failed" to null
        val lines = normalized.lines()
        val summary = normalizeErrorMessage(lines.first())
        val stack = lines.drop(1).joinToString("\n").trim().ifEmpty { null }
        return summary to stack
    }

    override fun close() {
        domBridge.clear()
        if (!jsHost.isClosed) {
            jsHost.close()
        }
    }
}
