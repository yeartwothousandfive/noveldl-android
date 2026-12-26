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
import java.security.InvalidAlgorithmParameterException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json

/**
 * Fake [CookieCrypto] that is reversible, so save/load round-trips work in a plain JVM
 * unit test without the Android Keystore.
 */
private class ReversibleFakeCrypto : CookieCrypto {
    override fun encryptToBase64(plaintext: String): String =
        Base64.getEncoder().encodeToString(plaintext.toByteArray(Charsets.UTF_8))

    override fun decryptFromBase64(ciphertext: String): String =
        String(Base64.getDecoder().decode(ciphertext), Charsets.UTF_8)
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
        prefs.values[key] = prefs.values[key]!! + "!!!invalid!!!"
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

    @Test
    fun saveEncryptionFailureDoesNotThrowAndReportsError() {
        var reported: Throwable? = null
        val throwingCrypto = object : CookieCrypto {
            override fun encryptToBase64(plaintext: String): String =
                throw InvalidAlgorithmParameterException("Caller-provided IV not permitted")

            override fun decryptFromBase64(ciphertext: String): String = ciphertext
        }
        val resilient = EncryptedCookiePersistence(
            prefs = prefs,
            json = json,
            crypto = throwingCrypto,
            onSaveError = { reported = it },
        )

        resilient.save(listOf(StoredCookie.from(clearanceCookie())))

        assertTrue("Encryption error should be reported via callback", reported is InvalidAlgorithmParameterException)
        assertFalse("Failed save must not write plaintext or corrupt prefs", prefs.contains(EncryptedCookiePersistence.KEY_COOKIES))
    }

    @Test
    fun cipherGeneratedAesGcmIvFormatRoundTripsWithRandomizedCiphertext() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val jcaGcmCrypto = object : CookieCrypto {
            override fun encryptToBase64(plaintext: String): String {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                val iv = cipher.iv
                assertEquals(12, iv.size)
                val body = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
                return Base64.getEncoder().encodeToString(iv + body)
            }

            override fun decryptFromBase64(ciphertext: String): String {
                val data = Base64.getDecoder().decode(ciphertext)
                val iv = data.copyOfRange(0, 12)
                val body = data.copyOfRange(12, data.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
                return String(cipher.doFinal(body), Charsets.UTF_8)
            }
        }

        val gcmPersistence = EncryptedCookiePersistence(prefs, json, jcaGcmCrypto)
        val cookie = StoredCookie.from(clearanceCookie())

        gcmPersistence.save(listOf(cookie))
        val firstStored = prefs.values[EncryptedCookiePersistence.KEY_COOKIES]!!
        assertFalse(firstStored.contains("session_token_abc"))

        val loaded = gcmPersistence.load()
        assertEquals(1, loaded.size)
        assertEquals("cf_clearance", loaded.first().name)
        assertEquals("session_token_abc", loaded.first().value)

        gcmPersistence.save(listOf(cookie))
        val secondStored = prefs.values[EncryptedCookiePersistence.KEY_COOKIES]!!
        assertFalse("Fresh cipher-generated IV must produce distinct ciphertext", firstStored == secondStored)
    }
}
