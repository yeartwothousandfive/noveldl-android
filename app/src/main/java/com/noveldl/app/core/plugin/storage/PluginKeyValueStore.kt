package com.noveldl.app.core.plugin.storage

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-plugin scoped key-value store backing LNReader's `@libs/storage`
 * (`storage`, `localStorage`, and `sessionStorage`).
 */
interface PluginKeyValueStore {
    fun get(pluginId: String, namespace: String, key: String): String?
    fun set(pluginId: String, namespace: String, key: String, valueJson: String, expiresAtMs: Long?)
    fun delete(pluginId: String, namespace: String, key: String)
    fun clearNamespace(pluginId: String, namespace: String)
    fun clearPlugin(pluginId: String)
    fun getAllKeys(pluginId: String, namespace: String): List<String>

    companion object {
        const val DEFAULT_MAX_KEY_LENGTH = 512
        const val DEFAULT_MAX_VALUE_BYTES = 256 * 1024 // 256 KB
        const val DEFAULT_MAX_ENTRIES_PER_PLUGIN = 500
        const val DEFAULT_MAX_BYTES_PER_PLUGIN = 2 * 1024 * 1024 // 2 MB
    }
}

@Serializable
private data class StoredPluginValue(
    val valueJson: String,
    val expiresAtMs: Long? = null,
)

private object PluginKvKeyCodec {
    private const val VERSION_PREFIX = "v1"

    fun pluginPrefix(pluginId: String): String =
        "$VERSION_PREFIX:${sha256Hex(pluginId)}:"

    fun namespacePrefix(pluginId: String, namespace: String): String =
        "${pluginPrefix(pluginId)}${sha256Hex(namespace)}:"

    fun buildKey(pluginId: String, namespace: String, key: String): String =
        "${namespacePrefix(pluginId, namespace)}$key"

    fun extractUserKey(fullKey: String, pluginScopePrefix: String): String {
        val separatorIdx = fullKey.indexOf(':', startIndex = pluginScopePrefix.length)
        return if (separatorIdx >= 0) fullKey.substring(separatorIdx + 1) else ""
    }

    fun utf8ByteLength(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        val out = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            out.append(HEX_DIGITS[v ushr 4])
            out.append(HEX_DIGITS[v and 0x0F])
        }
        return out.toString()
    }

    private const val HEX_DIGITS = "0123456789abcdef"
}

