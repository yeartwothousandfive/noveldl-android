package com.noveldl.app.core.network

import android.content.SharedPreferences
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Persists [StoredCookie] JSON encrypted at rest through [CookieCrypto], backed by a regular
 * `SharedPreferences` file. The ciphertext itself carries no credentials; only the
 * device-bound key in the Android Keystore can decrypt it.
 *
 * Upgrade path: existing installs stored plaintext cookie JSON under `noveldl_cookies`.
 * Decryption of legacy plaintext fails on first load after the upgrade, so cookies are
 * invalidated and users re-solve Cloudflare challenges — acceptable per plan 004. Tampered
 * or key-lost ciphertext is treated the same way.
 */
class EncryptedCookiePersistence(
    private val prefs: SharedPreferences,
    private val json: Json,
    private val crypto: CookieCrypto,
    private val onSaveError: ((Throwable) -> Unit)? = null,
) : CookiePersistence {
    override fun load(): List<StoredCookie> {
        val raw = prefs.getString(KEY_COOKIES, null) ?: return emptyList()
        return runCatching {
            val decrypted = crypto.decryptFromBase64(raw)
            json.decodeFromString<List<StoredCookie>>(decrypted)
        }.getOrDefault(emptyList())
    }

    override fun save(cookies: List<StoredCookie>) {
        runCatching {
            val encoded = json.encodeToString(cookies)
            prefs.edit().putString(KEY_COOKIES, crypto.encryptToBase64(encoded)).apply()
        }.onFailure { err ->
            onSaveError?.invoke(err)
        }
    }

    companion object {
        internal const val PREFS_NAME = "noveldl_cookies"
        internal const val KEY_COOKIES = "cookies_json"
    }
}
