package com.noveldl.app.core.plugin.storage

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
}

@Serializable
private data class StoredPluginValue(
    val valueJson: String,
    val expiresAtMs: Long? = null,
)

class InMemoryPluginKeyValueStore(
    private val clock: () -> Long = System::currentTimeMillis,
) : PluginKeyValueStore {
    private val store = ConcurrentHashMap<String, StoredPluginValue>()

    override fun get(pluginId: String, namespace: String, key: String): String? {
        val fullKey = buildKey(pluginId, namespace, key)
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
        store[buildKey(pluginId, namespace, key)] = StoredPluginValue(valueJson, expiresAtMs)
    }

    override fun delete(pluginId: String, namespace: String, key: String) {
        store.remove(buildKey(pluginId, namespace, key))
    }

    override fun clearNamespace(pluginId: String, namespace: String) {
        val prefix = buildPrefix(pluginId, namespace)
        store.keys.removeIf { it.startsWith(prefix) }
    }

    override fun clearPlugin(pluginId: String) {
        val prefix = "$pluginId::"
        store.keys.removeIf { it.startsWith(prefix) }
    }

    override fun getAllKeys(pluginId: String, namespace: String): List<String> {
        val prefix = buildPrefix(pluginId, namespace)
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

    private fun buildPrefix(pluginId: String, namespace: String): String = "$pluginId::$namespace::"
    private fun buildKey(pluginId: String, namespace: String, key: String): String =
        "${buildPrefix(pluginId, namespace)}$key"
}

class SharedPreferencesPluginKeyValueStore(
    context: Context,
    private val json: Json,
    private val clock: () -> Long = System::currentTimeMillis,
) : PluginKeyValueStore {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val sessionStore = InMemoryPluginKeyValueStore(clock)

    override fun get(pluginId: String, namespace: String, key: String): String? {
        if (namespace == NAMESPACE_SESSION) {
            return sessionStore.get(pluginId, namespace, key)
        }
        val fullKey = buildKey(pluginId, namespace, key)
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
        val encoded = json.encodeToString(StoredPluginValue(valueJson, expiresAtMs))
        prefs.edit().putString(buildKey(pluginId, namespace, key), encoded).apply()
    }

    override fun delete(pluginId: String, namespace: String, key: String) {
        if (namespace == NAMESPACE_SESSION) {
            sessionStore.delete(pluginId, namespace, key)
            return
        }
        prefs.edit().remove(buildKey(pluginId, namespace, key)).apply()
    }

    override fun clearNamespace(pluginId: String, namespace: String) {
        if (namespace == NAMESPACE_SESSION) {
            sessionStore.clearNamespace(pluginId, namespace)
            return
        }
        val prefix = buildPrefix(pluginId, namespace)
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    override fun clearPlugin(pluginId: String) {
        sessionStore.clearPlugin(pluginId)
        val prefix = "$pluginId::"
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    override fun getAllKeys(pluginId: String, namespace: String): List<String> {
        if (namespace == NAMESPACE_SESSION) {
            return sessionStore.getAllKeys(pluginId, namespace)
        }
        val prefix = buildPrefix(pluginId, namespace)
        val now = clock()
        val expiredKeys = mutableListOf<String>()
        val activeKeys = mutableListOf<String>()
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
        return activeKeys
    }

    private fun buildPrefix(pluginId: String, namespace: String): String = "$pluginId::$namespace::"
    private fun buildKey(pluginId: String, namespace: String, key: String): String =
        "${buildPrefix(pluginId, namespace)}$key"

    companion object {
        private const val PREFS_NAME = "noveldl_plugin_kv"
        const val NAMESPACE_SESSION = "session"
    }
}