class InMemoryPluginKeyValueStore(
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxKeyLength: Int = PluginKeyValueStore.DEFAULT_MAX_KEY_LENGTH,
    private val maxValueBytes: Int = PluginKeyValueStore.DEFAULT_MAX_VALUE_BYTES,
    private val maxEntriesPerPlugin: Int = PluginKeyValueStore.DEFAULT_MAX_ENTRIES_PER_PLUGIN,
    private val maxBytesPerPlugin: Int = PluginKeyValueStore.DEFAULT_MAX_BYTES_PER_PLUGIN,
) : PluginKeyValueStore {
    private val lock = Any()
    private val store = ConcurrentHashMap<String, StoredPluginValue>()

    override fun get(pluginId: String, namespace: String, key: String): String? {
        val fullKey = PluginKvKeyCodec.buildKey(pluginId, namespace, key)
        val entry = store[fullKey] ?: return null
        val expires = entry.expiresAtMs
        if (expires != null && expires <= clock()) {
            store.remove(fullKey)
            return null
        }
        return entry.valueJson
    }

    override fun set(
        pluginId: String,
        namespace: String,
        key: String,
        valueJson: String,
        expiresAtMs: Long?,
    ) {
        if (key.length > maxKeyLength) return
        val newValueBytes = PluginKvKeyCodec.utf8ByteLength(valueJson)
        if (newValueBytes > maxValueBytes) return
        val newEntryBytes = PluginKvKeyCodec.utf8ByteLength(key) + newValueBytes
        val fullKey = PluginKvKeyCodec.buildKey(pluginId, namespace, key)
        val pluginScopePrefix = PluginKvKeyCodec.pluginPrefix(pluginId)

        synchronized(lock) {
            val now = clock()
            if (expiresAtMs != null && expiresAtMs <= now) {
                store.remove(fullKey)
                return
            }
            var otherEntries = 0
            var otherBytes = 0L
            val iterator = store.entries.iterator()
            while (iterator.hasNext()) {
                val (existingKey, existingValue) = iterator.next()
                if (!existingKey.startsWith(pluginScopePrefix)) continue
                val exp = existingValue.expiresAtMs
                if (exp != null && exp <= now) {
                    iterator.remove()
                    continue
                }
                if (existingKey == fullKey) continue
                otherEntries++
                val userKey = PluginKvKeyCodec.extractUserKey(existingKey, pluginScopePrefix)
                otherBytes += PluginKvKeyCodec.utf8ByteLength(userKey) +
                    PluginKvKeyCodec.utf8ByteLength(existingValue.valueJson)
            }
            if (otherEntries + 1 > maxEntriesPerPlugin) return
            if (otherBytes + newEntryBytes > maxBytesPerPlugin) return
            store[fullKey] = StoredPluginValue(valueJson, expiresAtMs)
        }
    }

    override fun delete(pluginId: String, namespace: String, key: String) {
        synchronized(lock) {
            store.remove(PluginKvKeyCodec.buildKey(pluginId, namespace, key))
        }
    }

    override fun clearNamespace(pluginId: String, namespace: String) {
        val prefix = PluginKvKeyCodec.namespacePrefix(pluginId, namespace)
        synchronized(lock) {
            store.keys.removeIf { it.startsWith(prefix) }
        }
    }

    override fun clearPlugin(pluginId: String) {
        val prefix = PluginKvKeyCodec.pluginPrefix(pluginId)
        synchronized(lock) {
            store.keys.removeIf { it.startsWith(prefix) }
        }
    }

    override fun getAllKeys(pluginId: String, namespace: String): List<String> {
        val prefix = PluginKvKeyCodec.namespacePrefix(pluginId, namespace)
        val now = clock()
        return store.entries
            .asSequence()
            .filter { (k, v) ->
                if (!k.startsWith(prefix)) return@filter false
                val exp = v.expiresAtMs
                if (exp != null && exp <= now) {
                    store.remove(k)
                    false
                } else {
                    true
                }
            }
            .map { (k, _) -> k.removePrefix(prefix) }
            .toList()
    }
}

