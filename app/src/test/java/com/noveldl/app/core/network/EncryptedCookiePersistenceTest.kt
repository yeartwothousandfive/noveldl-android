package com.noveldl.app.core.network

import android.content.SharedPreferences
import android.content.SharedPreferences.Editor
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import okhttp3.Cookie
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import kotlinx.serialization.json.Json

/**
 * Fake [CookieCrypto] that is reversible, so save/load round-trips work in a plain JVM
 * unit test without the Android Keystore.
 */
private class ReversibleFakeCrypto : CookieCrypto {
    override fun encryptToBase64(plaintext: String): String = "enc:${plaintext.length}:$plaintext"
    override fun decryptFromBase64(ciphertext: String): String {
        val body = ciphertext.substring("enc:".length)
        val parts = body.split(':', limit = 2)
        if (parts.size != 2 || parts[0].toInt() != parts[1].length) {
            throw IllegalArgumentException("invalid ciphertext")
        }
        return parts[1]
    }
}

/** Fake [CookieCrypto] whose decryption always fails (legacy plaintext or lost key). */
private class FailingCrypto : CookieCrypto {
    override fun encryptToBase64(plaintext: String): String = "garbage"
    override fun decryptFromBase64(ciphertext: String): String =
        throw IllegalStateException("key unavailable")
}

/** In-memory [SharedPreferences] fake — the real class is Android-only. */
private class FakePrefs : SharedPreferences {
    val values = mutableMapOf<String, String>()

    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defaultValue: String?): String? =
        values[key] ?: defaultValue
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = defaultValue
    override fun getInt(key: String, defaultValue: Int): Int = defaultValue
    override fun getLong(key: String, defaultValue: Long): Long = defaultValue
    override fun getFloat(key: String, defaultValue: Float): Float = defaultValue
    override fun getStringSet(key: String, defaultValue: Set<String>?): Set<String>? =
        defaultValue
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun edit(): Editor = FakeEditor(this)
    override fun registerOnSharedPreferenceChangeListener(
        listener: OnSharedPreferenceChangeListener,
    ) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: OnSharedPreferenceChangeListener,
    ) = Unit

    private class FakeEditor(private val prefs: FakePrefs) : Editor {
        override fun putString(key: String, value: String?): Editor {
            if (value == null) prefs.values.remove(key) else prefs.values[key] = value
            return this
        }
        override fun putBoolean(key: String, value: Boolean): Editor = this
        override fun putInt(key: String, value: Int): Editor = this
        override fun putLong(key: String, value: Long): Editor = this
        override fun putFloat(key: String, value: Float): Editor = this
        override fun putStringSet(key: String, values: Set<String>?): Editor = this
        override fun remove(key: String): Editor {
            prefs.values.remove(key)
            return this
        }
        override fun clear(): Editor {
            prefs.values.clear()
            return this
        }
        override fun commit(): Boolean = true
        override fun apply() = Unit
    }
}

class EncryptedCookiePersistenceTest {

    private lateinit var prefs: FakePrefs
    private lateinit var persistence: EncryptedCookiePersistence

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun clearanceCookie(): Cookie = Cookie.Builder()
        .name("cf_clearance")
        .value("session_token_abc")
        .domain("novel.example.com")
        .path("/")
        .expiresAt(System.currentTimeMillis() + 86_400_000)
        .build()

    @Before
    fun setUp() {
        prefs = FakePrefs()
        persistence = EncryptedCookiePersistence(prefs, json, ReversibleFakeCrypto())
    }

    @Test
    fun saveAndLoadRoundTripsWithoutStoringPlaintext() {
        val cookie = StoredCookie.from(clearanceCookie())
        assertEquals("cf_clearance", cookie.name)
        assertEquals("session_token_abc", cookie.value)

        persistence.save(listOf(cookie))

        val stored = prefs.values[EncryptedCookiePersistence.KEY_COOKIES]
        assertTrue("Ciphertext must be stored", !stored.isNullOrBlank())
        assertFalse("Plaintext cookie value must not be stored at rest",
            stored!!.contains("session_token_abc"))

        val loaded = persistence.load()
        assertEquals(1, loaded.size)
        assertEquals("cf_clearance", loaded.first().name)
        assertEquals("session_token_abc", loaded.first().value)
    }

    @Test
    fun legacyPlaintextCookiesAreInvalidatedOnUpgrade() {
        prefs.values[EncryptedCookiePersistence.KEY_COOKIES] =
            """[{"name":"cf_clearance","value":"legacy_plaintext","expiresAt":999999999999,"domain":"novel.example.com","path":"/","secure":true,"httpOnly":true,"hostOnly":true}]"""
        assertTrue("Undecryptable legacy cookies must be invalidated", persistence.load().isEmpty())
    }

    @Test
    fun tamperedCiphertextYieldsEmptyList() {
        val cookie = StoredCookie.from(clearanceCookie())
        persistence.save(listOf(cookie))

        val key = EncryptedCookiePersistence.KEY_COOKIES
        prefs.values[key] = prefs.values[key]!!.replace("session_token_abc", "tampered")
        assertTrue("Tampered ciphertext must not be decrypted", persistence.load().isEmpty())
    }

    @Test
    fun failingCryptoYieldsEmptyList() {
        val failing = EncryptedCookiePersistence(prefs, json, FailingCrypto())
        val cookie = StoredCookie.from(clearanceCookie())
        failing.save(listOf(cookie))
        assertTrue("Decryption failure must yield an empty cookie list", failing.load().isEmpty())
    }

    @Test
    fun emptyPrefsYieldsEmptyList() {
        assertTrue(persistence.load().isEmpty())
    }
}
