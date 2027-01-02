package com.noveldl.app.core.logging

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.noveldl.app.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.IdentityHashMap
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class LogLevel(val shortLabel: String, val displayLabel: String) {
    DEBUG("D", "Debug"),
    INFO("I", "Info"),
    WARN("W", "Warn"),
    ERROR("E", "Error"),
    ;

    companion object {
        fun fromShortLabel(code: String): LogLevel =
            entries.firstOrNull { it.shortLabel == code } ?: INFO
    }
}

data class LogEntry(
    val id: Long,
    val timestampUtc: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val correlationId: String? = null,
) {
    fun formatLine(): String = if (correlationId.isNullOrBlank()) {
        "$timestampUtc [${level.shortLabel}] $tag: $message"
    } else {
        "$timestampUtc [${level.shortLabel}] [corr=$correlationId] $tag: $message"
    }
}

/**
 * Coroutine-scoped and thread-local correlation ID propagation so browse operations,
 * download jobs, and downstream synchronous OkHttp interceptors share one trace ID.
 */
object LogCorrelation {
    private val threadLocal = ThreadLocal<String?>()

    fun current(): String? = threadLocal.get()

    fun newId(prefix: String = "req"): String {
        val cleanPrefix = prefix.trim().ifEmpty { "req" }
        return "$cleanPrefix-${UUID.randomUUID().toString().take(8)}"
    }

    internal fun set(id: String?): String? {
        val previous = threadLocal.get()
        if (id.isNullOrBlank()) {
            threadLocal.remove()
        } else {
            threadLocal.set(id)
        }
        return previous
    }

    internal fun restore(previous: String?) {
        if (previous.isNullOrBlank()) {
            threadLocal.remove()
        } else {
            threadLocal.set(previous)
        }
    }
}

class LogCorrelationElement(
    val correlationId: String,
) : ThreadContextElement<String?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<LogCorrelationElement>

    override fun updateThreadContext(context: CoroutineContext): String? =
        LogCorrelation.set(correlationId)

    override fun restoreThreadContext(context: CoroutineContext, oldState: String?) {
        LogCorrelation.restore(oldState)
    }
}

suspend fun <T> withLogCorrelation(
    correlationId: String = LogCorrelation.newId(),
    block: suspend () -> T,
): T = withContext(LogCorrelationElement(correlationId)) {
    block()
}

/**
 * Redacts sensitive credentials, session cookies, and secret query parameters before
 * diagnostic logs are stored, displayed, or exported.
 */