class SharedPreferencesPluginKeyValueStore(
    context: Context,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxKeyLength: Int = PluginKeyValueStore.DEFAULT_MAX_KEY_LENGTH,
    private val maxValueBytes: Int = PluginKeyValueStore.DEFAULT_MAX_VALUE_BYTES,
    private val maxEntriesPerPlugin: Int = PluginKeyValueStore.DEFAULT_MAX_ENTRIES_PER_PLUGIN,
    private val maxBytesPerPlugin: Int = PluginKeyValueStore.DEFAULT_MAX_BYTES_PER_PLUGIN,
) : PluginKeyValueStore {
    private val lock = Any()
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val sessionStore = InMemoryPluginKeyValueStore(
        clock = clock,
        maxKeyLength = maxKeyLength,
        maxValueBytes = maxValueBytes,
        maxEntriesPerPlugin = maxEntriesPerPlugin,
        maxBytesPerPlugin = maxBytesPerPlugin,
    )

    override fun get(pluginId: String, namespace: String, key: String): String? {
        if (namespace == NAMESPACE_SESSION) {
            return sessionStore.get(pluginId, namespace, key)
        }
        val fullKey = PluginKvKeyCodec.buildKey(pluginId, namespace, key)
        val raw = prefs.getString(fullKey, null) ?: return null
        val entry = runCatching { json.decodeFromString<StoredPluginValue>(raw) }.getOrNull()
            ?: return null
        val expires = entry.expiresAtMs
        if (expires != null && expires <= clock()) {
            prefs.edit().remove(fullKey).apply()
            return null
        }
        return entry.valueJson
    }

    override fun set(
        pluginId: String,
        namespace: String,
        key: String,
        valueJson: String,
        expiresAtMs: Long?,
    ) {
        if (namespace == NAMESPACE_SESSION) {
            sessionStore.set(pluginId, namespace, key, valueJson, expiresAtMs)
            return
        }
        if (key.length > maxKeyLength) return
        val newValueBytes = PluginKvKeyCodec.utf8ByteLength(valueJson)
        if (newValueBytes > maxValueBytes) return
        val newEntryBytes = PluginKvKeyCodec.utf8ByteLength(key) + newValueBytes
        val fullKey = PluginKvKeyCodec.buildKey(pluginId, namespace, key)
        val pluginScopePrefix = PluginKvKeyCodec.pluginPrefix(pluginId)

        synchronized(lock) {
            val now = clock()
            if (expiresAtMs != null && expiresAtMs <= now) {
                prefs.edit().remove(fullKey).apply()
                return
            }
            val expiredKeys = mutableListOf<String>()
            var otherEntries = 0
            var otherBytes = 0L
            for ((existingKey, raw) in prefs.all) {
                if (!existingKey.startsWith(pluginScopePrefix)) continue
                val rawString = raw as? String ?: continue
                val parsed = runCatching { json.decodeFromString<StoredPluginValue>(rawString) }
                    .getOrNull()
                if (parsed == null) {
                    expiredKeys += existingKey
                    continue
                }
                val exp = parsed.expiresAtMs
                if (exp != null && exp <= now) {
                    expiredKeys += existingKey
                    continue
                }
                if (existingKey == fullKey) continue
                otherEntries++
                val userKey = PluginKvKeyCodec.extractUserKey(existingKey, pluginScopePrefix)
                otherBytes += PluginKvKeyCodec.utf8ByteLength(userKey) +
                    PluginKvKeyCodec.utf8ByteLength(parsed.valueJson)
            }

            if (otherEntries + 1 > maxEntriesPerPlugin || otherBytes + newEntryBytes > maxBytesPerPlugin) {
                if (expiredKeys.isNotEmpty()) {
                    val editor = prefs.edit()
                    expiredKeys.forEach { editor.remove(it) }
                    editor.apply()
                }
                return
            }

            val encoded = json.encodeToString(StoredPluginValue(valueJson, expiresAtMs))
            val editor = prefs.edit()
            expiredKeys.forEach { editor.remove(it) }
            editor.putString(fullKey, encoded)
            editor.apply()
        }
    }

    override fun delete(pluginId: String, namespace: String, key: String) {
        if (namespace == NAMESPACE_SESSION) {
            sessionStore.delete(pluginId, namespace, key)
            return
        }
        synchronized(lock) {
            prefs.edit().remove(PluginKvKeyCodec.buildKey(pluginId, namespace, key)).apply()
        }
    }

    override fun clearNamespace(pluginId: String, namespace: String) {
        if (namespace == NAMESPACE_SESSION) {
            sessionStore.clearNamespace(pluginId, namespace)
            return
        }
        val prefix = PluginKvKeyCodec.namespacePrefix(pluginId, namespace)
        synchronized(lock) {
            val editor = prefs.edit()
            prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    override fun clearPlugin(pluginId: String) {
        sessionStore.clearPlugin(pluginId)
        val prefix = PluginKvKeyCodec.pluginPrefix(pluginId)
        synchronized(lock) {
            val editor = prefs.edit()
            prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    override fun getAllKeys(pluginId: String, namespace: String): List<String> {
        if (namespace == NAMESPACE_SESSION) {
            return sessionStore.getAllKeys(pluginId, namespace)
        }
        val prefix = PluginKvKeyCodec.namespacePrefix(pluginId, namespace)
        val now = clock()
        val expiredKeys = mutableListOf<String>()
        val activeKeys = mutableListOf<String>()
        synchronized(lock) {
            for ((fullKey, raw) in prefs.all) {
                if (!fullKey.startsWith(prefix)) continue
                val rawString = raw as? String ?: continue
                val entry = runCatching { json.decodeFromString<StoredPluginValue>(rawString) }
                    .getOrNull() ?: continue
                val expires = entry.expiresAtMs
                if (expires != null && expires <= now) {
                    expiredKeys += fullKey
                } else {
                    activeKeys += fullKey.removePrefix(prefix)
                }
            }
            if (expiredKeys.isNotEmpty()) {
                val editor = prefs.edit()
                expiredKeys.forEach { editor.remove(it) }
                editor.apply()
            }
        }
        return activeKeys
    }

    companion object {
        private const val PREFS_NAME = "noveldl_plugin_kv"
        const val NAMESPACE_SESSION = "session"
    }
}
