package com.noveldl.app.core.plugin.runtime

import android.content.Context
import com.noveldl.app.R
import java.io.File

/**
 * Loader for the sandboxed JavaScript bootstrap (`res/raw/lnreader_bootstrap.js`)
 * evaluated in each QuickJS session to provide LNReader-compatible CommonJS
 * `require(...)` shims (`cheerio`, `htmlparser2`, `@libs/fetch`, `@libs/novelStatus`,
 * `@libs/filterInputs`, `@libs/pluginError`, `@libs/isAbsoluteUrl`, `@libs/defaultCover`,
 * `@libs/storage`, `urlencode`, `dayjs`) plus standard web globals (`fetch`, `Headers`,
 * `FormData`, `URL`, `URLSearchParams`, `atob`, `btoa`, `console`).
 */
internal object LnReaderJsBootstrap {

    @Volatile
    private var cachedScript: String? = null

    val SCRIPT: String
        get() = loadScript(context = null)

    fun loadScript(context: Context? = null): String {
        cachedScript?.let { return it }
        return synchronized(this) {
            cachedScript?.let { return it }
            val loaded = loadFromRawResource(context)
                ?: loadFromClasspath()
                ?: loadFromProjectTree()
                ?: error("Unable to load lnreader_bootstrap.js from raw resource or test classpath.")
            cachedScript = loaded
            loaded
        }
    }

    private fun loadFromRawResource(context: Context?): String? {
        if (context == null) return null
        return runCatching {
            context.resources
                ?.openRawResource(R.raw.lnreader_bootstrap)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun loadFromClasspath(): String? {
        return runCatching {
            LnReaderJsBootstrap::class.java.classLoader
                ?.getResourceAsStream("lnreader_bootstrap.js")
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun loadFromProjectTree(): String? {
        val candidates = listOf(
            File("src/main/res/raw/lnreader_bootstrap.js"),
            File("app/src/main/res/raw/lnreader_bootstrap.js"),
        )
        return candidates
            .firstOrNull { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?.takeIf { it.isNotBlank() }
    }
}