object LogRedactor {
    private val BEARER_REGEX = Regex("(?i)(Bearer\\s+)[A-Za-z0-9._~+/=-]+")
    private val AUTH_HEADER_REGEX =
        Regex("(?i)(Authorization\\s*:\\s*(?:(?:Bearer|Basic|Token|ApiKey)\\s+)?)[A-Za-z0-9._~+/=-]+")
    private val API_KEY_HEADER_REGEX =
        Regex("(?i)(X-API-Key\\s*:\\s*)[^\\s,;\"'\\r\\n]+")
    private val JSON_SECRET_REGEX =
        Regex("(?i)(\"(?:pin|token|password|authorization|secret|api_key|apikey|access_token|accesstoken|refresh_token|refreshtoken|client_secret|clientsecret|id_token|idtoken|cookie)\"\\s*:\\s*\")[^\"]*(\")")
    private val QUERY_SECRET_REGEX =
        Regex(
            "(?i)([?&#](?:X-Amz-Signature|X-Amz-Credential|X-Amz-Security-Token|Signature|token|access_token|accesstoken|refresh_token|refreshtoken|id_token|idtoken|oauth_token|auth|key|api_key|apikey|client_secret|clientsecret|secret|password|passwd|session|session_id|sid|jwt|sig|credential|cookie)=)[^&#\\s\"'<>\\)\\]]+",
        )
    private val COOKIE_HEADER_REGEX =
        Regex("(?i)((?:Set-)?Cookie\\s*:\\s*)[^\\r\\n]+")
    private val SESSION_COOKIE_REGEX =
        Regex("(?i)(\\b(?:cf_clearance|__cf_bm|PHPSESSID|JSESSIONID|connect\\.sid)=)[^;\\s\"'&]+")
    private val URL_USERINFO_REGEX =
        Regex("(https?://)[^/@\\s\"'<>]+@")
    private val JWT_REGEX =
        Regex("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b")
    private val URL_SECRET_PATH_SEGMENT_REGEX =
        Regex(
            "(?i)(https?://[^\\s\"'<>)]+/(?:tokens?|sessions?|auth|keys?|secrets?|api[-_]?keys?)/)([^/?#\\s\"'<>\\)\\]]+)",
        )
    private val URL_HEX_TOKEN_SEGMENT_REGEX =
        Regex("(https?://[^\\s\"'<>)]+/)([0-9a-fA-F]{32,})(?=[/?#\\s\"'<>\\)\\]]|$)")
    private val INLINE_JS_STACK_REGEX =
        Regex("(?i)(?:\\s*\\|\\s*)?jsStack\\s*=\\s*[^\\r\\n]+")
    private val JS_STACK_FRAME_LINE_REGEX =
        Regex("^\\s*at\\s+.*(?:\\.js:\\d+|<eval>|<anonymous>|noveldl-bootstrap\\.js).*$")
    private val LOG_ENTRY_LINE_START_REGEX =
        Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} \\[[DIWE]] ")
    private val JVM_EXCEPTION_LINE_REGEX =
        Regex("^(?:Caused by: |\\tSuppressed: )?[a-z]+(?:\\.[a-zA-Z0-9_$]+)+:(?:\\s.*)?$")

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        return input
            .replace(AUTH_HEADER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(API_KEY_HEADER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(BEARER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(JSON_SECRET_REGEX) { "${it.groupValues[1]}[REDACTED]${it.groupValues[2]}" }
            .replace(URL_USERINFO_REGEX) { "${it.groupValues[1]}[REDACTED]@" }
            .replace(QUERY_SECRET_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(URL_SECRET_PATH_SEGMENT_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(URL_HEX_TOKEN_SEGMENT_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(JWT_REGEX, "[REDACTED]")
            .replace(COOKIE_HEADER_REGEX) { "${it.groupValues[1]}[REDACTED]" }
            .replace(SESSION_COOKIE_REGEX) { "${it.groupValues[1]}[REDACTED]" }
    }

    /**
     * Strips plugin JavaScript stack traces (`JS stack:` blocks, inline `jsStack=...`, and
     * standalone `.js:line` / `<eval>` frames) while preserving JVM stack frames and messages.
     */
    fun stripPluginJsStacks(input: String): String {
        if (input.isEmpty()) return input
        val lines = input.lines()
        val out = ArrayList<String>(lines.size)
        var skippingJsStack = false
        for (line in lines) {
            if (skippingJsStack) {
                val isNewEntry = LOG_ENTRY_LINE_START_REGEX.containsMatchIn(line)
                val isJvmStackStart = JVM_EXCEPTION_LINE_REGEX.matches(line.trim()) ||
                    line.startsWith("\tat ")
                if (isNewEntry || isJvmStackStart) {
                    skippingJsStack = false
                } else {
                    continue
                }
            }
            if (line.trim().equals("JS stack:", ignoreCase = true)) {
                skippingJsStack = true
                out.add("[plugin JS stack redacted]")
                continue
            }
            if (JS_STACK_FRAME_LINE_REGEX.matches(line)) {
                continue
            }
            out.add(line.replace(INLINE_JS_STACK_REGEX, " [plugin JS stack redacted]"))
        }
        return out.joinToString("\n")
    }

    fun redactForExport(input: String): String {
        if (input.isEmpty()) return input
        return redact(stripPluginJsStacks(input))
    }

    fun sanitizeUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return rawUrl
        return redact(rawUrl)
    }

    fun formatHostOnly(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return "(none)"
        return runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.takeIf { it.isNotBlank() } ?: return "(invalid)"
            val host = uri.host?.takeIf { it.isNotBlank() } ?: return "(invalid)"
            val portPart = if (uri.port > 0) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        }.getOrElse { "(invalid)" }
    }
}

/**
 * Pure thread-safe in-memory log buffer backing [AppLogger], designed for easy JVM unit testing.
 * Retains at most [maxEntries] entries, dropping the oldest once the cap is reached.
 * [AppLogger] constructs the buffer with [DEFAULT_MAX_ENTRIES] by default.
 */
class AppLogBuffer(
    private val maxEntries: Int = UNLIMITED_ENTRIES,
) {
    private val lock = Any()
    private val idCounter = AtomicLong(0L)
    private val deque = ArrayDeque<LogEntry>(maxEntries.coerceAtMost(600))
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    fun append(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        timestamp: Instant = Instant.now(),
        correlationId: String? = null,
    ): LogEntry {
        val cleanTag = tag.trim().ifBlank { "App" }
        val cleanCorrelationId = correlationId?.trim()?.takeIf { it.isNotEmpty() }
        val baseMessage = LogRedactor.redact(message.trim())
        val fullMessage = if (throwable != null) {
            val stack = formatThrowable(throwable)
            if (baseMessage.isBlank()) stack else "$baseMessage\n$stack"
        } else {
            baseMessage
        }

        val entry = LogEntry(
            id = idCounter.incrementAndGet(),
            timestampUtc = TIMESTAMP_FMT.format(timestamp),
            level = level,
            tag = cleanTag,
            message = fullMessage,
            correlationId = cleanCorrelationId,
        )

        synchronized(lock) {
            if (maxEntries < UNLIMITED_ENTRIES && deque.size >= maxEntries) {
                deque.removeFirst()
            }
            deque.addLast(entry)
            _entries.value = deque.toList()
        }
        return entry
    }

    fun loadPersistedLines(lines: List<String>) {
        if (lines.isEmpty()) return
        val parsed = mutableListOf<LogEntry>()
        for (rawLine in lines) {
            if (rawLine.isBlank()) continue
            val match = LINE_REGEX.matchEntire(rawLine)
            if (match != null) {
                parsed.add(
                    LogEntry(
                        id = idCounter.incrementAndGet(),
                        timestampUtc = match.groupValues[1],
                        level = LogLevel.fromShortLabel(match.groupValues[2]),
                        tag = match.groupValues[4],
                        message = LogRedactor.redact(match.groupValues[5]),
                        correlationId = match.groupValues[3].takeIf { it.isNotBlank() },
                    ),
                )
            } else if (parsed.isNotEmpty()) {
                val last = parsed.removeAt(parsed.lastIndex)
                parsed.add(last.copy(message = "${last.message}\n${LogRedactor.redact(rawLine)}"))
            }
        }

        val trimmed = if (maxEntries < UNLIMITED_ENTRIES && parsed.size > maxEntries) {
            parsed.takeLast(maxEntries)
        } else {
            parsed
        }

        synchronized(lock) {
            val combined = if (deque.isEmpty()) {
                trimmed
            } else {
                val merged = trimmed + deque
                if (maxEntries < UNLIMITED_ENTRIES) merged.takeLast(maxEntries) else merged
            }
            deque.clear()
            deque.addAll(combined)
            _entries.value = deque.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            deque.clear()
            _entries.value = emptyList()
        }
    }

    companion object {
        const val UNLIMITED_ENTRIES = Int.MAX_VALUE
        // Finite in-memory cap so long-running downloads/extended sessions cannot
        // grow the buffer without bound and OOM the process. Oldest entries are
        // dropped first by [AppLogBuffer.append]; persist logs via writeExportFile
        // before they are evicted if long-term retention is needed.
        const val DEFAULT_MAX_ENTRIES = 2000

        val TIMESTAMP_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .withZone(ZoneOffset.UTC)

        private val LINE_REGEX =
            Regex("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) \\[([DIWE])] (?:\\[corr=([^\\]]+)] )?([^:]+): (.*)$")

        fun formatEntries(entries: List<LogEntry>, header: String? = null): String = buildString {
            if (!header.isNullOrBlank()) {
                append(header.trimEnd())
                append("\n\n")
            }
            if (entries.isEmpty()) {
                append("(no log entries)")
            } else {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) append('\n')
                    append(entry.formatLine())
                }
            }
        }

        private fun formatThrowable(throwable: Throwable): String {
            val sb = StringBuilder()
            val visited = IdentityHashMap<Throwable, Boolean>()

            fun appendThrowable(t: Throwable, prefix: String) {
                if (visited.put(t, true) != null) {
                    sb.append(prefix).append("[CIRCULAR REFERENCE: ").append(t).append("]\n")
                    return
                }
                sb.append(prefix).append(t).append('\n')
                for (frame in t.stackTrace) {
                    sb.append("\tat ").append(frame).append('\n')
                }
                for (suppressed in t.suppressed) {
                    appendThrowable(suppressed, "\tSuppressed: ")
                }
                t.cause?.let { cause ->
                    appendThrowable(cause, "Caused by: ")
                }
            }

            appendThrowable(throwable, "")
            return LogRedactor.redact(sb.toString().trimEnd())
        }
    }
}

/**
 * Persistent diagnostic logger with in-memory ring buffer, automatic secret redaction,
 * crash capture, and `.log` export/share support via `FileProvider`.
 */
@Singleton
open class AppLogger @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val fileLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val buffer = AppLogBuffer(maxEntries = AppLogBuffer.DEFAULT_MAX_ENTRIES)

    @Volatile
    private var crashHandlerInstalled = false

    val entries: StateFlow<List<LogEntry>> = buffer.entries

    init {
        ioScope.launch { loadPersistedLogs() }
    }

    fun d(tag: String, message: String, correlationId: String? = LogCorrelation.current()) =
        log(LogLevel.DEBUG, tag, message, null, correlationId)

    fun i(tag: String, message: String, correlationId: String? = LogCorrelation.current()) =
        log(LogLevel.INFO, tag, message, null, correlationId)

    fun w(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        correlationId: String? = LogCorrelation.current(),
    ) = log(LogLevel.WARN, tag, message, throwable, correlationId)

    fun e(
        tag: String,
        message: String,
        throwable: Throwable? = null,
        correlationId: String? = LogCorrelation.current(),
    ) = log(LogLevel.ERROR, tag, message, throwable, correlationId)

    fun log(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        correlationId: String? = LogCorrelation.current(),
    ) {
        logInternal(level, tag, message, throwable, correlationId, synchronousPersist = false)
    }

    private fun logInternal(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable?,
        correlationId: String?,
        synchronousPersist: Boolean,
    ) {
        val entry = buffer.append(
            level = level,
            tag = tag,
            message = message,
            throwable = throwable,
            correlationId = correlationId,
        )
        if (synchronousPersist) {
            persistEntry(entry)
        } else {
            ioScope.launch { persistEntry(entry) }
        }
        if (BuildConfig.DEBUG || level == LogLevel.WARN || level == LogLevel.ERROR) {
            runCatching {
                val logTag = "NovelDL/${entry.tag}".take(23)
                logToLogcatChunked(level, logTag, entry.message)
            }
        }
    }

    fun clear() {
        buffer.clear()
        ioScope.launch {
            synchronized(fileLock) {
                runCatching {
                    activeLogFile().delete()
                }
            }
        }
    }

    fun buildDiagnosticHeader(
        installedPluginCount: Int? = null,
        activeJobCount: Int? = null,
        levelFilter: LogLevel? = null,
        shownEntries: Int? = null,
        totalEntries: Int? = null,
    ): String {
        val device = deviceDisplayName()
        val generatedUtc = AppLogBuffer.TIMESTAMP_FMT.format(Instant.now())
        val filterLabel = levelFilter?.displayLabel ?: "All"
        return buildString {
            appendLine("=== NovelDL Diagnostics ===")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) [${BuildConfig.BUILD_TYPE}]")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: $device")
            if (installedPluginCount != null || activeJobCount != null) {
                val pluginsPart = installedPluginCount?.let { "$it installed" } ?: "n/a"
                val queuePart = activeJobCount?.let { "$it active" } ?: "n/a"
                appendLine("Plugins: $pluginsPart | Queue: $queuePart")
            }
            if (shownEntries != null && totalEntries != null) {
                appendLine("Entries: $shownEntries/$totalEntries (filter=$filterLabel)")
            }
            append("Generated (UTC): $generatedUtc")
        }
    }

    fun formatReport(
        levelFilter: LogLevel? = null,
        installedPluginCount: Int? = null,
        activeJobCount: Int? = null,
        includePluginJsStacks: Boolean = false,
    ): String {
        val current = entries.value
        val filtered = if (levelFilter == null) {
            current
        } else {
            current.filter { it.level == levelFilter }
        }
        val rawReport = AppLogBuffer.formatEntries(
            entries = filtered,
            header = buildDiagnosticHeader(
                installedPluginCount = installedPluginCount,
                activeJobCount = activeJobCount,
                levelFilter = levelFilter,
                shownEntries = filtered.size,
                totalEntries = current.size,
            ),
        )
        return if (includePluginJsStacks) {
            LogRedactor.redact(rawReport)
        } else {
            LogRedactor.redactForExport(rawReport)
        }
    }

    fun suggestedExportFilename(): String {
        val stamp = EXPORT_FILENAME_FMT.format(Instant.now())
        return "noveldl-logs-$stamp.log"
    }

    fun writeExportFile(
        levelFilter: LogLevel? = null,
        installedPluginCount: Int? = null,
        activeJobCount: Int? = null,
        includePluginJsStacks: Boolean = false,
    ): File {
        val dir = logsDir()
        // Clean up previous temporary export snapshots
        dir.listFiles { f -> f.name.startsWith("noveldl-logs-") && f.name.endsWith(".log") }
            ?.forEach { runCatching { it.delete() } }

        val exportFile = File(dir, suggestedExportFilename())
        exportFile.writeText(
            formatReport(
                levelFilter = levelFilter,
                installedPluginCount = installedPluginCount,
                activeJobCount = activeJobCount,
                includePluginJsStacks = includePluginJsStacks,
            ),
        )
        return exportFile
    }

    fun buildShareIntent(exportFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            exportFile,
        )
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, exportFile.name)
            putExtra(Intent.EXTRA_STREAM, contentUri)
            clipData = ClipData.newRawUri(exportFile.name, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, "Export NovelDL Logs").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                logInternal(
                    level = LogLevel.ERROR,
                    tag = "Crash",
                    message = "Uncaught exception on thread '${thread.name}'",
                    throwable = throwable,
                    correlationId = LogCorrelation.current(),
                    synchronousPersist = true,
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    private fun deviceDisplayName(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return when {
            model.isBlank() -> manufacturer.ifBlank { "Android Device" }
            manufacturer.isBlank() || model.startsWith(manufacturer, ignoreCase = true) -> model
            else -> "$manufacturer $model"
        }
    }

    private fun logsDir(): File {
        val baseDir = runCatching { context.filesDir }.getOrNull()
            ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp", "noveldl-logs")
        return File(baseDir, "logs").apply { mkdirs() }
    }

    private fun activeLogFile(): File = File(logsDir(), ACTIVE_LOG_FILENAME)

    private fun loadPersistedLogs() {
        synchronized(fileLock) {
            runCatching {
                val file = activeLogFile()
                if (file.exists() && file.length() > 0L) {
                    buffer.loadPersistedLines(file.readLines())
                }
            }
        }
    }

    private fun persistEntry(entry: LogEntry) {
        synchronized(fileLock) {
            runCatching {
                val file = activeLogFile()
                file.appendText("${LogRedactor.redact(entry.formatLine())}\n")
            }
        }
    }

    private fun logToLogcatChunked(level: LogLevel, logTag: String, message: String) {
        if (message.length <= LOGCAT_CHUNK_SIZE) {
            emitLogcat(level, logTag, message)
            return
        }
        var offset = 0
        while (offset < message.length) {
            val end = (offset + LOGCAT_CHUNK_SIZE).coerceAtMost(message.length)
            emitLogcat(level, logTag, message.substring(offset, end))
            offset = end
        }
    }

    private fun emitLogcat(level: LogLevel, logTag: String, chunk: String) {
        when (level) {
            LogLevel.DEBUG -> Log.d(logTag, chunk)
            LogLevel.INFO -> Log.i(logTag, chunk)
            LogLevel.WARN -> Log.w(logTag, chunk)
            LogLevel.ERROR -> Log.e(logTag, chunk)
        }
    }

    companion object {
        const val ACTIVE_LOG_FILENAME = "noveldl-app.log"
        private const val LOGCAT_CHUNK_SIZE = 3500
        private val EXPORT_FILENAME_FMT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)
                .withZone(ZoneOffset.UTC)
    }
}
